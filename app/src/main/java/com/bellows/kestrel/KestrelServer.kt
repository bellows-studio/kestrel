package com.bellows.kestrel

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import fi.iki.elonen.NanoHTTPD.newChunkedResponse
import fi.iki.elonen.NanoHTTPD.newFixedLengthResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * HTTP API + static web UI.
 *
 *   GET    /                      web UI (assets/web)
 *   GET    /api/status            model / engine state
 *   GET    /api/chats             chat list
 *   GET    /api/chats/{id}/messages
 *   DELETE /api/chats/{id}
 *   POST   /api/chat              multipart FormData (image?, message, visualize, chat_id,
 *                                 truncate_after) or JSON (message, image?, ...)  ->  SSE
 *   DELETE /api/facts             clear long-term memory
 */
class KestrelServer(
    private val app: Context,
    port: Int,
    private val db: Database
) : NanoHTTPD(port) {

    private val prefs = app.getSharedPreferences("kestrel", Context.MODE_PRIVATE)

    private companion object {
        /** Added to the system prompt when the web UI's flowchart toggle is on. */
        const val VISUALIZE_PROMPT =
            "You are an expert Java Tutor. Output the Java code. Then output a flowchart using strict " +
                "Mermaid.js syntax inside a ```mermaid code block. Do not use special characters in node brackets."
    }

    // Single worker: generations run strictly one after another.
    private val worker = Executors.newSingleThreadExecutor()

    // text/event-stream would otherwise be gzip-buffered when the browser sends Accept-Encoding: gzip.
    override fun useGzipWhenAccepted(r: Response?): Boolean = false

    override fun stop() {
        super.stop()
        worker.shutdownNow()
    }

    override fun serve(session: IHTTPSession): Response =
        try {
            route(session)
        } catch (e: Throwable) {
            err(Status.INTERNAL_ERROR, e.message ?: e.javaClass.simpleName)
        }

    private fun route(s: IHTTPSession): Response {
        val uri = s.uri
        val m = s.method
        val p = uri.trim('/').split('/')
        return when {
            m == Method.GET && (uri == "/" || uri == "/index.html") -> asset("web/index.html", "text/html")
            m == Method.GET && uri == "/style.css" -> asset("web/style.css", "text/css")
            m == Method.GET && uri == "/app.js" -> asset("web/app.js", "application/javascript")
            m == Method.GET && uri == "/api/status" -> status()
            m == Method.GET && uri == "/api/chats" -> json(db.listChats())
            m == Method.GET && p.size == 4 && p[0] == "api" && p[1] == "chats" && p[3] == "messages" ->
                messages(p[2])
            m == Method.DELETE && p.size == 3 && p[0] == "api" && p[1] == "chats" -> deleteChat(p[2])
            m == Method.DELETE && uri == "/api/facts" -> {
                db.clearFacts()
                json(JSONObject().put("ok", true))
            }
            m == Method.POST && uri == "/api/chat" -> chat(s)
            else -> err(Status.NOT_FOUND, "Not found")
        }
    }

    // ---------- simple endpoints ----------

    private fun status(): Response {
        val path = prefs.getString("model_path", null)
        return json(
            JSONObject()
                .put("state", LlamaEngine.state.name)
                .put("message", LlamaEngine.message)
                .put("model", if (path != null) File(path).name else "")
                .put("vision", visionReady())
                .put("version", app.packageManager.getPackageInfo(app.packageName, 0).versionName)
        )
    }

    /** True when a vision model and its projector are imported. Vision is optional (ADR-0002). */
    private fun visionReady(): Boolean {
        val v = prefs.getString("vision_path", null)
        val p = prefs.getString("mmproj_path", null)
        return v != null && p != null && File(v).exists() && File(p).exists()
    }

    private fun messages(idText: String): Response {
        val id = idText.toLongOrNull() ?: return err(Status.BAD_REQUEST, "Bad chat id")
        val arr = JSONArray()
        for (m in db.messages(id)) {
            arr.put(JSONObject().put("role", m.role).put("content", m.content))
        }
        return json(arr)
    }

    private fun deleteChat(idText: String): Response {
        val id = idText.toLongOrNull() ?: return err(Status.BAD_REQUEST, "Bad chat id")
        db.deleteChat(id)
        // Queue the KV-cache cleanup behind any running generation.
        worker.execute { LlamaEngine.forgetChat(id) }
        return json(JSONObject().put("ok", true))
    }

    // ---------- chat (SSE) ----------

    /** One /api/chat request, from either multipart FormData (the web UI) or a JSON body. */
    private class ChatReq(
        val text: String,
        val imagePath: String?,      // normalised JPEG in the app cache, deleted after the reply
        val visualize: Boolean,
        val chatId: Long,
        val truncateAfter: Long?,
        val resume: Boolean,
        val maxTokens: Int?,
        val temperature: Float?
    )

    private class BadRequest(msg: String) : Exception(msg)

    private fun parseChat(s: IHTTPSession): ChatReq {
        val contentType = (s.headers["content-type"] ?: "").lowercase()
        val files = HashMap<String, String>()
        s.parseBody(files)

        if (contentType.startsWith("multipart/form-data") ||
            contentType.startsWith("application/x-www-form-urlencoded")
        ) {
            val p = s.parms
            var image: String? = null
            val tmp = files["image"]
            if (tmp != null && File(tmp).length() > 0) {
                // NanoHTTPD deletes its temp file when the request ends; the worker runs later.
                val dst = File(app.cacheDir, "upload_${System.nanoTime()}.jpg")
                try {
                    ImageUtil.normalize(tmp, dst)
                } catch (e: Exception) {
                    dst.delete()
                    throw BadRequest("Could not read that image: ${e.message}")
                }
                image = dst.absolutePath
            }
            val tr = p["truncate_after"]?.trim().orEmpty()
            val trunc = if (tr.isEmpty()) null else
                tr.toLongOrNull()?.takeIf { it >= 0 }
                    ?: throw BadRequest("truncate_after must be a non-negative integer")
            return ChatReq(
                text = (p["message"] ?: "").trim(),
                imagePath = image,
                visualize = p["visualize"].equals("true", ignoreCase = true),
                chatId = p["chat_id"]?.trim()?.toLongOrNull() ?: -1L,
                truncateAfter = trunc,
                resume = p["continue"].equals("true", ignoreCase = true),
                maxTokens = p["max_tokens"]?.toIntOrNull(),
                temperature = p["temperature"]?.toFloatOrNull()
            )
        }

        // JSON body (curl, scripts)
        val body = JSONObject(files["postData"] ?: "{}")
        var trunc: Long? = null
        if (body.has("truncate_after") && !body.isNull("chat_id")) {
            val v = body.opt("truncate_after")
            if (v != null && v != JSONObject.NULL) {
                if ((v !is Int && v !is Long) || (v as Number).toLong() < 0) {
                    throw BadRequest("truncate_after must be a non-negative integer")
                }
                trunc = v.toLong()
            }
        }
        // A JSON caller passes a server-local image path; multipart callers upload bytes.
        val jsonImage = body.optString("image", "").trim().ifEmpty { null }
        if (jsonImage != null && !File(jsonImage).isFile) {
            throw BadRequest("Image file not found: $jsonImage")
        }
        return ChatReq(
            text = body.optString("message", "").trim(),
            imagePath = jsonImage?.let { p ->
                // Same normalised-cache-copy flow as multipart: the caller's file is never
                // touched, and the temp copy is deleted after the reply.
                val dst = File(app.cacheDir, "upload_\${System.nanoTime()}.jpg")
                try {
                    ImageUtil.normalize(p, dst)
                } catch (e: Exception) {
                    dst.delete()
                    throw BadRequest("Could not read that image: \${e.message}")
                }
                dst.absolutePath
            },
            visualize = body.optBoolean("visualize", false),
            chatId = body.optLong("chat_id", -1L),
            truncateAfter = trunc,
            resume = body.optBoolean("continue", false),
            maxTokens = if (body.has("max_tokens")) body.optInt("max_tokens") else null,
            temperature = if (body.has("temperature")) body.optDouble("temperature").toFloat() else null
        )
    }

    /**
     * Routing matrix (has_image, has_text, visualize):
     *
     *   img txt viz | what happens
     *   ------------+--------------------------------------------------------------------------
     *    -   -   *  | 400 "Send a message or attach an image."  (returned before anything starts)
     *    -   Y   -  | Coder answers the text
     *    -   Y   Y  | Coder answers the text, Java Tutor prompt -> code + ```mermaid flowchart
     *    Y   -   -  | Vision reads the image, Coder explains / solves the extracted text
     *    Y   -   Y  | same, with the Java Tutor + flowchart prompt
     *    Y   Y   -  | Vision reads the image, Coder answers the typed text about the extracted text
     *    Y   Y   Y  | same, with the Java Tutor + flowchart prompt
     */
    private fun chat(s: IHTTPSession): Response {
        val req = try {
            parseChat(s)
        } catch (e: BadRequest) {
            return err(Status.BAD_REQUEST, e.message ?: "Bad request")
        }
        val hasImage = req.imagePath != null
        val hasText = req.text.isNotEmpty()
        if (!req.resume && !hasImage && !hasText) {
            return err(Status.BAD_REQUEST, "Send a message or attach an image.")
        }
        if (hasImage && !visionReady()) {
            req.imagePath?.let { File(it).delete() }
            return err(Status.BAD_REQUEST, "No vision model imported. Add a vision model + projector, then restart the server.")
        }

        val format = ChatFormat.from(prefs.getString("format", null))
        // Thinking models need room to reason and IBM recommends temperature 1.0 for Granite 4.2.
        val maxTokens = (req.maxTokens ?: if (format.thinks) 3072 else 1024).coerceIn(16, 4096)
        val temperature = (req.temperature ?: if (format.thinks) 1.0f else 0.7f).coerceIn(0f, 2f)

        // "continue": carry on the last reply of this chat instead of sending a new message.
        if (req.resume) {
            if (req.chatId <= 0 || !db.chatExists(req.chatId)) {
                req.imagePath?.let { File(it).delete() }
                return err(Status.BAD_REQUEST, "Nothing to continue")
            }
            return stream(Job(req.chatId, true, format, maxTokens, temperature, req))
        }

        var chatId = req.chatId
        var existing = true
        if (chatId <= 0 || !db.chatExists(chatId)) {
            chatId = db.createChat(req.text.ifEmpty { "Image" }.replace('\n', ' ').take(40))
            existing = false
        }
        return stream(Job(chatId, existing, format, maxTokens, temperature, req))
    }

    private class Job(
        val chatId: Long,
        val existingChat: Boolean,
        val format: ChatFormat,
        val maxTokens: Int,
        val temperature: Float,
        val req: ChatReq
    )

    /** What a resumed reply needs: the prompt (ending mid-reply), the text so far, and the row to update. */
    private class Resume(val prompt: String, val prior: String, val assistantId: Long?)

    /** Runs on the worker thread, after any generation the user just stopped has finished saving. */
    private fun buildResume(
        cid: Long, format: ChatFormat, maxTokens: Int, extraSystem: String?
    ): Resume? {
        val msgs = db.messages(cid)
        if (msgs.isEmpty()) return null
        val a = if (msgs.last().role == "assistant") msgs.last() else null
        val uIdx = msgs.lastIndex - (if (a != null) 1 else 0)
        if (uIdx < 0 || msgs[uIdx].role != "user") return null
        val prior = a?.content ?: ""
        val budget = (Memory.budgetChars(LlamaEngine.N_CTX, maxTokens) - prior.length).coerceAtLeast(1500)
        val base = Memory.buildPrompt(
            db, cid, msgs[uIdx].content, format, budget,
            skipLast = if (a != null) 2 else 1, extraSystem = extraSystem
        )
        return Resume(base + ChatFormat.resumeText(prior, format.thinks), prior, a?.id)
    }

    /** SSE stream for one request: status lines ("fake thinking"), then tokens. */
    private fun stream(job: Job): Response {
        val cid = job.chatId
        val format = job.format
        val req = job.req
        val q = QueueInputStream()
        q.push(sse(JSONObject().put("chat_id", cid)))

        worker.execute {
            val reply = StringBuilder()
            val split = if (format.thinks) ThinkSplitter(true) else null
            val emit: (Boolean, String) -> Unit = { thought, t ->
                q.push(sse(JSONObject().put(if (thought) "thinking" else "token", t)))
            }
            val thinkLine: (String) -> Unit = { t -> q.push(sse(JSONObject().put("thinking", t))) }
            var failed = false
            var limited = false
            var userSaved = job.existingChat   // a brand-new chat with no saved message gets removed again
            var resumeId: Long? = null
            try {
                if (!q.closed) {
                    val extraSystem = if (req.visualize) VISUALIZE_PROMPT else null
                    val prompt: String = if (req.resume) {
                        thinkLine("\uD83E\uDDE0 Analyzing logic...\n")
                        val r = buildResume(cid, format, job.maxTokens, extraSystem)
                            ?: throw IllegalStateException("Nothing to continue")
                        resumeId = r.assistantId
                        if (split != null) split.seed(r.prior) else reply.append(r.prior)
                        r.prompt
                    } else {
                        // 1. image -> text
                        var ocrText = ""
                        if (req.imagePath != null) {
                            thinkLine("\uD83D\uDC41\uFE0F Reading image...\n")
                            ocrText = LlamaEngine.extractText(req.imagePath, thinkLine)   // swaps Coder <-> Vision
                            if (ocrText.isBlank() && req.text.isEmpty()) {
                                throw IllegalStateException("No text could be read from that image.")
                            }
                        }
                        // 2. statuses
                        thinkLine("\uD83E\uDDE0 Analyzing logic...\n")
                        if (req.visualize) thinkLine("\uD83D\uDCCA Structuring flowchart...\n")

                        // 3. user turn + RAG prompt (truncate + build + insert, atomically)
                        val userContent = buildString {
                            append(req.text)
                            if (ocrText.isNotBlank()) {
                                if (isNotEmpty()) append("\n\n")
                                append("\uD83D\uDCCE Text extracted from attached image (OCR):\n```\n")
                                append(ocrText.take(6000))
                                append("\n```")
                                if (req.text.isEmpty()) {
                                    append("\n\nExplain what this is. If it is code or a programming task, review or solve it.")
                                }
                            }
                        }
                        val trunc = if (job.existingChat) req.truncateAfter else null
                        val pr = db.inTransaction {
                            if (trunc != null) db.truncateMessages(cid, trunc)
                            val p0 = Memory.buildPrompt(
                                db, cid, userContent, format,
                                Memory.budgetChars(LlamaEngine.N_CTX, job.maxTokens),
                                extraSystem = extraSystem
                            )
                            db.addMessage(cid, "user", userContent)
                            p0
                        }
                        userSaved = true
                        db.touchChat(cid)
                        Memory.learn(db, req.text)
                        pr
                    }

                    if (LlamaEngine.state != LlamaEngine.State.READY) {
                        failed = true
                        q.push(sse(JSONObject().put("error", LlamaEngine.message)))
                    } else if (!q.closed) {
                        limited = LlamaEngine.generate(
                            cid, prompt, format.stops, job.maxTokens, job.temperature
                        ) { piece ->
                            if (split != null) {
                                split.feed(piece, emit)
                            } else {
                                reply.append(piece)
                                q.push(sse(JSONObject().put("token", piece)))
                            }
                            !q.closed
                        }
                        split?.finish(emit)
                        if (limited) q.push(sse(JSONObject().put("truncated", true)))
                    }
                }
            } catch (t: Throwable) {
                failed = true
                q.push(sse(JSONObject().put("error", t.message ?: t.javaClass.simpleName)))
            } finally {
                // Partial replies are saved too, so "Continue" can pick them up later.
                val r = if (split != null) split.stored() else reply.toString().trim()
                if (r.isNotEmpty() && userSaved) {
                    val id = resumeId
                    if (id != null) db.updateMessage(id, r) else db.addMessage(cid, "assistant", r)
                }
                if (!userSaved) db.deleteChat(cid)
                req.imagePath?.let { File(it).delete() }
                if (split != null && !failed && !limited && !q.closed && split.answer.isBlank()) {
                    q.push(sse(JSONObject().put("error", "The model stopped without giving an answer.")))
                }
                q.push(sse(JSONObject().put("done", true)))
                q.finish()
            }
        }

        val resp = newChunkedResponse(Status.OK, "text/event-stream; charset=utf-8", q)
        resp.addHeader("Cache-Control", "no-cache")
        resp.addHeader("X-Accel-Buffering", "no")
        return resp
    }

    // ---------- helpers ----------

    private fun sse(o: JSONObject) = "data: $o\n\n"

    private fun json(o: Any): Response =
        newFixedLengthResponse(Status.OK, "application/json; charset=utf-8", o.toString())

    private fun err(status: Status, msg: String): Response =
        newFixedLengthResponse(
            status, "application/json; charset=utf-8", JSONObject().put("error", msg).toString()
        )

    private fun asset(path: String, mime: String): Response =
        try {
            val bytes = app.assets.open(path).use { it.readBytes() }
            newFixedLengthResponse(
                Status.OK, "$mime; charset=utf-8", ByteArrayInputStream(bytes), bytes.size.toLong()
            ).also { it.addHeader("Cache-Control", "no-cache") }
        } catch (e: IOException) {
            err(Status.NOT_FOUND, "Not found")
        }
}

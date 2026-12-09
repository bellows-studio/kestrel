package com.bellows.kestrel

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Owns the loaded model and context. One generation at a time (guarded by [lock]).
 * Each chat gets its own saved KV-cache file; it is swapped in when you switch chats and
 * written back when you switch away, so long chats don't need their history re-processed.
 */
object LlamaEngine {

    enum class State { IDLE, LOADING, READY, ERROR }

    @Volatile
    var state = State.IDLE
        private set

    @Volatile
    var message = "No model loaded"
        private set

    const val N_CTX = 6144   // room for a thinking model's reasoning + the reply

    /**
     * true  = the Coder model is unloaded while the Vision model reads an image, then reloaded
     *         (lowest RAM use, costs a few seconds per image).
     * false = the Coder stays loaded; Vision is loaded next to it for the image only.
     * Both are fine on 12 GB; leave true if you want the smallest footprint.
     */
    const val SWAP_MODELS = true

    private const val MEDIA_MARKER = "<__media__>"   // where mtmd puts the image in the prompt
    // Prompt for the vision model. This is ChatML with the image as the only user content, which
    // is what LightOnOCR-style OCR models expect. If a different vision model answers oddly,
    // this is the one line to change (keep MEDIA_MARKER in it).
    private const val VISION_PROMPT = "<|im_start|>user\n$MEDIA_MARKER<|im_end|>\n<|im_start|>assistant\n"
    private const val VISION_N_CTX = 4096
    private const val VISION_MAX_TOKENS = 1536

    private val lock = Any()
    @Volatile
    private var abortAll = false
    private var model = 0L
    private var ctx = 0L
    private var activeChat = -1L
    private var kvDir: File? = null
    private var textPath: String? = null
    private var threads = 4

    private var visionPath: String? = null
    private var mmprojPath: String? = null

    /**
     * The Coder (text model) is required. The Vision model and its projector (mmproj) are
     * optional (ADR-0002): pass null when they are not imported and vision simply stays off.
     * A half-imported pair (one file present, the other missing) also runs text-only.
     * [useGpu] = "Force GPU inference": every layer on the Vulkan GPU instead of the CPU.
     */
    fun load(
        context: Context,
        textPath: String,
        visionPath: String?,
        mmprojPath: String?,
        useGpu: Boolean
    ) {
        if (state == State.LOADING || state == State.READY) return
        if (!File(textPath).exists()) {
            fail("Missing: text model. Import a text model first.")
            return
        }
        // Vision is optional: both files must exist, otherwise run text-only.
        val vPath = visionPath?.takeIf { File(it).exists() }
        val pPath = mmprojPath?.takeIf { File(it).exists() }
        val visionOn = vPath != null && pPath != null
        state = State.LOADING
        message = "Loading model…"
        this.textPath = textPath
        this.visionPath = if (visionOn) vPath else null
        this.mmprojPath = if (visionOn) pPath else null
        threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
        val dir = File(context.filesDir, "kv").also { it.mkdirs() }
        val libDir = context.applicationInfo.nativeLibraryDir
        Thread {
            synchronized(lock) {
                abortAll = false
                kvDir = dir
                try {
                    LlamaBridge.loadNative()
                    check(LlamaBridge.loaded) {
                        "Native libraries not loaded (${LlamaBridge.loadError}). See README.txt."
                    }
                    val where = LlamaBridge.backendInit(libDir, useGpu)
                    loadCoder()
                    message = "Model ready · vision ${if (visionOn) "on" else "off"} · $where"
                    state = State.READY
                } catch (t: Throwable) {
                    release()
                    message = t.message ?: t.javaClass.simpleName
                    state = State.ERROR
                }
            }
        }.start()
    }

    fun fail(text: String) {
        message = text
        state = State.ERROR
    }

    /** Frees the model. Blocks until any running generation has stopped, so call from a worker thread. */
    fun unload() {
        abortAll = true
        try { if (LlamaBridge.loaded) LlamaBridge.visionAbort() } catch (t: Throwable) { }
        state = State.IDLE
        message = "Stopped"
        synchronized(lock) {
            saveActive()
            release()
            activeChat = -1L
        }
    }

    /** Called when a chat is deleted. */
    fun forgetChat(id: Long) {
        synchronized(lock) {
            kvFile(id)?.delete()
            if (activeChat == id) {
                if (ctx != 0L) {
                    try { LlamaBridge.kvClear(ctx) } catch (t: Throwable) { }
                }
                activeChat = -1L
            }
        }
    }

    /**
     * Reads the text out of an image with the Vision model.
     *
     * Swap: save this chat's KV cache -> unload the Coder -> Vision loads, reads, frees itself
     * (native side) -> [onStatus] is told -> the Coder is loaded again. The chat's KV cache is
     * restored from disk by the next generate(), so history is not re-processed.
     * Call from the worker thread. Throws on failure (the Coder is always reloaded first).
     */
    /** True while the vision model is reading an image. Chat requests fail fast instead of queueing. */
    @Volatile
    var visionBusy = false
        private set

    private val visionExec = Executors.newSingleThreadExecutor()
    private val startExec = Executors.newSingleThreadExecutor()

    fun extractText(imagePath: String, onStatus: (String) -> Unit): String {
        val vPath = visionPath
        val pPath = mmprojPath
        check(vPath != null && pPath != null) { "No vision model is set up." }
        check(!visionBusy) { "Vision is already reading an image - try again in a moment." }
        visionBusy = true
        try {
            synchronized(lock) {
                check(state == State.READY) { message }
                if (SWAP_MODELS) {
                    saveActive()
                    releaseCoder()
                    activeChat = -1L
                }
            }
            // The reader runs off the engine lock with a watchdog: a stuck or pathological image
            // must never wedge the whole server (text chat used to block behind it forever).
            val job = visionExec.submit(java.util.concurrent.Callable {
                LlamaBridge.visionExtract(
                    vPath, pPath, imagePath, VISION_PROMPT, VISION_N_CTX, VISION_MAX_TOKENS, threads
                )
            })
            var text = ""
            var failure: Throwable? = null
            try {
                text = job.get(120, TimeUnit.SECONDS)
            } catch (te: TimeoutException) {
                LlamaBridge.visionAbort()
                failure = IllegalStateException("Reading the image took too long and was stopped. Try a smaller picture.")
            } catch (t: Throwable) {
                failure = t
            }
            onStatus("⚙️ Unloading Vision & Loading Coder...\n")
            synchronized(lock) {
                if (ctx == 0L) {
                    try {
                        loadCoder()
                    } catch (t: Throwable) {
                        state = State.ERROR
                        message = t.message ?: t.javaClass.simpleName
                        throw t
                    }
                }
            }
            failure?.let { throw it }
            return text.trim()
        } finally {
            visionBusy = false
        }
    }

    /**
     * Streams text through [onText]; return false from it to cancel (e.g. client disconnected).
     * Stop strings are cut out of the output and never emitted.
     * Returns true when generation ended because it ran out of tokens (reply is unfinished).
     */
    fun generate(
        chatId: Long,
        prompt: String,
        stops: List<String>,
        maxTokens: Int,
        temperature: Float,
        onText: (String) -> Boolean
    ): Boolean {
        check(!visionBusy) { "Vision is reading an image - try again in a moment." }
        return synchronized(lock) {
            check(state == State.READY) { message }
            switchChat(chatId)

            // Prefill under a watchdog: a giant pasted file (or a thermally throttled phone) can
            // sit in the native decode for many minutes, silently blocking every later message.
            val startJob = startExec.submit(java.util.concurrent.Callable {
                LlamaBridge.generateStart(ctx, prompt, maxTokens, temperature, 0.95f, 40)
            })
            val n = try {
                startJob.get(90, TimeUnit.SECONDS)
            } catch (te: TimeoutException) {
                LlamaBridge.generateAbort(ctx)
                throw IllegalStateException("The model took too long to start reading your message (very long message or a busy phone). Try a shorter message or a new chat.")
            }
            check(n >= 0) { "The prompt could not be processed (code $n). It may be longer than the context." }

            val maxGen = minOf(maxTokens, N_CTX - n - 1)
            var produced = 0
            var stoppedByStr = false
            val out = StringBuilder()
            var emitted = 0
            var cancelled = false
            val hold = (stops.maxOfOrNull { it.length } ?: 1) - 1

            while (true) {
                if (abortAll) { cancelled = true; break }
                val piece = LlamaBridge.generateNext(ctx) ?: break
                produced++
                if (piece.isEmpty()) continue
                out.append(piece)

                var cut = -1
                val from = maxOf(0, emitted - hold - 1)
                for (s in stops) {
                    val i = out.indexOf(s, from)
                    if (i >= 0 && (cut < 0 || i < cut)) cut = i
                }
                if (cut >= 0) {
                    out.setLength(cut)
                    stoppedByStr = true
                    break
                }

                // Hold back the tail that could still turn into a stop string.
                var safe = out.length - hold
                if (safe > emitted && Character.isHighSurrogate(out[safe - 1])) safe--
                if (safe > emitted) {
                    if (!onText(out.substring(emitted, safe))) { cancelled = true; break }
                    emitted = safe
                }
            }
            if (!cancelled && out.length > emitted) onText(out.substring(emitted))
            LlamaBridge.generateAbort(ctx)
            !cancelled && !stoppedByStr && produced >= maxGen - 1
        }
    }

    // ---- internals (call with lock held) ----

    private fun kvFile(id: Long): File? = kvDir?.let { File(it, "chat_$id.bin") }

    private fun switchChat(chatId: Long) {
        if (activeChat == chatId) return
        saveActive()
        LlamaBridge.kvClear(ctx)
        val f = kvFile(chatId)
        if (f != null && f.exists()) {
            val ok = try { LlamaBridge.stateLoadFile(ctx, f.absolutePath) } catch (t: Throwable) { false }
            if (!ok) LlamaBridge.kvClear(ctx)
        }
        activeChat = chatId
    }

    private fun saveActive() {
        val f = kvFile(activeChat) ?: return
        if (activeChat > 0 && ctx != 0L) {
            try { LlamaBridge.stateSaveFile(ctx, f.absolutePath) } catch (t: Throwable) { }
        }
    }

    private fun loadCoder() {
        val path = textPath ?: throw IllegalStateException("No model path")
        model = LlamaBridge.loadModel(path, true)
        check(model != 0L) { "Could not load the model file." }
        ctx = LlamaBridge.newContext(model, N_CTX, threads)
        if (ctx == 0L) {
            try { LlamaBridge.freeModel(model) } catch (t: Throwable) { }
            model = 0L
            throw IllegalStateException("Could not create a context (try a smaller model).")
        }
        activeChat = -1L
    }

    /** Frees the Coder model + context but keeps the llama backend alive. */
    private fun releaseCoder() {
        try { if (ctx != 0L) LlamaBridge.freeContext(ctx) } catch (t: Throwable) { }
        try { if (model != 0L) LlamaBridge.freeModel(model) } catch (t: Throwable) { }
        ctx = 0L
        model = 0L
    }

    private fun release() {
        releaseCoder()
        try { if (LlamaBridge.loaded) LlamaBridge.backendFree() } catch (t: Throwable) { }
    }
}

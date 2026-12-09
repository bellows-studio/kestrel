package com.darksh3ep.kestrel

/**
 * Chat templates. Pick the one that matches your GGUF model on the main screen.
 * Special tokens are written into the prompt text, so the native bridge must tokenize
 * with parse_special = true and add_special = false (see README.txt).
 */
enum class ChatFormat(val label: String, val stops: List<String>) {
    CHATML("ChatML (Qwen, Yi, many others)", listOf("<|im_end|>", "<|im_start|>")),
    LLAMA3("Llama 3 / 3.1 / 3.2", listOf("<|eot_id|>", "<|start_header_id|>")),
    GEMMA("Gemma 1 / 2 / 3", listOf("<end_of_turn>", "<start_of_turn>")),
    GRANITE("IBM Granite 4.2 - thinking", listOf("<|im_end|>", "<|im_start|>")),
    GRANITE_FAST("IBM Granite 4.2 - no thinking", listOf("<|im_end|>", "<|im_start|>")),
    PLAIN("Plain text (base models)", listOf("\nUser:", "\nuser:"));

    /** True when the model starts inside a <think> block (the template pre-fills the opener). */
    val thinks: Boolean get() = this == GRANITE

    /** [turns] are (role, content) pairs, oldest first, ending with the new user turn. */
    fun format(system: String, turns: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        when (this) {
            CHATML, GRANITE, GRANITE_FAST -> {
                val granite = this != CHATML
                sb.append("<|im_start|>system\n").append(system).append("<|im_end|>\n")
                for ((role, text) in turns) {
                    sb.append("<|im_start|>").append(role).append('\n')
                    // Granite renders past assistant turns with an empty think block.
                    if (granite && role == "assistant") sb.append("<think></think>")
                    sb.append(text).append("<|im_end|>\n")
                }
                sb.append("<|im_start|>assistant\n")
                if (this == GRANITE) sb.append("<think>\n")
                else if (this == GRANITE_FAST) sb.append("<think></think>")
            }
            LLAMA3 -> {
                sb.append("<|begin_of_text|><|start_header_id|>system<|end_header_id|>\n\n")
                    .append(system).append("<|eot_id|>")
                for ((role, text) in turns) {
                    sb.append("<|start_header_id|>").append(role).append("<|end_header_id|>\n\n")
                        .append(text).append("<|eot_id|>")
                }
                sb.append("<|start_header_id|>assistant<|end_header_id|>\n\n")
            }
            GEMMA -> {
                sb.append("<bos>")
                var first = true
                for ((role, text) in turns) {
                    val gemmaRole = if (role == "assistant") "model" else "user"
                    val body = if (first && role == "user") system + "\n\n" + text else text
                    first = false
                    sb.append("<start_of_turn>").append(gemmaRole).append('\n')
                        .append(body).append("<end_of_turn>\n")
                }
                sb.append("<start_of_turn>model\n")
            }
            PLAIN -> {
                sb.append(system).append("\n\n")
                for ((role, text) in turns) {
                    sb.append(if (role == "assistant") "Assistant: " else "User: ")
                        .append(text).append('\n')
                }
                sb.append("Assistant: ")
            }
        }
        return sb.toString()
    }

    companion object {
        fun from(name: String?): ChatFormat = values().firstOrNull { it.name == name } ?: CHATML

        private val rThink = Regex("<think>[\\s\\S]*?(?:</think>|\\z)")

        /** Removes <think>...</think> (or an unclosed <think>... tail) from a stored reply. */
        fun stripThink(s: String): String =
            if (s.indexOf("<think>") < 0) s else rThink.replace(s, "").trim()

        /**
         * Text to put right after the assistant opener so the model carries on from a stored,
         * partly written reply. For thinking formats the opener already ends with "<think>\n".
         */
        fun resumeText(stored: String, thinks: Boolean): String = when {
            stored.isEmpty() -> ""
            !thinks -> stored
            stored.startsWith("<think>") -> stored.removePrefix("<think>").trimStart('\n')
            else -> "</think>\n\n$stored"
        }
    }
}

/**
 * Splits a streamed reply into "thinking" and "answer" parts at </think>.
 * Starts inside the think block when the prompt already ended with "<think>".
 * Text that could still turn out to be part of a tag is held back until it is clear.
 */
class ThinkSplitter(startInThink: Boolean) {
    private var inThink = startInThink
    private val buf = StringBuilder()
    private var thinkStarted = false
    private var answerStarted = false
    val thinking = StringBuilder()
    val answer = StringBuilder()

    fun feed(piece: String, emit: (Boolean, String) -> Unit) {
        buf.append(piece)
        drain(false, emit)
    }

    /** Flushes whatever is still held back. */
    fun finish(emit: (Boolean, String) -> Unit) = drain(true, emit)

    /**
     * What to store in the chat history: "<think>..</think>answer". If the reply was cut off while
     * still thinking, the unclosed "<think>..." is stored so it can be continued later.
     */
    fun stored(): String {
        val a = answer.toString().trim()
        val t = thinking.toString().trim()
        if (a.isEmpty()) return if (t.isEmpty()) "" else "<think>\n$t"
        return if (t.isEmpty()) a else "<think>\n$t\n</think>\n\n$a"
    }

    /** Pre-loads what an interrupted reply already contained (its [stored] form) before continuing it. */
    fun seed(stored: String) {
        if (stored.startsWith("<think>")) {
            val body = stored.removePrefix("<think>")
            val j = body.indexOf("</think>")
            if (j < 0) {
                thinking.append(body.trim())
                thinkStarted = thinking.isNotEmpty()
                inThink = true
            } else {
                thinking.append(body.substring(0, j).trim())
                thinkStarted = thinking.isNotEmpty()
                answer.append(body.substring(j + "</think>".length).trim())
                answerStarted = answer.isNotEmpty()
                inThink = false
            }
        } else if (stored.isNotBlank()) {
            answer.append(stored.trim())
            answerStarted = true
            inThink = false
        }
    }

    private fun drain(last: Boolean, emit: (Boolean, String) -> Unit) {
        while (true) {
            val tag = if (inThink) "</think>" else "<think>"
            val i = buf.indexOf(tag)
            if (i >= 0) {
                out(inThink, buf.substring(0, i), emit)
                buf.delete(0, i + tag.length)
                inThink = !inThink
                continue
            }
            val keep = if (last) 0 else partial(tag)
            val n = buf.length - keep
            if (n > 0) {
                out(inThink, buf.substring(0, n), emit)
                buf.delete(0, n)
            }
            return
        }
    }

    /** Length of the longest buffer suffix that is a proper prefix of [tag]. */
    private fun partial(tag: String): Int {
        var k = minOf(tag.length - 1, buf.length)
        while (k > 0) {
            if (tailIs(tag.substring(0, k))) return k
            k--
        }
        return 0
    }

    private fun tailIs(suffix: String): Boolean {
        if (suffix.length > buf.length) return false
        for (j in suffix.indices) if (buf[buf.length - suffix.length + j] != suffix[j]) return false
        return true
    }

    private fun out(thought: Boolean, text0: String, emit: (Boolean, String) -> Unit) {
        var text = text0
        if (text.isEmpty()) return
        if (thought) {
            if (!thinkStarted) { text = text.trimStart(); if (text.isEmpty()) return; thinkStarted = true }
            thinking.append(text)
        } else {
            if (!answerStarted) { text = text.trimStart(); if (text.isEmpty()) return; answerStarted = true }
            answer.append(text)
        }
        emit(thought, text)
    }
}

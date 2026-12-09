package com.darksh3ep.kestrel

import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue

/**
 * Blocking InputStream fed by a producer thread. NanoHTTPD reads it and writes each
 * chunk to the socket, which is what makes Server-Sent Events stream live.
 * close() is called by NanoHTTPD when the client goes away, so the producer can stop.
 */
class QueueInputStream : InputStream() {
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val eof = ByteArray(0)
    private var current: ByteArray? = null
    private var pos = 0
    private var finished = false

    @Volatile
    var closed = false
        private set

    fun push(text: String) {
        if (!closed) queue.put(text.toByteArray(Charsets.UTF_8))
    }

    fun finish() {
        queue.put(eof)
    }

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (finished) return -1
        if (len == 0) return 0
        var chunk: ByteArray? = current
        if (chunk == null || pos >= chunk.size) {
            val next: ByteArray = queue.take()
            if (next === eof) {
                finished = true
                return -1
            }
            current = next
            pos = 0
            chunk = next
        }
        val n = minOf(len, chunk.size - pos)
        System.arraycopy(chunk, pos, b, off, n)
        pos += n
        return n
    }

    override fun available(): Int = 0

    override fun close() {
        closed = true
    }
}

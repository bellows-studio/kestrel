package com.darksh3ep.kestrel

/**
 * Kotlin side of the JNI bridge. Only declarations live here – the native implementations
 * come from pre-compiled libraries in app/src/main/jniLibs/arm64-v8a/ (see README.txt for the
 * exact symbol contract that libkestrel_jni.so must export).
 *
 * libllama.so / libggml*.so are llama.cpp itself. They export a C API, not JNI symbols, so a thin
 * JNI glue library (libkestrel_jni.so) that forwards these calls to llama.cpp is required.
 *
 * Handles (model / ctx) are native pointers stored in a Long; 0 means failure.
 */
object LlamaBridge {

    @Volatile
    var loaded = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    /** Loads the native libraries. Safe to call repeatedly. */
    @Synchronized
    fun loadNative() {
        if (loaded) return
        // Dependencies first. Names that don't exist in your build are simply skipped.
        // (The CPU variants libggml-cpu-*.so and the GPU library are loaded by ggml itself in backendInit.)
        for (name in listOf("ggml-base", "ggml-cpu", "ggml", "llama", "mtmd")) {
            try {
                System.loadLibrary(name)
            } catch (e: UnsatisfiedLinkError) {
                // optional – the glue library will fail below if something real is missing
            }
        }
        try {
            System.loadLibrary("kestrel_jni")
            loaded = true
            loadError = null
        } catch (e: UnsatisfiedLinkError) {
            loadError = e.message
        }
    }

    /**
     * Loads the ggml backends from [libDir] (the app's native lib folder) and returns where inference
     * will run ("CPU" or "GPU (name)"). The best CPU variant for this phone is chosen automatically.
     * With [useGpu] the Vulkan GPU library is loaded too; throws if it cannot be used.
     */
    external fun backendInit(libDir: String, useGpu: Boolean): String
    external fun backendFree()

    /** llama_model_load_from_file. Returns a model handle, or 0. */
    external fun loadModel(path: String, useMmap: Boolean): Long
    external fun freeModel(model: Long)

    /** llama_init_from_model. Returns a context handle, or 0. */
    external fun newContext(model: Long, nCtx: Int, nThreads: Int): Long
    external fun freeContext(ctx: Long)

    /** Clears the whole KV cache of [ctx]. */
    external fun kvClear(ctx: Long)

    /**
     * Starts a generation: tokenizes [prompt], reuses the longest common prefix already in the
     * KV cache, decodes the rest. Returns the prompt token count, or a negative error code.
     */
    external fun generateStart(
        ctx: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int
    ): Int

    /** Next piece of text (complete UTF-8 only; "" while a character is incomplete), or null when finished. */
    external fun generateNext(ctx: Long): String?

    /** Ends the current generation early. Safe to call at any time. */
    external fun generateAbort(ctx: Long)

    /** llama_state_save_file – writes KV cache + tokens to [path]. */
    external fun stateSaveFile(ctx: Long, path: String): Boolean

    /** llama_state_load_file – restores KV cache + tokens from [path]. */
    external fun stateLoadFile(ctx: Long, path: String): Boolean

    /**
     * Vision OCR in one self-contained call: loads the vision model + [mmprojPath], reads the
     * image, returns the text, and frees everything again before returning. Throws
     * RuntimeException with a readable message on failure. [prompt] must contain the media marker.
     */
    external fun visionExtract(
        modelPath: String,
        mmprojPath: String,
        imagePath: String,
        prompt: String,
        nCtx: Int,
        maxTokens: Int,
        nThreads: Int
    ): String

    /** Asks a running [visionExtract] to stop generating (it still frees its memory). */
    external fun visionAbort()
}

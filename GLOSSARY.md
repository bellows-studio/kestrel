# Glossary

Single-context repo: all terms below describe the Kestrel app as a whole.

## Models

- **Coder** — the primary text model (GGUF) used for chat generation. Exactly one coder is active; importing another replaces it.
- **Vision model** — an optional multimodal GGUF used only to read images (OCR, describe). Loaded on demand for image reads, then unloaded; it never answers chat turns. See ADR-0002.
- **Projector (mmproj)** — the companion GGUF file a vision model requires. No projector, no vision.
- **Chat format** — the prompt template applied to the coder: CHATML, LLAMA3, GEMMA, GRANITE (thinking), GRANITE_FAST, PLAIN.

## Engine

- **Engine** — `LlamaEngine`, the process-wide singleton that owns llama.cpp state. States: IDLE → LOADING → READY → ERROR.
- **KV cache** — per-chat cached model state stored under `filesDir/kv` and swapped in on chat switch.
- **Vision swap** — unloading the coder while a vision model reads an image, then reloading it. Controlled by SWAP_MODELS.

## App

- **Server** — `KestrelServer`, the NanoHTTPD HTTP server (default port 8080) exposing the web UI and the chat API.
- **Facts** — user-pinned facts injected into prompts; managed from the web UI.
- **Floating bubble** — overlay bubble that opens the web UI.
- **Slots** — the import slots in MainActivity: TEXT (required), VISION and MMPROJ (optional since ADR-0002).

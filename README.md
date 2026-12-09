<p align="center"><img src=".github/assets/icon.png" width="110" alt="Kestrel logo"/></p>

<h1 align="center">Kestrel</h1>

<p align="center">Local-first AI chat for Android.<br/>
Everything runs <strong>on your phone</strong> — a GGUF model via <a href="https://github.com/ggml-org/llama.cpp">llama.cpp</a> through a JNI bridge, a built-in web-UI server, and a long-term memory store. No cloud, no accounts, no telemetry.</p>

## Features

- **Text chat** with any llama.cpp-compatible GGUF model, streamed token-by-token over SSE
- **Optional vision**: import a vision model + projector (mmproj) and attach images — OCR-then-explain in one tap. No vision model? The app runs happily text-only
- **Embedded web server**: use Kestrel from a browser on the same network, or script it over HTTP (`/api/chat` accepts multipart or JSON, replies as `text/event-stream`)
- **Long-term memory**: facts are extracted as you chat and re-injected into future prompts
- **KV-cache chat slots**: fast follow-ups; per-chat cache reset
- **Floating bubble** quick-capture (on supported builds)

## Recommended models

Import GGUF files from Hugging Face (in-app: **Import**). Pick one per slot — 3B–4B Q4 models are the sweet spot for phones:

| Slot | Suggested model | Size | Notes |
|------|----------------|------|-------|
| Text (everyday chat) | [`ibm-granite/granite-4.0-h-tiny-GGUF`](https://huggingface.co/ibm-granite/granite-4.0-h-tiny-GGUF) | ~2–7B | Official Granite hybrid GGUF; fast, tuned for tooling + reasoning |
| Text (general) | [`bartowski/Qwen_Qwen3-4B-GGUF`](https://huggingface.co/bartowski/Qwen_Qwen3-4B-GGUF) | 4B | `Q4_K_M` is a good default |
| Text (code help) | [`bartowski/Qwen2.5-Coder-3B-Instruct-GGUF`](https://huggingface.co/bartowski/Qwen2.5-Coder-3B-Instruct-GGUF) | 3B | `Q4_K_M` |
| Vision + Projector | [`ggml-org/Qwen2.5-VL-3B-Instruct-GGUF`](https://huggingface.co/ggml-org/Qwen2.5-VL-3B-Instruct-GGUF) | 3B | Ships both the model and its `mmproj` file — import **both** |
| Vision (larger) | [`unsloth/Qwen2.5-VL-7B-Instruct-GGUF`](https://huggingface.co/unsloth/Qwen2.5-VL-7B-Instruct-GGUF) | 7B | Better OCR, needs a beefy phone |
| Vision (tiny) | [`ggml-org/SmolVLM2-500M-Video-Instruct-GGUF`](https://huggingface.co/ggml-org/SmolVLM2-500M-Video-Instruct-GGUF) | 0.5B | Minimal OCR helper |

Notes:
- Only the **text** model is required — vision model and projector are optional (ADR-0002 in `docs/adr/`).
- Vision needs **both** the vision GGUF and its **mmproj** projector file, and the server must be (re)started after import.
- Quantise down if RAM-tight: `Q4_K_M` ≈ quality/speed sweet spot.

### Smallest & fastest

Low-RAM phones, instant replies — the tiny Qwen coder family:

| Slot | Suggested model | Size | Notes |
|------|----------------|------|-------|
| Text (smallest) | [`bartowski/Qwen2.5-Coder-0.5B-Instruct-GGUF`](https://huggingface.co/bartowski/Qwen2.5-Coder-0.5B-Instruct-GGUF) | 0.5B | Snappy code-flavoured chat |
| Text (fast) | [`bartowski/Qwen2.5-Coder-1.5B-Instruct-GGUF`](https://huggingface.co/bartowski/Qwen2.5-Coder-1.5B-Instruct-GGUF) | 1.5B | Best speed/quality trade-off on tight hardware |
| Text (fast chat) | [`bartowski/Qwen_Qwen3-0.6B-GGUF`](https://huggingface.co/bartowski/Qwen_Qwen3-0.6B-GGUF) | 0.6B | Tiny Qwen3, thinking mode optional |

### Sample tiny vision setup

The lightest vision combo that still reads photos well — runs on a modest phone (tested on a Helio G81, CPU-only). Import **both** files from [`ggml-org/SmolVLM-500M-Instruct-GGUF`](https://huggingface.co/ggml-org/SmolVLM-500M-Instruct-GGUF):

| Slot | File | Size |
|------|------|------|
| Text (vision chat) | `SmolVLM-500M-Instruct-Q8_0.gguf` | 417 MB |
| Vision (projector) | `mmproj-SmolVLM-500M-Instruct-Q8_0.gguf` | 104 MB |

Even lighter: the same family's [SmolVLM-256M](https://huggingface.co/ggml-org/SmolVLM-256M-Instruct-GGUF) answers instantly (167 MB + 99 MB projector) but is noticeably dimmer. The projector must come from the same repo as the text model — a projector only speaks its own model's language.

## Build

Native libraries (llama.cpp + JNI glue) are built by GitHub Actions:

1. **Actions → Build native → Run workflow** (optionally pin `llama_ref`, default `b9878`)
2. Download the artifact and copy its `jniLibs/` into `app/src/main/jniLibs/`
3. Open in Android Studio (SDK 33, NDK) or run `./gradlew :app:assembleDebug`
4. Install the APK (arm64-v8a, Android 9+)

The optional Vulkan GPU backend is controlled by a workflow input; without it, models run on CPU.

## HTTP API (while the in-app server is running)

```
GET    /                      web UI
GET    /api/status            model/engine state (+ "vision": bool)
GET    /api/chats             chat list
GET    /api/chats/{id}/messages
DELETE /api/chats/{id}
POST   /api/chat              multipart (image?, message, visualize, chat_id, truncate_after)
                              or JSON (message, image: local path?, ...) -> SSE stream
DELETE /api/facts             clear long-term memory
```

Example: `curl -N -F message="hi" http://<phone-ip>:<port>/api/chat`

## License

MIT — see [`LICENSE`](LICENSE) and [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
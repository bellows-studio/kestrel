# Design: Make the vision model + projector optional (text-model-only operation)

Date: 2026-12-09
Status: approved (user, chat)

## Intent and why

Kestrel currently refuses to start unless all three GGUF files are imported
(text model, vision model, mmproj). On a budget phone (POCO C75) the owner
mostly wants plain text chat with a small, fast model; forcing a vision model
+ projector to be imported first blocks that. Vision stays fully supported
when the files are present.

## Goals / non-goals / anti-goals

- Goal: start and chat with only the text model imported.
- Goal: importing vision + mmproj later enables image OCR exactly as today.
- Goal: sending an image with no vision model gives a clean, explicit error.
- Non-goal: hot-swapping models while the server is running (imports stay
  blocked while running, unchanged).
- Non-goal: changing formats, GPU toggle, KV-cache behavior, or the API shape.
- Anti-goal: a silent failure or a crash when an image arrives without vision.

## Constraints

- No new dependencies; Kotlin + NanoHTTPD app as today.
- JNI bridge (`LlamaBridge`) is unchanged — vision paths are simply not used
  when absent.
- `extractText()` is called only from the `/api/chat` route and already guards
  with "No vision model is set up." — kept as the backstop.

## Approaches considered

1. **Vision fully optional; status flag drives the web UI (chosen).** All four
   gates relaxed; `/api/status` reports vision availability; web UI hides the
   attach button when unavailable; `/api/chat` returns 400 for images with no
   vision model. Polished and honest in both UI and API.
2. **Vision optional, server-side error only.** Same relaxation but the attach
   button always shows and the user learns via a 400 on send. Less polish, less
   code. Rejected: the flag is cheap and the button is misleading without it.
3. **A settings toggle "enable vision".** Rejected: redundant state — the
   presence of the imported files already says it.

## The change, file by file

- `MainActivity.kt` — `tryStart()`: require only the TEXT slot; refresh()
  labels hint "(optional)" for vision/mmproj.
- `KestrelService.kt` — require only `model_path`; pass nullable vision/mmproj
  paths; updated fail message.
- `LlamaEngine.kt` — `load()` takes nullable `visionPath`/`mmprojPath`;
  validates only the non-null ones; ready message "vision off" when absent.
  `extractText()` keeps its existing guard.
- `KestrelServer.kt` — `/api/chat`: when `imagePath != null` and no vision
  model is set, return `400 "No vision model imported."` before any work;
  `/api/status` gains `"vision": true|false`.
- `assets/web/index.html` — on status load, hide the attach button when
  vision is false (and skip appending `image` in the form, defensively).

## Verification

- `gradlew :app:compileDebugKotlin` (or assembleDebug) compiles cleanly.
- Manual scenario walkthrough: text-only start, chat works; with vision files,
  attach → OCR flow unchanged; image without vision → 400 with clear message;
  attach button hidden in text-only mode.

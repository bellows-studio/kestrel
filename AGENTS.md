# Kestrel — on-device LLM server for Android

Kestrel runs llama.cpp entirely on-device (no cloud): import GGUF models in the app, start the server, and chat from the built-in web UI or any HTTP client on the network.

## Agent skills

Configured by `setup-matt-pocock-skills`; these conventions are binding for agents working in this repo.

- **Issue tracker**: [docs/agents/issue-tracker.md](docs/agents/issue-tracker.md) — GitHub Issues via the `gh` CLI.
- **Triage labels**: [docs/agents/triage-labels.md](docs/agents/triage-labels.md)
- **Domain docs**: [docs/agents/domain.md](docs/agents/domain.md) — read [GLOSSARY.md](GLOSSARY.md) and [docs/adr/](docs/adr/) before exploring; use the glossary's vocabulary.

## Project layout

- `app/src/main/java/com/darksh3ep/kestrel/` — Kotlin sources (service, NanoHTTPD server, engine, web API)
- `app/src/main/assets/web/index.html` — the entire web UI (single file, inline JS/CSS)
- `native-build/` — JNI glue (`src/kestrel_jni.cpp`, CMake) and `build-native.yml` GitHub Actions workflow
- `.so` binaries are NOT committed; the cloud workflow builds them (see `native-build/build-native.yml`)

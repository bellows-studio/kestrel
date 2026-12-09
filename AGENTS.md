# Kestrel — on-device LLM server for Android

Kestrel runs llama.cpp entirely on-device (no cloud): import GGUF models in the app, start the server, and chat from the built-in web UI or any HTTP client on the network.

## Agent skills

Configured by `setup-matt-pocock-skills`; these conventions are binding for agents working in this repo.

- **Issue tracker**: [docs/agents/issue-tracker.md](docs/agents/issue-tracker.md) — GitHub Issues via the `gh` CLI.
- **Triage labels**: [docs/agents/triage-labels.md](docs/agents/triage-labels.md)
- **Domain docs**: [docs/agents/domain.md](docs/agents/domain.md) — read [GLOSSARY.md](GLOSSARY.md) and [docs/adr/](docs/adr/) before exploring; use the glossary's vocabulary.

## Project layout

- `app/src/main/java/com/bellows/kestrel/` — Kotlin sources (service, NanoHTTPD server, engine, web API)
- `app/src/main/assets/web/index.html` — the entire web UI (single file, inline JS/CSS)
- `native-build/` — JNI glue (`src/kestrel_jni.cpp`, CMake) and `build-native.yml` GitHub Actions workflow
- `.so` binaries are NOT committed; the cloud workflow builds them (see `native-build/build-native.yml`)

## Release checklist
1. Bump versionName/versionCode in app/build.gradle, commit, tag vX.Y.Z, push.
2. Actions -> "Release" -> Run workflow with the tag (llama_ref b9878 unless the native layer changed).
   CI builds the .so files + SIGNED Kestrel-<version>-arm64.apk and uploads it to the release.
3. NEVER upload locally-built APKs: local assembleDebug/assembleRelease have NO native libs
   (jniLibs/*.so are produced by CI only; see app/src/main/jniLibs/arm64-v8a/PUT_SO_FILES_HERE.txt).
4. Assets are always signed with the release keystore (secrets KEYSTORE_BASE64 / KEYSTORE_PASSWORD);
   local copy: keystore/kestrel-release.jks (gitignored). Losing it = users can't update in place.
5. Release assets must be named Kestrel-<version>-arm64.apk (the updater matches this pattern).

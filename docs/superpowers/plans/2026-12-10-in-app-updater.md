# In-app Updater Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Kestrel checks GitHub for a newer release, shows what's new, downloads the APK, and opens Android's install prompt — all from inside the app.

**Architecture:** One `Updater.kt` holds parsing/version logic + download; `MainActivity` gets a small Updates card that drives it; install handoff uses FileProvider + ACTION_VIEW guarded by REQUEST_INSTALL_PACKAGES. Pure logic is JVM-unit-tested; network/install verified by build + manual pass.

**Tech Stack:** Kotlin, org.json (in framework, plus testImplementation org.json for JVM tests), HttpURLConnection, SharedPreferences, FileProvider.

**Spec:** docs/superpowers/specs/2026-12-10-in-app-updater-design.md

## Global Constraints
- Zero new runtime dependencies; testImplementation only: `junit:junit:4.13.2`, `org.json:json:20240303`.
- arm64-v8a only; assets named `Kestrel-<version>-arm64.apk`; repo `bellows-studio/kestrel`.
- Never install without a user tap; no modals/nagging — one quiet card.
- Version compare: strip leading `v`, split on `.`, compare numerically component-wise, missing components = 0.
- `minSdk 28`, `targetSdk 33`; existing UI colors: `#FFFFFF` headings, `@color/muted` hints, `@color/surface` buttons.

## Review Focus
1. Offline / GitHub API rate limit → card shows a quiet failure line, app keeps working (test: malformed-JSON parse returns null; code step wraps IOException).
2. Draft/prerelease or no APK asset → treated as "no update", never a broken link (test: findArm64Apk returns null without matching assets).
3. Numeric version compare (1.10 > 1.9) (test).
4. Cached APK deleted between download and install → error line, no crash (code step: file-exists check before intent).
5. Double-tap Check/Install → single in-flight guard (code step: `busy` flag).

---

### Task 1: Updater core — parse, compare, asset pick (with JVM tests)

**Files:**
- Create: `app/src/main/java/com/bellows/kestrel/Updater.kt`
- Create: `app/src/test/java/com/bellows/kestrel/UpdaterTest.kt`
- Modify: `app/build.gradle` (testImplementation deps)

**Interfaces:**
- Produces: `data class UpdateInfo(val version: String, val notes: String, val apkUrl: String, val apkSizeBytes: Long)`; `object Updater { fun isNewer(remote: String, current: String): Boolean; fun parseLatest(json: String): UpdateInfo?; fun checkForUpdate(currentVersion: String): UpdateInfo? }` (checkForUpdate does the HTTP GET; added fully in Task 2).

- [x] **Step 1: Add test deps** — in `dependencies {}`: `testImplementation 'junit:junit:4.13.2'` and `testImplementation 'org.json:json:20240303'`.
- [x] **Step 2: Write failing tests** in `UpdaterTest.kt`: `isNewer("v1.1.2","1.1.1")` true; `isNewer("1.1.1","v1.1.1")` false; `isNewer("v1.10","1.9")` true; `isNewer("1.1.1","1.1.1.0")` false; `parseLatest` with a JSON sample (tag_name `v1.1.2`, body "notes", assets: `Kestrel-1.1.2-arm64.apk` 10 bytes + `README.md`) returns version "1.1.2", notes "notes", the APK url, 10; `parseLatest` with no `.apk` asset returns null; `parseLatest("{bad")` returns null.
- [x] **Step 3: Run tests, confirm they fail** — `$env:ANDROID_HOME='V:\local\Android\Sdk'; java -cp gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --console=plain` → compilation error / failures.
- [x] **Step 4: Implement** `Updater.kt` per the Interfaces block: `isNewer` numeric compare; `parseLatest` org.json with try/catch → null, asset pick = name startsWith "Kestrel-" && endsWith "-arm64.apk", fallback any name.endsWith(".apk"), else null; map to UpdateInfo (version without leading v).
- [x] **Step 5: Re-run tests → PASS.**
- [x] **Step 6: Commit** — `feat: updater core (version compare, release parsing)`.

### Task 2: Fetch + download

**Files:** Modify: `app/src/main/java/com/bellows/kestrel/Updater.kt`

**Interfaces:**
- Produces: `fun checkForUpdate(currentVersion: String): UpdateInfo?` (GET `https://api.github.com/repos/bellows-studio/kestrel/releases/latest`, header `User-Agent: Kestrel`, 10s timeouts, IOException/JSON errors → null, returns info only when `isNewer(info.version, currentVersion)`); `fun download(apk: File, url: String, onProgress: (Int) -> Unit): Boolean` (8 KB buffer, progress 0..100, deletes partial file on failure).

- [x] **Step 1: Implement both functions** in `Updater.kt`; `download` streams `HttpURLConnection.inputStream` to `apk.outputStream`, calls `onProgress(percent)` per chunk.
- [x] **Step 2: Compile check** — same gradle command → PASS.
- [x] **Step 3: Commit** — `feat: updater fetch and download`.

### Task 3: Updates card in the UI

**Files:**
- Modify: `app/src/main/res/layout/activity_main.xml` (append section after the Server block, before the final hint TextView)
- Modify: `app/src/main/java/com/bellows/kestrel/MainActivity.kt`

**Interfaces:**
- Consumes: Task 1/2 Updater API.
- Produces IDs: `tvUpdateVersion`, `btnCheckUpdates`, `tvUpdateStatus`, `btnInstallUpdate`, `pbUpdate` (horizontal ProgressBar, initially gone).

- [x] **Step 1: Layout** — heading "Updates" (16sp bold white, marginTop 22dp), `tvUpdateVersion` (muted 13sp, "Current: <versionName>"), `btnCheckUpdates` (surface tint, "Check for updates"), `tvUpdateStatus` (muted, hidden), `pbUpdate` (hidden, horizontal, max 100), `btnInstallUpdate` (accent tint, "Download & install", hidden). Match existing style exactly.
- [x] **Step 2: Wire in MainActivity** — `onCreate`: set tvUpdateVersion from `packageManager.getPackageInfo(packageName,0).versionName`; auto-check if `SharedPreferences("updater")` `last_check` older than 24h (silent); btnCheckUpdates → `busy` guard, status "Checking…", background thread → `checkForUpdate`, save `last_check`, on main thread show "v<version> available" + notes (first 4 lines) + unpacked size from apkSizeBytes, show btnInstallUpdate, or "You're up to date" / "Couldn't check for updates".
- [x] **Step 3: Compile + run on phone** — build `Kestrel-1.1.1-debug.apk`, install, tap Check → either "up to date" (current lineage) or an update card (v1.1.1+ release once assets are correct).
- [x] **Step 4: Commit** — `feat: updates card in main screen`.

### Task 4: Install handoff + permission + verification

**Files:**
- Modify: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/xml/file_paths.xml`
- Modify: `app/src/main/java/com/bellows/kestrel/Updater.kt` (installer helper)
- Modify: `app/src/main/java/com/bellows/kestrel/MainActivity.kt` (btnInstallUpdate flow)

**Interfaces:**
- Produces: `fun Updater.openInstaller(context: Context, apk: File)` — FileProvider URI `content://<applicationId>.fileprovider/update/update.apk` via `FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)`, Intent ACTION_VIEW, type `application/vnd.android.package-archive`, FLAG_GRANT_READ_URI_PERMISSION, `startActivity`.

- [ ] **Step 1: Manifest** — `<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>` + `<provider android:name="androidx.core.content.FileProvider" android:authorities="${applicationId}.fileprovider" android:exported="false" android:grantUriPermissions="true"><meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths"/></provider>`.
- [ ] **Step 2: file_paths.xml** — `<paths><cache-path name="update" path="updater/"/></paths>`; download target becomes `File(cacheDir, "updater/update.apk")` (mkdirs first).
- [ ] **Step 3: btnInstallUpdate flow** — if `!packageManager.canRequestPackageInstalls()` → Toast "Allow installs from Kestrel" + `Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))`, return (user retries); else `busy` guard → download with pbUpdate progress → verify `apk.exists()` → `openInstaller`; on failure status "Download failed".
- [ ] **Step 4: Compile + manual pass on phone** — install debug, Check, Download & install → Android installer opens; permission prompt flow on first use.
- [ ] **Step 5: Commit + push** — `feat: in-app updater (download + install handoff)`.
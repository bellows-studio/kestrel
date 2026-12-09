# In-app updater — design

Date: 2026-12-10 · Status: approved approach, pending doc sign-off

## Intent
Kestrel users can update the app from inside the app: it checks GitHub releases,
shows what's new, downloads the APK, and hands it to Android's installer.

## Goals
- Check for updates: manual button + light automatic check on app launch (at most once per 24h, remembered in prefs).
- Show newer version + release notes + size when one exists.
- One tap: download to cache with progress, then the Android install prompt.
- Graceful first-time flow for the "install unknown apps" permission.

## Non-goals
- No silent/background auto-install (Android forbids it for normal apps anyway; we never install without a tap).
- No delta updates, no WorkManager scheduling, no Play/F-Droid channels.
- No phoning home beyond the one GitHub API call + asset download.

## Anti-goals
- An updater that nags: no dialogs, modals, or repeated notifications. A single quiet card is the whole surface.

## Constraints
- Zero new dependencies: HttpURLConnection + org.json (already in), downloaded on a background thread.
- arm64-v8a only; release assets must be named `Kestrel-<version>-arm64.apk`.
- Repo constant: `bellows-studio/kestrel`.

## Approaches considered
1. **Full in-app updater (chosen)** — check, download, install prompt in-app. One special permission (REQUEST_INSTALL_PACKAGES), first-run hand-off to system settings, then one-tap updates.
2. **Browser handoff** — banner opens the GitHub release page; user installs manually. Less code, no permission, but leaves the app and is two hops. Rejected: weaker than what "updater" means.
3. **Background scheduled checks (WorkManager)** — rejected as overkill: launch-time check covers the use case without a new dependency and without battery/scheduling complexity.

## Design
- `Updater` (app/src/main/java/com/bellows/kestrel/Updater.kt): GET
  `https://api.github.com/repos/bellows-studio/kestrel/releases/latest`, parse
  `tag_name` + `body` + assets. Version compare: strip leading `v`, dotted numeric
  vs BuildConfig.VERSION_NAME. Asset match: prefix `Kestrel-`, suffix `-arm64.apk`,
  fallback to any `.apk` asset. Returns UpdateInfo(version, notes, url, size).
- UI (MainActivity): a small "Updates" card — current version, "Check for updates";
  when an update exists: "vX available", notes, "Download & install" with progress.
  Auto-check on launch (24h throttle) just primes the card.
- Install: download to cacheDir/update.apk (progress callbacks), FileProvider URI +
  ACTION_VIEW package-archive intent. Manifest: REQUEST_INSTALL_PACKAGES +
  FileProvider. If !canRequestPackageInstalls() → ACTION_MANAGE_UNKNOWN_APP_SOURCES
  settings screen, then retry.
- Release pipeline (built 2026-12-10): .github/workflows/release.yml builds natives + signed
  release APK in CI from secrets (KEYSTORE_BASE64/KEYSTORE_PASSWORD), uploads Kestrel-<ver>-arm64.apk
  to the release. Local builds have no .so files (CI-only) and are never published. All published
  APKs share one signing key so updates install over existing installs.
  the asset-naming rule in the release checklist (AGENTS.md).

## Left to the builder
Exact card placement/styling, error strings, the 24h default value, cancellation of an in-flight download.

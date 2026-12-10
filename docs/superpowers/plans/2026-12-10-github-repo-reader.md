# GitHub Repo Reader Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Pasting a GitHub link in chat makes Kestrel fetch the repo's stats + README, or a linked file's contents, and feed it to the model as a LIVE INFO block.

**Architecture:** Extend the existing `Live.gather` trigger system in `Memory.kt` with a GitHub regex + fetch helper, exactly mirroring the Wikipedia/weather helpers. Single fetch per link, unauthenticated GitHub API, output capped like every other live source.

**Tech Stack:** Kotlin, org.json (already a dependency), java.net.HttpURLConnection via existing `httpGet`.

**Spec:** `docs/superpowers/specs/2026-12-10-github-repo-reader-design.md`

## Global Constraints

- No new dependencies; org.json `JSONObject` only (pattern used by `weather`/`wiki`).
- Output budget: embedded README/file content capped at 1500 chars; `gather`'s overall `.take(1800)` stays untouched.
- No auth/token: only public repos, unauthenticated `api.github.com` (60 req/hr).
- Errors follow the existing helper style: a readable one-liner the model relays, never an exception escape, never blocking the reply (HTTP timeouts already capped at 3.5s/4.5s in `httpGet`).
- Version: versionName `1.1.9`, versionCode `11` in `app/build.gradle`.
- Build on Windows with `ANDROID_HOME=V:\\local\\Android\\Sdk`; run one plain ASCII git command per call.
- Repo commit style: conventional (`feat:`, `fix:`).

## Review Focus

- Link embedded in a longer sentence/question ("what does github.com/x/y do?") → trigger fires, surrounding text ignored. Probe in Task 1 Step 4.
- Repo with no README (or empty) → model told the README is unavailable, reply still works. Probe in Task 1 Step 4.
- Deleted/renamed repo (GitHub 404) → readable "not found" note, no crash. Probe in Task 1 Step 4.
- Non-GitHub links (gitlab.com, gist.github.com, bare domain) → no trigger, no bogus fetch. Probe in Task 1 Step 4 (regex unit probe).
- Phone offline → same offline wording as wiki/weather, no hang. Verified on device in Task 2 Step 4.
- User message over 400 chars containing a link → `gather` returns "" (pre-existing cap, documented as expected).

---

### Task 1: GitHub trigger + fetch helpers in Memory.kt

**Files:**
- Modify: `app/src/main/java/com/bellows/kestrel/Memory.kt` (Live object: regexes after line 159, gather wiring at lines 191-200, new helper after `wiki()` at line 388, `httpGet` signature at line 228)
- Test: probe script (PC-side, throwaway, run from `C:\\Users\\markl\\AppData\\Local\\Temp\\opencode`)

**Interfaces:**
- Consumes: existing `httpGet(url: String): String`, `isOnline(): Boolean`, `gather(raw: String, facts: List<String>): String`.
- Produces:
  - `httpGet(url: String, accept: String = "application/json"): String` (default keeps every existing call site valid).
  - `private fun github(t: String): String` — full text of the user message in, LIVE INFO line out; all regexes private to `Live`.

- [ ] **Step 1: Add the link regexes** to `Live` (after `rRealtime`, line 159):

```kotlin
private val rGithubLink = Regex(
    "(?i)(?:https?://)?github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?" +
        "(?:/(?:blob|raw|tree)/([^/\\s]+)/([^\\s)]+))?"
)
```

- [ ] **Step 2: Widen `httpGet`** (Memory.kt:228) to `httpGet(url: String, accept: String = "application/json"): String` and set `c.setRequestProperty("Accept", accept)`. No other body changes; existing call sites compile unchanged.

- [ ] **Step 3: Implement `private fun github(t: String): String`** after `wiki()`, following the `wiki()`/`weather()` pattern (offline check first; try/catch returning a readable note):

  1. `val m = rGithubLink.find(t) ?: return ""` — pull owner/repo, optional branch/path; trim trailing `. , ; : ! ? )` from the path capture.
  2. Offline → return the wiki-style offline note mentioning GitHub.
  3. Repo meta: `JSONObject(httpGet("https://api.github.com/repos/$owner/$repo"))` → \`description\`, \`language\`, \`stargazers_count\`. Any field may be absent — use `optString`/`optInt`.
  4. If branch+path present: fetch file via `httpGet("https://raw.githubusercontent.com/$owner/$repo/$branch/$path")` (no accept override needed) and build: file path, then contents `.take(1500)`, with a \`[file may be truncated]\` marker when capped.
  5. Else: fetch README via `httpGet("https://api.github.com/repos/$owner/$repo/readme", "application/vnd.github.raw")` and build: repo line (name — description · language · N stars), then README `.take(1500)` with the same truncation marker. Empty README body → say the repo has no README.
  6. Catch `Exception` → if the message contains \`HTTP 404\` return a "repo or file not found" note; if it contains \`HTTP 403\` return a "GitHub is rate-limiting this connection, try later" note; otherwise the generic network-failure wording. Never rethrow.

- [ ] **Step 4: Wire it into `gather`** (Memory.kt:191) as the FIRST content check, before the weather/`wikiTopic` else-branch — a URL outranks the other triggers:

```kotlin
if (rGithubLink.containsMatchIn(t)) {
    out.add(github(t))
    handled = true
} else if (rWeather.containsMatchIn(t)) {
```

  (keeps the existing `if/else` chain shape).

- [ ] **Step 5: PC-side probe of the real endpoints** (same URLs the Kotlin will hit) from Temp — assert: repo meta returns 200 with `description`/`stargazers_count` for `bellows-studio/kestrel`; readme endpoint with `Accept: application/vnd.github.raw` returns markdown, not JSON; raw file fetch of a known path returns source text; a nonsense repo returns 404. Also regex-probe in JS: link in a sentence, `gist.github.com` and `gitlab.com` do NOT match, trailing `)`/`.` stripped from path.

- [ ] **Step 6: Compile gate:** `gradlew :app:compileDebugKotlin` (ANDROID_HOME set) → BUILD SUCCESSFUL.

- [ ] **Step 7: Commit** `feat: github repo and file links fetch live info` (Memory.kt only).

### Task 2: Ship v1.1.9

**Files:**
- Modify: `app/build.gradle` (versionCode 10→11, versionName "1.1.9"→"1.1.9")

**Interfaces:**
- Consumes: Task 1's committed Memory.kt; existing Release GitHub workflow (tag → APK `Kestrel-1.1.9-arm64.apk`).

- [ ] **Step 1:** Bump `versionCode` to `11` and `versionName` to `"1.1.9"` in `app/build.gradle`; commit `release: v1.1.9`.

- [ ] **Step 2:** `gradlew :app:assembleDebug` → BUILD SUCCESSFUL (full compile gate).

- [ ] **Step 3:** Push main, create + push tag `v1.1.9`, dispatch the Release workflow, watch it to success, confirm the release exists with asset `Kestrel-1.1.9-arm64.apk` (same loop as previous releases).

- [ ] **Step 4:** Ask the user to install, then live-probe the phone server: send \`what is github.com/bellows-studio/kestrel\` and confirm the reply uses fetched README content, not hallucination.

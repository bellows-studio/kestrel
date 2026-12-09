# Optional Vision (text-model-only operation) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let Kestrel start and chat with only the text model imported; vision model + mmproj become optional extras, with a clean 400 error and a hidden attach button when they're absent.

**Architecture:** Relax the three-file gate at each of its four enforcement points (Activity, Service, Engine, Server) so vision paths flow through as nullable; the server reports vision availability in `/api/status` and rejects images when no vision model is set; the web UI's status poll hides the attach button accordingly. The JNI bridge is untouched.

**Tech Stack:** Kotlin, Android (AGP 9.2.0), NanoHTTPD, org.json, single-file inline-JS web UI.

**Spec:** `docs/superpowers/specs/2026-12-09-optional-vision-design.md`

## Global Constraints

- No new dependencies; no JNI (`LlamaBridge`) changes.
- Vision behavior when files ARE present must stay byte-for-byte the same flow (OCR swap logic in `LlamaEngine.extractText` untouched).
- Not a git repo — no commit steps; each task ends at a compiling state instead.
- Test infra: none exists (no `app/src/test`). Verification is `gradlew :app:compileDebugKotlin` per task plus the manual checklist in Task 5. Do not introduce a test framework for this change (disproportionate; spec non-goal).

## Review Focus

- JSON `/api/chat` (non-multipart) callers can still send an image path with no vision model → must get the same 400, not a crash. (Task 3 guard sits after parsing, covers both bodies.)
- Attach staged, then vision absent: UI never sends `image` when hidden — but the server guard is the backstop either way. (Task 3 test pins the API; Task 4 pins the UI.)
- Stale prefs: `vision_path` set but file deleted → must count as "no vision" (exists() check), not a failed start. (Task 1 + Task 3 use File.exists() everywhere.)
- Status flag shape: `vision` is a boolean on `/api/status`, never missing (JSONObject.put of boolean is total). (Task 3.)
- Import while running stays blocked (`canImport` logic unchanged) — vision can only be added between runs. (Task 2 keeps refresh() logic; verify no accidental change.)

---

### Task 1: Engine + Service accept nullable vision paths

**Files:**
- Modify: `app/src/main/java/com/darksh3ep/kestrel/LlamaEngine.kt:54-71` (load signature + validation), `LlamaEngine.kt:91` (ready message)
- Modify: `app/src/main/java/com/darksh3ep/kestrel/KestrelService.kt:85-93`

**Interfaces:**
- Produces: `LlamaEngine.load(context: Context, textPath: String, visionPath: String?, mmprojPath: String?, useGpu: Boolean)` — vision params now nullable; `visionPath`/`mmprojPath` private fields become `String?` (already are).
- Consumes: unchanged `LlamaBridge`, unchanged `extractText` guard (line 144) — keep as backstop.

- [ ] **Step 1: Change `load()` signature and validation in `LlamaEngine.kt`**

KDoc: "All three files are required" → "Only the text model is required; the vision model and projector are optional (images need both)." Validation filters only non-null paths:

```kotlin
val missing = listOf("text model" to textPath, "vision model" to visionPath, "vision projector" to mmprojPath)
    .filter { it.second != null && !File(it.second).exists() }.map { it.first }
```

- [ ] **Step 2: Ready message reflects vision state (`LlamaEngine.kt:91`)**

`message = "Model ready · ${if (visionPath != null && mmprojPath != null) "vision on" else "vision off"} · $where"`

- [ ] **Step 3: Relax the service gate in `KestrelService.kt:85-93`**

Load when `textPath != null` (vision/mmproj passed through as-is, may be null); else `LlamaEngine.fail("Import a text model first. (Vision model and projector are optional.)")`

- [ ] **Step 4: Compile**

Run: `gradlew :app:compileDebugKotlin` (add `--no-daemon` if the daemon misbehaves; if no Android SDK on this machine, note it and rely on Task 5's cloud-build check)
Expected: BUILD SUCCESSFUL

### Task 2: Activity gate + labels

**Files:**
- Modify: `app/src/main/java/com/darksh3ep/kestrel/MainActivity.kt:142-148` (tryStart), `MainActivity.kt:178-179` (refresh labels)

**Interfaces:**
- Consumes: `Slot` enum unchanged; `slotFile(slot)` unchanged.
- Produces: start gate now checks only `Slot.TEXT`.

- [ ] **Step 1: `tryStart()` requires only the text model**

Replace the `missing` list/filter block with: `if (slotFile(Slot.TEXT) == null) { toast("Import a text model first. (Vision model and projector are optional.)"); return }`

- [ ] **Step 2: Optional labels in `refresh()`**

`tvVision` empty label → "No vision model (optional)"; `tvMmproj` empty label → "No vision projector (optional)". Button enable/disable logic untouched.

- [ ] **Step 3: Compile**

Run: `gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

### Task 3: Server — status flag + image guard

**Files:**
- Modify: `app/src/main/java/com/darksh3ep/kestrel/KestrelServer.kt:87-95` (status), `KestrelServer.kt:~211-214` (chat guard)

**Interfaces:**
- Consumes: `prefs` (already a field), `Status.BAD_REQUEST`, `err(...)`.
- Produces: `/api/status` JSON gains `"vision": Boolean`; `POST /api/chat` with `imagePath != null` and no vision → 400 `"No vision model imported. Add a vision model + projector, then restart the server."`

- [ ] **Step 1: Add a private `visionReady()` helper to `KestrelServer`**

```kotlin
/** Vision needs both files present; a stale pref pointing at a deleted file counts as absent. */
private fun visionReady(): Boolean {
    val v = prefs.getString("vision_path", null)?.let(::File)?.takeIf { it.exists() } ?: return false
    val p = prefs.getString("mmproj_path", null)?.let(::File)?.takeIf { it.exists() } ?: return false
    return true
}
```

- [ ] **Step 2: Expose it in `status()`** — `.put("vision", visionReady())` on the JSONObject.

- [ ] **Step 3: Guard in `chat()`** right after the existing `if (!req.resume && !hasImage && !hasText)` 400: `if (hasImage && !visionReady()) return err(Status.BAD_REQUEST, "No vision model imported. Add a vision model + projector, then restart the server.")`

- [ ] **Step 4: Compile**

Run: `gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

### Task 4: Web UI — hide attach button when vision is off

**Files:**
- Modify: `app/src/main/assets/web/index.html:291` (el map), `index.html:840-851` (poll)

**Interfaces:**
- Consumes: `/api/status` `s.vision` (Task 3).
- Produces: `el.attachBtn`; attach button hidden whenever `s.vision` is false; staged image cleared if vision is off.

- [ ] **Step 1: Add `attachBtn: $('#attachBtn'),` to the `el` map (line 291)**

- [ ] **Step 2: In `poll()`'s try block, after the status line:**

```js
el.attachBtn.hidden = !s.vision;
if (!s.vision) clearAttach();
```

(`clearAttach()` already exists at line ~490 and is safe when nothing is staged.)

### Task 5: Verify

- [ ] **Step 1: Full compile** — `gradlew :app:assembleDebug` (if an Android SDK is present locally; otherwise note that verification happens in the GitHub Actions cloud build).
- [ ] **Step 2: Scenario checklist** (manual, on device or by code walk):
  - Text-only: import one GGUF → Start server → READY, message contains "vision off"; `/api/status` has `"vision": false`; web UI shows no 📎.
  - `curl -F image=@x.jpg -F message=hi` → 400 with the exact message.
  - With all three files: READY says "vision on"; attach → OCR flow unchanged; `"vision": true`.
  - Stale pref test: delete the vision file from `models/vision/` → start still succeeds (text-only), `"vision": false`.

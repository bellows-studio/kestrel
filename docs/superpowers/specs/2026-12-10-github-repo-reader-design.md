# GitHub repo reader — design (short)

**Date:** 2026-12-10 · **Status:** approved (approach B picked by user)

## Intent
Paste a GitHub link in chat; Kestrel fetches the repo's public info and feeds it
to the model as live context, so questions like "what is this repo / what does
this file do" get real answers instead of hallucination.

## Goals
- Works with public repos, no login/token (unauthenticated GitHub API, 60 req/hr is plenty for one user).
- Fits the existing Live.gather trigger system in Memory.kt — same shape as the Wikipedia/weather triggers.
- Output capped (~1800 chars, like other live info) — on-phone models have a small context window.

## Non-goals
- No private repos / auth tokens.
- No browsable repo or model-steered follow-up fetches (deferred approach C).
- No GitHub code search (requires auth).

## Approaches considered
- **A. README + stats only** — cheapest; can't answer questions about real code.
- **B. A + file links (picked)** — also detects /blob/ URLs and fetches that file's contents. Matches how the user already works (pasting files and asking about them).
- **C. Browsable repo** — file tree + follow-up fetches steered by the model; biggest change, fragile with 0.5B–3B models. Deferred.

## Design
- Extend `Live.gather` in `app/src/main/java/com/bellows/kestrel/Memory.kt` with a GitHub trigger, regex-checked before the model reply like the other triggers:
  - **Repo link** `github.com/<owner>/<repo>` → GET `api.github.com/repos/<owner>/<repo>` (description, language, stars) + GET `.../readme` with `Accept: application/vnd.github.raw`; insert as `[LIVE INFO]` block, README capped by `take()`.
  - **File link** `github.com/<owner>/<repo>/blob/<branch>/<path...>` → same repo meta (short) + GET `raw.githubusercontent.com/<owner>/<repo>/<branch>/<path>` for the file contents, capped by `take()`.
- Reuse the existing `httpGet` helper and 8s timeout; failures degrade to a one-line note (same as wiki/weather errors), never block the reply.
- Ship as **v1.1.9** (versionCode 11) via the existing Release workflow; verified by asking Kestrel about a real repo over HTTP.

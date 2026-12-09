# 0002 — Vision model is optional

Date: 2026-12-09

## Status

Accepted

## Context

Originally the service refused to start unless all three imports were present: a text (coder) model, a vision model, and a projector (mmproj). On low-RAM phones like the POCO C75 the vision model is rarely worth its storage and RAM, and the hard gate blocked users who only want text chat.

## Decision

Only the **text model** is required. The vision model and projector slots become optional:

- `LlamaEngine` treats missing vision paths as "no vision" instead of a load error.
- `KestrelService` starts with just a text model; the failure message says vision is optional.
- `MainActivity` gates server start on the text slot only and labels the vision slots "(optional)".
- `KestrelServer` reports a `vision` flag in `/api/status` and returns HTTP 400 for image chats when no vision model is imported.
- The web UI hides the attach button when `status.vision` is false.

Spec: `docs/superpowers/specs/2026-12-09-optional-vision-design.md`; plan: `docs/superpowers/plans/2026-12-09-optional-vision.md`.

## Consequences

Users can chat with a text-only setup; image attach only appears when vision is configured. No JNI or build changes.

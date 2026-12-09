# 0001 — Record architecture decisions

Date: 2026-12-09

## Status

Accepted

## Context

Kestrel is a small, single-developer Android app. Decisions made in chat (model support, feature gates, build pipeline) need to survive longer than the conversation that made them.

## Decision

We record significant architecture decisions as short MADR-style ADRs in `docs/adr/`, numbered sequentially. Agents must read ADRs touching the area they work in and flag conflicts rather than silently overriding them.

## Consequences

Slight writing overhead per decision; in exchange, onboarding and agent context stay cheap.

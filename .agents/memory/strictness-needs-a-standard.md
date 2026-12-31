---
name: strictness-needs-a-standard
description: Refuse input beyond what the platform parser does only when a standard or a real defect demands it; compare with other frameworks first
metadata:
  node_type: memory
  type: feedback
  originSessionId: 7f8555d9-9a04-4134-90e3-880f0eec9076
  modified: 2026-12-20T20:12:07.108Z
---

Don't make parsing stricter than the platform (and than comparable frameworks) on a hypothetical argument. On 2026-12-20 the issue-12 number grammar (no `+`, no leading zero, ASCII digits, finite JSON doubles) was undone. Simon asked: "Was there an RFC that mentions it?" and "Why are you so strongly opinionated on this?". All 12 frameworks compared (Tapir, http4s, http4k, Ktor, Spring, axum, Go, ASP.NET Core, FastAPI, Hono+zod, Effect, Servant) accept `012` and `+12`, and no CVE was found. The proxy-differential argument alone did not count.

**Why:** strictness that no standard requires makes the library refuse what every other framework accepts, and it's a hidden departure for users.

**How to apply:** before proposing to refuse input, name the RFC section or the concrete defect. Check what the usual comparison projects do (clone them; see [[typed-http-goal]]). If neither supports it, keep the platform behaviour and don't argue for it strongly. Related: [[typed-http-decisions]].

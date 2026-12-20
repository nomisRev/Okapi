---
name: openapi-kt-corpus
description: Where the API Guru corpus of real OpenAPI documents is cached on Simon's machine, for counting how real APIs are shaped
metadata:
  type: reference
---

Simon's `~/Developer/OpenAPI-kt` has an opt-in exploration module that downloads the API Guru catalogue (`exploration/README.md`). The downloaded documents stay under `exploration/build/<run>/specs/*.json`; the newest run seen on 2026-12-19 was `census-2026-12-03` with 2,528 JSON documents (OpenAPI 3 and Swagger 2).

He refers to it as "the OpenAPI-kt corpus" and expects design limits for the HTTP framework ([[typed-http-goal]]) to be checked against it. It is build output, so a run can be missing or replaced: list `exploration/build` first.

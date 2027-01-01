# 6. Awkward inputs in the contract of the engines

## Problem

`http-engine-tests` is the suite that every engine runs on itself: `EngineContract` (every engine), `SocketContract` (an engine with a connection of its own) and `EndpointsContract` (typed endpoints over it). An engine extends one and says how a handler is served and called. A third party's engine does the same, and is done when the suite passes (`docs/engines.md`, 9).

Its tests send ordinary inputs. `a request arrives as it was sent` has six path segments, four query parameters and two headers. What an engine escapes, splits, trims or decodes was not checked: an empty segment, a `%` in a query name, a tab inside a header value, every byte value in a body.

## What others do

| | Engines | Generated inputs |
|---|---|---|
| http4k | `ServerContract`, `HttpClientContract`: abstract classes that an engine extends, with chosen inputs. `requiredMethods` lets an engine leave out a method. | none |
| http4s | `ClientRouteTestBattery` (abstract, chosen inputs) and a suite per server | for its codecs, not its engines: `org.http4s.laws` (`parse(render(a)) == a`) on ScalaCheck generators |
| Arrow | none | kotest-property, on kotlin-test |
| flow-codec | none | Jazzer: coverage-guided fuzzing of the decoders, JVM only, in a module of its own |

## Decision (2026-12-20)

**A table of awkward inputs in the contract, with no dependency.** Each engine, ours or a third party's, gets every case by extending the contract.

Generated inputs were tried first, with kotest-property: `checkAll(200, Arb.request())`. They were dropped because kotest-property 6 depends on `kotest-framework-engine` (it imports `IterationSkippedException` from it), as well as `kotlin-reflect`, `rgxgen` and `java-diff-utils`. All of these would reach every third party through `http-engine-tests`. Randomness also adds little here: Netty, Node and Deno parse the HTTP, and they are tested far harder than we can. Most of the value is in knowing which inputs are hard, and a table holds that. Random inputs and fuzzing pay off for code that parses bytes itself, such as a native engine of our own.

## Built

`awkward` in `EngineContract.kt`, and `a request with awkward parts arrives as it was sent`. It covers:
- empty path segments;
- what a path escapes: `%`, `/`, `?`, `#`, a space, `+`, a control character, non-ASCII, a surrogate pair;
- query names and values that are empty, that need escaping, or that repeat;
- a header name made of every token character, and values with a tab and spaces inside, a comma, quotes, a colon, and every visible ASCII character;
- every byte value in a body, under a registry method and a non-registry one.

`awkwardResponses` and `a response with awkward parts arrives as it was sent`: 33 statuses from 200 to 599, with names and without (`299`, `499`, `599`), each with the awkward headers and every byte. `204`, `205` and `304` carry no body, and a redirect has a `Location`.

`awkwardCuts` and `a body arrives whole however it is cut in both directions`: one byte per chunk, odd sizes, empty chunks among others, only empty chunks, no chunks, and one chunk over 64 KiB. Each is sent with its length and without one (chunked), as a request and as a response.

`a CR or an LF or a NUL in a header never makes another header` (rewritten by issue 19: refused, not stripped): CR, LF, CRLF, NUL and a blank line, at the start, the middle and the end of a value and of a name, in a request and in a response (issue 5).

All of them pass on Netty, the in-memory `fetch` engine, Node and Deno.

## What an engine may change

A table states what "as it was sent" allows. Each exclusion has a comment next to it:
- `.` and `..` as a segment: `fetch` removes them (8.1, 8.2).
- Spaces or tabs at the ends of a header value: a runtime trims them, and RFC 9110, 5.5 says they are not part of the value.
- A body with `GET` or `HEAD`: Netty sends it, and the `fetch` client refuses it with an `IllegalArgumentException`,
  because `fetch` cannot send one (issue 19; issue 11, item 4 had both refuse it).
- `CONNECT`, `TRACE` and `TRACK`: `fetch` refuses them.
- A repeated header: `fetch` joins it with `, `. The test `a header that is sent twice…` covers that.

## Found

- **`[""]` and `[]` are the same target.** Both are written as `/`, and `/` arrives as `[]`. So `Request` had two values for one target, and a round trip changed the request on every engine. **Decided (2026-12-20):** `Request` turns `[""]` into `[]`, so one target has one path. `Request` is no longer a data class, because a data class cannot change what its constructor is given; `copy`, `equals`, `hashCode` and `toString` are written out. The table now sends both. A route for the root therefore answers `[""]` too. A trailing slash anywhere else is still a segment of its own: `/a/` is `["a", ""]`.

## Settled questions (2026-12-20)

- **Any token as a method.** `EngineContract.methods` lists what `every method arrives…` sends: the methods of the registry, `PURGE`, `X-ANY`, a token of every token character, and `patch` in lower case. An engine overrides it when its platform carries fewer, as http4k's `requiredMethods` does, and says so in `docs/engines.md`. Netty, Deno and the in-memory engine carry all of them. Node's parser answers 400 to any method that is not in `http.METHODS`, so the Node runner keeps only those, and asks Node for that list.
- **Fuzzing** is left out. Netty, Node and Deno parse the HTTP, so a fuzzer would test them and not us. It is worth it for an engine of our own that parses bytes, and belongs with that engine.

## Open question

- **The Node and Deno runner.** Kotlin Toolchain runs the tests of a `wasmJs` library in headless Chrome only, and has no setting for Node (`./kotlin show settings`). Gradle has one, `wasmJs { nodejs() }`. In a page nothing can listen on a socket, so the server engines of Node and Deno cannot be tested there. `http-fetch-live` is therefore a program that calls each test of the contract from a list kept by hand, and a third party's engine on Node needs the same list and misses a test added later. The fix is in the toolchain: Wasm tests on Node.

## Done when (done 2026-12-20)

- The tables of requests, responses, cuts and bad characters pass on every engine.
- The `[""]` question is decided.

The open questions stay open; each can become an issue of its own.

## Scheduling checks

Use [test-coordination](../tools/verification/test-coordination/) for ordering between peers.
The [timing audit](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/event-controlled-tests/DELAY-AUDIT.md)
and [replay scripts](https://github.com/nomisRev/Okapi/tree/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/event-controlled-tests)
remain available with [issue 84](https://github.com/nomisRev/Okapi/issues/84). Two checks still need work.

- Exercise idle and linger timers with a transport and clock controlled together.
  A delayed reader can miss a real deadline even when coroutine test time is paused.
- Observe when a producer has actually stalled behind the transport.
  A low count after a fixed delay can also mean the producer ran slowly.

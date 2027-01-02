# Isolating jco on Node

These probes explain the [component results](../../../../../wasi/examples/wasi-http/runtimes.md#node) with
`@bytecodealliance/preview2-shim` 0.32.4 on
macOS arm64 with Node 22.22.2 and 24.20.0. They run without Kotlin.
They exercise the WASI shim separately from the project's `http-fetch` engine.

| Case | What the probes isolated |
| --- | --- |
| `methods`, `query` | [The shim lowercases extension methods](../1-query-method/ISSUE.md). Node preserves `QUERY` and `PROPFIND`. Method spelling matters under [RFC 9110 §9.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.1). |
| First upstream SSE event, `stop-events`, `stop-stream` | [Dropping the reader](../2-response-drop/ISSUE.md) left the origin connected. In the other direction, a writer ran out of capacity after disconnect and its pollable stayed unready. Both shared cases timed out after 10 s. |
| `upload-lifetime` | [Dropping an unfinished upload](../3-upload-lifetime/ISSUE.md) left the peer waiting. The serial server was still reading the first request when the client sent the next. The contract timed out after 30 s. |
| `GET /empty` | [The first read](#empty-get) can return before EOF is visible. The demo then returns 400. |
| Three raw requests | [Node and the shim](#request-parsing) behaved identically. |

The linked issue drafts each have a standalone script. The method and upload
scripts fail their final assertions on these versions. The response script
prints observations. The time limits belong to the tests. [WASI HTTP](https://github.com/WebAssembly/WASI/blob/v0.2.9/proposals/http/wit/types.wit#L621-L628)
recommends propagating an error on an unfinished upload and leaves the
mechanism to the host. Calling `finish` would signal successful completion.

## Upstream review

We kept jco 1.44.0, its transpiled components and the two Node versions
fixed and rebuilt only the shim from [c9ce440d](https://github.com/bytecodealliance/jco/commit/c9ce440d506442098c0b360d6fec70091e934771).
The [client now closes an unfinished response](https://github.com/bytecodealliance/jco/commit/7e36dbf6da6d3561e68ca0e6cb8d74aa69ac6c0e).
The SSE check passed, bringing the demo to 18 of 19. Only the empty GET
differed. The jco row in the runtime table uses the published shim.

The server writer still waited after disconnect, and the standalone
method and upload probes still failed. In the shared suite
`upload-lifetime` changed from a timeout to a protocol error. Both
source-build runs also logged a worker error during response cleanup.
The `fails-after` assertion passed before teardown, but the Node 24 run
reported an additional host exit. The [isolated disposal probe](../4-response-disposal/ISSUE.md)
reproduces that error on both the published and source builds.

Keep the client case as a release check. The remaining reports concern
method spelling, server disconnects, unfinished uploads and server
response disposal. The older [jco issue 335](https://github.com/bytecodealliance/jco/issues/335)
concerned a guest that omitted resource drops. These probes release the
child streams explicitly.

## Running the other probes

Copy [empty.mjs](empty.mjs), [wire.mjs](wire.mjs) and [tag.wat](tag.wat)
into an empty directory and run there. The HTTP probes use loopback.

```sh
npm install --prefix . --ignore-scripts --no-save --no-package-lock @bytecodealliance/preview2-shim@0.32.4 @bytecodealliance/jco@1.44.0
node empty.mjs
node wire.mjs
```

### Empty GET

The GET has no body under [RFC 9112 §6.3, item 7](https://www.rfc-editor.org/rfc/rfc9112.html#section-6.3).
On both versions the probe printed `read: 0 bytes` then `closed`.
[WASI I/O](https://github.com/WebAssembly/WASI/blob/v0.2.12/proposals/io/wit/streams.wit#L31-L57)
allows an empty nonblocking read while a stream is open. Immediate EOF is
also valid. The [adapter](../../../../../engines/http-wasi/src/WasiHandler.kt) probes once
so a slow upload cannot delay the handler. Only immediate EOF gives
`Content.Empty`. The [demo](../../../../../wasi/examples/wasi-http/src/Main.kt) checks that exact value.

### Request parsing

Both servers returned 400 for raw UTF-8 in the path and query before their
handlers ran. The percent-encoded controls passed. This agrees with the URI
grammar in [RFC 3986 §§3.3–3.4](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.3).

Both servers returned 200 with the first authority when given two `Host`
lines. [Node documents discarding duplicate Host values](https://nodejs.org/download/docs/v22.20.0/api/http.html#messageheaders).
[RFC 9112 §3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2)
requires 400. The guest sees only one authority. Keep the 400 expectation
and check duplicate handling at the listener.

### Exception support

The component in `tag.wat` only exports a no-op function. A single Wasm
exception tag reproduces the translation failure before the CLI looks for
an HTTP handler. Removing `(tag)` lets the default transpiler succeed.

```sh
jco=./node_modules/.bin/jco
"$jco" parse tag.wat -o tag.wasm
"$jco" serve tag.wasm --host 127.0.0.1 --port 0
# The previous command reports "exceptions proposal not enabled".
"$jco" transpile tag.wasm --bindgen-enable-wasm-exnref --out-dir out
node --input-type=module -e 'import { run } from "./out/tag.js"; run()'
```

`jco serve --help` in 1.44.0 exposes no equivalent flag. The
[component runs](../../../../../wasi/examples/wasi-http/runtimes.md#node) used explicit transpilation.

# HTTPServer fails during cleanup when the handler drops an unfinished response

Observed with `@bytecodealliance/preview2-shim` 0.32.4 and a build from
[c9ce440d](https://github.com/bytecodealliance/jco/commit/c9ce440d506442098c0b360d6fec70091e934771)
on macOS arm64 with Node 22.22.2 and 24.20.0. Local draft only.

Copy [repro.mjs](repro.mjs) into an empty directory and run there.

```sh
npm install --prefix . --ignore-scripts --no-save --no-package-lock @bytecodealliance/preview2-shim@0.32.4
node repro.mjs finish
node repro.mjs drop
```

The handler commits a response, writes one byte and releases the output
stream. The control calls `outgoing-body.finish` and exits normally.
When the handler instead drops the body, the worker reports
`TypeError: Cannot read properties of undefined (reading 'pollState')`
and Node exits with status 1. The peer is still reading in both runs.

[WASI HTTP](https://github.com/WebAssembly/WASI/blob/v0.2.9/proposals/http/wit/types.wit#L621-L635)
allows a producer to abandon an incomplete body after releasing its child
stream. I expected the host to signal a failed exchange and keep serving.

The [body disposal](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/io/worker-thread.ts#L499-L504)
removes the stream entry. When the [handler returns](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/nodejs/http.ts#L800-L803),
the server also disposes the stream. The [worker](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/io/worker-thread.ts#L955-L958)
then reads the poll state of the missing entry.

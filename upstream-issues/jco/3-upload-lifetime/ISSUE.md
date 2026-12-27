# Node preview2-shim leaves a POST open after dropping an unfinished outgoing body

Reproduced with `@bytecodealliance/preview2-shim@0.32.4` on macOS arm64 with
Node 22.22.2 and 24.20.0. The [reproducer](repro.mjs) uses the Node shim
directly and a native Node HTTP/1.1 server. It needs no Wasm component.

Copy `repro.mjs` to an empty directory and run there.

```sh
npm install --prefix . --ignore-scripts --no-save --no-package-lock @bytecodealliance/preview2-shim@0.32.4
node repro.mjs
```

The server receives one byte and flushes 200 headers. The client observes
that response and drops the child output stream. The control calls
`outgoing-body.finish`. The second run drops the body without finishing it.
Both runs keep the response alive while observing the request.

```text
finish complete
drop still open
```

The second assertion fails. The peer sees neither the end of the chunked
upload nor an abort before the test closes the socket. A handler that
reads until EOF can remain blocked and prevent a serial server from handling
its next request.

[WASI HTTP 0.2.9 outgoing-body](https://github.com/WebAssembly/WASI/blob/v0.2.9/proposals/http/wit/types.wit#L621-L628)
says the host should propagate the error from a dropped unfinished body
to the protocol. The test expects an abort for this HTTP/1.1 connection.
The one-second observation window is a test bound. WASI prescribes neither
a deadline nor a particular mechanism.

The worker [pipes the stream into the request](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/io/worker-http.ts#L169-L175).
[Finishing ends the stream, while disposal deletes its map entry](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/io/worker-thread.ts#L496-L504).
Could the host signal the error to the peer when an unfinished upload is
dropped? Calling `finish` on cancellation would mark partial data as complete.

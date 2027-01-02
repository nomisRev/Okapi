# preview2-shim server writer stays blocked after the reader disconnects

Observed with `@bytecodealliance/preview2-shim` 0.32.4 on Node 22.22.2 and
24.20.0, macOS arm64. Local investigation only. Nothing filed.

Copy [repro.mjs](repro.mjs) into an empty directory and run there.

```sh
npm install --prefix . --ignore-scripts --no-save --no-package-lock @bytecodealliance/preview2-shim@0.32.4
node repro.mjs
```

The script tests each direction against a plain Node HTTP peer over
loopback. A worker runs the shim so synchronous calls leave the peer free
to make progress. Both Node versions printed the same observations.

```text
Origin saw disconnect after drop: false
Shim server after disconnect: { sent: 114688, ready: false, permit: 0n }
```

**Client control.** The origin sends one event with `Connection: close` and
leaves the body unfinished. The client reads the event, drops the input
stream, then drops the incoming body. The origin still has an open response
two seconds later. The [worker](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/io/worker-thread.ts#L757-L765)
deletes the stream handle without closing the HTTP response.
[`IncomingBody` disposal](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/nodejs/http.ts#L63-L87)
does nothing in 0.32.4.

[Upstream fixed the client case](https://github.com/bytecodealliance/jco/commit/7e36dbf6da6d3561e68ca0e6cb8d74aa69ac6c0e).
With the shim built from [c9ce440d](https://github.com/bytecodealliance/jco/commit/c9ce440d506442098c0b360d6fec70091e934771)
the first line became `true` on both Node versions. The server observation
below stayed the same.

**Shim server.** A plain client reads one event and destroys its socket.
After the client's close event, the shim accepts more writes until its
buffer fills. Two seconds later a writer waiting for space still has no
signal. The byte count depends on buffering. The
[server](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/io/worker-http.ts#L55-L66)
pipes the stream into Node's response without forwarding a premature
close back to the writer.

**Question for maintainers.** Can the server wake a writer whose reader
has disconnected? A producer can otherwise keep running or wait for
capacity after its consumer leaves.

This is a cancellation limitation. [WASI HTTP 0.2.9](https://github.com/WebAssembly/WASI/blob/v0.2.9/proposals/http/wit/types.wit#L507-L532)
specifies the order of resource drops. [WASI I/O](https://github.com/WebAssembly/WASI/blob/v0.2.9/proposals/io/wit/streams.wit#L187-L196)
requires a closed output stream to poll ready. Neither specifies a deadline
for mapping a TCP disconnect to a closed stream. [RFC 9112 §9.3](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3)
requires consuming the whole response before connection reuse. It sets
no deadline for aborting a response the application stops reading.

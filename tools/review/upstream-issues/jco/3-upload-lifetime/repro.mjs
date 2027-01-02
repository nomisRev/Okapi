import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import { setTimeout as sleep } from "node:timers/promises";
import { outgoingHandler, types } from "@bytecodealliance/preview2-shim/http";

async function exercise(finish) {
  const server = createServer();
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  try {
    const incoming = once(server, "request", { signal: AbortSignal.timeout(5000) });
    const request = new types.OutgoingRequest(new types.Fields());
    request.setScheme({ tag: "HTTP" });
    request.setAuthority("127.0.0.1:" + server.address().port);
    request.setMethod({ tag: "post" });
    request.setPathWithQuery("/");
    const body = request.body();
    const future = outgoingHandler.handle(request);
    const stream = body.write();
    stream.blockingWriteAndFlush(new Uint8Array([65]));

    // A real peer receives a byte and sends headers before the upload ends.
    const [req, res] = await incoming;
    const [chunk] = await once(req, "data", { signal: AbortSignal.timeout(5000) });
    assert.equal(chunk.toString(), "A");
    res.flushHeaders();
    const ready = future.subscribe();
    for (let i = 0; i < 500 && !ready.ready(); i++) await sleep(10);
    assert.ok(ready.ready(), "expected response headers");
    ready[Symbol.dispose]();
    const response = future.get().val.val;
    assert.equal(response.status(), 200);
    future[Symbol.dispose]();

    stream[Symbol.dispose]();
    if (finish) types.OutgoingBody.finish(body);
    else body[Symbol.dispose]();

    // Keep the response alive to isolate the effect of dropping the upload.
    for (let i = 0; i < 100 && !req.destroyed && !req.complete; i++) await sleep(10);
    const result = req.complete ? "complete" : req.destroyed ? "aborted" : "still open";
    console.log(finish ? "finish" : "drop", result);
    response[Symbol.dispose]();
    return result;
  } finally {
    server.close();
    server.closeAllConnections();
  }
}

assert.equal(await exercise(true), "complete");
assert.equal(await exercise(false), "aborted");

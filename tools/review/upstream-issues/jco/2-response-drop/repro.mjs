import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer, get } from "node:http";
import { setTimeout as sleep } from "node:timers/promises";
import { Worker, isMainThread, parentPort, workerData } from "node:worker_threads";

const host = "127.0.0.1";
const event = "data: 1\n\n";

// The shim uses synchronous calls. Let a plain Node peer run independently.
if (isMainThread) {
  const signal = AbortSignal.timeout(15000);
  const origin = createServer((req, res) => {
    res.writeHead(200, { "Content-Type": "text/event-stream", Connection: "close" });
    res.write(event);
  });
  origin.listen(0, host);
  await once(origin, "listening");
  const client = new Worker(new URL(import.meta.url), { workerData: origin.address().port });
  try {
    const [[, res], [message]] = await Promise.all([
      once(origin, "request", { signal }), once(client, "message", { signal }),
    ]);
    assert.equal(message, "dropped");
    await sleep(2000);
    assert.notEqual(client.threadId, -1);
    console.log("Origin saw disconnect after drop:", res.destroyed);
  } finally {
    await client.terminate();
    origin.closeAllConnections();
    origin.close();
  }

  const closed = new Int32Array(new SharedArrayBuffer(4));
  const server = new Worker(new URL(import.meta.url), { workerData: closed });
  try {
    const [port] = await once(server, "message", { signal });
    const result = once(server, "message", { signal });
    const [res] = await once(get({ host, port, agent: false, signal }), "response");
    let received = "";
    for await (const chunk of res.iterator({ destroyOnReturn: false })) {
      received += chunk.toString();
      if (received.length >= event.length) break;
    }
    assert.equal(received, event);
    const socket = res.socket;
    const disconnected = once(socket, "close", { signal });
    socket.destroy();
    await disconnected;
    Atomics.store(closed, 0, 1);
    Atomics.notify(closed, 0);
    console.log("Shim server after disconnect:", ...(await result));
  } finally {
    await server.terminate();
  }
} else {
  const { HTTPServer, outgoingHandler, types } = await import("@bytecodealliance/preview2-shim/http");
  if (typeof workerData === "number") {
    const req = new types.OutgoingRequest(new types.Fields());
    req.setMethod({ tag: "get" });
    req.setScheme({ tag: "HTTP" });
    req.setAuthority(host + ":" + workerData);
    req.setPathWithQuery("/");
    const upload = req.body();
    const future = outgoingHandler.handle(req);
    types.OutgoingBody.finish(upload);
    const poll = future.subscribe();
    poll.block();
    poll[Symbol.dispose]();
    const response = future.get().val.val;
    const body = response.consume();
    response[Symbol.dispose]();
    future[Symbol.dispose]();
    const input = body.stream();
    let received = "";
    while (received.length < event.length) {
      received += new TextDecoder().decode(input.blockingRead(3n));
    }
    assert.equal(received, event);
    input[Symbol.dispose]();
    body[Symbol.dispose]();
    parentPort.postMessage("dropped");
    setInterval(() => {}, 10000); // Keep the host alive during observation.
  } else {
    const server = new HTTPServer({
      handle(req, out) {
        const response = new types.OutgoingResponse(new types.Fields());
        const body = response.body();
        types.ResponseOutparam.set(out, { tag: "ok", val: response });
        const output = body.write();
        output.blockingWriteAndFlush(new TextEncoder().encode(event));
        assert.notEqual(Atomics.wait(workerData, 0, 0, 5000), "timed-out");
        const block = new Uint8Array(16384);
        let sent = 0;
        try {
          while (output.checkWrite() >= block.length && sent < 1024 * 1024) {
            output.write(block);
            sent += block.length;
          }
          const poll = output.subscribe();
          Atomics.wait(workerData, 0, 1, 2000);
          try {
            parentPort.postMessage({ sent, ready: poll.ready(), permit: output.checkWrite() });
          } finally {
            poll[Symbol.dispose]();
          }
        } catch (error) {
          if (!["closed", "last-operation-failed"].includes(error.tag)) throw error;
          parentPort.postMessage({ sent, error: error.tag });
        }
        output[Symbol.dispose]();
        types.OutgoingBody.finish(body);
      },
    });
    server.listen(0, host);
    parentPort.postMessage(server.address().port);
  }
}

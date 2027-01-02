import assert from "node:assert/strict";
import { once } from "node:events";
import { get } from "node:http";
import { HTTPServer, types } from "@bytecodealliance/preview2-shim/http";

// RFC 9112, 6.3 (7). No Content-Length or Transfer-Encoding on this GET.
// wasi:io/streams.read may report no bytes ready before reporting EOF.
const server = new HTTPServer({
  handle(request, out) {
    const body = request.consume();
    const input = body.stream();
    try {
      const first = input.read(16384n);
      console.log("read:", first.length, "bytes");
      assert.equal(first.length, 0);
      const next = input.blockingRead(16384n);
      assert.fail(`expected EOF, received ${next.length} bytes`);
    } catch (error) {
      if (error.tag !== "closed") throw error;
      console.log("closed");
    } finally {
      input[Symbol.dispose]();
      body[Symbol.dispose]();
      request[Symbol.dispose]();
    }
    const response = new types.OutgoingResponse(new types.Fields());
    const output = response.body();
    types.ResponseOutparam.set(out, { tag: "ok", val: response });
    types.OutgoingBody.finish(output);
  },
});

const host = "127.0.0.1";
try {
  server.listen(0, host);
  const req = get({ host, port: server.address().port, agent: false });
  const [res] = await once(req, "response");
  res.resume();
  await once(res, "end");
  assert.equal(res.statusCode, 200);
} finally {
  server.stop();
}

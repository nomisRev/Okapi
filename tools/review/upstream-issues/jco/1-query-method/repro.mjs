import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer, request } from "node:http";
import { HTTPServer, types } from "@bytecodealliance/preview2-shim/http";

const host = "127.0.0.1";
const native = [];
const incoming = [];
const control = createServer((req, res) => {
  native.push(req.method);
  res.end();
});
const shim = new HTTPServer({
  handle(req, out) {
    incoming.push(req.method());
    const response = new types.OutgoingResponse(new types.Fields());
    const body = response.body();
    types.ResponseOutparam.set(out, { tag: "ok", val: response });
    types.OutgoingBody.finish(body);
  },
});

control.listen(0, host);
await once(control, "listening");
try {
  shim.listen(0, host);
  for (const method of ["GET", "QUERY", "PROPFIND"]) {
    for (const server of [control, shim]) {
      const req = request({ host, port: server.address().port, method, agent: false });
      req.end();
      const [res] = await once(req, "response");
      res.resume();
      await once(res, "end");
      assert.equal(res.statusCode, 200);
    }
    console.log(native.at(-1), incoming.at(-1));
  }
} finally {
  control.close();
  shim.stop();
}

assert.deepEqual(native, ["GET", "QUERY", "PROPFIND"]);
assert.deepEqual(incoming, [
  { tag: "get" },
  { tag: "other", val: "QUERY" },
  { tag: "other", val: "PROPFIND" },
]);

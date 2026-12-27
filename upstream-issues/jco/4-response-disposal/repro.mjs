import { get } from "node:http";
import { once } from "node:events";
import { HTTPServer, types } from "@bytecodealliance/preview2-shim/http";

const mode = process.argv[2];
if (mode !== "finish" && mode !== "drop") throw new Error("Run with finish or drop");
const host = "127.0.0.1";
const server = new HTTPServer({
  handle(request, out) {
    request[Symbol.dispose]();
    const response = new types.OutgoingResponse(new types.Fields());
    const body = response.body();
    types.ResponseOutparam.set(out, { tag: "ok", val: response });
    const output = body.write();
    output.blockingWriteAndFlush(new TextEncoder().encode("a"));
    output[Symbol.dispose]();
    if (mode === "finish") types.OutgoingBody.finish(body);
    else body[Symbol.dispose]();
    console.log("handler returned");
  },
});

try {
  server.listen(0, host);
  const req = get({ host, port: server.address().port, agent: false, signal: AbortSignal.timeout(3000) });
  const [res] = await once(req, "response");
  for await (const chunk of res) console.log(chunk.toString());
  console.log("response ended");
} finally {
  server.stop();
}

import { once } from "node:events";
import { createServer } from "node:http";
import { connect } from "node:net";
import { HTTPServer, types } from "@bytecodealliance/preview2-shim/http";

const host = "127.0.0.1";
const node = createServer((req, res) => {
  console.log("Node", req.url, req.headers.host);
  res.end();
});
const shim = new HTTPServer({
  handle(req, out) {
    console.log("WASI", req.pathWithQuery(), req.authority());
    req[Symbol.dispose]();
    const response = new types.OutgoingResponse(new types.Fields());
    const body = response.body();
    types.ResponseOutparam.set(out, { tag: "ok", val: response });
    types.OutgoingBody.finish(body);
  },
});

try {
  node.listen(0, host);
  await once(node, "listening");
  shim.listen(0, host);
  // RFC 3986, 3.3 and 3.4. Compare escaped and literal UTF-8 bytes.
  for (const target of ["/caf%C3%A9", "/café", "/a?q=caf%C3%A9", "/a?q=café", "/"]) {
    // RFC 9112, 3.2. The duplicate Host case requires a 400.
    const headers = target === "/" ? "Host: a.example\r\nHost: b.example" : "Host: x.example";
    for (const server of [node, shim]) {
      const socket = connect(server.address().port, host);
      socket.setTimeout(5000, () => socket.destroy(new Error("No response")));
      socket.write(`GET ${target} HTTP/1.1\r\n${headers}\r\nConnection: close\r\n\r\n`);
      let data = "";
      for await (const chunk of socket) data += chunk;
      console.log(server === node ? "Node" : "shim", target, data.split("\r\n")[0]);
    }
  }
} finally {
  node.close();
  shim.stop();
}

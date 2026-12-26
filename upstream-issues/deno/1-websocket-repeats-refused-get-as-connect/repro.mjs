import { execFileSync, spawn } from "node:child_process"
import { once } from "node:events"
import { mkdtempSync, readFileSync, rmSync } from "node:fs"
import { createSecureServer } from "node:http2"
import { tmpdir } from "node:os"
import { join } from "node:path"

const dir = mkdtempSync(join(tmpdir(), "deno-websocket-"))
const cert = join(dir, "cert.pem")
const key = join(dir, "key.pem")
try {
  execFileSync("openssl", [
    "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
    "-keyout", key, "-out", cert, "-subj", "/CN=localhost",
    "-addext", "subjectAltName=IP:127.0.0.1",
    "-addext", "basicConstraints=critical,CA:FALSE"
  ], { stdio: "ignore" })
  const server = createSecureServer({
    cert: readFileSync(cert), key: readFileSync(key),
    allowHTTP1: true, settings: { enableConnectProtocol: true }
  })
  server.on("upgrade", (req, socket) => {
    console.log("HTTP/1.1", req.method, req.url, req.headers.dpop)
    socket.end('HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: DPoP\r\nContent-Length: 0\r\n\r\n')
  })
  server.on("stream", (stream, headers) => {
    console.log("HTTP/2", headers[":method"], headers[":path"], headers.dpop)
    stream.respond({ ":status": 401, "www-authenticate": "DPoP" })
    stream.end()
  })
  server.listen(0, "127.0.0.1")
  await once(server, "listening")
  try {
    const url = "wss://127.0.0.1:" + server.address().port + "/chat"
    const child = spawn("deno", [
      "run", "--allow-net=127.0.0.1", "--cert=" + cert, "-", url
    ], { stdio: ["pipe", "inherit", "inherit"], timeout: 10000 })
    child.stdin.end(`
      const ws = new WebSocket(Deno.args[0], { headers: { DPoP: "marker-for-GET" } })
      ws.onerror = event => console.log(event.message)
    `)
    const [exitCode] = await once(child, "exit")
    if (exitCode !== 0) throw new Error("Deno failed or timed out")
  } finally {
    server.close()
  }
} finally {
  rmSync(dir, { recursive: true })
}

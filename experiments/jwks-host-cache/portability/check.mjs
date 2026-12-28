import assert from "node:assert/strict"
import { HTTPServer } from "@bytecodealliance/preview2-shim/http"

// Distinct top-level modules instantiate three guests with the same mapped store.
const handlers = []
for (let i = 0; i < 3; i++) {
  handlers.push((await import(`./mapped/probe.js?instance=${i}`)).incomingHandler)
}
const server = new HTTPServer({handle(request, out) { handlers.shift().handle(request, out) }})
await server.listen(0, "127.0.0.1")
const observed = []
for (let i = 0; i < 3; i++) {
  const res = await fetch(`http://127.0.0.1:${server.address().port}/`, {signal: AbortSignal.timeout(3000)})
  observed.push([res.headers.get("x-seen"), res.status - 200])
  await res.arrayBuffer()
}
console.log("jco mapped", observed)
assert.deepEqual(observed, [["0", 1], ["1", 2], ["1", 3]])
process.exit(0)

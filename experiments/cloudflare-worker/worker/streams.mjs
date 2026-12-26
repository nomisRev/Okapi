// Run with Node 22+ while wrangler dev is serving the Worker locally.
import assert from 'node:assert/strict'
import { once } from 'node:events'

const origin = 'http://127.0.0.1:8799'
const signal = AbortSignal.timeout(10000)
const response = await fetch(origin + '/events', { signal })
assert.match(response.headers.get('content-type'), /^text\/event-stream/)
assert.equal(await response.text(), [0, 1, 2].map(i => `event: tick\nid: ${i}\ndata: ${i}\n\n`).join(''))

const socket = new WebSocket('ws://127.0.0.1:8799/echo')
socket.binaryType = 'arraybuffer'
try {
  await once(socket, 'open', { signal })
  for (const message of ['hello 🌎', Uint8Array.of(0, 2, 255), '']) {
    const received = once(socket, 'message', { signal })
    socket.send(message)
    const [{ data }] = await received
    assert.deepEqual(typeof data === 'string' ? data : new Uint8Array(data), message)
  }
} finally {
  socket.close(1000)
}
const [close] = await once(socket, 'close', { signal })
assert.equal(close.code, 1000)
console.log('Worker event stream and WebSocket echo passed')

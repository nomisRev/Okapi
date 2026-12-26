// Run with node or bun. A raw peer records the request line before any URL parsing.
import { createServer } from 'node:net'

const server = createServer(socket => {
    let line = ''
    socket.on('data', chunk => {
        line += chunk.toString()
        if (!line.includes('\r\n')) return
        console.log('wire', line.split('\r\n')[0])
        socket.end('HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n')
    })
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
try {
    for (const path of ['/a//b/', '//a//b/', '///a//b/']) {
        const request = new Request('http://127.0.0.1:' + server.address().port + path)
        console.log('path', new URL(request.url).pathname)
        await fetch(request)
    }
} finally {
    server.close()
}

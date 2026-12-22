import { readFileSync, writeFileSync } from 'node:fs'
import assert from 'node:assert/strict'

const text = 'Café + A&B=~*'
const binary = new Uint8Array([0, 255, 13, 10, 128])
if (process.argv[2] === 'write') {
    const values = new URLSearchParams([['title', text], ['tag', ''], ['tag', 'x,y']])
    writeFileSync('url.txt', values.toString())
    const body = new FormData()
    body.append('file', new Blob([binary], { type: 'application/octet-stream' }), 'a.bin')
    body.append('title', text)
    body.append('file', new Blob([], { type: 'text/plain' }), 'empty.txt')
    const r = new Response(body)
    writeFileSync('node.type', r.headers.get('content-type'))
    writeFileSync('node.body', new Uint8Array(await r.arrayBuffer()))
} else {
    for (const name of ['bounded', 'streamed', 'typed']) {
        const headers = { 'content-type': readFileSync(name+'.type', 'utf8') }
        const form = await new Response(readFileSync(name+'.body'), { headers }).formData()
        assert.equal(form.get('title'), text)
        if (name === 'typed') {
            assert.deepEqual([...form.keys()], ['file', 'title', 'copies', 'file'])
            assert.equal(form.get('copies'), '2')
        }
        const files = form.getAll('file')
        assert.deepEqual(files.map(f => f.name), ['a.bin', 'empty.txt'])
        assert.deepEqual(new Uint8Array(await files[0].arrayBuffer()), binary)
        assert.equal(files[1].size, 0)
    }
    console.log('Node read the bounded and streamed Kotlin bodies')
}

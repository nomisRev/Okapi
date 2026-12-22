import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'

// The workerd process owns its own store and port. Never use a developer's .wrangler/state.
async function serve(app, test, entry = []) {
  const state = await mkdtemp(join(tmpdir(), 'worker-'))
  const child = spawn('npx', ['--yes', process.argv[2], 'dev', ...entry, '--local',
    '--ip', '127.0.0.1', '--port', '0', '--inspector-port', '0', '--persist-to', state], {
    cwd: new URL('../' + app + '/', import.meta.url),
    env: { ...process.env, WRANGLER_SEND_METRICS: 'false', NO_COLOR: '1' },
    detached: true,
  })
  let log = ''
  const exited = once(child, 'exit')
  // npx, Wrangler and workerd run in a separate process group. Stop all three on Ctrl-C.
  const stop = () => {
    if (child.pid && child.exitCode === null && !child.signalCode) process.kill(-child.pid, 'SIGTERM')
  }
  process.once('SIGINT', stop)
  process.once('SIGTERM', stop)
  child.stdout.on('data', chunk => { log += chunk })
  child.stderr.on('data', chunk => { log += chunk })
  try {
    const until = Date.now() + 30000
    while (!log.includes('Ready on ') && child.exitCode === null && !child.signalCode && Date.now() < until) {
      await sleep(50)
    }
    const url = log.match(/Ready on (http:\/\/[^\s]+)/)?.[1]
    assert.ok(url, 'Wrangler failed to start')
    await test(async (path, status = 200, method = 'GET', body) => {
      const response = await fetch(url + path, {
        method, signal: AbortSignal.timeout(10000),
        headers: body && { 'content-type': 'application/json' },
        body: JSON.stringify(body),
      })
      const text = await response.text()
      assert.equal(response.status, status, method + ' ' + path + ' returned ' + response.status + ' ' + text)
      return text
    }, url)
    console.log(app + ' passed in workerd')
  } catch (error) {
    console.error(log)
    throw error
  } finally {
    process.off('SIGINT', stop)
    process.off('SIGTERM', stop)
    stop()
    await exited
    await rm(state, { recursive: true, force: true })
  }
}

await serve('example-cloudflare', async request => {
  assert.equal(await request('/hello/Ada'), 'Hello, Ada!')
  assert.equal(await request('/hello/Ada%20Lovelace'), 'Hello, Ada Lovelace!')
  await request('/hello/Ada', 405, 'POST')
  await request('/hello/Ada', 200, 'HEAD')
  await request('/missing', 404)
})

await serve('http-cloudflare-live', async (request, url) => {
  assert.equal(await request('/hello'), 'Hello')
  await request('/notes/missing', 404)
  await request('/notes', 400, 'PUT', { bad: 'note' })
  const notes = Array.from({ length: 12 }, (_, i) => ({ id: String(i), text: 'résumé ' + i }))
  await Promise.all(notes.map(note => request('/notes', 204, 'PUT', note)))
  for (const route of ['notes', 'shared', 'locked']) {
    await Promise.all(notes.map(async ({ id, text }) => assert.equal(await request('/' + route + '/' + id), text)))
    console.log(route + ' passed for 12 concurrent requests')
  }
  await request('/notes/0', 204, 'DELETE')
  await request('/notes/0', 404)
  await request('/later', 204, 'POST', { id: 'later', text: 'done' })
  const deadline = Date.now() + 5000
  while (true) {
    const response = await fetch(url + '/notes/later', { signal: AbortSignal.timeout(2000) })
    const value = await response.text()
    if (response.status === 200) {
      assert.equal(value, 'done')
      break
    }
    assert.equal(response.status, 404)
    assert.ok(Date.now() < deadline, 'Background write never arrived')
    await sleep(50)
  }
  await Promise.all(notes.map(async () => {
    assert.deepEqual((await request('/ticks')).trim().split('\n'), ['0', '1', '2'])
  }))
  console.log('12 streams sharing a mutex passed')
  const stream = await fetch(url + '/hold', { signal: AbortSignal.timeout(5000) })
  assert.equal(stream.status, 200)
  const reader = stream.body.getReader()
  assert.equal((await reader.read()).done, false)
  await reader.cancel()
  assert.equal(await request('/locked/1'), notes[1].text)
  console.log('Cancelling a stream released its mutex')
  await request('/file', 404)
  for (const size of [0, 27, 5 * 1024 * 1024, 10 * 1024 * 1024 + 17]) {
    const bytes = Buffer.allocUnsafe(size)
    for (let i = 0; i < size; i++) bytes[i] = (i * 13 + (i >>> 18)) & 255
    const response = await fetch(url + '/file', {
      method: 'PUT', body: bytes, headers: { 'content-type': 'application/octet-stream' },
      signal: AbortSignal.timeout(30000),
    })
    assert.equal(response.status, 204, await response.text())
    const file = await fetch(url + '/file', { signal: AbortSignal.timeout(30000) })
    assert.equal(file.status, 200)
    assert.ok(bytes.equals(Buffer.from(await file.arrayBuffer())), 'R2 round trip of ' + size + ' bytes')
  }
  await request('/file', 204, 'DELETE')
  await request('/file', 404)
  console.log('R2 empty, single and multipart round trips passed')

  await request('/rollback', 204, 'POST')
  assert.deepEqual(JSON.parse(await request('/jobs')), [])
  await request('/cdn-cgi/local/scheduled?cron=0+3+*+*+*')
  const jobs = [{ id: 'retry', text: 'again' }, { id: 'once', text: "Ada's λ" }]
  await Promise.all(jobs.map(job => request('/jobs', 204, 'POST', job)))
  const until = Date.now() + 15000
  while (true) {
    const rows = JSON.parse(await request('/jobs'))
    if (rows.some(row => row.attempts === 2) && rows.length === 3) {
      assert.deepEqual(rows, [
        { id: 'cron', attempts: 1, text: null },
        { id: 'once', attempts: 1, text: "Ada's λ" },
        { id: 'retry', attempts: 2, text: 'again' },
      ])
      break
    }
    assert.ok(Date.now() < until, 'Missing delivery: ' + JSON.stringify(rows))
    await sleep(250)
  }
  console.log('D1 rollback, scheduled insert and per-message retry passed')
  await request('/fail', 500)
  assert.equal(await request('/hello'), 'Hello')
})

async function waitForPrint(request, id) {
  const until = Date.now() + 15000
  while (true) {
    const rows = JSON.parse(await request('/prints'))
    assert.equal(rows.length, 1)
    assert.equal(rows[0].id, id)
    if (rows[0].ready === 1) return request('/art/' + id)
    assert.ok(Date.now() < until, 'Print was never delivered')
    await sleep(200)
  }
}

await serve('example-press', async request => {
  assert.match(await request('/'), /Afterglow/)
  await request('/sheet', 404)
  await request('/art/1', 404)
  await request('/prints', 400, 'POST', { title: '', palette: 0 })
  await request('/prints', 400, 'POST', { title: 'Unknown', palette: 5 })
  for (const title of ['Bad\uFFFE', 'Bad\uFFFF', 'Bad\u0001']) {
    const draft = { title, palette: 1 }
    await request('/preview?' + new URLSearchParams(draft), 400)
    await request('/prints', 400, 'POST', draft)
  }
  // JSON can carry a lone surrogate. URLSearchParams would replace it before sending.
  for (const title of ['Bad\uD800', 'Bad\uDFFF']) {
    await request('/prints', 400, 'POST', { title, palette: 1 })
  }
  assert.deepEqual(JSON.parse(await request('/prints')), [])
  const title = 'Sand & <sea> 🌊'
  const proof = await request('/preview?' + new URLSearchParams({ title, palette: 1 }))
  assert.ok(proof.includes('Sand &amp; &lt;sea&gt; 🌊'))
  const print = JSON.parse(await request('/prints', 202, 'POST', { title, palette: 1 }))
  assert.equal(print.ready, 0)
  assert.ok(!print.deferred)
  const svg = await waitForPrint(request, print.id)
  assert.ok(svg.includes('Sand &amp; &lt;sea&gt; 🌊'))
  assert.ok(!svg.includes('PROOF'))
  await request('/cdn-cgi/local/scheduled?cron=0+18+*+*+*')
  const sheet = await request('/sheet')
  assert.ok(sheet.includes(svg))
  await request('/sheet', 204, 'POST')
  assert.equal(await request('/sheet'), sheet)
})

await serve('example-press', async request => {
  const draft = { title: 'One order', palette: 0 }
  const print = JSON.parse(await request('/prints', 202, 'POST', draft))
  assert.equal(print.deferred, true)
  assert.equal(print.ready, 0)
  await request('/art/' + print.id, 404)
  await request('/cdn-cgi/local/scheduled?cron=0+18+*+*+*')
  assert.ok((await waitForPrint(request, print.id)).includes(draft.title))
  console.log('Scheduled recovery after a failed queue send passed')
}, ['../http-cloudflare-live/deferred.mjs', '--config', 'wrangler.toml'])

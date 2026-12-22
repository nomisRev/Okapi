import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'

// The workerd process owns its own store and port. Never use a developer's .wrangler/state.
async function serve(app, test) {
  const state = await mkdtemp(join(tmpdir(), 'worker-'))
  const child = spawn('npx', ['--yes', process.argv[2], 'dev', '--local',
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
  await request('/fail', 500)
  assert.equal(await request('/hello'), 'Hello')
})

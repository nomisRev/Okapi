import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { createInterface } from 'node:readline'

const child = spawn(process.execPath, ['--import', './http-fetch-live/node-io.mjs', process.argv[2], '--signal-test'], {
    stdio: ['ignore', 'pipe', 'inherit'],
})
const exited = once(child, 'close')
const deadline = setTimeout(() => child.kill('SIGKILL'), 20_000)
try {
    const lines = createInterface({ input: child.stdout })
    const events = []
    let response
    for await (const line of lines) {
        if (line.startsWith('port ')) {
            response = fetch('http://127.0.0.1:' + Number(line.slice(5)) + '/slow', {
                signal: AbortSignal.timeout(15_000),
            }).then(async r => [r.status, await r.text()]).catch(error => error)
        } else {
            events.push(line)
            if (line === 'entered') child.kill('SIGTERM')
        }
    }
    assert.deepEqual(await exited, [143, null])
    assert.deepEqual(await response, [200, 'done'])
    assert.deepEqual(events, ['entered', 'closed listener', 'stopped worker', 'released dependency'])
    console.log('Node SIGTERM passed')
} finally {
    clearTimeout(deadline)
    if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL')
    await exited
}

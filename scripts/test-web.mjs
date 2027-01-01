// Toolchain 0.15 links these tests but does not run them with ./kotlin test.
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

process.chdir(fileURLToPath(new URL('../', import.meta.url)))
const js = ['http', 'http-app', 'http-engine-tests', 'http-fetch', 'http-json-schema', 'http-openapi', 'kmp-jwt', 'http-jwt', 'http-oauth', 'http-oidc',
    'http-compression-brotli', 'http-compression-zstd']
const wasi = ['http', 'http-engine-tests', 'http-json-schema', 'http-openapi']
const tasks = [...js.map(m => ':' + m + ':linkJsTest'), ...wasi.map(m => ':' + m + ':linkWasmWasiTestDebug')]
const link = spawnSync('./kotlin', ['task', ...tasks], {stdio: 'inherit'})
if (link.error) throw link.error
if (link.status !== 0) process.exit(1)

function run(name, platform, file, args, countPassed) {
    const result = spawnSync(process.execPath, args, {
        env: {...process.env, KOTLIN_TEST_FILE: file}, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024
    })
    if (result.error) throw result.error
    const passed = countPassed(result.stdout)
    if (result.status !== 0 || !passed) {
        console.error(name, platform, 'failed or ran no tests', result.stdout, result.stderr)
        process.exitCode = 1
    } else console.log(name, platform, passed, 'passed')
}

const root = 'build/artifacts/CompiledWebArtifact/'
for (const name of js) {
    const file = root + name + 'jsTestrelease/kotlin-output/' + name + '_test.mjs'
    run(name, 'js', file, ['--test', '--test-reporter=tap', 'scripts/run-js.mjs'],
        output => Number(/^# pass (\d+)$/m.exec(output)?.[1]))
}
for (const name of wasi) {
    const file = root + name + 'wasmWasiTestdebug/kotlin-output/' + name + '_test.wasm'
    // Kotlin's WASI adapter exits successfully even when it reports a failed test.
    run(name, 'wasmWasi', file, ['scripts/run-wasi.mjs'], output => {
        const started = output.match(/^##teamcity\[testStarted /gm)?.length
        const finished = output.match(/^##teamcity\[testFinished /gm)?.length
        return started === finished && !/^##teamcity\[testFailed /m.test(output) && finished
    })
}

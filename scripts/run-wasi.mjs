// The generated launcher needs wasi.finalizeBindings, absent on Node 22.
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { WASI } from 'node:wasi'

const directory = mkdtempSync(join(tmpdir(), 'typed-http-'))
try {
    writeFileSync(join(directory, 'welcome.txt'), 'hello')
    const wasi = new WASI({version: 'preview1', preopens: {'/public': directory}})
    const module = new WebAssembly.Module(readFileSync(process.env.KOTLIN_TEST_FILE))
    const instance = new WebAssembly.Instance(module, wasi.getImportObject())
    wasi.initialize(instance)
    instance.exports.startUnitTests()
} finally {
    rmSync(directory, {recursive: true, force: true})
}

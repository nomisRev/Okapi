// kotlin-test selects its Jasmine adapter when these globals are present.
// node:test waits for the Promise returned by runTest.
import { describe, it } from 'node:test'
import { pathToFileURL } from 'node:url'

let registered = 0
Object.assign(globalThis, {
    describe, xdescribe: describe.skip, xit: it.skip,
    it(name, test) {
        registered++
        return it(name, test)
    },
})
await import(pathToFileURL(process.env.KOTLIN_TEST_FILE))
if (!registered) throw Error('No Kotlin tests registered')

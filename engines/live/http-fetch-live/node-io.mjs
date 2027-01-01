// KotlinX IO looks up Node's os and fs modules through require in Kotlin/JS.
// Install it only in the test process, before any Kotlin initializers run.
import { createRequire } from 'node:module'

globalThis.require = createRequire(import.meta.url)

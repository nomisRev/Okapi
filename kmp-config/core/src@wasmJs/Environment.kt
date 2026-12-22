@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.nomisrev.config

import arrow.core.raise.context.raise

private fun hasProcess(): Boolean = js("typeof process !== 'undefined' && !!process.env")
private fun nodeGet(key: String): String? = js("Object.hasOwn(process.env, key) ? process.env[key] : null")
private fun hasDeno(): Boolean = js("typeof Deno !== 'undefined' && !!Deno.env")
private fun denoGet(key: String): String? = js("Deno.env.get(key) ?? null")

/** A browser has no process environment. Pass a source of public settings there. */
actual fun environment(): Source = Source("environment") { key ->
    try {
        when {
            hasDeno() -> denoGet(key)
            hasProcess() -> nodeGet(key)
            else -> null
        }
    } catch (_: JsException) {
        raise(Unavailable)
    }
}

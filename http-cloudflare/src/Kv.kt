@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import kotlin.js.Promise
import kotlinx.coroutines.await

/** A Workers KV namespace bound in wrangler.toml. */
external interface KvNamespace : JsAny

private fun read(kv: KvNamespace, key: String): Promise<JsString?> = js("kv.get(key)")
private fun write(kv: KvNamespace, key: String, value: String): Promise<JsAny?> = js("kv.put(key, value)")
private fun remove(kv: KvNamespace, key: String): Promise<JsAny?> = js("kv.delete(key)")

suspend fun KvNamespace.get(key: String): String? = read(this, key).await<JsString?>()?.toString()

suspend fun KvNamespace.put(key: String, value: String) {
    write(this, key, value).await<JsAny?>()
}

suspend fun KvNamespace.delete(key: String) {
    remove(this, key).await<JsAny?>()
}

@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import http.Content
import http.fetch.readableChunks
import http.fetch.toUint8Array
import kotlin.js.Promise
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

external interface R2Bucket : JsAny

/** Read [content] once, in the invocation that fetched the file. */
class Stored(val content: Content.Stream, val size: Long, val etag: String)

private external interface File : JsAny {
    val body: JsAny
    val size: Double
    val httpEtag: String
}

private external interface Multipart : JsAny {
    fun uploadPart(number: Int, bytes: JsAny): Promise<JsAny>
    fun complete(parts: JsArray<JsAny>): Promise<JsAny?>
    fun abort(): Promise<JsAny?>
}

private fun read(bucket: R2Bucket, key: String): Promise<File?> = js("bucket.get(key)")
private fun remove(bucket: R2Bucket, key: String): Promise<JsAny?> = js("bucket.delete(key)")
private fun write(bucket: R2Bucket, key: String, data: JsAny): Promise<JsAny?> = js("bucket.put(key, data)")
private fun start(bucket: R2Bucket, key: String): Promise<Multipart> = js("bucket.createMultipartUpload(key)")
private fun parts(): JsArray<JsAny> = js("[]")
private fun append(parts: JsArray<JsAny>, part: JsAny): Unit = js("void parts.push(part)")
private fun buffer(size: Int): JsAny = js("new Uint8Array(size)")
private fun prefix(data: JsAny, length: Int): JsAny = js("data.subarray(0, length)")
private fun copy(src: JsAny, from: Int, end: Int, dest: JsAny, offset: Int): Unit =
    js("dest.set(src.subarray(from, end), offset)")

suspend fun R2Bucket.get(key: String): Stored? {
    val file = read(this, key).await<File?>() ?: return null
    val size = file.size.toLong()
    return Stored(Content.Stream(size, readableChunks(file.body)), size, file.httpEtag)
}

suspend fun R2Bucket.delete(key: String) {
    remove(this, key).await<JsAny?>()
}

suspend fun R2Bucket.put(key: String, content: Content) {
    when (content) {
        Content.Empty -> write(this, key, buffer(0)).await<JsAny?>()
        is Content.Bytes -> write(this, key, content.bytes.toUint8Array()).await<JsAny?>()
        is Content.Stream -> upload(key, content)
    }
}

// R2 needs a length for each part. All except the last must be equally sized and at least 5 MiB.
// https://developers.cloudflare.com/r2/objects/upload-objects/#multipart-upload
private const val PART = 5 * 1024 * 1024

private suspend fun R2Bucket.upload(key: String, content: Content.Stream) {
    val length = content.length
    val limit = minOf(length ?: PART.toLong(), PART.toLong()).toInt()
    var total = 0L
    var used = 0
    var upload: Multipart? = null
    val parts = parts()
    // A small single-chunk stream can go straight to put without reserving a full part.
    var data = buffer(0)
    var capacity = 0

    suspend fun flush() {
        currentCoroutineContext().ensureActive()
        // Cancelling await cannot cancel the JS operation. Keep its handle for abort.
        val session = upload ?: withContext(NonCancellable) {
            start(this@upload, key).await<Multipart>().also { upload = it }
        }
        currentCoroutineContext().ensureActive()
        val part = session.uploadPart(parts.length + 1, prefix(data, used)).await<JsAny>()
        append(parts, part)
        used = 0
    }

    try {
        content.chunks.collect { chunk ->
            total += chunk.size
            check(length == null || total <= length) { "R2 upload exceeded the declared length $length" }
            if (chunk.size == 0) return@collect
            val bytes = chunk.toUint8Array()
            if (capacity == 0 && chunk.size <= PART) {
                data = bytes
                capacity = chunk.size
                used = chunk.size
                return@collect
            }
            var from = 0
            while (from < chunk.size) {
                if (used == PART) flush()
                val count = minOf(PART - used, chunk.size - from)
                if (used + count > capacity) {
                    capacity = minOf(limit, maxOf(used + count, capacity * 2))
                    val expanded = buffer(capacity)
                    copy(data, 0, used, expanded, 0)
                    data = expanded
                }
                copy(bytes, from, from + count, data, used)
                used += count
                from += count
            }
        }
        check(length == null || total == length) { "R2 upload ended at $total of $length bytes" }
        val session = upload
        if (session == null) {
            write(this, key, prefix(data, used)).await<JsAny?>()
        } else {
            flush()
            session.complete(parts).await<JsAny?>()
        }
    } catch (failure: Throwable) {
        upload?.let { session ->
            try {
                withContext(NonCancellable) { session.abort().await<JsAny?>() }
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            }
        }
        throw failure
    }
}

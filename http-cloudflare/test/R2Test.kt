@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import http.Content
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString

private fun delayedBucket(fail: Boolean = false): R2Bucket = js(
    """({
        calls: [],
        createMultipartUpload() {
            this.calls.push("start")
            if (fail) return Promise.reject(new Error("Cannot open upload"))
            return new Promise(resolve => {
                this.open = () => resolve({
                    uploadPart: async () => { this.calls.push("part"); return {} },
                    abort: async () => { this.calls.push("abort") },
                    complete: async () => { this.calls.push("complete") }
                })
            })
        }
    })"""
)

private fun release(bucket: R2Bucket): Unit = js("bucket.open()")
private fun calls(bucket: R2Bucket): String = js("bucket.calls.join(' ')")
private fun smallBucket(): R2Bucket = js(
    """({
        async put(key, bytes) {
            this.capacity = bytes.buffer.byteLength
            this.value = Array.from(bytes).join(' ')
        }
    })"""
)
private fun capacity(bucket: R2Bucket): Int = js("bucket.capacity")
private fun value(bucket: R2Bucket): String = js("bucket.value")

class R2Test {
    @Test fun cancellingWhileOpeningAbortsBeforeTheFirstPart() = runTest {
        val bucket = delayedBucket()
        val chunk = ByteString(ByteArray(64 * 1024))
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            bucket.put("file", Content(flow { repeat(81) { emit(chunk) } }))
        }
        assertEquals("start", calls(bucket))
        job.cancel()
        release(bucket)
        job.join()
        assertEquals("start abort", calls(bucket))
    }

    @Test fun failedCreationDoesNotStartAnyParts() = runTest {
        val bucket = delayedBucket(fail = true)
        val chunk = ByteString(ByteArray(64 * 1024))
        assertFails { bucket.put("file", Content(flow { repeat(81) { emit(chunk) } })) }
        assertEquals("start", calls(bucket))
    }

    @Test fun growthStopsAtTheDeclaredLength() = runTest {
        val bucket = smallBucket()
        val chunks = flowOf(ByteString(byteArrayOf(1, 2)), ByteString(byteArrayOf(3)))
        bucket.put("file", Content(chunks, 3L))
        assertEquals("1 2 3", value(bucket))
        assertEquals(3, capacity(bucket))
    }

    @Test fun smallFragmentsDoNotReserveAFullMultipartBuffer() = runTest {
        for (length in listOf(2L, null)) {
            val bucket = smallBucket()
            val chunks = flowOf(ByteString(byteArrayOf(1)), ByteString(byteArrayOf(2)))
            bucket.put("file", Content(chunks, length))
            assertEquals("1 2", value(bucket))
            assertEquals(2, capacity(bucket))
        }
    }
}

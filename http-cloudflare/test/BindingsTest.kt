@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import http.Content
import http.json
import http.text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString

private fun trigger(): Trigger = js("({cron:'0 18 * * *', scheduledTime:1800000000000})")
private fun batch(): Batch = js(
    """({queue:'jobs', messages:['1','bad','2','3'].map(body => ({
        body, ack() { this.result = 'ok' }, retry() { this.result = 'retry' }
    }))})"""
)
private fun decisions(batch: Batch): String = js("batch.messages.map(m => m.result).join(' ')")
private fun bucket(): R2Bucket = js(
    """({
        state:'new',
        async createMultipartUpload() {
            return {
                uploadPart: async () => { this.state = 'uploaded'; return {} },
                abort: async () => { this.state = 'aborted' },
                complete: async () => { this.state = 'completed' }
            }
        }
    })"""
)
private fun state(bucket: R2Bucket): String = js("bucket.state")
private fun db(): D1Database = js("({})")

class BindingsTest {
    @Test fun anInvalidBodyAndAFailedConsumerOnlyRetryTheirOwnMessages() = runTest {
        val scope = WorkerScope()
        val batch = batch()
        scope.queue("jobs", json<Int>()) { if (it == 2) error("try again") }
        scope.consume(batch)
        assertEquals("ok retry retry ok", decisions(batch))
    }

    @Test fun missingHandlersFailAndDuplicatesCannotReplaceExistingOnes() = runTest {
        val scope = WorkerScope()
        assertFailsWith<IllegalStateException> { scope.scheduled(trigger()) }
        assertFailsWith<IllegalStateException> { scope.consume(batch()) }
        var whenScheduled = 0L
        scope.cron("0 18 * * *") { whenScheduled = it }
        scope.queue("jobs", text()) {}
        assertFailsWith<IllegalArgumentException> { scope.queue("jobs", text()) {} }
        assertFailsWith<IllegalArgumentException> { scope.cron("0 18 * * *") {} }
        scope.scheduled(trigger())
        assertEquals(1800000000000L, whenScheduled)
    }

    @Test fun d1RefusesALongThatCouldBeRoundedBeforeBinding() = runTest {
        assertFailsWith<IllegalArgumentException> { db().execute("SELECT ?", 9007199254740993L) }
    }

    @Test fun anInterruptedStreamAbortsTheMultipartUpload() = runTest {
        val bucket = bucket()
        val chunk = ByteString(ByteArray(64 * 1024))
        val interrupted = Content(flow {
            repeat(81) { emit(chunk) }
            error("interrupted")
        })
        val failure = assertFailsWith<IllegalStateException> { bucket.put("object", interrupted) }
        assertEquals("interrupted", failure.message)
        assertEquals("aborted", state(bucket))
    }
}

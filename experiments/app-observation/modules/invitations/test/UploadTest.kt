package observation

import http.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Test

class UploadTest {
    @Test
    suspend fun `the current observer finishes before the upload can fail`() {
        val events = mutableListOf<String>()
        val upload = CompletableDeferred<Unit>()
        val observer = object : Telemetry {
            override suspend fun client(operation: Operation?, request: Request) = object : Telemetry.Exchange {
                override fun end(response: Response?, failure: Throwable?) {
                    events += "end ${response?.status} ${failure?.message}"
                }
            }
        }
        // A fake transport returns a complete response while still sending the request.
        val client = HttpClient {
            callWaitsFor(upload)
            Response(Status.Ok)
        }.with(observer)
        val problem = assertFailsWith<IllegalStateException> {
            client.exchange(Request(Method.POST, ["upload"])) {
                events += "read response"
                upload.completeExceptionally(IllegalStateException("upload failed"))
            }
        }
        events += "caller ${problem.message}"
        // Characterize app-stack. Revisit when the engine reports completion of each attempt.
        assertEquals(["end 200 null", "read response", "caller upload failed"], events)
    }
}

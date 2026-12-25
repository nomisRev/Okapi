package observation

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource.context.install
import http.*
import http.app.testApp
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.*
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Test

private val migrate = Span("migrate")
private val release = Span("close store")

class ManagedTest {
    @Test
    suspend fun `each start owns its SDK through setup worker shutdown and resource cleanup`() {
        val log = mutableListOf<String>()
        val startApp: suspend context(ResourceScope) (Boolean) -> Application = { fail ->
            val spans = InMemorySpanExporter.create()
            val sdk = install({
                log += "open telemetry"
                OpenTelemetrySdk.builder().setTracerProvider(
                    SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
                ).build()
            }) { sdk, _ ->
                try {
                    assertEquals(["migrate", "close store"], spans.finishedSpanItems.map { it.name })
                } finally {
                    sdk.close()
                    log += "close telemetry"
                }
            }
            application(sdk.instruments("lifecycle")) {
                install({ Unit }) { _, _ -> release { log += "close store" } }
                server.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        log += "stop worker"
                    }
                }
                migrate {
                    log += "migrate"
                    if (fail) error("migration failed")
                }
                []
            }
        }

        suspend fun run(fail: Boolean) = testApp(app = {
            val app = context(this) { startApp(fail) }
            app.start(this, contextOf<Clock>(), contextOf<HttpClient>())
        }) { log += "serve" }

        run(false)
        assertEquals(["open telemetry", "migrate", "serve", "stop worker", "close store", "close telemetry"], log)
        log.clear()
        val failure = assertFailsWith<IllegalStateException> { run(true) }
        assertEquals("migration failed", failure.message)
        assertTrue(failure.suppressedExceptions.isEmpty())
        assertEquals(["open telemetry", "migrate", "stop worker", "close store", "close telemetry"], log)
    }
}

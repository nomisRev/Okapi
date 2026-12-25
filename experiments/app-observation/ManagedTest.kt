package observation

import arrow.fx.coroutines.resource.context.install
import http.*
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.*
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
        var fail = false
        val app = managedApplication {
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

        app.test { log += "serve" }
        val expected = ["open telemetry", "migrate", "serve", "stop worker", "close store", "close telemetry"]
        assertEquals(expected, log)
        log.clear()
        val snapshot = app.record { log += "serve" }
        assertEquals(1, snapshot.spans(migrate).size)
        assertEquals(1, snapshot.spans(release).size)
        assertEquals(expected, log)
        log.clear()
        fail = true
        val failure = assertFailsWith<IllegalStateException> { app.test { error("served") } }
        assertEquals("migration failed", failure.message)
        assertContains(failure.suppressedExceptions.single().message!!, "SPAN migrate")
        assertEquals(["open telemetry", "migrate", "stop worker", "close store", "close telemetry"], log)
    }
}

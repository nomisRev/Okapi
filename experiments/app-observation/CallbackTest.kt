package observation

import brave.Tracing
import brave.handler.MutableSpan
import brave.handler.SpanHandler
import brave.propagation.TraceContext
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry
import io.opentelemetry.api.common.AttributesBuilder
import io.opentelemetry.context.Context
import io.opentelemetry.instrumentation.api.instrumenter.AttributesExtractor
import io.opentelemetry.instrumentation.api.instrumenter.Instrumenter
import io.opentelemetry.sdk.OpenTelemetrySdk
import kotlin.test.*
import org.junit.jupiter.api.Test

// Exercise the libraries directly. The Java agent has its own exception handling.
class CallbackTest {
    private val failure = IllegalStateException("broken instrumentation")

    @Test
    fun `Micrometer propagates a failing stop handler after the write`() {
        val registry = ObservationRegistry.create()
        registry.observationConfig().observationHandler(object : ObservationHandler<Observation.Context> {
            override fun supportsContext(context: Observation.Context) = true
            override fun onStop(context: Observation.Context) = throw failure
        })
        var writes = 0
        assertSame(failure, assertFails {
            Observation.createNotStarted("create", registry).observe<Int> { ++writes }
        })
        assertEquals(1, writes)
    }

    @Test
    fun `OpenTelemetry Instrumenter propagates a failing end extractor after the write`() {
        OpenTelemetrySdk.builder().build().use { sdk ->
            val instrumenter = Instrumenter.builder<String, Int>(sdk, "comparison") { "create" }
                .addAttributesExtractor(object : AttributesExtractor<String, Int> {
                    override fun onStart(attrs: AttributesBuilder, parent: Context, request: String) {}
                    override fun onEnd(
                        attrs: AttributesBuilder, context: Context, request: String, result: Int?, error: Throwable?,
                    ) = throw failure
                }).buildInstrumenter()
            var writes = 0
            assertSame(failure, assertFails {
                val context = instrumenter.start(Context.root(), "row")
                val result = ++writes
                instrumenter.end(context, "row", result, null)
                result
            })
            assertEquals(1, writes)
        }
    }

    @Test
    fun `Brave contains a failing end handler after the write`() {
        var called = false
        Tracing.newBuilder().addSpanHandler(object : SpanHandler() {
            override fun end(context: TraceContext, span: MutableSpan, cause: Cause): Boolean {
                called = true
                throw failure
            }
        }).build().use { tracing ->
            var writes = 0
            val span = tracing.tracer().newTrace().name("create").start()
            val result = try { ++writes } finally { span.finish() }
            assertTrue(called)
            assertEquals(1, result)
        }
    }
}

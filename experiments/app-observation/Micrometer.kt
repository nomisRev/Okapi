package observation

import http.micrometer.telemetry
import io.micrometer.core.instrument.MeterRegistry

fun MeterRegistry.metrics() = Metrics(Micrometer(this), telemetry())

internal class Micrometer(private val registry: MeterRegistry) : Meter {
    override fun <A> increment(counter: Counter<A>, value: A) {
        val dimension = counter.dimension
        if (dimension == null) registry.counter(counter.name).increment()
        else project {
            val category = counter.category(value)!!
            registry.counter(counter.name, dimension, category.label).increment()
        }
    }
}

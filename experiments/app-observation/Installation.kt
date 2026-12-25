package observation

import http.Telemetry
import http.plus

class Tracing(val tracer: Tracer, internal val http: Telemetry = Telemetry.None)
class Metrics(val meter: Meter, internal val http: Telemetry = Telemetry.None)

class Instruments internal constructor(
    val http: Telemetry = Telemetry.None,
    val tracer: Tracer = Tracer.None,
    val meter: Meter = Meter.None,
) {
    constructor(tracing: Tracing, metrics: Metrics) :
        this(tracing.http + metrics.http, tracing.tracer, metrics.meter)

    companion object {
        val None = Instruments()
    }
}

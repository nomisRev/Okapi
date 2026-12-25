package boundary

// These imports must fail in the shared engine contract, even on the JVM.
import observation.record
import kotlinx.coroutines.test.runTest
import http.netty.nettyServer
import http.app.runApplication
import io.opentelemetry.api.OpenTelemetry
import io.micrometer.core.instrument.MeterRegistry
import http.jwt.Jwks
import io.github.nomisrev.config.Config

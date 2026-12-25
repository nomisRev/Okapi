package boundary

// Even with the JVM launcher, the application cannot see Netty, test libraries or optional integrations.
import observation.record
import kotlinx.coroutines.test.runTest
import io.opentelemetry.api.OpenTelemetry
import io.micrometer.core.instrument.MeterRegistry
import http.jwt.Jwks
import http.app.netty
import http.netty.nettyServer
import io.netty.channel.Channel

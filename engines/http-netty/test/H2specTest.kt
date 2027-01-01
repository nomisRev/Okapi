package http.netty

import arrow.fx.coroutines.resourceScope
import com.github.dockerjava.api.DockerClient
import http.*
import http.engine.TestCertificates
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.testcontainers.DockerClientFactory
import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.startupcheck.StartupCheckStrategy
import org.testcontainers.utility.DockerImageName

/** h2spec, about 150 checks of RFC 9113 and RFC 7541, against the server. It runs in Docker, and fails without it: a check that is skipped is not seen to be. */
class H2specTest {
    @Test fun `h2spec over h2c`() = h2spec(tls = false)

    @Test fun `h2spec over tls`() = h2spec(tls = true)

    private fun h2spec(tls: Boolean) = runBlocking(Dispatchers.Default) {
        check(DockerClientFactory.instance().isDockerAvailable) { "h2spec runs in Docker, and Docker is not running: start it." }
        resourceScope {
            val server = nettyServer({ request -> request.body.toByteString(); Response(Status.Ok, body = Content("hello")) },
                host = "127.0.0.1", h2c = !tls, tls = if (tls) TestCertificates.localhost else null)
            Testcontainers.exposeHostPorts(server.port.number)
            val command = ["-h", "host.testcontainers.internal", "-p", "${server.port.number}", "-o", "3"] + if (tls) listOf("-t", "-k") else listOf()
            val output = withContext(Dispatchers.IO) {
                H2spec().use {
                    it.withCommand(*command.toTypedArray()).withStartupCheckStrategy(Exited).start()
                    it.logs
                }
            }
            val failed = failures(output) - EITHER
            assertEquals(if (tls) KNOWN - "3.5/2" else KNOWN, failed, output.substringAfter("Failures:", output))
        }
    }

    /** `5.1/6` for each `× 6: …` under `5.1. Stream States`. */
    private fun failures(output: String): Set<String> {
        var section = ""
        return output.lines().mapNotNullTo(sortedSetOf()) { line ->
            Regex("""^\s+(\d+(\.\d+)*)\. """).find(line)?.let { section = it.groupValues[1] }
            Regex("""^\s+× (\d+):""").find(line)?.let { "$section/${it.groupValues[1]}" }
        }
    }

    private companion object {
        /** What fails, and why. A change here is a change in what the server does. */
        val KNOWN = sortedSetOf(
            // A connection that does not start with the preface of HTTP/2 is one of HTTP/1.1, when h2c shares the port with it.
            "3.5/2",
            // Netty's, which it leaves out of its own run of h2spec (testsuite-http2/pom.xml of 4.2.22.Final): it does not check the state of a stream
            // that a HEADERS frame names. Ktor checks it in a logger of frames; here it is left to Netty (tools/review/upstream-issues/netty).
            "5.1/12", "5.1.1/2",
            // Netty's: GOAWAY with FLOW_CONTROL_ERROR is expected, and Netty sends another code.
            "6.9.1/2",
        )

        /**
         * What passes or fails by what came first, and is not looked at here. `5.1/6` sends a second HEADERS frame on a stream whose request has ended,
         * and does not wait for the response. After the response the stream is closed, and Netty answers STREAM_CLOSED as the check asks. Before it,
         * Netty counts the frame as one too many and answers PROTOCOL_ERROR, which fails the check. So it failed alone and passed in a full run of the tests.
         * What the server does in each order is in `Http2Test`, `a second head on a stream ends the stream and the others go on`, where the order is set.
         */
        val EITHER: Set<String> = ["5.1/6"]
    }
}

private class H2spec : GenericContainer<H2spec>(DockerImageName.parse("summerwind/h2spec:2.6.0"))

/** Started when it has run to its end, whatever its status: h2spec ends with 1 when a check fails. */
private object Exited : StartupCheckStrategy() {
    init { withTimeout<Exited>(Duration.ofMinutes(3)) }

    override fun checkStartupState(client: DockerClient, id: String): StartupStatus =
        if (getCurrentState(client, id).running == true) StartupStatus.NOT_YET_KNOWN else StartupStatus.SUCCESSFUL
}

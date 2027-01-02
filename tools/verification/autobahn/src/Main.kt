package autobahn

import arrow.fx.coroutines.resourceScope
import http.*
import http.java.javaClient
import http.netty.nettyClient
import http.netty.nettyServer
import http.okhttp.okHttpClient
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import kotlinx.coroutines.*

private const val image = "crossbario/autobahn-testsuite@sha256:519915fb568b04c9383f70a1c405ae3ff44ab9e35835b085239c258b6fac3074"
// The largest data frame in groups 1 through 7 is the 256 KiB message in 7.1.6.
private const val limit = 256 * 1024
private val root = File(checkNotNull(System.getenv("AUTOBAHN_REPORTS"))).absoluteFile

private fun docker(vararg args: String): String {
    val process = ProcessBuilder("docker", *args).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    check(process.waitFor() == 0) { "Docker failed: $output" }
    return output.trim()
}

private fun start(mode: String, config: String, vararg options: String): String {
    val dir = root.resolve(mode)
    check(dir.mkdirs()) { "Use a fresh report directory: $dir" }
    dir.resolve("spec.json").writeText("""
        { $config, "outdir": "/reports", "cases": ["1.*","2.*","3.*","4.*","5.*","6.*","7.*"],
          "exclude-cases": [], "exclude-agent-cases": {} }
    """.trimIndent())
    return docker("run", "-d", "--platform", "linux/amd64", *options,
        "-v", "$dir:/reports", image, "wstest", "-m", mode, "-s", "/reports/spec.json")
}

private inline fun container(id: String, block: () -> Unit) {
    try {
        block()
    } catch (e: Throwable) {
        println(docker("logs", "--tail", "20", id))
        throw e
    } finally {
        docker("rm", "-f", id)
    }
}

private suspend fun server() = resourceScope {
    val server = nettyServer({ webSocket(maxMessageBytes = limit) { incoming.collect { send(it) } } }, host = "127.0.0.1")
    val linux = System.getProperty("os.name") == "Linux"
    val host = if (linux) "127.0.0.1" else "host.docker.internal"
    val spec = """"servers": [{"agent":"netty-server","url":"ws://$host:${server.port.number}/"}]"""
    val id = start("fuzzingclient", spec, "--network", if (linux) "host" else "bridge")
    container(id) {
        while (docker("inspect", "-f", "{{.State.Running}}", id) == "true") delay(1000)
        check(docker("wait", id) == "0")
    }
}

private suspend fun HttpClient.caseCount(): Int {
    val result = webSocket(Request(Method.GET, ["getCaseCount"])) {
        val text = (receive() as WebSocketMessage.Text).text
        incoming.collect {}
        text
    }
    return (result as SocketResult.Value).value.toInt()
}

private suspend fun clients() = resourceScope {
    // Autobahn checks the handshake Host port against its configured port.
    val port = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
    val id = start("fuzzingserver", """"url": "ws://0.0.0.0:$port"""", "-p", "127.0.0.1:$port:$port")
    container(id) {
        val origin = "http://127.0.0.1:$port"
        val netty = nettyClient(origin)
        var count = 0
        withTimeout(30000) {
            while (count == 0) {
                try {
                    count = netty.caseCount()
                } catch (_: IOException) {
                    delay(100)
                }
            }
        }
        check(count == 246) { "Expected 246 Autobahn cases, got $count" }
        val agents = mapOf("netty" to netty, "jdk" to javaClient(origin), "okhttp" to okHttpClient(origin))
        coroutineScope {
            agents.map { [name, client] ->
                async {
                    for (case in 1..count) {
                        val query: QueryParameters = ["case" to case.toString(), "agent" to name]
                        withTimeout(30000) {
                            client.webSocket(Request(Method.GET, ["runCase"], query), maxMessageBytes = limit) {
                                incoming.collect { send(it) }
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        netty.webSocket(Request(Method.GET, ["updateReports"], ["agent" to "netty"])) { incoming.collect {} }
    }
}

fun main(): Unit = runBlocking(Dispatchers.IO) {
    withTimeout(600000) {
        awaitAll(async { server() }, async { clients() })
    }
}

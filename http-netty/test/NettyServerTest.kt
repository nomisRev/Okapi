package http.netty

import testing.scenario
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter

import kotlin.test.assertIs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.CoroutineContext
import arrow.fx.coroutines.resourceScope
import com.sun.net.httpserver.HttpServer
import http.ConnectionFailed
import http.Content
import http.HttpHandler
import http.Method
import http.Method.GET
import http.Method.POST
import http.Origin
import http.Port
import http.Request
import http.Response
import http.Scheme
import http.Status
import http.chunks
import http.connection
import http.decodeToString
import http.toByteString
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.io.bytestring.ByteString
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

/** The Netty engine with someone else at the other end: bytes written by hand, and the client and the server of the JDK. */
class NettyServerTest {
    private fun live(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(60.seconds) { block() } }

    /** Writes [bytes] to the server of [handler], and reads until the server closes the connection. */
    private suspend fun exchange(handler: HttpHandler, bytes: String, context: CoroutineContext = EmptyCoroutineContext): String = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context)
        withContext(Dispatchers.IO) {
            Socket("127.0.0.1", server.port.number).use { socket ->
                socket.getOutputStream().apply { write(bytes.toByteArray()); flush() }
                socket.getInputStream().readBytes().decodeToString()
            }
        }
    }

    private val echo: HttpHandler = { request -> Response(Status.Ok, body = Content("${request.method} /${request.path.joinToString("/")} ${request.body.decodeToString()}")) }

    @Test
    fun `requests after each other go over one connection`() = live {
        val ports = java.util.concurrent.CopyOnWriteArrayList<Port?>()
        resourceScope {
            val server = nettyServer({ request ->
                ports += connection()?.port
                Response(Status.Ok, body = Content(request.body.toByteString()))
            }, host = "127.0.0.1")
            val http = nettyClient("http://127.0.0.1:${server.port}")
            repeat(5) { assertEquals("n$it", http(Request(POST, ["x"], body = Content("n$it"))).body.decodeToString()) }
        }
        assertEquals(5, ports.size)
        assertEquals(1, ports.toSet().size, "$ports")
    }

    @Test
    fun `requests that do not wait for their responses are answered in their order`() = live {
        // Offer a scheduling point in each handler. Replies must still follow wire order.
        val yielding: HttpHandler = { request ->
            kotlinx.coroutines.yield()
            Response(Status.Ok, body = Content(request.path.last()))
        }
        val answer = exchange(yielding, "GET /n/1 HTTP/1.1\r\nHost: x\r\n\r\nGET /n/2 HTTP/1.1\r\nHost: x\r\n\r\nGET /n/3 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertEquals(["1", "2", "3"], Regex("content-length: 1\r\n(?:.*\r\n)*?\r\n(\\d)", RegexOption.IGNORE_CASE).findAll(answer).map { it.groupValues[1] }.toList(), answer)
        assertEquals(3, Regex("HTTP/1.1 200 OK").findAll(answer).count(), answer)
    }

    @Test
    fun `a thousand requests in one write are a thousand responses`() = live {
        val requests = (1..1000).joinToString("") { "GET /n/$it HTTP/1.1\r\nHost: x\r\n${if (it == 1000) "Connection: close\r\n" else ""}\r\n" }
        val answer = exchange({ request -> Response(Status.Ok, body = Content("<${request.path.last()}>")) }, requests)
        assertEquals((1..1000).map { "<$it>" }, Regex("<\\d+>").findAll(answer).map { it.value }.toList())
    }

    @Test
    fun `a target in the absolute form is read with its own host`() = live {
        // RFC 9112, 3.2.2: a server accepts it, and takes the host of the target over `Host`.
        var origin: Origin? = null
        val seeing: HttpHandler = { request -> origin = request.origin; Response(Status.Ok, body = Content(request.path.joinToString("/"))) }
        val answer = exchange(seeing, "GET http://elsewhere.example:8080/users/7 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(answer.startsWith("HTTP/1.1 200 OK") && answer.endsWith("users/7"), answer)
        assertEquals(Origin("http://elsewhere.example:8080"), origin)
        // Its scheme too, over a connection without TLS (RFC 9112, 3.3).
        assertTrue(exchange(seeing, "GET https://elsewhere.example/x HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 200 OK"))
        assertEquals(Origin("https://elsewhere.example"), origin)
        assertTrue(exchange(seeing, "GET ftp://elsewhere.example/x HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
    }

    @Test
    fun `a request that cannot be read is refused before the handler`() = live {
        var called = 0
        val counting: HttpHandler = { called++; Response(Status.Ok) }
        assertTrue(exchange(counting, "GET /users/%zz HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        // A method is a token: `B@EW` is not one.
        assertTrue(exchange(counting, "B@EW /pot HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(exchange(counting, "GE T /pot HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(exchange(counting, "GET /${"a".repeat(5000)} HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 414 "))
        assertTrue(exchange(counting, "OPTIONS * HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(exchange(counting, "this is not HTTP\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertEquals(0, called)
    }

    @Test
    fun `a body on a GET or a HEAD is sent and arrives`() = live {
        // RFC 9110, 9.3.1: a client SHOULD NOT send one, and there are APIs that ask for it.
        val lengths = Channel<Int>(Channel.UNLIMITED)
        resourceScope {
            val server = nettyServer({ request -> lengths.send(request.body.toByteString().size); Response(Status.NoContent) }, host = "127.0.0.1")
            val http = nettyClient("http://127.0.0.1:${server.port}")
            for (method in [GET, Method.HEAD]) for (body in [Content("a body"), Content(flowOf("a body".encodeToByteString()))]) {
                assertEquals(Status.NoContent, http(Request(method, ["x"], body = body)).status, "$method")
                assertEquals(6, lengths.receive(), "$method")
            }
        }
    }

    @Test
    fun `a header value that Netty refuses is answered with 500`() = live {
        // A space at the start, a control character and DEL: Netty refuses each when it is added. Nothing is sent yet, so
        // the response is a 500, as Ktor and Spring answer on Netty, and not a connection that ends (issue 18).
        for (value in [" a", "\ta", "a\u0001b", "a\u000Bb", "a\u007Fb", "a\r\nb", "a\u0000b", "a\n"]) {
            val writing: HttpHandler = { Response(Status.Ok, ["X" to value], Content("ok")) }
            // The failure goes to the scope as one of the handler, after the response: one that is not caught would fail a test that comes later.
            val reported = CompletableDeferred<Throwable>()
            val answer = exchange(writing, "GET /x HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n", CoroutineExceptionHandler { _, failure -> reported.complete(failure) })
            assertIs<IllegalArgumentException>(reported.await(), value)
            assertTrue(answer.startsWith("HTTP/1.1 500 Internal Server Error"), "${value.map { it.code }}: $answer")
        }
    }

    @Test
    fun `a method that no registry names reaches the handler`() = live {
        assertTrue(exchange(echo, "BREW /pot HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").let { it.startsWith("HTTP/1.1 200 OK") && it.endsWith("BREW /pot ") })
    }

    @Test
    fun `a request of HTTP 1_1 names its host once and the handler is told which`() = live {
        val origins = java.util.concurrent.CopyOnWriteArrayList<Origin?>()
        val telling: HttpHandler = { request -> origins += request.origin; Response(Status.Ok) }
        assertTrue(exchange(telling, "GET /a HTTP/1.1\r\nHost: Example.COM:8080\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 200 OK"))
        assertTrue(exchange(telling, "GET /a HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 200 OK"))
        assertTrue(exchange(telling, "GET /a HTTP/1.1\r\nHost: [::1]:9000\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 200 OK"))
        assertEquals([Origin("http://example.com:8080"), Origin("http://example.com"), Origin(Scheme.Http, "::1", Port(9000))], origins.toList())
        // No host, two of them, and one that is not a host: the handler is not called.
        assertTrue(exchange(telling, "GET /a HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(exchange(telling, "GET /a HTTP/1.1\r\nHost: a.example\r\nHost: b.example\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(exchange(telling, "GET /a HTTP/1.1\r\nHost: user@a.example\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertTrue(exchange(telling, "GET /a HTTP/1.1\r\nHost:\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"))
        assertEquals(3, origins.size)
        // HTTP/1.0 had no `Host`: such a request does not say where it was sent.
        assertTrue(exchange(telling, "GET /a HTTP/1.0\r\n\r\n").startsWith("HTTP/1.1 200 OK"))
        assertEquals(null, origins.last())
    }

    @Test
    fun `a client that was given no origin sends each request where it says and refuses one that does not say`() = live {
        resourceScope {
            val ports = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Port?>>()
            fun named(name: String): HttpHandler = { ports += name to connection()?.port; Response(Status.Ok, body = Content(name)) }
            val first = Origin(Scheme.Http, "127.0.0.1", nettyServer(named("first"), host = "127.0.0.1").port)
            val second = Origin(Scheme.Http, "127.0.0.1", nettyServer(named("second"), host = "127.0.0.1").port)
            val http = nettyClient()
            val answers = [first, second, first, second, first].map { http(Request(GET, ["x"], origin = it)).body.decodeToString() }
            assertEquals(["first", "second", "first", "second", "first"], answers)
            // An origin has connections of its own, and they are kept for its next request.
            assertEquals(1, ports.filter { it.first == "first" }.map { it.second }.toSet().size, "$ports")
            assertEquals(1, ports.filter { it.first == "second" }.map { it.second }.toSet().size, "$ports")
            assertEquals(2, ports.map { it.second }.toSet().size, "$ports")
            assertTrue("origin" in assertFailsWith<IllegalArgumentException> { http(Request(GET, ["x"])) }.message!!)
            // An origin of https is reached over TLS: nothing listens there.
            assertFailsWith<ConnectionFailed> { http(Request(GET, ["x"], origin = Origin("https://127.0.0.1:1"))) }
        }
    }

    @Test
    fun `a stream to HTTP 1_0 ends where the connection ends`() = live {
        val ticks: HttpHandler = { Response(Status.Ok, body = Content(flow { repeat(3) { emit("tick $it\n".encodeToByteString()) } })) }
        val answer = exchange(ticks, "GET /ticks HTTP/1.0\r\n\r\n")
        assertTrue("transfer-encoding" !in answer.lowercase(), answer)
        assertEquals("tick 0\ntick 1\ntick 2\n", answer.substringAfter("\r\n\r\n"))
    }

    @Test
    fun `a response of 205 is sent without content`() = live {
        val answer = exchange({ Response(Status.ResetContent, body = Content("a body")) }, "GET /a HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(answer.startsWith("HTTP/1.1 205") && answer.endsWith("\r\n\r\n") && "content-length: 0" in answer.lowercase(), answer)
    }

    @Test
    fun `a request of HTTP 1_0 that asks to keep its connection is told it is kept`() = live {
        // RFC 9112, 9.3 and C.2.2: a connection of HTTP/1.0 persists only when the server says `keep-alive`.
        val answer = exchange(echo, "GET /a HTTP/1.0\r\nConnection: keep-alive\r\n\r\nGET /b HTTP/1.0\r\n\r\n")
        val responses = answer.split("HTTP/1.1 200 OK").drop(1)
        assertEquals(2, responses.size, answer)
        assertTrue("connection: keep-alive" in responses[0].lowercase() && responses[0].endsWith("GET /a "), answer)
        assertTrue("connection: close" in responses[1].lowercase() && responses[1].endsWith("GET /b "), answer)
    }

    @Test
    fun `a body in chunks and a body that waits for 100 Continue are read`() = live {
        val chunked = "POST /a HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n1\r\n \r\n5\r\nworld\r\n0\r\n\r\n"
        val expecting = "POST /b HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\nExpect: 100-continue\r\nConnection: close\r\n\r\nhi"
        val answer = exchange(echo, chunked + expecting)
        assertTrue("POST /a hello world" in answer, answer)
        assertTrue("HTTP/1.1 100 Continue" in answer, answer)
        assertTrue(answer.endsWith("POST /b hi"), answer)
    }

    @Test
    fun `a server that stops lets the exchange it is in end`() = live { scenario {
        val stopped = event("listener closed")
        val arrived = CompletableDeferred<Unit>()
        val slow: HttpHandler = {
            arrived.complete(Unit)
            stopped.await()
            Response(Status.Ok, body = Content("done"))
        }
        resourceScope {
            val clients = this
            val [http, answer] = resourceScope {
                val server = nettyServer(slow, host = "127.0.0.1", bootstrap = { closed(stopped) })
                val http = context(clients) { nettyClient("http://127.0.0.1:${server.port}") }
                val answer = async { http(Request(GET, ["slow"])).body.decodeToString() }
                arrived.await()
                http to answer
                // The scope of the server ends here, with the request still being answered.
            }
            assertEquals("done", answer.await())
            // And it does not listen any more.
            assertFailsWith<ConnectionFailed> { http(Request(GET, ["x"])) }
        }
    } }

    @Test
    fun `a request whose body arrives while the server stops is answered`() = live { scenario {
        val received = event("first request bytes received")
        val stopped = event("listener closed")
        val outer = this
        resourceScope {
            val clients = this
            val answer = resourceScope {
                val server = nettyServer(echo, host = "127.0.0.1", bootstrap = { closed(stopped) }, pipeline = {
                    addBefore("http", "first-body", object : ChannelInboundHandlerAdapter() {
                        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
                            ctx.fireChannelRead(msg)
                            if (msg is io.netty.handler.codec.http.HttpContent) {
                                ctx.pipeline().remove(this)
                                received.signal()
                            }
                        }
                    })
                })
                val http = context(clients) { nettyClient("http://127.0.0.1:${server.port}") }
                val body = Content(flow {
                    emit("hello".encodeToByteString())
                    stopped.await()
                    emit(" world".encodeToByteString())
                }, length = 11)
                val answer = outer.async { http(Request(POST, ["x"], body = body)).body.decodeToString() }
                received.await()
                answer
            }
            assertEquals("POST /x hello world", answer.await())
        }
    } }

    @Test
    fun `a request that waits behind one answered while the server stops is not taken`() = live { scenario {
        val first = event("first handler entered")
        val secondSent = event("second request sent")
        val stopping = event("listener closed")
        val handler: HttpHandler = { request ->
            if (request.path.last() == "1") first.signal()
            stopping.await()
            Response(Status.Ok, body = Content("<${request.path.last()}>"))
        }
        val outer = this
        val answer = resourceScope {
            val server = nettyServer(handler, host = "127.0.0.1", bootstrap = {
                handler(object : ChannelInboundHandlerAdapter() {
                    override fun channelInactive(ctx: ChannelHandlerContext) {
                        ctx.fireChannelInactive()
                        stopping.signal()
                    }
                })
            })
            val socket = withContext(Dispatchers.IO) { Socket("127.0.0.1", server.port.number) }
            val answer = outer.async(Dispatchers.IO) {
                socket.use {
                    it.getOutputStream().apply { write("GET /n/1 HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); flush() }
                    first.await()
                    it.getOutputStream().apply { write("GET /n/2 HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); flush() }
                    secondSent.signal()
                    it.getInputStream().readBytes().decodeToString()
                }
            }
            secondSent.await()
            first.await()
            answer
        }.await()
        // RFC 9112, 9.6: the stopping server finishes the current response and takes no further request.
        assertTrue("<1>" in answer && "connection: close" in answer.lowercase(), answer)
        assertTrue("<2>" !in answer, answer)
    } }

    @Test
    fun `an exchange that outlasts the grace of a stopping server is cancelled`() = live {
        val arrived = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val waiting: HttpHandler = {
            arrived.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val outer = this
        resourceScope {
            val clients = this
            resourceScope {
                val server = nettyServer(waiting, host = "127.0.0.1", grace = 200.milliseconds)
                val http = context(clients) { nettyClient("http://127.0.0.1:${server.port}") }
                outer.launch { runCatching { http(Request(GET, ["x"])) } }
                arrived.await()
            }
            // The scope of the server has ended: the exchange was cancelled after its grace, and waited for.
            assertTrue(cancelled.isCompleted)
        }
    }

    @Test
    fun `cancelling the code that started a server reaches its handlers only after grace`() = live { scenario {
        val stopped = event("listener closed")
        val arrived = CompletableDeferred<Unit>()
        val slow: HttpHandler = {
            arrived.complete(Unit)
            stopped.await()
            Response(Status.Ok, body = Content("done"))
        }
        resourceScope {
            val port = CompletableDeferred<Port>()
            val starter = launch {
                resourceScope {
                    port.complete(nettyServer(slow, host = "127.0.0.1", bootstrap = { closed(stopped) }).port)
                    awaitCancellation()
                }
            }
            val http = nettyClient("http://127.0.0.1:${port.await()}")
            val answer = async { http(Request(GET, ["slow"])).body.decodeToString() }
            arrived.await()
            starter.cancel()
            // S5: the handler is not a child of the starter. It is let finish, within the grace of the stop.
            assertEquals("done", answer.await())
            starter.join()
        }
    } }

    @Test
    fun `what a handler leaves of a request is dropped and the connection goes on`() = live {
        val ports = java.util.concurrent.CopyOnWriteArrayList<Port?>()
        resourceScope {
            // The handler answers at once, and reads nothing of the body.
            val server = nettyServer({ ports += connection()?.port; Response(Status.Ok) }, host = "127.0.0.1")
            val http = nettyClient("http://127.0.0.1:${server.port}")
            // Half a megabyte is under the 1 MiB that is dropped: the connection goes on.
            assertEquals(Status.Ok, http(Request(POST, ["a"], body = Content(ByteString(ByteArray(512 * 1024))))).status)
            assertEquals(Status.Ok, http(Request(GET, ["b"])).status)
        }
        assertEquals(2, ports.size, "$ports")
        assertEquals(ports[0], ports[1], "$ports")
    }

    @Test
    fun `the client of the JDK and this server understand each other`() = live {
        resourceScope {
            val server = nettyServer(echo, host = "127.0.0.1")
            val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
            val origin = "http://127.0.0.1:${server.port}"
            withContext(Dispatchers.IO) {
                val get = client.send(HttpRequest.newBuilder(URI("$origin/users/7")).build(), HttpResponse.BodyHandlers.ofString())
                assertEquals(200 to "GET /users/7 ", get.statusCode() to get.body())
                // A body of which the JDK does not say the length: it sends it in chunks.
                val upload = HttpRequest.newBuilder(URI("$origin/files")).POST(HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream("x".repeat(100_000).toByteArray()) }).build()
                assertEquals("POST /files " + "x".repeat(100_000), client.send(upload, HttpResponse.BodyHandlers.ofString()).body())
                val expecting = HttpRequest.newBuilder(URI("$origin/files")).expectContinue(true).POST(HttpRequest.BodyPublishers.ofString("continued")).build()
                assertEquals("POST /files continued", client.send(expecting, HttpResponse.BodyHandlers.ofString()).body())
            }
            client.close()
        }
    }

    @Test
    fun `this client and the server of the JDK understand each other`() = live {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes()
            val answer = "${exchange.requestMethod} ${exchange.requestURI} ${body.decodeToString()} host=${exchange.requestHeaders.getFirst("Host")}".toByteArray()
            // A length of 0 is how this server is told to send in chunks.
            exchange.sendResponseHeaders(200, if (exchange.requestURI.path == "/chunks") 0 else answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        server.start()
        try {
            resourceScope {
                val port = server.address.port
                val http = nettyClient("http://127.0.0.1:$port")
                assertEquals("GET /users/a%20b?q=1%2B1  host=127.0.0.1:$port", http(Request(GET, ["users", "a b"], ["q" to "1+1"])).body.decodeToString())
                assertEquals("POST /chunks hello host=127.0.0.1:$port", http(Request(POST, ["chunks"], body = Content("hello"))).body.decodeToString())
                val streamed = Content(flow { repeat(3) { emit("part $it,".encodeToByteString()) } })
                val response = http(Request(POST, ["chunks"], body = streamed))
                assertEquals("POST /chunks part 0,part 1,part 2, host=127.0.0.1:$port", response.body.chunks().let { Content(it).toByteString() }.let { Content(it).toString() })
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `the small chunks that arrive together are one chunk for the handler`() = live {
        val chunks = java.util.concurrent.atomic.AtomicInteger()
        val handler: HttpHandler = { request ->
            var size = 0
            request.body.chunks().collect { size += it.size; chunks.incrementAndGet() }
            Response(Status.Ok, body = Content("$size"))
        }
        val body = "1\r\nA\r\n".repeat(20_000) + "0\r\n\r\n"
        val answer = exchange(handler, "POST /x HTTP/1.1\r\nHost: a\r\nConnection: close\r\nTransfer-Encoding: chunked\r\n\r\n$body")
        assertTrue(answer.endsWith("20000"), answer)
        assertTrue(chunks.get() < 1_000, "${chunks.get()} chunks")
    }
}

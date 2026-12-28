package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.util.concurrent.Executors
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString

@OptIn(ExperimentalCoroutinesApi::class)
class SourceTest {
    private val request = Request(Method.GET, ["guard"])
    private val chunk = ByteString(byteArrayOf(1))
    private val shapes: List<String> = ["direct", "operator", "count", "relay", "both"]

    private fun client(shape: String, body: Flow<ByteString>): HttpClient {
        val chunks = if (shape == "operator" || shape == "both") body.map { it }.catch { throw it } else body
        assertEquals(shape != "operator" && shape != "both", chunks is AbstractFlow<*>)
        val client = HttpClient { Response(Status.Ok, body = Content(chunks, 2L)) }
        if (shape == "direct" || shape == "operator") return client
        return client.with({ next -> { req ->
            val response = next(req)
            val source = response.body.chunks()
            val wrapped = if (shape == "relay") flow { emitAll(source) } else source.onEach { check(it.size == 1) }
            assertEquals(shape == "relay", wrapped is AbstractFlow<*>)
            response.copy(body = Content(wrapped, 2L))
        } })
    }

    @Test
    fun `early stop failure and cancellation release once through either guard`() = runBlocking {
        for (shape in shapes) for (stop in ["first", "fail", "cancel", "unread", "all"]) {
            var releases = 0
            var seen = 0
            val client = client(shape, flow {
                try {
                    emit(chunk)
                    emit(chunk)
                } finally {
                    withContext(NonCancellable) {
                        yield()
                        releases++
                    }
                }
            })
            lateinit var escaped: Content
            val failure = runCatching {
                client.exchange(request) { response ->
                    escaped = response.body
                    assertEquals(2L, (escaped as Content.Stream).length)
                    val stream = escaped.chunks()
                    when (stop) {
                        "unread" -> Unit
                        "first" -> { assertEquals(chunk, stream.first()) }
                        else -> stream.collect {
                            yield()
                            seen++
                            if (stop == "fail") throw IllegalArgumentException("downstream")
                            if (stop == "cancel") currentCoroutineContext().cancel(CancellationException("reader"))
                        }
                    }
                }
            }.exceptionOrNull()
            when (stop) {
                "fail" -> assertEquals("downstream", assertIs<IllegalArgumentException>(failure).message)
                "cancel" -> assertEquals("reader", assertIs<CancellationException>(failure).message)
                else -> assertNull(failure)
            }
            assertEquals(when (stop) { "all" -> 2; "fail", "cancel" -> 1; else -> 0 }, seen)
            assertEquals(1, releases, "$shape $stop")
            assertFailsWith<StreamOver> { escaped.toByteString() }
            assertEquals(1, releases)
            assertTrue(isActive)
        }
    }

    @Test
    fun `closing nested streams joins the source and spares the escaped reader`() = runBlocking {
        withTimeout(10_000) {
            for (shape in shapes) {
                var releases = 0
                val client = client(shape, flow {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            yield()
                            releases++
                        }
                    }
                })
                val reader = client.exchange(request) { response ->
                    async(start = CoroutineStart.UNDISPATCHED) {
                        assertFailsWith<StreamOver> { response.body.toByteString() }
                        yield()
                        assertTrue(isActive)
                    }
                }
                assertEquals(1, releases, shape)
                reader.await()
                assertEquals(1, releases)
            }
        }
    }

    @Test
    fun `checked sources reject invalid context and emission after failure`() = runBlocking {
        for (shape in shapes) for (wrongContext in [true, false]) {
            var seen = 0
            val client = client(shape, flow {
                if (wrongContext) withContext(CoroutineName("other")) { emit(chunk) }
                else try {
                    emit(chunk)
                } catch (_: IllegalArgumentException) {
                    emit(chunk)
                }
            })
            assertFailsWith<IllegalStateException> {
                client.exchange(request) { response ->
                    response.body.chunks().collect {
                        yield()
                        if (++seen == 1) throw IllegalArgumentException()
                    }
                }
            }
            assertEquals(if (wrongContext) 0 else 1, seen)
        }
    }

    @Test
    fun `suspension and cancellation restore both reusable threads`() {
        val key = ContextKey.named<String>("guard")
        val local = ThreadLocal<String>()
        fun assertValue(value: String?) {
            assertEquals(value, Context.current().get(key))
            assertEquals(value, local.get())
        }
        val caller = Executors.newSingleThreadExecutor()
        val producer = Executors.newSingleThreadExecutor()
        caller.asCoroutineDispatcher().use { reader ->
            producer.asCoroutineDispatcher().use { worker ->
                for (shape in shapes) for (cancel in [false, true]) {
                    val value = "$shape $cancel"
                    val ctx = Context.root().with(key, value).asContextElement() + local.asContextElement(value)
                    runBlocking {
                        withContext(reader + ctx) {
                            val client = client(shape, flow {
                                assertValue(value)
                                withContext(worker) {
                                    assertValue(value)
                                    yield()
                                    assertValue(value)
                                }
                                try {
                                    yield()
                                    emit(chunk)
                                    emit(chunk)
                                } finally {
                                    assertValue(value)
                                }
                            })
                            val failure = runCatching {
                                client.exchange(request) { response ->
                                    response.body.chunks().collect {
                                        assertValue(value)
                                        yield()
                                        assertValue(value)
                                        if (cancel) currentCoroutineContext().cancel(CancellationException("reader"))
                                    }
                                }
                            }.exceptionOrNull()
                            if (cancel) assertIs<CancellationException>(failure) else assertNull(failure)
                            assertValue(value)
                        }
                    }
                    caller.submit { assertValue(null) }.get()
                    producer.submit { assertValue(null) }.get()
                }
            }
        }
    }
}

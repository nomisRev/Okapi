package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.util.concurrent.Executors
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString

// Keep this observation separate from tests. The standalone flowOn probe can leak by itself.
internal fun restoration() {
    for (mode in ["direct", "operator", "standalone", "flowOn", "wrapped", "buffer"]) {
        for (reader in [true, false]) observe(mode, reader)
    }
}

private fun observe(mode: String, reader: Boolean) {
    val key = ContextKey.named<String>("exchange")
    val local = ThreadLocal<String>()
    fun elements(value: String) = Context.root().with(key, value).asContextElement() + local.asContextElement(value)
    fun sample() = "${Context.current().get(key) ?: "-"}/${local.get() ?: "-"}"
    val caller = Executors.newSingleThreadExecutor()
    caller.asCoroutineDispatcher().use { loop ->
        val extra = if (reader) elements("reader") else EmptyCoroutineContext
        val scope = CoroutineScope(loop + extra)
        try {
            val result = caller.submit<Deferred<String>> {
                scope.async(start = CoroutineStart.UNDISPATCHED) {
                    var during = ""
                    val source = flow {
                        yield()
                        emit(ByteString(byteArrayOf(1)))
                    }
                    val shifted = source.flowOn(elements("producer"))
                    val chunks = when (mode) {
                        "direct" -> source
                        "operator" -> source.map { it }.catch { throw it }
                        "wrapped" -> flow { emitAll(shifted) }
                        "buffer" -> shifted.buffer(0)
                        else -> shifted
                    }
                    if (mode == "standalone") chunks.collect { during = sample() }
                    else HttpClient { Response(Status.Ok, body = Content(chunks)) }
                        .exchange(Request(Method.GET, ["trace"])) { response ->
                            response.body.chunks().collect { during = sample() }
                        }
                    "$during ${sample()}"
                }
            }.get()
            val samples = runBlocking { withTimeout(10_000) { result.await() } }
            val next = caller.submit<String> { sample() }.get()
            println("restore $mode $reader $samples $next")
        } finally {
            scope.cancel()
        }
    }
}

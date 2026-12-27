package experiment

import arrow.fx.coroutines.resourceScope
import http.*
import http.netty.nettyClient
import http.netty.nettyServer
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.encodeToByteString

// For the typed-http checkout only. Run separately from the standalone reproduction.
fun main() = runBlocking {
    for (mode in ["plain", "sync", "yield", "buffer"]) {
        for (reader in [true, false]) withTimeout(15_000) {
            resourceScope {
                val key = ContextKey.named<String>("exchange")
                val local = ThreadLocal<String>()
                fun elements(name: String) = Context.root().with(key, name).asContextElement() + local.asContextElement(name)
                fun sample() = "OTel=${Context.current().get(key)} TL=${local.get()}"
                val after = CompletableDeferred<String>()
                val server = nettyServer({
                    val ctx = currentCoroutineContext()
                    val loop = (ctx[ContinuationInterceptor] as ExecutorCoroutineDispatcher).executor
                    val thread = Thread.currentThread()
                    ctx.job.invokeOnCompletion {
                        loop.execute {
                            after.complete("sameThread=${thread === Thread.currentThread()} ${sample()}")
                        }
                    }
                    val source = flow {
                        if (mode != "sync") yield()
                        emit(sample().encodeToByteString())
                    }
                    val response = if (mode == "plain") source else source.flowOn(elements("producer"))
                    Response(Status.Ok, body = Content(if (mode == "buffer") response.buffer(0) else response))
                }, host = "127.0.0.1", context = if (reader) elements("reader") else EmptyCoroutineContext)
                val client = nettyClient("http://127.0.0.1:${server.port}")
                val result = client(Request(Method.GET, ["probe"]))
                check(result.status == Status.Ok)
                println("$mode reader=$reader produced ${result.body.decodeToString()} next task ${after.await()}")
            }
        }
    }
}

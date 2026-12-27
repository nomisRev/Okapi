import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.util.concurrent.Executors
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private val key = ContextKey.named<String>("exchange")
private fun current() = Context.current().get(key)
private fun element(name: String) = Context.root().with(key, name).asContextElement()

fun main() {
    for (mode in ["direct", "sync", "yield", "worker", "reader yields", "buffer"]) {
        // A fresh caller thread per case so that a leaked value cannot affect the next case.
        Executors.newSingleThreadExecutor().use { caller ->
            caller.submit {
                check(current() == null)
                runBlocking(element("reader")) {
                    if (mode == "direct") {
                        withContext(element("producer")) { yield() }
                    } else {
                        val source = flow {
                            check(current() == "producer")
                            when (mode) {
                                "yield", "buffer" -> yield()
                                "worker" -> withContext(Dispatchers.Default) { check(current() == "producer") }
                            }
                            check(current() == "producer")
                            emit(Unit)
                            check(current() == "producer")
                        }.flowOn(element("producer"))
                        val body = if (mode == "buffer") source.buffer(0) else source
                        body.collect {
                            check(current() == "reader")
                            if (mode == "reader yields") yield()
                            check(current() == "reader")
                        }
                    }
                    println("$mode inside reader = ${current()}")
                }
                println("$mode after runBlocking = ${current()}")
            }.get()
        }
    }
    // Like a callback launching a request on a reusable event loop. Sample after resume has unwound.
    for (mode in ["otel", "local", "both", "buffer"]) {
        eventLoop(mode, reader = true)
        eventLoop(mode, reader = false)
    }
}

private fun eventLoop(mode: String, reader: Boolean) {
    val executor = Executors.newSingleThreadExecutor()
    executor.asCoroutineDispatcher().use { loop ->
        val parent = SupervisorJob()
        val local = ThreadLocal<String>()
        fun elements(name: String) = when (mode) {
            "otel" -> element(name)
            "local" -> local.asContextElement(name)
            else -> element(name) + local.asContextElement(name)
        }
        fun sample(place: String) = println("$mode reader=$reader $place OTel=${current()} TL=${local.get()}")
        val extra = if (reader) elements("reader") else EmptyCoroutineContext
        val scope = CoroutineScope(parent + loop + extra)
        val job = executor.submit<Job> {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val source = flow {
                    yield()
                    emit(Unit)
                }.flowOn(elements("producer"))
                val body = if (mode == "buffer") source.buffer(0) else source
                body.collect { sample("in collect") }
                sample("after collect")
            }
        }.get()
        runBlocking { job.join() }
        check(!job.isCancelled)
        executor.submit { sample("next task") }.get()
        parent.complete()
    }
}

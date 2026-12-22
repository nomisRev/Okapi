@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import http.Body
import http.Content
import http.Headers
import http.Incoming
import http.Outgoing
import http.QueryParameters
import kotlin.js.Promise
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

external interface Queue : JsAny

private fun sendText(queue: Queue, text: String): Promise<JsAny?> =
    js("queue.send(text, { contentType: 'text' })")

/** Send a UTF-8 body as a text message. JSON stays encoded, including integers wider than JS numbers. */
suspend fun <A> Queue.send(value: A, body: Body<A>) {
    val out = Outgoing()
    body.write(value, out)
    val bytes = (out.body as Content.Bytes).bytes
    sendText(this, bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)).await<JsAny?>()
}

internal external interface Batch : JsAny {
    val queue: String
    val messages: JsArray<Message>
}

internal external interface Message : JsAny {
    fun ack()
    fun retry()
}

private fun messageText(message: Message): JsString? =
    js("typeof message.body === 'string' ? message.body : null")

internal external interface Trigger : JsAny {
    val cron: String
    val scheduledTime: Double
}

private val headers = Headers.Builder().build()
private val query = QueryParameters.Builder().build()

/** Event handlers share the same bindings and lifetime as the HTTP routes. */
class WorkerScope internal constructor() {
    private val schedules = mutableMapOf<String, suspend (Long) -> Unit>()
    private val consumers = mutableMapOf<String, suspend (String) -> Unit>()

    /** [run] receives the scheduled time in milliseconds since the Unix epoch. */
    fun cron(expression: String, run: suspend (Long) -> Unit) {
        require(expression !in schedules) { "Duplicate schedule $expression" }
        schedules[expression] = run
    }

    /** Handle one text message at a time. A failed message is retried independently of its neighbours. */
    fun <A> queue(name: String, body: Body<A>, each: suspend (A) -> Unit) {
        require(name !in consumers) { "Duplicate consumer for $name" }
        consumers[name] = { text ->
            each(body.read(Incoming(emptyMap(), query, headers, Content(text))))
        }
    }

    internal suspend fun scheduled(trigger: Trigger) {
        val run = checkNotNull(schedules[trigger.cron]) { "No handler for cron ${trigger.cron}" }
        run(trigger.scheduledTime.toLong())
    }

    internal suspend fun consume(batch: Batch) {
        val consume = checkNotNull(consumers[batch.queue]) { "No consumer for ${batch.queue}" }
        for (message in batch.messages.toList()) {
            try {
                consume(checkNotNull(messageText(message)) { "Expected a queue text message" }.toString())
            } catch (e: Throwable) {
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                // A decoder exception can contain the message body.
                println("Retrying a message on ${batch.queue} after ${e::class.simpleName}")
                message.retry()
                continue
            }
            message.ack()
        }
    }
}

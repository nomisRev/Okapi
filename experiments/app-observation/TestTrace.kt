@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package observation

import http.*
import kotlin.concurrent.atomics.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** A single test owns the history. No request, response, error value or attribute is retained. */
internal class TestTrace : Telemetry {
    private class Parent(val owner: TestTrace, val id: Int) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Parent>
    }

    private data class Step(
        val id: Int, val parent: Int?, val name: String, val result: String = "", val reason: String = "",
    )

    private val recent = AtomicReference<List<Step>>([])

    private suspend fun begin(name: String, root: Boolean = false): Parent {
        val parent = currentCoroutineContext()[Parent]?.takeIf { !root && it.owner === this }?.id
        while (true) {
            val before = recent.load()
            val id = (before.lastOrNull()?.id ?: 0) + 1
            val after = before.takeLast(31) + Step(id, parent, name.take(160))
            if (recent.compareAndSet(before, after)) return Parent(this, id)
        }
    }

    private inline fun Parent.change(update: (Step) -> Step) {
        while (true) {
            val before = recent.load()
            val index = before.indexOfFirst { it.id == id }
            if (index < 0) return
            val after = before.toMutableList()
            after[index] = update(before[index])
            if (recent.compareAndSet(before, after)) return
        }
    }

    override suspend fun server(request: Request) = exchange("SERVER", request, null)
    override suspend fun client(operation: Operation?, request: Request) = exchange("CLIENT", request, operation)

    private suspend fun exchange(side: String, request: Request, operation: Operation?): Telemetry.Exchange {
        val method = request.method.name
        fun label(op: Operation?) = "$side $method " + (op?.path?.template ?: "<unknown>")
        val step = begin(label(operation))
        return object : Telemetry.Exchange {
            override val context = step

            override fun rejected(status: Status, reason: String?) {
                if (reason != null) step.change { it.copy(reason = " " + reason.take(80)) }
            }

            override fun routed(operation: Operation) {
                val name = label(operation).take(160)
                step.change { it.copy(name = name) }
            }

            override fun end(response: Response?, failure: Throwable?) {
                val outcome = when {
                    failure is CancellationException -> "cancelled"
                    failure != null -> "failed"
                    response != null -> response.status.code.toString()
                    else -> "no response"
                }
                step.change { it.copy(result = " → $outcome") }
            }
        }
    }

    fun observing(delegate: Tracer): Tracer = object : Tracer by delegate {
        override suspend fun <I, E, O, R : O> trace(
            span: Span<I, O>, input: I, parent: SpanParent, links: List<SpanLink>,
            error: ErrorFields<E>?, block: suspend ((E) -> Unit) -> R,
        ): R {
            val step = begin("SPAN " + span.name, parent == SpanParent.Root)
            return withContext(step) {
                delegate.trace(span, input, parent, links, error) { report ->
                    block { value ->
                        step.change { it.copy(result = " → typed error") }
                        report(value)
                    }
                }
            }
        }
    }

    fun attachTo(failure: Throwable) {
        val steps = recent.load()
        if (steps.isEmpty() || failure is CancellationException) return
        val report = buildString {
            append("HTTP test trace")
            val omitted = steps.first().id - 1
            if (omitted > 0) append(" ($omitted earlier operations omitted)")
            for (step in steps) {
                append("\n  #").append(step.id).append(' ').append(step.name)
                append(step.result).append(step.reason)
                if (step.parent != null) append(" [parent #").append(step.parent).append(']')
            }
        }
        failure.addSuppressed(AssertionError(report))
    }
}

/** Observe calls on the caller's own client, including a real engine. */
suspend fun HttpClient.test(check: Check) {
    val trace = TestTrace()
    try {
        context(with(trace)) { check() }
    } catch (failure: Throwable) {
        trace.attachTo(failure)
        throw failure
    }
}

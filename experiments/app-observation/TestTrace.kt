@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package observation

import http.*
import observation.RecordedTrace.Completion
import kotlin.concurrent.atomics.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** A single test owns the history. No request, response, error value or attribute is retained. */
internal class TestTrace(private val record: Boolean) : Telemetry {
    // Previous is chronological. The causal parent is captured separately in Step.parent.
    private class Parent(val owner: TestTrace, initial: Step, val previous: Parent?) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Parent>
        val id = initial.id
        val step = AtomicReference(initial)
    }

    private val recent = AtomicReference<List<Parent>>([])

    private suspend fun begin(
        name: String, side: Side? = null, operation: Operation? = null,
        span: Span<*, *>? = null, error: ErrorFields<*>? = null, root: Boolean = false,
    ): Parent {
        val parent = currentCoroutineContext()[Parent]?.takeIf { !root && it.owner === this }?.id
        while (true) {
            val before = recent.load()
            val id = (before.lastOrNull()?.id ?: 0) + 1
            val step = Step(id, parent, name.take(160), side, operation, span, error)
            val entry = Parent(this, step, if (record) before.lastOrNull() else null)
            if (recent.compareAndSet(before, before.takeLast(31) + entry)) return entry
        }
    }

    private inline fun Parent.change(update: (Step) -> Step) {
        while (true) {
            val before = step.load()
            if (step.compareAndSet(before, update(before))) return
        }
    }

    override suspend fun server(request: Request) = exchange(Side.Server, request, null)
    override suspend fun client(operation: Operation?, request: Request) = exchange(Side.Client, request, operation)

    private suspend fun exchange(side: Side, request: Request, operation: Operation?): Telemetry.Exchange {
        val method = request.method.name
        fun label(op: Operation?) = "${side.name.uppercase()} $method " + (op?.path?.template ?: "<unknown>")
        val step = begin(label(operation), side, operation)
        return object : Telemetry.Exchange {
            override val context = step

            override fun rejected(status: Status, reason: String?) {
                if (reason != null) step.change { it.copy(reason = if (record) reason else reason.take(80)) }
            }

            override fun routed(operation: Operation) {
                val name = label(operation).take(160)
                step.change { it.copy(name = name, operation = operation) }
            }

            override fun end(response: Response?, failure: Throwable?) {
                val completion = when {
                    failure is CancellationException -> Completion.Cancelled
                    failure != null -> Completion.Failed
                    else -> Completion.Completed
                }
                step.change { it.copy(status = response?.status, completion = completion) }
            }
        }
    }

    fun observing(delegate: Tracer): Tracer = object : Tracer by delegate {
        override suspend fun <I, E, O, R : O> trace(
            span: Span<I, O>, input: I, parent: SpanParent, links: List<SpanLink>,
            error: ErrorFields<E>?, block: suspend ((E) -> Unit) -> R,
        ): R {
            val step = begin("SPAN " + span.name, span = span, error = error, root = parent == SpanParent.Root)
            return withContext(step) {
                delegate.trace(span, input, parent, links, error) { report ->
                    block { value ->
                        val type = value?.let { it::class }
                        step.change { it.copy(reportedError = true, errorType = type) }
                        report(value)
                    }
                }
            }
        }
    }

    fun snapshot(): RecordedTrace {
        check(record)
        val entries = generateSequence(recent.load().lastOrNull()) { it.previous }
        return RecordedTrace(entries.map { it.step.load() }.toList().asReversed())
    }

    fun attachTo(failure: Throwable) {
        val steps = recent.load().map { it.step.load() }
        if (steps.isEmpty() || failure is CancellationException) return
        val report = buildString {
            append("HTTP test trace")
            val omitted = steps.first().id - 1
            if (omitted > 0) append(" ($omitted earlier operations omitted)")
            for (step in steps) {
                append("\n  #").append(step.id).append(' ').append(step.name)
                append(step.outcome())
                step.reason?.let { append(' ').append(it.take(80)) }
                if (step.parent != null) append(" [parent #").append(step.parent).append(']')
            }
        }
        failure.addSuppressed(AssertionError(report))
    }
}

/** Observe calls on the caller's own client, including a real engine. */
suspend fun HttpClient.test(check: Check) {
    observe(check, record = false)
}

suspend fun HttpClient.record(check: Check): RecordedTrace = observe(check, record = true).snapshot()

private suspend fun HttpClient.observe(check: Check, record: Boolean): TestTrace {
    val trace = TestTrace(record)
    try {
        context(with(trace)) { check() }
        return trace
    } catch (failure: Throwable) {
        trace.attachTo(failure)
        throw failure
    }
}

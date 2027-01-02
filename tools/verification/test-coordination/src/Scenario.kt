package testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Uses its caller's dispatcher and clock. Real engines must use a real dispatcher. */
suspend fun scenario(timeout: Duration = 10.seconds, block: suspend Scenario.() -> Unit) {
    var state: Scenario? = null
    val completed = withTimeoutOrNull(timeout) {
        coroutineScope {
            Scenario(this).also { state = it }.block()
        }
        true
    }
    if (completed == null) throw AssertionError("Scenario timed out after $timeout: ${state?.describe()}")
    state!!.verify()
}

class Scenario internal constructor(scope: CoroutineScope) : CoroutineScope by scope {
    private val events = MutableStateFlow<List<Event>>(emptyList())
    private val violations = MutableStateFlow<List<String>>(emptyList())

    fun event(name: String): Event {
        require(name.isNotBlank())
        val event = Event(name, ::violation)
        events.update { before ->
            require(before.none { it.name == name }) { "Duplicate event name: $name" }
            before + event
        }
        return event
    }

    fun gate(name: String): Gate = Gate(event("$name: arrived"), event("$name: released"), ::violation)

    private fun violation(message: String): Nothing {
        violations.update { it + message }
        throw AssertionError(message)
    }

    internal fun describe(): String = events.value.joinToString { "${it.name}=${if (it.signalled) "signalled" else "pending"}" }

    internal fun verify() {
        val failures = violations.value + events.value.filterNot { it.signalled }.map { "Event never signalled: ${it.name}" }
        if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("; "))
    }
}

/** A one-shot broadcast. Signalling is non-suspending and safe from a foreign callback thread. */
class Event internal constructor(val name: String, private val violation: (String) -> Nothing) {
    private val completion = CompletableDeferred<Unit>()
    internal val signalled: Boolean get() = completion.isCompleted

    fun signal() {
        if (!completion.complete(Unit)) violation("Event signalled twice: $name")
    }

    suspend fun await() = completion.await()
}

/** Pauses once. The controller must observe arrival before releasing it. */
class Gate internal constructor(
    private val arrived: Event,
    private val released: Event,
    private val violation: (String) -> Nothing,
) {
    suspend fun pause() {
        arrived.signal()
        released.await()
    }

    suspend fun awaitArrival() = arrived.await()

    fun release() {
        if (!arrived.signalled) violation("Gate released before arrival: ${arrived.name}")
        released.signal()
    }
}

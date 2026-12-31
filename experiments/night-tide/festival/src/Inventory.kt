package tickets

import arrow.core.raise.Raise
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration

/** One performance, at most one live order per subject. All state transitions share a lock. */
internal class Inventory(private val clock: Clock, capacity: Int, private val ttl: Duration) {
    private val lock = Mutex()
    private val current = mutableMapOf<String, Ticket>()
    private val expired = mutableMapOf<String, Int>()
    private var sequence = 1000
    private val stock = MutableStateFlow(Availability(capacity, capacity))
    val updates = stock.asStateFlow()

    init { require(capacity > 0 && ttl.isPositive()) }

    private fun publish() {
        val capacity = stock.value.capacity
        stock.value = Availability(capacity - current.values.sumOf { it.seats }, capacity)
    }

    private fun expire(now: Long) {
        val overdue = current.filterValues { (it.expiresAt ?: Long.MAX_VALUE) <= now }
        if (overdue.isEmpty()) return
        for ([subject, ticket] in overdue) {
            expired[subject] = ticket.key
            current.remove(subject)
        }
        publish()
    }

    private suspend inline fun <A> transaction(block: (Long) -> A): A = lock.withLock {
        val now = clock.now().toEpochMilliseconds()
        expire(now)
        block(now)
    }

    suspend fun sweep() = transaction { }
    suspend fun account(subject: String) = transaction { Account(current[subject]) }

    context(errors: Raise<Refusal>)
    suspend fun reserve(subject: String, order: Order, quote: suspend () -> Int): Ticket {
        if (order.seats !in 1..4) errors.raise(Refusal.InvalidQuantity)
        // No network I/O under the inventory lock. Recheck both ownership and seats at commit.
        val total = quote() * order.seats
        return transaction { now ->
            val previous = current[subject]
            when {
                previous?.seats == order.seats -> previous
                previous != null -> errors.raise(Refusal.AlreadyBooked)
                order.seats > stock.value.remaining -> errors.raise(Refusal.SoldOut)
                else -> Ticket(++sequence, order.seats, total, now + ttl.inWholeMilliseconds).also {
                    current[subject] = it
                    publish()
                }
            }
        }
    }

    context(missing: Raise<Missing>, late: Raise<Expired>)
    suspend fun confirm(subject: String, key: Int): Ticket = transaction {
        if (expired[subject] == key) late.raise(Expired)
        val held = current[subject]?.takeIf { it.key == key } ?: missing.raise(Missing)
        held.copy(expiresAt = null).also { current[subject] = it }
    }

    context(missing: Raise<Missing>)
    suspend fun release(subject: String, key: Int) = transaction {
        val ticket = current[subject]
        if (ticket?.key != key || ticket.expiresAt == null) missing.raise(Missing)
        current.remove(subject)
        publish()
    }
}

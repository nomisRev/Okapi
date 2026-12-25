package tickets

import arrow.core.raise.Raise
import arrow.core.raise.ensure
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One performance. Keep expired keys so a late retry cannot reserve a second time. */
class Inventory(private val capacity: Int, private val ttl: Duration) {
    private data class Hold(val ticket: Ticket, val until: Instant) {
        fun active(now: Instant) = ticket.confirmed || now < until
    }

    init {
        require(capacity > 0 && ttl.isPositive())
    }

    private val holds = mutableMapOf<Int, Hold>()
    private val lock = Mutex()

    context(errors: Raise<Refusal>)
    private fun replay(order: Order, now: Instant): Ticket? {
        val hold = holds[order.key] ?: return null
        errors.ensure(hold.ticket.seats == order.seats) { Refusal.ReusedKey }
        errors.ensure(hold.active(now)) { Refusal.Expired }
        return hold.ticket
    }

    private fun remaining(now: Instant) = capacity - holds.values.sumOf { if (it.active(now)) it.ticket.seats else 0 }

    context(clock: Clock, errors: Raise<Refusal>)
    suspend fun reserve(order: Order, price: suspend () -> Int): Ticket {
        errors.ensure(order.seats > 0) { Refusal.InvalidQuantity }
        errors.ensure(order.seats <= capacity) { Refusal.SoldOut }
        lock.withLock { replay(order, clock.now()) }?.let { return it }

        // Two callers can read a quote concurrently. Recheck both the key and capacity at commit.
        val cents = price().toLong() * order.seats
        return lock.withLock {
            val now = clock.now()
            replay(order, now)?.let { return@withLock it }
            errors.ensure(remaining(now) >= order.seats) { Refusal.SoldOut }
            val ticket = Ticket(order.key, order.seats, cents, confirmed = false)
            holds[order.key] = Hold(ticket, now + ttl)
            ticket
        }
    }

    context(clock: Clock, errors: Raise<Refusal>)
    suspend fun confirm(key: Int): Ticket = lock.withLock {
        val hold = holds[key] ?: errors.raise(Refusal.Unknown)
        errors.ensure(hold.active(clock.now())) { Refusal.Expired }
        val sold = hold.ticket.copy(confirmed = true)
        holds[key] = hold.copy(ticket = sold)
        sold
    }

    context(clock: Clock)
    suspend fun available(): Int = lock.withLock { remaining(clock.now()) }

    suspend fun manifest(): List<Ticket> = lock.withLock {
        holds.values.mapNotNull { it.ticket.takeIf(Ticket::confirmed) }
    }
}

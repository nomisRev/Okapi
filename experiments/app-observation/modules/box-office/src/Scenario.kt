package tickets

import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.flow.toList

/** A consumer of the public API, shared by the wire-level checks. */
context(_: HttpClient)
suspend fun buyLastSeats() {
    check(Office.available() == 2)
    recover<Refusal, Unit>({
        val held = Office.reserve(Order(1, 2))
        check(held == Ticket(1, 2, 5000L, false))
        check(Office.reserve(Order(1, 2)) == held)
        val sold = Office.confirm(1)
        check(sold.confirmed)
        check(Office.manifest { it.toList() } == [sold])
    }) { error("Unexpected refusal: $it") }
    recover<Refusal, Unit>({
        Office.reserve(Order(2, 1))
        error("Oversold")
    }) { check(it == Refusal.SoldOut) }
    check(Office.available() == 0)
}

package tickets

import arrow.core.raise.Raise
import http.*

// Every generated property has exactly the contexts and value arguments of its contract.
// In particular no-input plus zero errors introduces neither Unit arguments nor Raise<Nothing>.
fun publicSignatures(client: OpenBookingsClient) {
    val zero: suspend (Int) -> Status.NoContent = client.zero
    val one: suspend context(Raise<Status.NotFound>) (Int) -> Status.NoContent = client.one
    val two: suspend context(Raise<Status.NotFound>, Raise<Declined>) (Int) -> Status.NoContent = client.two
    val three: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) (Int) -> Status.NoContent = client.three
    val noZero: suspend () -> Status.NoContent = client.noZero
    val noOne: suspend context(Raise<Status.NotFound>) () -> Status.NoContent = client.noOne
    val noTwo: suspend context(Raise<Status.NotFound>, Raise<Declined>) () -> Status.NoContent = client.noTwo
    val noThree: suspend context(Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) () -> Status.NoContent = client.noThree
    val unitInput: suspend (Unit) -> Status.NoContent = client.unitInput
}

fun securedSignatures(client: BoundBookingsClient) {
    val health: suspend () -> Status.NoContent = client.health
    val zero: suspend context(Raise<Status.Unauthorized>) (Int) -> Status.NoContent = client.zero
    val one: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>) (Int) -> Status.NoContent = client.one
    val two: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>) (Int) -> Status.NoContent = client.two
    val three: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) (Int) -> Status.NoContent = client.three
    val noZero: suspend context(Raise<Status.Unauthorized>) () -> Status.NoContent = client.noZero
    val noOne: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>) () -> Status.NoContent = client.noOne
    val noTwo: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>) () -> Status.NoContent = client.noTwo
    val noThree: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) () -> Status.NoContent = client.noThree
    val unitInput: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>) (Unit) -> Status.NoContent = client.unitInput
}

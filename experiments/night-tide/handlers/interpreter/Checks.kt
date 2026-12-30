package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*

private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
private val wrongError = Interpreted.secure.server(auth) { _, _ -> raise(Status.BadRequest) } // error
private val wrongSuccess = Interpreted.secure.server(auth) { _, _ -> Status.Accepted } // success
private suspend fun missingContexts(client: InterpretedClient) = client.secure(1) // contexts
private val unbound = Interpreted.client(HttpClient { Response(Status.NoContent) }).secure // credentials
private val boundReference = Interpreted.secure.server(auth, ::confirmBooking) // reference
private val publicZeroError = OpenBookings.noZero.server { raise(Status.BadRequest) } // public-zero-error
private val publicOneError = OpenBookings.noOne.server { raise(Declined(Refusal.SoldOut)) } // public-one-error
private val publicTwoError = OpenBookings.noTwo.server { raise(Expired) } // public-two-error
private val securedZeroError = BoundBookings.noZero.server(auth) { _ -> raise(Status.NotFound) } // secured-zero-error
private val securedOneError = BoundBookings.noOne.server(auth) { _ -> raise(Declined(Refusal.SoldOut)) } // secured-one-error
private val securedTwoError = BoundBookings.noTwo.server(auth) { _ -> raise(Expired) } // secured-two-error
private val publicZeroSuccess = OpenBookings.noZero.server { Status.Accepted } // public-zero-success
private val securedZeroSuccess = BoundBookings.noZero.server(auth) { _ -> Status.Accepted } // secured-zero-success
private suspend fun publicNoArgument(client: OpenBookingsClient) = client.noZero(Unit) // no-input
private suspend fun publicNeedsArgument(client: OpenBookingsClient) = client.zero() // input-required
private suspend fun missingOne(client: OpenBookingsClient) = client.noOne() // one-context
context(_: Raise<Status.NotFound>)
private suspend fun missingSecond(client: OpenBookingsClient) = client.noTwo() // second-context
private suspend fun missingAuth(client: BoundBookingsClient) = client.noZero() // auth-context
private val mixedUnbound = BoundBookings.client(HttpClient { Response(Status.NoContent) }).noZero // mixed-credentials

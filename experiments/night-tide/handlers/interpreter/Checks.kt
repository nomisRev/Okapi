package tickets

import arrow.core.raise.context.raise
import http.*

private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
private val wrongError = Interpreted.secure.server(auth) { _, _ -> raise(Status.BadRequest) } // error
private val wrongSuccess = Interpreted.secure.server(auth) { _, _ -> Status.Accepted } // success
private suspend fun missingContexts(client: InterpretedClient) = client.secure(1) // contexts
private val unbound = Interpreted.client(HttpClient { Response(Status.NoContent) }).secure // credentials
private val boundReference = Interpreted.secure.server(auth, ::confirmBooking) // reference

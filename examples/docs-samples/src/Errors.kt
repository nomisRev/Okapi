package samples.errors

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import kotlinx.serialization.Serializable

@Serializable
data class Declined(val reason: String)

val bearer = Security.bearer()
val declined = case(Status.Conflict, json<Declined>())

// --8<-- [start:independent-errors]
private val commonErrors = errors(Status.NotFound, declined)

object Reservations : Group() {
    private val authenticated = Endpoint.secured(bearer).errors(Status.Unauthorized)
    val release by authenticated.delete { "holds" / int("key") }
        .errors(commonErrors).errors(Status.Gone)
        .returns(Status.NoContent)
    val health by Endpoint.get("health").returns(Status.NoContent)
    val refresh by Endpoint.post("refresh").parameters { fixed(Unit) }.returns(Status.NoContent)
}

context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Status.Gone>)
suspend fun release(principal: String, key: Int): Status.NoContent {
    if (principal.isEmpty()) raise(Status.Unauthorized)
    when (key) {
        0 -> raise(Status.NotFound)
        2 -> raise(Declined("Already paid"))
        3 -> raise(Status.Gone)
    }
    return Status.NoContent
}

val authentication = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { token: String -> token }
val application = routes(
    Reservations.release.server(authentication) { principal, key -> release(principal, key) },
    Reservations.health.server { Status.NoContent },
    Reservations.refresh.server { _: Unit -> Status.NoContent },
)

fun releaseClient(http: HttpClient): suspend context(
    Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Status.Gone>,
) (Int) -> Status.NoContent = Reservations.release.client(http)
// --8<-- [end:independent-errors]

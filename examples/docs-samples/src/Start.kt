package samples.start

import arrow.core.raise.Raise
import arrow.fx.coroutines.resourceScope
import http.*
import http.Method.*
import http.netty.nettyClient
import http.netty.nettyServer
import kotlinx.serialization.Serializable

// The page docs/start.md shows the regions of this file, between `--8<-- [start:name]` and `--8<-- [end:name]`.

// --8<-- [start:describe]
@Serializable
data class User(val id: Int, val name: String)

val getUser = Endpoint(GET, "users" / Path.int("id"), ok(json<User>()))
// --8<-- [end:describe]

// --8<-- [start:serve]
val users = mapOf(1 to User(1, "Ada"), 2 to User(2, "Grace"))

val app: HttpHandler = routes([
    getUser.server { id -> users.getValue(id) },
])
// --8<-- [end:serve]

// --8<-- [start:call]
suspend fun inMemory(): User {
    val get: suspend (Int) -> User = getUser.client(HttpClient(app))
    return get(1)
}
// --8<-- [end:call]

// --8<-- [start:netty]
suspend fun overTheNetwork(): User = resourceScope {
    val server = nettyServer(app, host = "127.0.0.1")
    val http = nettyClient("http://127.0.0.1:${server.port}")
    getUser.client(http)(2)
}
// --8<-- [end:netty]

// --8<-- [start:errors]
@Cases
sealed interface UserError {
    @Serializable
    data class NotFound(val id: Int) : UserError
}

val userError = Cases.UserError(
    notFound = case(Status.NotFound, json()),
)

val findUser = Endpoint(GET, "users" / Path.int("id"), ok(json<User>()), userError)
// --8<-- [end:errors]

// --8<-- [start:raise]
val strict: HttpHandler = routes([
    findUser.server { id -> users[id] ?: raise(UserError.NotFound(id)) },
])
// --8<-- [end:raise]

// --8<-- [start:context]
context(_: HttpClient, _: Raise<UserError>)
suspend fun shout(id: Int): String = findUser(id).name.uppercase()
// --8<-- [end:context]

// --8<-- [start:fluent]
val health = Endpoint(GET, "health", case(Status.NoContent))
val fluentHealth = Endpoint.get("health").returns(Status.NoContent)

val lookup = Endpoint.post("users/lookup")
    .parameters { json<Int>() }
    .errors(userError)
    .returns(ok(json<User>()))
// --8<-- [end:fluent]

// --8<-- [start:groups]
class Users(root: String) : Group() {
    private val user = Path { root / int("id") }

    val find by Endpoint.get(user)
        .errors(userError)
        .returns(ok(json<User>()))

    val rename by Endpoint.post { user / "name" }
        .parameters { id -> Parts.Pair(id, text()) }
        .errors(userError)
        .returns(ok(json<User>()))
}

object Api : Group() {
    val users by Users("v1/users")
    val health by Endpoint.get("health").id("ping").returns(Status.NoContent)
}
// --8<-- [end:groups]

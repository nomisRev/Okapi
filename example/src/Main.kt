package example

import arrow.core.raise.Raise
import arrow.core.raise.either
import example.ApiError.Forbidden
import example.ApiError.Invalid
import example.ApiError.NotFound
import example.ApiError.Unauthorized
import example.Saved.Created
import example.Saved.Updated
import http.Content
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Method.PUT
import http.Request
import http.client
import http.decodeToString
import http.invoke
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.SigningKey
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.io.bytestring.ByteString

fun ApiError.show(): String = when (this) {
    is NotFound -> "not found: $what"
    is Invalid -> "invalid: $problems"
    Unauthorized -> "unauthorized"
    Forbidden -> "forbidden"
}

/** A function of an application: what it calls with is in its context, as is where an error goes, and its body is the calls. */
context(_: HttpClient, _: Raise<ApiError>)
suspend fun promote(id: Int): User = UserApi.rename(id to NewUser(UserApi.get(id).name.uppercase()))

suspend fun main() {
    // The issuer of the access tokens runs in this process, and the API reads its keys over HTTP like those of any issuer.
    val issuer = Issuer(SigningKey.generate(Algorithm.ES256, kid = "2026-12"))
    val server: HttpHandler = app(HttpClient(issuer.http))
    // A client of the server without a network between them. With one it is `nettyClient("https://…")`, and the rest is the same.
    val http = HttpClient(server)

    // A client is the endpoint read the other way: the same function type as the handler.
    val list: suspend (Page) -> List<User> = UserApi.list.client(http)
    val get: suspend Raise<ApiError>.(Int) -> User = UserApi.get.client(http)
    val save: suspend Raise<ApiError>.(SaveUser) -> Saved = UserApi.save.client(http)
    val rename = UserApi.rename.client(http)
    // A secured endpoint is the same function, and the client is told where its credential comes from.
    val delete = UserApi.delete.client(http) { "s3cret" }
    val me: suspend Raise<ApiError>.() -> User = UserApi.me.client(http) { "s3cret" }
    val purgeAs = { token: String -> purge.client(http) { token } }
    val tags = RepositoryApi.tags.client(http)
    val up: suspend () -> String = health.client(http)
    // A stream is a flow on this side too, and it is read in a block: when the block ends, the connection is given back.
    val export = UserApi.export.client(http)
    val avatar = UserApi.avatar.client(http)

    println(up())
    println(list(Page(size = 2)))
    println(either { get(9) }.mapLeft { it.show() })

    for (input in listOf(SaveUser(1, user = NewUser("Ada L.")), SaveUser(7, user = NewUser("Barbara")), SaveUser(1, "old", NewUser("x")))) {
        val text = either {
            when (val result = save(input)) {
                is Updated -> "updated ${result.user}"
                is Created -> "created ${result.user} at ${result.location}"
            }
        }.fold({ it.show() }, { it })
        println(text)
    }
    println(either { rename(2 to NewUser("Grace H.")) })
    println(either { delete(2) })
    println(either { delete(2) }.mapLeft { it.show() })
    println(tags(Tags(Owner("kotlin"), Repository("kotlinx.coroutines"))))
    println(either { me() })
    // A token with the scope of the endpoint, one without it, and a text that is not a token.
    val tokens = listOf(issuer.token("ci", "audit:read", "audit:write"), issuer.token("dashboard", "audit:read"), "nobody")
    for (token in tokens) println(either { purgeAs(token)(1) }.mapLeft { it.show() })
    println(export { users -> users.toList() })
    val kilobyte = ByteString(ByteArray(1024))
    println(either { avatar(1 to flowOf(kilobyte, kilobyte, kilobyte)) })
    println(either { avatar(9 to flowOf(kilobyte)) }.mapLeft { it.show() })

    println("--- with the client in the context")
    // The same calls without a function in between. The client was given the credential of `bearer` once, for every endpoint with it.
    context(http.with(bearer) { "s3cret" }) {
        println(health())
        println(either { promote(1) })
        println(either { promote(9) }.mapLeft { it.show() })
        println(either { UserApi.me() })
        println(UserApi.export { users -> users.toList().size })
    }

    println("--- on the wire")
    println(UserApi.save.encode(SaveUser(1, ifMatch = "Ada", user = NewUser("Ada"))))
    println(server(Request(PUT, listOf("users", "1"), body = Content("""{"name":"Ada"}"""))))
    println(server(Request(PUT, listOf("users", "8"), body = Content("""{"name":"Hedy"}"""))))
    println(server(Request(PUT, listOf("users", "8"), headers = ["If-Match" to "x"], body = Content("{}"))))
    println(server(Request(PUT, listOf("users", "8"), headers = ["Content-Type" to "text/xml"], body = Content("<user/>"))))
    println(server(Request(GET, listOf("users"), query = ["page" to "x", "size" to "y"])))
    println(server(Request(GET, listOf("users", "one"))))
    println(RepositoryApi.branches.encode(Branches("kotlin", "kotlinx.coroutines", prefix = "dev")))
    println(search.encode(Search("ada", Page(2))))
    println(events.encode(Events(7, levels = setOf(Level.Warning, Level.Error))))
    println(UserApi.delete.encode(2, "s3cret"))
    println(server(Request(GET, listOf("me"))))
    val exported = server(UserApi.export.encode(Unit))
    println(exported)
    print(exported.body.decodeToString())

    println("--- as documentation")
    listOf(UserApi.list, UserApi.get, UserApi.save, RepositoryApi.branches, events, UserApi.delete, purge, UserApi.export, UserApi.avatar, health).forEach { println(it.describe()) }
}

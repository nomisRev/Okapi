package example

import arrow.core.raise.ensure
import arrow.core.raise.withError
import example.ApiError.Forbidden
import example.ApiError.Invalid
import example.ApiError.NotFound
import example.ApiError.Unauthorized
import example.Saved.Created
import example.Saved.Updated
import http.Authentication
import http.HttpClient
import http.HttpHandler
import http.Route
import http.Status
import http.jwt.Jwks
import http.routes
import http.server
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.fold

class Admin(val name: String)

class Grant(val client: String, val scopes: Set<String>)

/** [issuer] is the HTTP client for the host of the issuer of the access tokens. */
fun app(issuer: HttpClient): HttpHandler = routes(appRoutes(issuer))

internal fun appRoutes(issuer: HttpClient): List<Route> {
    val db = sortedMapOf(1 to User(1, "Ada"), 2 to User(2, "Grace"), 3 to User(3, "Edsger"))
    val admins = mapOf("s3cret" to Admin("root"))
    // The keys of the issuer are asked for when the first token arrives, and again when a token names a key that is new.
    val access = Jwt.verifier<Access>(Jwks(issuer), issuers = [ISSUER], audiences = [AUDIENCE], type = "at+jwt")

    // How a credential is verified is written once for its scheme. A request without one never comes here: it is answered 401.
    val sessions = Authentication(bearer) { token -> admins[token] ?: raise(Unauthorized) }
    // The scopes of a token are compared with those of each endpoint by its route: a token without them is answered with a 403.
    val tokens = Authentication(oauth, granted = { grant -> grant.scopes }) { token ->
        // Why a token is refused is a `JwtProblem`. The API does not tell it to the sender of the token.
        val granted = withError({ _: JwtProblem -> Unauthorized }) { access.verify(token) }
        Grant(granted.sub, granted.scopes)
    }
    return [
        UserApi.list.server { page -> db.values.drop((page.number - 1) * page.size).take(page.size) },
        UserApi.get.server { id -> db[id] ?: raise(NotFound("user $id")) },
        UserApi.create.server { new ->
            ensure(new.name.isNotBlank()) { Invalid(["name is blank"]) }
            User(db.lastKey() + 1, new.name).also { db[it.id] = it }
        },
        UserApi.save.server { [id, ifMatch, user] ->
            val current = db[id]
            ensure(ifMatch == null || ifMatch == current?.name) { Invalid(["stale: $ifMatch"]) }
            val next = User(id, user.name).also { db[id] = it }
            if (current == null) Created(next, location = "/users/$id") else Updated(next)
        },
        UserApi.rename.server { [id, new] ->
            val current = db[id] ?: raise(NotFound("user $id"))
            current.copy(name = new.name).also { db[id] = it }
        },
        UserApi.delete.server(sessions) { _, id ->
            db.remove(id) ?: raise(NotFound("user $id"))
            Status.NoContent
        },
        UserApi.me.server(sessions) { admin -> User(0, admin.name) },
        UserApi.export.server { db.values.toList().asFlow() },
        UserApi.avatar.server { [id, bytes] ->
            // An error is raised before the stream is read: after it there is nothing to answer it with.
            ensure(id in db) { NotFound("user $id") }
            bytes.fold(0L) { size, chunk -> size + chunk.size }
        },
        purge.server(tokens) { grant, id -> if (id in db) grant.scopes.size else raise(NotFound("user $id")) },
        RepositoryApi.branches.server { [_, name, prefix] -> ["main", "develop"].filter { it.startsWith(prefix) }.map { "$name:$it" } },
        RepositoryApi.tags.server { [owner, name] -> ["${owner.value}/${name.value}@1.0"] },
        search.server { [text, page] -> db.values.filter { text in it.name.lowercase() }.take(page.size) },
        health.server { "up" },
    ]
}

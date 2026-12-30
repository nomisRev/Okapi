package writes

import http.*
import http.cache.*
import http.cache.experiment.write.*
import products.*

private val failures = Cases.RenameError(
    required = case(Status.PreconditionRequired),
    invalid = case(Status.BadRequest),
    mismatch = case(Status.PreconditionFailed),
).malformed { problems ->
    if (problems.all { it.status == Status.PreconditionRequired }) RenameError.Required
    else RenameError.Invalid
}

val change = Endpoint(Method.PUT, "products" / Path.long("id"), ok(json<Product>()), failures) { id ->
    Parts.Change(id, ifMatch(), json(), ifNoneMatch())
}

fun interface Changes {
    // Invoke accepts while holding the row lock and commit only if it returns true.
    suspend fun rename(id: Long, name: String, accepts: (Int) -> Boolean): UpdateProduct
}

fun changeRoute(store: Changes) = change.server { input ->
    val result = store.rename(input.id, input.body.name) { version ->
        val current = Validators(EntityTag.strong("v$version"))
        // RFC 9110, 13.2.2. If-Match supersedes If-Unmodified-Since on this required path.
        input.expected.matches(current) && input.excluded?.weaklyMatches(current) != true
    }
    when (result) {
        is UpdateProduct.Updated -> result.product
        UpdateProduct.VersionMismatch -> raise(RenameError.Mismatch)
    }
}

package fixed

import aggregate.Store
import arrow.core.raise.Raise
import http.*
import http.cache.Validators
import http.cache.experiment.write.*
import products.Product
import products.NewProduct
import products.RenameError
import products.UpdateProduct

// The header names and requiredness are wired once. Callers supply only the values.
fun requiredMatch() = Parts.RequiredMatch(
    ifMatch = ifMatch(),
    ifNoneMatch = ifNoneMatch().optional(),
)

fun writeConditions() = WriteConditionsPart()

// Prototype the modifier without making it available on arbitrary request parts.
class WriteConditionsPart internal constructor() : Part<WriteConditions, InRequest> by Parts.WriteConditions(
    ifMatch = ifMatch().optional(),
    ifNoneMatch = ifNoneMatch().optional(),
    ifUnmodifiedSince = ifUnmodifiedSince(),
) {
    fun requireIfMatch() = requiredMatch()
}

private val failures = Cases.RenameError(
    required = case(Status.PreconditionRequired),
    invalid = case(Status.BadRequest),
    mismatch = case(Status.PreconditionFailed),
)
private val path = "products" / Path.long("id")

val required = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.Rename(id, requiredMatch(), json())
}

val modified = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.Rename(id, writeConditions().requireIfMatch(), json())
}

val optional = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.Edit(id, writeConditions(), json())
}

fun requiredRoute(store: Store) = required.server { input ->
    rename(store, input.id, input.body, input.conditions::allowsWrite)
}

// Product editor policy only. The normal If-Match part accepts lists and wildcards.
fun singleRevisionRoute(store: Store) = required.server { input ->
    val ambiguous = input.conditions.ifMatch.foldStrong(
        onAny = { true },
        onStrongTags = { tags -> tags.any { it != tags.first() } },
    )
    if (ambiguous) raise(RenameError.Invalid)
    // Zero strong candidates still fail the ordinary comparison with 412.
    rename(store, input.id, input.body, input.conditions::allowsWrite)
}

fun optionalRoute(store: Store) = optional.server { input ->
    rename(store, input.id, input.body, input.conditions::allowsWrite)
}

private suspend fun Raise<RenameError>.rename(
    store: Store,
    id: Long,
    body: NewProduct,
    accepts: (Validators?) -> Boolean,
): Product = when (val result = store.rename(id, body.name, accepts)) {
    is UpdateProduct.Updated -> result.product
    UpdateProduct.VersionMismatch -> raise(RenameError.Mismatch)
}

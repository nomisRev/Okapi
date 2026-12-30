package aggregate

import arrow.core.raise.Raise
import http.*
import http.cache.*
import http.cache.experiment.aggregate.*
import http.cache.experiment.write.ifMatch
import products.*

private val failures = Cases.RenameError(
    required = case(Status.PreconditionRequired),
    invalid = case(Status.BadRequest),
    mismatch = case(Status.PreconditionFailed),
)
private val path = "products" / Path.long("id")

val required = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.RequiredEdit(id, conditions(ifMatch = ifMatch()), json())
}

val optional = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.OptionalEdit(id, conditions(ifMatch = ifMatch().optional()), json())
}

fun interface Store {
    // Supply validators for the selected representation under the same lock as the write.
    suspend fun rename(id: Long, name: String, accepts: (Validators?) -> Boolean): UpdateProduct
}

fun requiredRoute(store: Store) = required.server { input ->
    rename(store, input.id, input.body, input.conditions)
}

fun optionalRoute(store: Store) = optional.server { input ->
    rename(store, input.id, input.body, input.conditions)
}

private suspend fun Raise<RenameError>.rename(
    store: Store,
    id: Long,
    body: NewProduct,
    conditions: WriteConditions<EntityTags?>,
): Product = when (val result = store.rename(id, body.name, conditions::allowsWrite)) {
    is UpdateProduct.Updated -> result.product
    UpdateProduct.VersionMismatch -> raise(RenameError.Mismatch)
}

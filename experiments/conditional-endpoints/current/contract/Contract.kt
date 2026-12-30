package current.contract

import arrow.core.raise.context.raise
import fixed.Edit
import fixed.Rename
import fixed.requiredMatch
import fixed.writeConditions
import http.*
import http.cache.Validators
import products.NewProduct
import products.Product

// Independent types let callers recover each failure even though the wire format is always text.
data class InvalidRequest(val message: String)
data class LargeRequest(val message: String)
data class UnsupportedMedia(val message: String)
data class MatchRequired(val message: String)

// The default request decoder already selects these statuses and emits UTF-8 text.
// A single .malformed callback would take over every decoding failure.
private val failures = errors(
    case(Status.BadRequest, text()).transform(::InvalidRequest, InvalidRequest::message),
    case(Status.ContentTooLarge, text()).transform(::LargeRequest, LargeRequest::message),
    case(Status.UnsupportedMediaType, text()).transform(::UnsupportedMedia, UnsupportedMedia::message),
    Status.PreconditionFailed,
)

// RFC 6585, 3. Only this operation requires a precondition. Its response explains how to retry.
private val missingMatch = case(Status.PreconditionRequired, text())
    .transform(::MatchRequired, MatchRequired::message)
    .description("Supply the current strong ETag in If-Match and retry.")

private val put = Endpoint.put { "products" / long("id") }
private val body = json<NewProduct>().limit(128)

val required = put
    .parameters { id -> Parts.Rename(id, requiredMatch(), body) }
    .errors(failures)
    .errors(missingMatch)
    .returns(ok(json<Product>()))

val optional = put
    .parameters { id -> Parts.Edit(id, writeConditions(), body) }
    .errors(failures)
    .returns(ok(json<Product>()))

fun interface Store {
    // The sample product exists. Check the current validators under the same lock as the update.
    // Return null only for a failed precondition.
    suspend fun rename(id: Long, name: String, accepts: (Validators?) -> Boolean): Product?
}

fun requiredRoute(store: Store) = required.server { input ->
    store.rename(input.id, input.body.name, input.conditions::allowsWrite)
        ?: raise(Status.PreconditionFailed)
}

fun optionalRoute(store: Store) = optional.server { input ->
    store.rename(input.id, input.body.name, input.conditions::allowsWrite)
        ?: raise(Status.PreconditionFailed)
}

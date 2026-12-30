package individual

import http.*
import http.cache.*
import http.cache.experiment.write.*
import kotlin.time.Instant
import products.*

// Same PUT as writes.change. This policy allows unconditional edits.
val edit = Endpoint(
    Method.PUT, "products" / Path.long("id"), ok(json<Product>()),
    Cases.RenameError(
        required = case(Status.PreconditionRequired),
        invalid = case(Status.BadRequest),
        mismatch = case(Status.PreconditionFailed),
    ),
) { id ->
    Parts.Edit(
        id = id,
        body = json(),
        expected = ifMatch().optional(),
        excluded = ifNoneMatch().optional(),
        unmodifiedSince = ifUnmodifiedSince(),
    )
}

fun interface DatedChanges {
    // Test the predicate and commit the update on the same locked row.
    suspend fun rename(id: Long, name: String, accepts: (Int, Instant?) -> Boolean): UpdateProduct
}

fun editRoute(store: DatedChanges) = edit.server { input ->
    val conditions = Conditions(
        ifMatch = input.expected,
        ifNoneMatch = input.excluded,
        ifUnmodifiedSince = input.unmodifiedSince,
    )
    val result = store.rename(input.id, input.body.name) { version, modified ->
        conditions.allowsWrite(Validators(EntityTag.strong("v$version"), modified))
    }
    when (result) {
        is UpdateProduct.Updated -> result.product
        UpdateProduct.VersionMismatch -> raise(RenameError.Mismatch)
    }
}

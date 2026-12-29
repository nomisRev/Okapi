package products

import arrow.core.raise.Raise
import http.*
import http.cache.*
import http.cache.experiment.direct.conditional
import kotlin.time.Duration.Companion.seconds

private val productPath = "products" / Path.long("id")
private val notFound = case(Status.NotFound).transform({ Missing }, { })

val getProduct = Endpoint(Method.GET, productPath, ok(json<Product>()), notFound).conditional()

val renameProduct = Endpoint(
    Method.PUT, productPath, ok(json<Product>()),
    Cases.RenameError(
        required = case(Status.PreconditionRequired),
        invalid = case(Status.BadRequest),
        mismatch = case(Status.PreconditionFailed),
    ),
) { id ->
    Parts.Rename(id, Header.string("If-Match").optional(), json())
}

interface Products {
    suspend fun find(id: Long): Product?
    suspend fun rename(id: Long, name: String, expected: Int): UpdateProduct
}

sealed interface UpdateProduct {
    data class Updated(val product: Product) : UpdateProduct
    data object VersionMismatch : UpdateProduct
}

// Slides 102–104. A single JSON representation, with a new version on every change.
fun readRoute(products: Products) = getProduct.server { [id, conditions] ->
    val product = products.find(id) ?: raise(Missing)
    val fields = CacheMetadata(
        validators = Validators(EntityTag.strong("v${product.version}")),
        control = CacheControl.maxAge(60.seconds),
    )
    conditions.respond(fields) { product }
}

// Slides 105–107. The store compares the old version while it writes the new one.
fun renameRoute(products: Products) = renameProduct.server { input ->
    val expected = expectedVersion(input.ifMatch)
    when (val result = products.rename(input.id, input.body.name, expected)) {
        is UpdateProduct.Updated -> result.product
        UpdateProduct.VersionMismatch -> raise(RenameError.Mismatch)
    }
}

// This example accepts a single version tag. Lists and * are outside its input format.
private fun Raise<RenameError>.expectedVersion(field: String?): Int {
    if (field == null) raise(RenameError.Required) // RFC 6585, 3
    val tag = EntityTag.parse(field.trim()) ?: raise(RenameError.Invalid)
    val version = tag.revision.removePrefix("v").toIntOrNull() ?: raise(RenameError.Mismatch)
    // RFC 9110, 13.1.1. A weak tag or a different opaque spelling cannot match.
    if (!tag.stronglyMatches(EntityTag.strong("v$version"))) raise(RenameError.Mismatch)
    return version
}

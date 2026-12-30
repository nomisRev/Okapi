package versioned

import comparison.*
import http.*
import http.cache.*
import kotlin.time.Duration.Companion.seconds
import products.*

// Eager model. The adapter returns the ordinary handler type.
fun adapted(products: Products) = getProduct.server(
    versioned(metadata = { _, product ->
        CacheMetadata(Validators(EntityTag.strong("v${product.version}")), CacheControl.maxAge(60.seconds))
    }) { id -> products.find(id) ?: raise(Missing) }
)

// Application supplies a stable version and policy. Kotlin infers Long for id.
fun automatic(products: Products) = getProduct.versionedServer { id ->
    val product = products.find(id) ?: raise(Missing)
    versioned(
        etag = EntityTag.strong("v${product.version}"),
        cacheControl = CacheControl.maxAge(60.seconds),
    ) { product }
}

// Ordinary server has full control over the decision. No wrapper or custom receiver.
fun explicit(products: Products, observe: (Decision) -> Unit) =
    getProduct.server { [id, conditions] ->
        val product = products.find(id) ?: raise(Missing)
        val fields = CacheMetadata(
            Validators(EntityTag.strong("v${product.version}")),
            CacheControl.maxAge(60.seconds),
        )
        when (conditions.evaluate(fields.validators).also(observe)) {
            Decision.Proceed -> Conditional.Found(product, fields)
            Decision.NotModified -> Conditional.NotModified(fields)
            Decision.PreconditionFailed -> Conditional.PreconditionFailed
        }
    }

// The same helper accepts the full metadata while the read transaction is open.
fun scoped(store: Store) = direct.versionedServer { input ->
    store.transaction(input) { row ->
        versioned(CacheMetadata(Validators(row.etag), lifetime, vary)) { row.render() }
    }
}

fun negotiated(store: Store) = direct.versionedServer(unacceptable = Failure.Unacceptable) { input ->
    store.transaction(input) { row ->
        versioned(CacheMetadata(Validators(row.etag), lifetime, vary)) { row.render() }
    }
}

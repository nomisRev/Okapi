# Read a product and rename the version you saw

Run the Netty client, server and H2 example from the repository root.

```sh
python3 -B experiments/conditional-endpoints/run.py --products
```

[Models.kt](Models.kt) declares the inputs and errors. [ProductRoutes.kt](ProductRoutes.kt)
shares the two endpoint values between client and server. The database and
[tests](ProductTest.kt) run on the JVM. The runner stages the same pinned
library and experimental extensions as the [catalogue](../README.md).

## GET /products/1

[Slide 102](https://nomisrev.github.io/intro-to-ktor-session/#/102) sets both
an ETag and a one-minute cache policy. [Slide 103](https://nomisrev.github.io/intro-to-ktor-session/#/103)
uses Ktor's ConditionalHeaders plugin. Here the endpoint declares the
additional responses and the handler decides when to compare validators.

```kotlin
val getProduct = Endpoint(Method.GET, productPath, ok(json<Product>()), notFound).conditional()

fun readRoute(products: Products) = getProduct.server { [id, conditions] ->
    val product = products.find(id) ?: raise(Missing)
    val fields = CacheMetadata(
        validators = Validators(EntityTag.strong("v${product.version}")),
        control = CacheControl.maxAge(60.seconds),
    )
    conditions.respond(fields) { product }
}
```

Kotlin infers `Endpoint<ReadRequest<Long>, Missing, Conditional<Product>>`.
The ordinary handler receives one request unpacked into `Long` and
`Conditions`. Its last expression has type `Conditional<Product>`.

[Slide 104](https://nomisrev.github.io/intro-to-ktor-session/#/104) is the
important cost check. The first request returns Keyboard and the strong
tag `"v1"`. The second sends that validator and receives a bodyless 304.
Both execute SELECT. The test deliberately uses a client without a cache.
A fresh local cache hit would avoid the second request entirely.

This fixture serves one stable JSON encoding. Every change increments the
row version. A production strong tag must distinguish changes in the bytes,
including changes in encoding or serialization.

## PUT /products/1

[Slide 105](https://nomisrev.github.io/intro-to-ktor-session/#/105) shows the
failure that occurs when a response hook evaluates If-Match against the
already updated row. A 412 at that point cannot undo the mutation.
[Slide 106](https://nomisrev.github.io/intro-to-ktor-session/#/106) puts the
comparison directly in the [database operation](Database.kt).

```sql
UPDATE products SET name = ?, version = version + 1
WHERE id = ? AND version = ?
```

[Slide 107](https://nomisrev.github.io/intro-to-ktor-session/#/107) maps the
outcome to HTTP. Here the endpoint infers `Endpoint<Rename, RenameError, Product>`.
The optional header lets the handler raise a typed 428 for an absent
precondition. A successful response contains the updated product.

```kotlin
fun renameRoute(products: Products) = renameProduct.server { input ->
    val expected = expectedVersion(input.ifMatch)
    when (val result = products.rename(input.id, input.body.name, expected)) {
        is UpdateProduct.Updated -> result.product
        UpdateProduct.VersionMismatch -> raise(RenameError.Mismatch)
    }
}
```

| Request | Status | Stored product after the request |
| --- | --- | --- |
| Rename with `"v1"` | 200 | Mechanical keyboard, version 2 |
| Rename with stale `"v1"` | 412 | Mechanical keyboard, version 2 |
| Read again with If-None-Match `"v1"` | 200 | Mechanical keyboard, version 2 |
| Rename with `"v2"` | 200 | Split keyboard, version 3 |

The concurrency test runs two requests with `"v1"` on separate database
connections. Only one can change the row. The final row must equal the
winning response and its version must be 2.

This mirrors the slides' single-version input. It deliberately accepts only
one entity tag. The application rejects unsupported lists and `*` with 400.
Both are valid forms in [general HTTP If-Match](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1).
A weak tag and a different opaque spelling such as `"v01"` fail strong
comparison with 412. A missing header results in [428](https://www.rfc-editor.org/rfc/rfc6585#section-3).
The UPDATE treats zero rows as a failed match, including an absent row.
There is no general conditional PUT helper in this example.

## Where the other handler comes in

The [flower shop](../walkthrough/FlowerShop.kt) also tries gzip negotiation.
That local overload requires an application error to raise for 406. Its
`negotiation.select(fields)` runs before validation. Its handler returns
`Reply<Catalogue>` to carry the outcome and the selected encoder together.
Neither the product GET nor the atomic PUT uses that overload.

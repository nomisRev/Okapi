# Which part of a versioned GET should be automatic?

[ReadExamples.kt](ReadExamples.kt) serves the same
`Endpoint<ReadRequest<Long>, Missing, Conditional<Product>>` in four ways.
All four preserve the endpoint object, use the same typed client, perform a
lookup for each transmitted GET and return the same outcomes. The application
still chooses what changes its validator and how long a response is fresh.

## Existing control

[The product handler](../products/ProductRoutes.kt) already automates conditional
outcomes. The handler decides where evaluation occurs, including the point
at which access, lookup and representation selection have finished.

```kotlin
getProduct.server { [id, conditions] ->
    val product = products.find(id) ?: raise(Missing)
    val fields = CacheMetadata(
        Validators(EntityTag.strong("v${product.version}")),
        CacheControl.maxAge(60.seconds),
    )
    conditions.respond(fields) { product }
}
```

`Conditions.respond(metadata, render): Conditional<A>` evaluates the validators
and runs the inline renderer only on Proceed. `Conditions.evaluate(validators):
Decision` gives the handler each branch. The [explicit example](ReadExamples.kt)
records a decision even when no product is sent. The cost of evaluating by
hand is mapping every branch back to a declared outcome.

## Automatic mode for an already materialized product

```kotlin
getProduct.server(
    versioned(metadata = { _, product ->
        CacheMetadata(Validators(EntityTag.strong("v${product.version}")), CacheControl.maxAge(60.seconds))
    }) { id -> products.find(id) ?: raise(Missing) }
)
```

The [function adapter](Versioned.kt) converts an ordinary business function
into exactly the function expected by the existing server.

```kotlin
fun <I, E, A> versioned(
    metadata: (I, A) -> CacheMetadata,
    load: suspend Raise<E>.(I) -> A,
): suspend Raise<E>.(ReadRequest<I>) -> Conditional<A>
```

Kotlin infers `Long`, `Missing` and `Product` at this call site. The metadata
function sees the input as well as the value, so a language-specific catalogue
can include that language in its tag and declare Vary. The benefit is
reusing a complete load function and policy. A 304 saves serialization and
transfer, but creating the value has already happened. This adapter assumes
the supplied metadata describes the final representation.

## Automatic mode for a scoped read

```kotlin
getProduct.versionedServer { id ->
    val product = products.find(id) ?: raise(Missing)
    versioned(
        etag = EntityTag.strong("v${product.version}"),
        cacheControl = CacheControl.maxAge(60.seconds),
    ) { product }
}
```

The receiver delegates to `Raise<E>` and supplies `versioned(metadata, render)`.
The shorter tag and policy overload constructs metadata. The receiver's
type is `VersionScope<E, A, R>`, with `R` fixed by the interpreter.

| Interpreter | Receiver function argument | Handler result |
| --- | --- | --- |
| `versionedServer { … }` | `I` | `Conditional<A>` |
| `versionedServer(unacceptable = error) { … }` | `I` | `Reply<A>` |

Both return the existing `Route`. The latter delegates to the
[single-selection gzip interpreter](../direct/overlay/Direct.kt). It requires
a declared 406 and checks that mapping at run time. Use the original
`responding` with `negotiation.select(fields)` for control over the selected
variant. Adding ordinary compression after a decision can let 304 hide a
406 or validate a gzip body against a strong identity tag.

The benefit shows up when metadata is available before materializing the
response. `versioned` awaits the render inside the transaction.

```kotlin
direct.versionedServer { input ->
    store.transaction(input) { row ->
        versioned(CacheMetadata(Validators(row.etag), lifetime, vary)) { row.render() }
    }
}
```

[Tests](VersionedTest.kt) measure one render on a matching wildcard for the
eager adapter and zero for the scoped one. A deferred callback passes the hit
and fails on the miss with a closed transaction. The new helper still
cannot guarantee access checks happen before the call, prevent an escaped
scope or keep a [streaming cursor](../streaming/README.md) open until collection.

## Why a separate interpreter?

The [overload](Overload.kt.txt) and [call sites](OverloadClient.kt.txt) are
a negative compiler probe. With both extensions imported, Kotlin 2.5.0
reports `Overload resolution ambiguity between candidates` for both
`getProduct.server { id -> … }` and `getProduct.server { [id, conditions] -> … }`.
The two candidates accept a single lambda. The original handler takes the
whole request on a Raise receiver. The proposed handler takes the domain
input on a VersionScope receiver. The new name keeps existing calls working.

I would start with `conditions.respond` and
`conditions.evaluate`. The adapter adds reuse for existing loaders. The
scoped interpreter mostly changes the spelling of an existing capability
and adds a second receiver API. Keep the explicit negotiation path for
cases where the coding must be selected before the decision.

Run `python3 -B experiments/conditional-endpoints/run.py --wasm --check-overload`.
The [staging helper](stage.py) adds the two intentionally ambiguous files
after the normal suites, then checks the compiler messages.

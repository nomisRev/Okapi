# Read a product, then edit the version you saw

**Recommendation for discussion.** Keep one endpoint value for each operation. Use the existing `Conditions.respond` for the common read and `evaluate` when the handler needs the branch. Prototype a required typed write header separately from the decision to enforce it in storage. The new `versioned` adapter earns its place only if we often reuse complete loaders. I would keep the scoped interpreter out of the public API for now.

Start with [the read handlers](versioned/ReadExamples.kt), [the write endpoint](ifmatch/ChangeRoute.kt) or [the framework comparison with signatures](frameworks.md). Everything below runs in a disposable copy. The production library already has [Conditions and Conditional](../../http/src/Conditional.kt). The endpoint transformation, special clients, new handlers and write parts are experiments.

## Follow one edit

The [integration test](test/VersionedWriteTest.kt) runs the same client code against three server implementations. Each uses one product, one JSON representation and a new strong tag each time its bytes change. The read and write are two operations on the same URI.

```kotlin
val http = HttpClient(routes(readRoute(store), changeRoute(store))).with(cache())
val inspect = getProduct.client(http)
val read = getProduct.valueClient(http)
val rename = change.client(http)
```

| Inferred binding | Type | Why use it? |
| --- | --- | --- |
| `getProduct` | `Endpoint<ReadRequest<Long>, Missing, Conditional<Product>>` | One GET describes inputs and outcomes for server, clients and documentation. |
| `inspect` | `suspend Raise<Missing>.(ReadRequest<Long>) -> Conditional<Product>` | The editor needs the metadata and the value. |
| `read` | `suspend Raise<Missing>.(Long) -> Product` | A list view only needs the product. |
| `rename` | `suspend Raise<RenameError>.(Change) -> Product` | A write carries the exact tag the editor saw. A mismatch is a declared error. |

Here is the successful path from the test. `either` and assertions observe the result in test code. An editor would handle missing, unavailable tags and conflicts explicitly.

```kotlin
val first = assertIs<Conditional.Found<Product>>(either { inspect(ReadRequest(id)) }.getOrNull())
val tag = assertNotNull(first.metadata.validators.tag)
assertFalse(tag.weak)
val edit = Change(id, IfMatch(tag), NewProduct("Split keyboard"))
val updated = either { rename(edit) }.getOrNull()
```

1. GET returns the product with `"v1"`. A value read during the next 60 seconds can use the fresh cache entry. The test counts one lookup.
2. PUT with `If-Match: "v1"` updates the product to version 2. Success invalidates the cached GET. The next read fetches version 2.
3. Replaying the edit with `"v1"` raises `RenameError.Mismatch` (412). Both the stored product and the fresh version 2 cache entry survive. Reload and resolve the conflict before retrying.
4. Substituting `IfMatch.Any` lets both edits succeed. The second can overwrite the first. If the business rule requires proof of a specific revision, require an explicit strong candidate and define how to reject a wildcard.

This test uses an in-process router and a mutex. The [JVM tests](ifmatch/LockedChangeTest.kt) additionally race real Netty requests against H2 and exercise a single SQL update. See [the complete header cases](ifmatch/README.md).

## Which read abstraction pays for itself?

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

Here `id` is a `Long`, `conditions` is `Conditions` and the last expression has type `Conditional<Product>`. The handler chooses when to check. The library decides which HTTP result follows. Where building the value is expensive, move that work into the lambda and obtain the validator from the same snapshot.

| API | Why it exists and what it composes with | Recommendation |
| --- | --- | --- |
| [`.conditional()`](direct/overlay/Direct.kt) | Adds a `ReadRequest<I>` and the three conditional outcomes to a plain endpoint. Ordinary `server` and `client` still work. | Keep exploring this transformation. |
| `Validators`, `CacheMetadata` | Validators identify the selected representation by tag or date. Metadata carries validators and response fields such as freshness policy and Vary, including on 304. | Keep freshness separate from comparison. |
| `Conditions.evaluate(validators)` | Orders the preconditions. A handler can record a decision, then map each branch to its response. | Use for fine control. |
| `Conditions.respond(fields) { … }` | Maps that same decision to 200, 304 or 412. Only a 200 invokes the renderer. | Default. This already supplies the automatic behavior. |
| [`server(versioned(metadata, load))`](versioned/README.md) | Adapts a reusable loader and a policy over input and value to an ordinary handler. Materializes the value even on 304. | Optional helper when the loader already pays this cost. |
| `versionedServer { … }` and `VersionScope` | Hide conditions, delegate `Raise` and await rendering in the caller's scope. | Defer. The existing inline helper can skip the same work. The extra receiver cannot enforce resource lifetimes. |
| [`responding(unacceptable = …)`](direct/README.md), `select`, `Reply<A>` | Select coding before evaluating. The error value says which declared error to raise for 406. The server result carries the chosen encoder through to serialization. Clients never receive `Reply`. | Keep specialized. A plain product GET needs none of these. |
| `conditionalClient`, `valueClient`, `with(cache())` | The first only unpacks `ReadRequest`. The second projects a value and rejects an unexpected 304 or 412. The cache owns reuse and merging a 304 with a stored body. | Prefer `client` for explicit conditions. Keep the value projection independent of cache installation. |

[Four handlers](versioned/VersionedTest.kt) agree on the wire. The performance difference is visible when only a revision is cheap to obtain. The eager adapter renders once on a matching wildcard, the scoped version zero times. Deferring a callback until the transaction closes fails on a miss. Suspending inside a transaction still does not keep a cursor alive while a [stream](streaming/README.md) is consumed later.

## Independent review and remaining decisions

The independent review challenged the need for another handler family. We checked two concrete objections.

* **Source compatibility.** The [compiler probe](versioned/OverloadClient.kt.txt) breaks both the new and the existing lambda when both `server` overloads are visible. A distinct name compiles. It still adds a second set of decisions for [secured handlers](secured/README.md), streams and negotiation. Those integrations have separate experiments. They were not verified with every new overload.
* **Control at the storage boundary.** A boolean comparison alone forces storage to load the version first. The [write part](ifmatch/IfMatch.kt) therefore exposes both `matches` for a locked snapshot and `fold` for translating strong candidates into a bound SQL predicate. The single-statement example covers If-Match alone. The route checks both tag fields while holding the lock. A positive If-Match can still be vetoed by If-None-Match.

The strongest case for a new API is the typed part. It can round-trip tags and express presence in the input type. A header codec cannot guarantee atomicity. Before publishing, settle these choices.

* **One tag representation or two?** Share the parser and represent absence, wildcard and zero candidates distinctly. Keep a field-specific wrapper only if it prevents picking the wrong comparison. The prototype exposes a parsed list internally in the staged checkout.
* **Who requires a condition?** `ifMatch()` plus this route's error mapping gives 428 on absence. `ifMatch().optional()` lets the application apply authorization and existence policy first. Malformed present input still fails decoding. The sample groups unrelated decoding failures into 400. A production error contract should preserve body size and media-type errors.
* **What does a version cover?** A database revision is a strong tag only if it tracks all changes to the selected bytes, including representation format. A weak tag cannot satisfy If-Match. For negotiated variants, establish which strong tag the write accepts. The example uses a single representation.
* **What would an unconditional request do?** This store treats a missing row as a failed match. An update-only API that would return 404 independently of preconditions should preserve that result. See [RFC 9110 §13.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2) and [§8.8.3.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8.3.3).

## Reproduce

Run `python3 -B experiments/conditional-endpoints/run.py --wasm --check-overload` at the repository root. The [runner](run.py) pins the base revision, stages the experiment, runs JVM and browser WasmJS tests, then verifies the two expected ambiguity diagnostics in a separate compilation. Without `--check-overload` the negative example stays out of the build.

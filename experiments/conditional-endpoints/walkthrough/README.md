# A flower shop from Kotlin to HTTP and back

Run from the repository root with Git history for the [pinned experiment](../run.py).

```sh
python3 -B experiments/conditional-endpoints/run.py --walkthrough
```

This runs two JVM tests. Each service starts a real Netty server on a loopback
port and an H2 database. The Netty client makes typed calls. A clock shared
by the origin and the client advances 61 seconds without sleeping. The server
prints the incoming precondition, status, SQL lookup count, render count and
outgoing tag for each step. A local hit has no server exchange.

Read [FlowerShop.kt](FlowerShop.kt) as application code. The optional
[InferredTypes.kt](InferredTypes.kt) checks the types separately during compilation.
The checks take values after inference and use an invariant type parameter.
No explicit type in that file is needed to compile the application.

## 1. One contract

[Selection and Catalogue](../inputs/src/Inputs.kt) are the domain types.
The [two errors](../src/Catalogue.kt) represent a missing shop or an unacceptable
content coding. KSP generates the input constructor from Selection.

```kotlin
val getCatalogue = Endpoint(
    Method.GET, "catalogues" / Path.string("shop"), ok(json<Catalogue>()), failures,
) { shop ->
    Parts.Selection(shop, Header.string("Accept-Language").default("en"))
}

val catalogue = getCatalogue.conditional()
```

| Binding | Kotlin infers |
| --- | --- |
| `getCatalogue` | `Endpoint<Selection, Failure, Catalogue>` |
| `catalogue` | `Endpoint<ReadRequest<Selection>, Failure, Conditional<Catalogue>>` |

The explicit `Catalogue` in `json<Catalogue>()` chooses the serializer.
The failure cases and the generated input constructor supply the other type
information. Only `catalogue` is mounted. There is one GET.

## 2. Choose a server

The ordinary `server` gives the handler a single request. Square brackets
unpack it into `input` of type `Selection` and `conditions` of type `Conditions`.

```kotlin
catalogue.server { [input, conditions] ->
    db.lookup(input) { row ->
        conditions.respond(row.metadata(clock)) { row.render() }
    }
}
```

For a service offering gzip, selection must precede validation. The extra
argument names the application's 406 case. The [local overload](ServerOverload.kt)
delegates to the earlier `responding`. Both names run in this example.
The ordinary handler always serves the identity representation.

```kotlin
catalogue.server(unacceptable = Failure.Unacceptable) { input, negotiation ->
    db.lookup(input) { row ->
        val fields = row.metadata(clock)
        val selected = negotiation.select(fields)
        val reply = selected.respond { row.render() }
        reply
    }
}
```

| Expression | Kotlin infers | When it matters |
| --- | --- | --- |
| Handler receiver | `Raise<Failure>` | The lookup can raise Missing before evaluating a wildcard. |
| `input`, `negotiation` | `Selection`, `Responder` | `negotiation.conditions` keeps the original request available. |
| `row` | `FlowerRow` | The result set stays open inside this callback. |
| `fields` | `CacheMetadata` | The row supplies a weak tag for shop, language and revision. |
| `selected` | `Selected` | Inspect its decision, coding and effective metadata here, including on 304. |
| `row.render()` | `Catalogue` | Read the product and build the value only on Proceed. |
| `reply` | `Reply<Catalogue>` | Keep the negotiated encoder paired with the outcome. |
| Either `server` call | `Route` | The same endpoint is the operation in all three runs. |

The [shorthand](FlowerShop.kt) calls the same object as a function. The
[route](../direct/overlay/Direct.kt#L84) takes the encoder from `reply.coding`
and passes `reply.result` to the endpoint for encoding. Only a 200 can use
that encoder. The client sees `Conditional<Catalogue>` or the projected value.
The 406 mapping is checked at run time when building the route. Kotlin can
tell that `Failure.Missing` belongs to the right enum but cannot tell it maps
to 404 instead of 406.

[Flowers.kt](Flowers.kt) runs blocking JDBC operations on Dispatchers.IO.
A single SELECT reads the revision and product columns. On 304 the lookup
still happens. What we skip is calling `getString("product")`, constructing
the catalogue and encoding JSON. The counter measures renders, not disk I/O.
A streaming body would need [a separate resource lifetime](../streaming/README.md).

## 3. Call it

```kotlin
val shared = http.with(cache(clock = clock))
val read = catalogue.valueClient(shared)
val inspect = catalogue.client(shared)
val validate = catalogue.conditionalClient(shared)
```

All three infer suspending extension functions on `Raise<Failure>`.

| Binding | Argument types | Result type |
| --- | --- | --- |
| `read` | `Selection` | `Catalogue` |
| `inspect` | `ReadRequest<Selection>` | `Conditional<Catalogue>` |
| `validate` | `Selection, Conditions` | `Conditional<Catalogue>` |

In [FlowerShopTest.kt](FlowerShopTest.kt), `val (read, inspect, validate) = reader`
binds the functions by property name. The calls run inside `recover` or
`either`. With this compiler, `reader.validate(shop, condition)` failed
receiver resolution inside `recover`. The local `validate(shop, condition)`
works. This is worth considering when choosing the client API.

## 4. Follow the actual calls

The clock starts at noon. Each 200 supplies a one-minute lifetime.
The test obtains the first validator from the real response.

| Step | Client call or event | HTTP | Kotlin sees |
| --- | --- | --- | --- |
| 1 | `inspect(ReadRequest(shop))` | 200 | Found with tulip and revision 1 metadata |
| 2 | `read(shop)` | Local | Tulip |
| 3 | Advance 61 seconds, then `read(shop)` | 304 | Tulip from the saved body |
| 4 | `validate(shop, condition)` with the same tag | 304 | NotModified with metadata |
| 5 | Publish rose in H2, then `read(shop)` | Local | Tulip during the renewed freshness window |
| 6 | `validate(shop, condition)` | 200 | Found with rose and revision 2 metadata |
| 7 | `read(shop)` | Local | Still tulip |
| 8a | `validate(shop, refresh)` | 200 | Found with rose, now stored |
| 8b | Repeat the refresh | 304 | Found with rose from the stored body |
| 8c | `read(shop)` | Local | Rose |
| 9 | If-Match with the current weak tag | 412 | PreconditionFailed |
| 10 | `read(Selection("flowers", "fr"))` | 200 | Tulipe, a different variant |
| 11 | If-None-Match * on a missing shop | 404 | Raised Failure.Missing |
| 12 | Refuse every coding with If-None-Match * | 406 | Raised Failure.Unacceptable |

Step 12 is a separate live test for both negotiated handlers.

### Who owns the validator?

```kotlin
val condition = Conditions.revalidate(validators)
val refresh = Conditions(control = CacheControl.NoCache)
```

The first supplies an application tag. The private cache bypasses stored
entries for explicit preconditions, so step 6 leaves the old entry in place.
The second asks the cache to check its own tag. It can replace the entry or
reuse the body after a matching 304. The same `validate` function therefore
delivers NotModified in step 4 and Found in step 8b, even though both
requests received 304. The difference comes from the middleware.

The tag is weak so it can describe the same catalogue across encodings.
[If-Match uses strong comparison](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1).
[Normal request checks precede conditions](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.1).
The fixture accepts exact language keys only. The client stores one variant
per target and checks Vary before reuse.

This is a buffered public GET. The overload is an experiment on this endpoint
shape. [Secured calls](../secured/README.md) use the earlier responder.
No library API changes are needed to run the walkthrough.

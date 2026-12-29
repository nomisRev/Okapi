# B and D on the same endpoint

[DirectCatalogue.kt](src/DirectCatalogue.kt) declares one value and gives it
three handlers. The return type of `.conditional()` expands to an existing type.

```kotlin
Endpoint<ReadRequest<Selection>, Failure, Conditional<Catalogue>>
```

The alternative [wrapper](../overlay/ConditionalRead.kt) made `.client(http)`
the shortest way to get a catalogue. It needed `.wire` to access the actual
operation. Here the endpoint goes straight into OpenAPI, the router or the
client. [DirectTest](test/DirectTest.kt) checks that the operation on the
route is the very same object, and the original clients can use it.

## Where the application needs control

Suppose a shop stores a revision and a large JSON document in the same row.
Access checks and row lookup have to run even when the caller has the latest
revision. Reading the document can wait.

**B.** For a service that serves only the identity representation, use the
existing server. The handler can also call `conditions.evaluate(validators)`
and choose how to build each outcome.

```kotlin
direct.server { [input, conditions] ->
    store.transaction(input) { view ->
        val fields = CacheMetadata(Validators(view.etag), lifetime, vary)
        conditions.respond(fields) { view.render() }
    }
}
```

**B with D.** For the same service with gzip, the handler still chooses when
to look up the row, supply its metadata and render it. The responder selects
the content coding before evaluating the conditions.

```kotlin
direct.responding(Failure.Unacceptable) { input, respond ->
    store.transaction(input) { view ->
        val fields = CacheMetadata(Validators(view.etag), lifetime, vary)
        respond(fields) { view.render() }
    }
}
```

**B with an observable decision.** Replace the last line inside the transaction
when the handler needs to inspect what happened, even on a bodyless response.

```kotlin
val selected = respond.select(fields)
observe(respond.conditions, selected)
selected.respond { view.render() }
```

The observer sees the original request directives, the selected coding, the
actual metadata and one of `Proceed`, `NotModified` or `PreconditionFailed`.
The [test](test/DirectTest.kt) uses a strong tag that describes the original
bytes. On a gzip request the selected metadata omits that tag. An If-Match
with the original tag then fails, a wildcard If-None-Match returns 304 and
an unconditional request renders once. The handler can branch on the
decision, including raising a declared error. Access checks inside the
renderer would still be skipped on a hit.

[HTTP precondition order](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.1)
and [coding-specific validators](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8.3.3)
are why the distinction matters. In the [control](../test/NegotiationTest.kt),
post-processing with gzip can let a 304 hide a 406.

## What callers pay

| Expression | Argument | Successful result |
| --- | --- | --- |
| `direct.client(http)` | `ReadRequest<Selection>` | `Conditional<Catalogue>` |
| `direct.conditionalClient(http)` | `Selection, Conditions` | `Conditional<Catalogue>` |
| `direct.valueClient(http)` | `Selection` | `Catalogue` |
| `direct.valueClient(http.with(cache()))` | `Selection` | `Catalogue` |

All keep `Raise<Failure>`. The second row only unpacks an argument. It is the
first adapter I would consider dropping. A value client treats an unsolicited
304 or 412 as an unexpected status. Only a cache with a matching stored body
can use a 304 to provide the value.

## Where the design still needs work

* [Direct.kt](overlay/Direct.kt) couples the encoder to the returned `Reply`.
  Even if a handler considers two variants, the one it returns determines
  how the response is written. This adds a server-side return type and a
  small route interpreter. Kotlin does not enforce the lifetime of a saved
  selection or forbid multiple calls.
* The [secured](../secured/README.md) and [custom](../composition/README.md)
  alternatives reuse the original responder. They perform a second coding
  selection in middleware. A shared implementation would need a way to pass
  the chosen encoder through the existing route machinery. The experiment
  covers fixed gzip with JSON and streamed plain text. The 406 mapping and
  supported endpoint shapes are checked at run time.
* [Streaming](../streaming/README.md) uses the direct endpoint and the existing
  callback client. The handler can defer construction of a flow. Its cursor
  must stay valid until collection ends. The secured export also exercises
  a scope failure, a step-up challenge, a hit and a tier change.
* The [custom 412](../composition/Custom.kt) changes the declared response
  fields. Use explicit cases when the application needs that freedom. A
  projection on the standard endpoint alone cannot supply an extra header.

Run `python3 -B experiments/conditional-endpoints/run.py --wasm` from the
repository root. The [runner](../run.py) builds a pinned disposable checkout.
The code is a comparison of public shapes. It leaves the library untouched.

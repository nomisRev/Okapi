# One catalogue contract, three ways to read it

For the [current endpoint builder and the 428 contract](current/README.md),
run `python3 -B experiments/conditional-endpoints/current/run.py --wasm`.
This checks both policies with independent typed errors, OpenAPI and a live Netty client.

For the [comparison of write conditions](conditions/README.md), run
`python3 -B experiments/conditional-endpoints/run.py --conditions --wasm`.
The comparison includes individual parts, a generic aggregate, two fixed
aggregates and a compiler check for missing required tags.

For the earlier [design review](review.md), follow a GET validator into a
conditional PUT. Compare the [versioned handlers](versioned/README.md),
the [typed If-Match part](ifmatch/README.md) and [the framework APIs](frameworks.md).

For the [product example from slides 102–107](products/README.md), run
`python3 -B experiments/conditional-endpoints/run.py --products`. It includes
both conditional GET and a version check inside the SQL UPDATE.

For a complete request from Kotlin to Netty and H2 and back, follow the
[flower shop walkthrough](walkthrough/README.md). Run just that example with
`python3 -B experiments/conditional-endpoints/run.py --walkthrough`.

For the follow-up, start with [B and D on the existing endpoint](direct/README.md).
It includes [secured reads](secured/README.md), [streams](streaming/README.md)
and [application-defined responses](composition/README.md). The same command
at the end runs both rounds.

Start with [the four handlers and their clients](src/Options.kt). The same shop
and language select the same catalogue. A lookup can fail with 404. The client
might refuse all available content codings, giving 406. The declared conditional
outcomes are 200 with JSON, 304 with metadata, and 412 without a body.

The question is whether the person writing the server, a reader interested in
the value and a reader doing synchronization all need the same Kotlin types.

## What changes at the call site?

| Candidate | What the handler receives | Who invokes the renderer? | Tradeoff |
| --- | --- | --- | --- |
| [A. Explicit](src/Options.kt#L8) | A generated input containing the HTTP conditions | Handler, via `conditions.respond` | All fields are visible. Every caller has to handle the protocol. |
| [B. Transformed](src/Options.kt#L19) | `Selection` and `Conditions` separately | Handler, via `conditions.respond` | A domain input can be reused. Moving fields between parameters alone leaves the ordering problem intact. |
| [C. Deferred](src/Options.kt#L30) | `Selection` | Framework, after the handler returns a `Representation` | A snapshot with independent lifetime works. An open cursor can expire before rendering. |
| [B with a scoped responder](src/Options.kt#L36) | `Selection` and a callable `respond` | Framework, while the handler awaits `respond` | Same negotiation as C. Application controls the lifetime. Costs one more parameter. |

A is the control. B, C and the scoped variant share the very same `catalogue`
object. The [transformation](overlay/ConditionalRead.kt) builds a single typed
wire endpoint. KSP generates both [input constructors](inputs/src/Inputs.kt).
[ComparisonTest](test/ComparisonTest.kt) compares the full OpenAPI documents,
compares encoded requests, and calls all four servers through both signatures.

```kotlin
val read = catalogue.client(client)
val cached = catalogue.client(client.with(cache()))
val check = catalogue.conditionalClient(client)
```

All three preserve `Raise<Failure>`. The first two take `Selection` and return
`Catalogue`. The last takes `Selection` and `Conditions` and returns
`Conditional<Catalogue>`. Explicit preconditions bypass transparent storage.
On stale entries the cache can validate and reuse a saved body. A plain read
receiving an unsolicited 304 or 412 throws `UnexpectedStatus`. That is a choice
under test. The experiment keeps 412 in the explicit result and leaves the
alternative of raising it open.

## What the smaller examples miss

* **Closing a transaction.** [The H2 comparison](test@jvm/LiveTest.kt#L89)
  reads the revision immediately and the product only on a miss. Both variants
  pass a 304. C then reads a closed JDBC result set on 200. The scoped version
  reads the row before leaving `use`. It returns an independent Kotlin value.
  Encoding that value can happen later. This does not establish stream safety.
* **Ordering.** With ordinary gzip middleware A and B omit `Accept-Encoding`
  from the 304's Vary and can answer 304 when the unconditional response is
  406. [The other two variants](overlay/Representations.kt) select before
  evaluation. [The live check](test@jvm/LiveTest.kt#L35) decompresses a 200
  and checks the corresponding GET and HEAD responses. See
  [RFC 9110 §13.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.1)
  and [§15.4.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.4.5).
* **An error hidden in render.** A [deliberately late 404](test/NegotiationTest.kt#L85)
  disappears on a hit. Decide access and existence before calling `respond`
  or returning a representation. The types cannot require an arbitrary lambda
  to have performed all application checks.
* **Security.** [The private route](test/PrivateTest.kt) uses `.wire.secured`
  with a fixture verifier. It preserves 401 and 403 before checking a wildcard.
  That path exposes `ReadRequest` again. The [secured follow-up](secured/Offers.kt)
  tries the simpler client and responder signatures directly on `Secured`.

The three failures above are captured as negative controls. A green run means
the experiment reproduced them.

## Limits of this comparison

The first round uses a bodyless GET request and one buffered JSON 200.
The follow-up also admits one streamed text/plain response.
The fixture recognizes two exact language names. The transformation checks
its restrictions at endpoint creation, including duplicate fields and statuses.
It rejects existing examples and described success cases to avoid silently
losing documentation. The wire endpoint remains available for tools that
consume `Operation`. `Read` itself is a wrapper.

The original responder uses the existing coding selector ahead of the same fixed gzip
middleware, which selects again while encoding. A production design would
need a single decision shared with the writer, including custom eligibility,
other media types and content codings. The handler supplies the error value
for 406. The responder can still be bypassed by returning a hand-built result.
No new cache policy, validator binding, range handling or JWKS behavior is
introduced.

## Reproduce

```sh
python3 -B experiments/conditional-endpoints/run.py --wasm
```

Omit `--wasm` for JVM only. The runner needs Git history containing
`177f355`, the project's Kotlin toolchain and, for WasmJS, its browser test
environment. It stages two modules and the HTTP extensions in a temporary
archive. Only there does it make `Described` and `Secured.route` internal,
expose parsed tag candidates internally, extract the metadata part and
separate selecting gzip from applying it.
The comparison consumes generated constructors from a separate module
because KSP generates platform sources.
H2 and Netty are JVM test dependencies. The root build does not run this
experiment.

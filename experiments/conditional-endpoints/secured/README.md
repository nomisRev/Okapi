# Conditional reads with OAuth scopes and step-up

[Offers.kt](Offers.kt) starts from a secured GET. Its transformed value is
still a `Secured`, usable directly by OpenAPI and the router. A route sees
the authenticated principal and domain input as separate arguments.

```kotlin
val conditionalOffers = offers.conditional()
val read = conditionalOffers.valueClient(http) { token() }
val check = conditionalOffers.conditionalClient(http) { token() }
```

[Both client views](SecuredRead.kt) use the existing secured client. `read`
returns a catalogue. `check` also takes conditions and exposes 200, 304
and 412. Both preserve typed application failures and `StepUpRequired`.
The original `.client(http) { token() }` still takes a `ReadRequest`.

[The tests](SecuredReadTest.kt) compare OpenAPI and encoded requests with
the opposite order of transformation. The same operation serves both clients.
Authentication, scope and step-up checks run first. The handler then checks
shop access and loads a snapshot. The responder selects the coding and evaluates
conditions inside the transaction. Only a 200 reads the row. The tag covers
the offer tier as well as the catalogue revision and language-specific product.

The fixture uses simulated credentials and `no-store`. This tests explicit
validation across tiers, leaving storage of authenticated responses open.
The scoped responder still uses the shared experiment's fixed gzip middleware
and repeats coding selection. Access checks inside the rendering lambda would
be skipped on a 304. Application code must perform them before calling `respond`.

The export also combines a protected endpoint and a streamed response. Its
native `offerExport.streaming(http) { token }` accepts a callback that sees
the whole conditional outcome. A matching gold tag yields 304 for gold.
Silver receives the silver bytes, and a caller lacking scope gets 403.

Run the suite with `python3 -B experiments/conditional-endpoints/run.py --wasm`
or omit `--wasm` for JVM only. The runner reuses the pinned experiment and
makes `Secured.route` internal in its disposable checkout so the handler can
see the request headers after authentication.

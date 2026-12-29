# Direct E2 interpreter

This slice interprets one authentication error and three business errors directly
through `Raise` and `recover`. It keeps the agreed comma/chained syntax and
reusable descriptions. It changes only disposable sources assembled by the
runner; no production migration is included.

```sh
python3 -B experiments/night-tide/handlers/interpreter/run.py
```

Use `--keep` to retain the project and its logs. Like the reusable control, this
depends on the shared Night Tide base, including files still untracked in this
checkout. It is not yet a standalone clean-checkout reproduction. The existing
two-module model/API layout keeps same-module KSP visibility separate from E2.

## Application boundary under review

[Contracts.kt](Contracts.kt) compiles this declaration. Explicit imports of
`http.direct.secured` and `http.direct.returns` select the experimental builder.

```kotlin
val secure by Endpoint.secured(bearer).errors(Status.Unauthorized)
    .post { "secure-reused" / int("key") }.id("secureBooking")
    .errors(commonErrors).errors(expiredBooking)
    .returns(Status.NoContent)
```

The second fixture uses `.errors(missingHold, declinedHold, expiredBooking)`.
Both finish as
`DirectEndpoint<OfficeToken, Int, Status.Unauthorized, Status.NotFound, Declined, Expired, Status.NoContent>`.
The class name and internal representation are experimental.

The handler takes the authenticated principal and decoded input:

```kotlin
context(
    _: Raise<Status.Unauthorized>,
    _: Raise<Status.NotFound>,
    _: Raise<Declined>,
    _: Raise<Expired>,
)
suspend fun confirmBooking(buyer: String, key: Int): Status.NoContent

val route = Interpreted.secure.server(auth) { buyer, key ->
    confirmBooking(buyer, key)
}
```

The endpoint client and generated bound client's `secure` property both have
this compiled function type:

```kotlin
suspend context(
    Raise<Status.Unauthorized>,
    Raise<Status.NotFound>,
    Raise<Declined>,
    Raise<Expired>,
) (Int) -> Status.NoContent
```

Bind credentials with `Interpreted.client(http).with(OfficeToken("Ada"))` or a
provider lambda. The principal is a server argument; credentials belong to the
bound client. Recovering `Expired` alone leaves the other contexts required.

Kotlin currently rejects `.server(auth, ::confirmBooking)`: the reference tries
to bind the four contexts where it is created. The lambda above compiles. The
negative fixture records this limitation, alongside undeclared errors, wrong
success values, missing client contexts and use before credential binding.

## Interpreter and evidence

[Direct.kt](Direct.kt) stores each declared codec. Nested `recover` blocks encode
the matching error directly to a `Response`; they create no nested `Either`.
The client dispatches by declared status and raises the decoded value through
the matching context. Unexpected responses and ordinary exceptions still escape.

An internal `Secured<..., Response>` bridge reuses authentication, challenges,
scopes, step-up and credential providers. The runner temporarily exposes the
existing route/exchange helpers and adds adapters for malformed input,
documentation, group security and generated clients. These are integration
points to design before migration, not additional production APIs.

For a transformed example, the prototype takes the declared codec explicitly:
`.errorExample(declinedHold, Declined(Refusal.SoldOut), "sold")`. It checks codec
identity at run time. This selector is a choice to review, not agreed syntax.

Verified on 2026-12-29:

- 28 JVM tests passed, including eight direct-interpreter tests and the retained
  controls. Direct and tagged paths produce equal status, headers, body and
  OpenAPI, including malformed-input selection and transformed examples.
- Authentication, scope and step-up reject before body collection. Tests retain
  challenges, check generated client recovery, interleave two bound clients,
  refresh a credential provider and cancel an active call with cleanup.
- Festival compiled for Wasm JS, including the direct API fixture. This is
  compilation evidence, not a Wasm runtime test.
- Five direct negative expressions, two composition expressions and the 12/8
  domain expressions were rejected as expected.
- Root `./kotlin test` passed across its configured platforms. It does not run
  these overlays.

## Next slices

This direct interpreter covers secured whole-response operations with three
business errors and one input. It does not establish a public arity maximum or
finish E2. Extend the comparison to zero, one and two errors, public endpoints,
no-input `Nothing`, and then the chosen maximum. Preserve both declaration
forms, reusable descriptions and precise contexts throughout. Adapt the FIR
overlap check to the new endpoint layout and verify generic substitutions.
Streaming and assets remain separate work. Review these handler/client
signatures before migrating `http` or the production generator.

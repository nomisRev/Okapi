# How should an endpoint describe a conditional write?

Take a single PUT to `/products/{id}`. An editor supplies the strong tag from its
last GET. A batch job may be allowed to edit unconditionally. These are two
alternative policies for the same route. Choose one when building the router.

**Agreed direction.** Keep individual parts for custom contracts.
For the common cases, compose those parts once with two fixed factories. Keep
the permissive read decoder away from mutation decisions.

The [current builder integration](../current/README.md) revisits the 428 response
and the shared error type below with independent error declarations.

The [spelling and revision policy experiment](#does-the-editor-need-one-revision)
compares shorter call sites and asks what an editor can safely infer from a required field.

## What changes at the endpoint?

| Input style | Require If-Match | Permit omission |
| --- | --- | --- |
| [Individual fields](../individual/README.md) | `ifMatch()`, `ifNoneMatch().optional()` | Both optional, plus `ifUnmodifiedSince()` |
| [Generic aggregate](../aggregate/README.md) | `conditions(ifMatch = ifMatch())` | `conditions(ifMatch = ifMatch().optional())` |
| [Fixed aggregates](FixedRoutes.kt) | `requiredMatch()` | `writeConditions()` |

All three use the same [tag part](TagPart.kt), [date part](../individual/UnmodifiedSince.kt)
and [shared comparison rules](shared.patch). The patch stages the previous
shared-tag prototype, replacing the earlier `IfMatch` value with `EntityTags`
and retaining the original tests. The matrix runs three implementations of
each policy. None of the factories below has been added to the library.

### Follow the required edit

The fixed version uses ordinary [generated constructors](FixedInputs.kt).
These are the relevant lines from [FixedParts.kt](FixedParts.kt) and [FixedRoutes.kt](FixedRoutes.kt).

```kotlin
fun requiredMatch() = Parts.RequiredMatch(
    ifMatch = ifMatch(),
    ifNoneMatch = ifNoneMatch().optional(),
)

val required = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.Rename(id, requiredMatch(), json())
}

fun requiredRoute(store: Store) = required.server { input ->
    rename(store, input.id, input.body, input.conditions::allowsWrite)
}
```

| Expression | Type or role |
| --- | --- |
| `requiredMatch()` | A request part that reads and writes `RequiredMatch`. The two fields keep their own header documentation. |
| `required` | `Endpoint<Rename, RenameError, Product>` |
| `input.conditions.ifMatch` | `EntityTags` |
| `input.conditions.ifNoneMatch` | `EntityTags?` |
| `input.conditions::allowsWrite` | A predicate accepted as `(Validators?) -> Boolean`. Null means no current representation. `Validators()` means one exists without a tag or date. |
| `required.client(http)` | `suspend Raise<RenameError>.(Rename) -> Product` |

For the alternative policy, the factory also decodes a modification date.
A required If-Match always supersedes that date, so the required factory
can omit it. Both policies honor If-None-Match.

```kotlin
val optional = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.Edit(id, writeConditions(), json())
}
```

The client can see the difference without spelling any generic type.

```kotlin
// In a Raise<RenameError> context, with id: Long and tag: EntityTag from GET.
val body = NewProduct("Split keyboard")
val save = required.client(http)
val product = save(Rename(id, RequiredMatch(tag), body))

// In the alternative application where omission is allowed.
val edit = optional.client(http)
val unconditional = edit(Edit(id, WriteConditions(), body))
```

The store tests the predicate while it holds the same lock as the update.
A failed check maps to `RenameError.Mismatch` (412). A separate lookup before
the write can race. The [fixed-client test](ParityTest.kt) locks a product
and rejects a stale retry. The [Netty and H2 test](../ifmatch/LockedChangeTest.kt)
exercises the individual required handler under contention. Its alternative
SQL statement only handles If-Match. A combined predicate must also enforce
any applicable exclusion and date.

## Does the editor need one revision?

The [spelling tests](SpellingTest.kt) compare the following expressions.

| Choice | Direct | Alternative |
| --- | --- | --- |
| Required endpoint input | `Parts.Rename(id, requiredMatch(), json())` | `Parts.Rename(id, writeConditions().requireIfMatch(), json())` |
| Client input | `Rename(id, RequiredMatch(tag), body)` | `Rename(id, WriteConditions.matching(tag), body)` |

Both endpoint declarations produce the same OpenAPI document. Both client
expressions produce a `RequiredMatch` and encode the same headers. The
modifier is discoverable alongside optional writes. It requires a dedicated
part type and in this implementation first constructs an unused optional
part. The companion factory returns a different type from its owner.
`WriteConditions.matching(tag)` fits `Rename`, while `Edit` expects a
`WriteConditions`. Prefer the direct forms unless discovery justifies the
extra surface. The original constructor remains useful for lists or exclusions.

Suppose two clients submit different names. The product starts at `"v1"`.
The first successful edit advances it to `"v2"`. Both clients send the same
If-Match field. The store checks the current version and commits under one lock.

| Supplied to both writes | Standard required route | Editor policy |
| --- | --- | --- |
| `*` | Both succeed | Reject before mutation |
| `"v1", "v2"` | Both succeed | Reject before mutation |
| `"v1"` | First succeeds, second gets 412 | Same |

Under [RFC 9110 §13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1),
any matching strong candidate satisfies the condition. Merely refusing
the wildcard still permits a list containing two successive versions.

The example [singleRevisionRoute](FixedRoutes.kt) limits an edit to one
distinct strong candidate. It rejects wildcards and multiple distinct
strong candidates using the sample's existing `Invalid` (400). That status
is an experiment choice. Both inputs are legal HTTP. Duplicates and weak
companions add no other possible strong match. Empty, weak-only and stale
candidates still fail the ordinary comparison (412), as does a matching
If-None-Match veto. The check limits the acceptable versions. It cannot
prove that a caller previously read that representation.

Keep the policy in the application for now. If the restriction becomes
part of the documented endpoint contract, model the allowed client input
and its error explicitly. This experiment reuses the same endpoint, so
the stricter handler alone cannot express that distinction to a client.

## What we learned from the independent review

* **Individual parts** expose candidates directly for a storage predicate.
  Both optional tag inputs have type `EntityTags?`. In the [swap test](../individual/IndividualTest.kt)
  Kotlin accepts the reversed fields. A request that should return 200 produces
  412. Named arguments make the mistake easier to spot.
* **A generic aggregate** centralizes that wiring. Its type parameter carries
  the required field through to a client. It also lets a caller supply
  `ifNoneMatch()` to the `ifMatch` argument. The header-name guard catches
  this at run time when constructing the part. A [custom part](../aggregate/AggregateTest.kt)
  that turns absence into a wildcard passes that guard. A non-null decoded
  value alone cannot prove the header arrived.
* **Fixed factories** remove that substitution point from the API and use the
  existing generated parts, including error accumulation. A single shared
  implementation can still wire fields incorrectly. The price is two input
  types, two constructors and an extra nested value in client calls.
* **The existing read part** drops malformed tags. The [negative control](ParityTest.kt)
  deliberately uses it on PUT, where a broken If-Match disappears and
  `allowsWrite` returns true. This is a reason to keep the shared evaluator
  internal in a public design and expose write decisions only through
  strictly decoded write inputs. The experiment keeps it public to make
  this failure observable.

## Cases to keep in view

The [same requests](ParityTest.kt) run against all six handlers. These results
assume an existing product with tag `"v1"` and a known modification date.

| Request | Required | Optional |
| --- | --- | --- |
| No tag or date | 428 | 200 |
| Malformed tag syntax, including missing If-Match with malformed If-None-Match | 400 | 400 |
| Empty or weak-only If-Match | 412 | 412 |
| Matching strong If-Match, older If-Unmodified-Since | 200 | 200 |
| Matching If-Match plus a weak match in If-None-Match | 412 | 412 |
| Older If-Unmodified-Since alone | 428 | 412 |
| Repeated date or unparseable text alone | 428 | 200 |

* Requiring If-Match permits `*`. That tests existence. A business rule
  requiring a particular revision must decide how to handle the wildcard.
* Apply ordinary access and existence checks before precondition evaluation.
  If an unconditional update would give 404, preserve it. Put the missing-header
  policy in the handler when it depends on that lookup. A required part
  rejects absence before the business handler can run.
* Dates resolve to seconds. Prefer strong tags for fast successive edits.
  The shared [date parser](../../../http/src/HttpDate.kt) accepts a recognized
  weekday even if it disagrees with the calendar date. Neither prototype
  changes that behavior.
* The shared example error type overstates the optional operation by declaring
  a 428 it never emits. The generated OpenAPI describes 428 without content,
  while the automatic missing-header response carries plain text. The tests
  capture both. The existing decoder preserves 415 for an unsupported media
  type alone and uses 400 for mixed problems. See [TagSemanticsTest.kt](TagSemanticsTest.kt).
* This comparison exercises the handler boundary, request fields and typed
  clients. It does not settle a public API for every combination of required
  fields, a required If-None-Match for create-only requests, authentication
  ordering or persistence across representations.

See [RFC 9110 §13.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1),
[§13.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2) and
[RFC 6585 §3](https://www.rfc-editor.org/rfc/rfc6585#section-3).

## Reproduce

Run `python3 -B experiments/conditional-endpoints/run.py --conditions --wasm`
from the repository root. Omit `--wasm` for JVM only. The runner stages the
experiments on the pinned `177f355` base. After the positive tests it compiles
[three deliberately incorrect calls](RequiredProbe.kt.txt) on JVM and checks
that each required input rejects null. The default comparison without
`--conditions` still uses the original wrapper. The pinned checkout predates
the latest endpoint builder and error API changes.

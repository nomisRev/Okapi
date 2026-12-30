# First production migration: typed response values

Direction approved by Simon, 2026-12-30, including the open Status representation
with custom singleton support. The requested [Effect/http4s comparison](STATUS_COMPARISON.md)
is complete. The experiment is complete through nine business errors plus
authentication; the production changes below are the next implementation step.
They have not yet been applied.

## Intended result

Make a status-only response carry its exact status type. Today both a bare 401
and a bare 404 carry Unit, so forwarding a raised Unit between contracts can
silently translate the wire status. Distinct status types require an explicit
translation. A typed success also prevents Kotlin from discarding a wrong final
status expression in a Unit-returning handler.

```kotlin
val missing: StatusCase<Status.NotFound> = case(Status.NotFound)
val described: StatusCase<Status.NotFound> = missing.description("Unknown hold")
val expired: Case<Expired> = case(Status.Gone, fixed(Expired))
val revision: Case<String> = case(Status.PreconditionFailed, Header.string("Revision"))
```

The E1 builder spelling stays intact. A one-error endpoint is enough to adopt
the typed foundation before introducing the generated interpreter families:

```kotlin
val release by Endpoint.delete { "holds" / int("key") }
    .errors(Status.NotFound)
    .returns(Status.NoContent)

release.server { key ->
    inventory.release(key) // may raise Status.NotFound
    Status.NoContent
}
```

Its endpoint-level client type becomes:

```kotlin
suspend context(Raise<Status.NotFound>) (Int) -> Status.NoContent
```

Returning Unit or `Status.Accepted`, or forwarding an unhandled
`Status.Unauthorized`, must fail compilation. Deliberate translation stays explicit:

```kotlin
attempt({ upstream() }, { _: Status.Unauthorized -> raise(Status.NotFound) })
```

## Buildable scope

1. **Typed statuses.** Replace the root value-class representation with distinct
   status objects. Preserve numeric equality, hashing, range validation, kind,
   bodiless behavior and `Status(code)` lookup. The tested open-class prototype
   supplies the implementation reference; custom status instances are decoded
   from the declared codec, without an application-wide registry.
2. **Typed cases and mappings.** Promote `StatusCase<S>`, preserving its type
   through `.description`, and `fixed(value)`. The one-argument `case` returns
   `StatusCase<S>`; the existing `case(status, part)` keeps the part's value type.
   `fixed` checks equality on write and instance identity for status values,
   since two distinct status objects can share a numeric code.
3. **Builder shorthand.** Make the existing single-error `.errors(status)` and
   `.returns(status)` preserve `S : Status`. Remove `noContent()` as already
   agreed. The real E1 builder remains the entry point; no experimental import
   is introduced into production samples.
4. **Affected consumers in the same commit.** Update handlers, clients, tests,
   examples and docs to return or raise the declared status. Review OAuth
   revocation and OIDC user-info status results. Where Unit is intentional in a
   low-level codec, write `case(status, fixed(Unit))`; do not add a public
   `empty`/`unitCase` compatibility factory. Preserve WebSocket and conditional
   response behavior while adapting their codecs.
5. **Existing generator integration.** Generated object branches take
   `StatusCase<*>`, which guarantees no header/body fields, and attach their
   known domain object with `fixed`. Data branches still take their own codec.
   Update generator expectations and consumers with the API change. This does
   not require generated bound clients or solving common KSP visibility first.

Check the shared E1 changes and commit boundaries before beginning: parts of
that work are still untracked/modified in this checkout. Do not silently include
another contributor's builder changes in this migration commit. If the combined
foundation is too large, land the Status representation first, with its tests;
land typed cases, builders and all affected callers together next. Each commit
must build on every configured platform.

## Approved representation

Promote the tested open `Status` representation, including deliberate custom
singleton subclasses, numeric lookup caching and optional custom reason phrases.
These already have an experiment and avoid a second representation change when
an application needs a custom status. Keep the existing production set of named
statuses for this first step; additional names in the prototype are independent
API additions and can be reviewed separately.

The opt-in is on declaring a custom status class, not on declaring an endpoint:

```kotlin
@OptIn(CustomStatusCode::class)
object ApplicationFailure : Status(499, "Application Failure")

val applicationFailure = case(ApplicationFailure)
```

This changes JVM representation and source signatures. The proposal does not add
deprecated aliases merely to retain the old Unit behavior. Preserve the existing
wire contract and document intentional public result-type changes.

## Acceptance evidence required for the migration

- Status numeric equality/hash/lookup, custom-instance recovery, reasons and
  validation; Netty encoding and shared engine behavior after the representation
  change. Carry over the existing standards citations; record any new behavior.
- Typed status-only success/error round trips, descriptions, JSON, headers,
  fixed objects, explicit Unit and numeric statuses with domain mappings.
- Compiler fixtures rejecting wrong success values and unintended forwarding;
  matching forwarding and explicit translation must compile.
- Object-branch generator checks reject a header/body codec even when its value
  type is a status. Retain the separate model/API KMP control.
- Production conditional/WebSocket, OAuth/OIDC, OpenAPI and example tests,
  followed by the required root all-platform suite and a clean-checkout build.

The following step integrates the direct interpreter and shared response dispatch
into the real builder. It will add the accepted comma/chained/reusable error
descriptions, zero-through-nine families, explicit-Unit/absent-input distinction,
and the FIR checks. The prototype `Encoded : Output<Response>` bridge must be
replaced as part of that integration. Generated bound clients remain E3.

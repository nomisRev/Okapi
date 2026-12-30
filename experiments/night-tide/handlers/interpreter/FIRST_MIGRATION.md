# Library implementation: typed response values

Direction approved by Simon, 2026-12-30, including the open Status representation
with custom singleton support. The requested [Effect/http4s comparison](STATUS_COMPARISON.md)
is complete. The experiment covers nine business errors plus authentication.
The typed response foundation below is now implemented in the library and its
callers. This is direct development of an unpublished `0.0.0-dev` library, with
no compatibility shims. The [multi-error interpreter](LIBRARY_INTEGRATION.md) is now integrated as the next library step.

## Result

A status-only response now carries its exact status type. Previously both a
bare 401 and a bare 404 carried Unit, so forwarding a raised Unit between
contracts could silently translate the wire status. Distinct status types require
an explicit translation. A typed success also prevents Kotlin from discarding a wrong final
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
val release = Endpoint(
    Method.DELETE, "holds" / Path.int("key"),
    case(Status.NoContent), case(Status.NotFound),
)

release.server { key ->
    inventory.release(key) // may raise Status.NotFound
    Status.NoContent
}
```

Its endpoint-level client type becomes:

```kotlin
suspend Raise<Status.NotFound>.(Int) -> Status.NoContent
```

Returning Unit or `Status.Accepted`, or forwarding an unhandled
`Status.Unauthorized`, must fail compilation. Deliberate translation stays explicit:

```kotlin
recover({ upstream() }) { _: Status.Unauthorized -> raise(Status.NotFound) }
```

## Implemented scope

1. **Typed statuses.** Named status objects replace the value class. Numeric
   equality, hashing, range validation, kind, bodiless behavior and `Status(code)`
   lookup are preserved. Custom values are recovered from their declared codec,
   without an application-wide registry.
2. **Typed cases and mappings.** `case(status)` returns `StatusCase<S>` and
   `.description` preserves that type. `case(status, part)` keeps the part's
   value type. `fixed(value)` checks equality on write and instance identity for
   status values, since distinct status objects can share a numeric code.
3. **Builder shorthand.** The shared E1 builder's single-error `.errors(status)`
   and `.returns(status)` preserve `S : Status`. `noContent()` is removed.
4. **Affected consumers.** Handlers, clients, tests, examples and docs return or
   raise the declared status. OAuth revocation yields `Status.Ok` internally;
   OIDC user-info and default WebSocket authentication errors use
   `Status.Unauthorized`. An intentional Unit codec uses
   `case(status, fixed(Unit))`; there is no replacement Unit factory.
5. **Existing generator integration.** Generated object branches take
   `StatusCase<*>`, which guarantees no header/body fields, and attach their
   known domain object with `fixed`. Data branches still take their own codec.
   Generator fixtures reject a header codec whose value type is a status.
   Bound clients and same-module common KSP visibility remain separate work.

The E1 builder is still separate shared work in this checkout. Its status
shorthands and affected tests have been updated, but its pre-existing changes
are not included in the typed-response commit.

## Approved representation

Use the tested open `Status` representation with deliberate custom singleton
subclasses and numeric lookup caching. Keep the existing set of named statuses
and canonical reason phrases. After the comparison review, custom reason phrase
APIs were deferred; the custom constructor accepts a numeric code only. Additional
status names in the prototype remain separate API additions.

The opt-in is on declaring a custom status class, not on declaring an endpoint:

```kotlin
@OptIn(CustomStatusCode::class)
object ApplicationFailure : Status(499)

val applicationFailure = case(ApplicationFailure)
```

The JVM representation and source signatures change directly. Existing wire
contracts are preserved; deprecated aliases for the old Unit behavior are absent.

## Acceptance checks

- Status numeric equality/hash/lookup, custom-instance recovery, reasons and
  validation; Netty encoding and shared engine behavior after the representation
  change. Carry over the existing standards citations; record any new behavior.
- Typed status-only success/error round trips, descriptions, JSON, headers,
  fixed objects, explicit Unit and numeric statuses with domain mappings.
- Compiler fixtures rejecting wrong success values and unintended forwarding;
  matching forwarding and explicit translation must compile.
- Object-branch generator checks reject a header/body codec even when its value
  type is a status. Retain the separate model/API KMP control.
- Library conditional/WebSocket, OAuth/OIDC, OpenAPI and example tests,
  followed by the required root all-platform suite and a clean-checkout build.

## Verification · 2026-12-30

The required `./kotlin test >build/test.log 2>&1; echo $?` returned **0** both
in the shared checkout and in a clean archive of `46f540d` with only the staged
status/codec patch applied. This runs all configured test platforms, including
the engine, OAuth/OIDC, compiler-fixture and generator suites. The clean run
excludes the concurrent E1 builder and other unrelated working-tree changes.

Earlier runs exposed dynamic-code OpenAPI fixtures and a Cloudflare Worker
handler still raising Unit; both are updated. Separate earlier full runs also
hit the unchanged Netty slow-reader assertion and an iOS simulator crash in
`kmp-jwt`. The isolated Netty rerun and both final full suites passed; neither
unrelated test was changed.

The historical Night Tide overlay runners were not rerun against the new library.
They still rewrite the old status/codec sources; their recorded results describe
the pre-foundation controls. The direct interpreter integration should replace
those overlays as its library tests land.

The current endpoint-level client retains its `Raise<E>` extension receiver.
The accepted multiple-context signatures arrive with the next interpreter step,
not with this response-codec change.

The following step integrates the direct interpreter and shared response dispatch
into the real builder. It will add the accepted comma/chained/reusable error
descriptions, zero-through-nine families, explicit-Unit/absent-input distinction,
and the FIR checks. The prototype `Encoded : Output<Response>` bridge must be
replaced as part of that integration. Generated bound clients remain E3.

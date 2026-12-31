# 69. From Night Tide to the application modules

**Open implementation plan.** Start with one public endpoint in `http`. Stop the first
migration when the [storefront](../experiments/night-tide/festival/src/Storefront.kt)
runs from the root [project](../project.yaml) with ordinary dependencies, generated
clients and no source overlays. A program using only the HTTP contract should still
need just `http`.

The [running example](../experiments/night-tide/README.md) fixes the behaviour to
preserve. [The earlier application experiment](../experiments/app-observation/README.md#module-boundaries)
separates responsibilities that Night Tide combines for convenience. Neither build
layout is the proposed release layout.

Before moving code, preserve the current example, its browser assets, compiler
fixtures and tests together in version control. Check a fresh checkout can run
`python3 experiments/night-tide/run.py --test` and `--check-types`. Record the
baseline of 18 passing JVM tests and nine rejected calls. Keep the unmerged
OAuth clock change and its caller migrations together when establishing that baseline.

## First pull request

- [ ] In [Endpoint.kt](../http/src/Endpoint.kt), expose the existing constructor
  helper inside the module. Add the companion and a minimal fluent builder alongside
  the existing functions. Start with literal GET and POST, explicit parameters,
  an optional error output and a required success output. Reuse `Part`, `Output`
  and the current validation and encoders. A bare status delegates to `case(status)`
  and carries `Unit`.
- [ ] In [docs-samples](../docs-samples/src/Start.kt) compile both ways of spelling
  the same operation. Run it through a real route and an in-memory client. Leave
  groups, path representation changes, generators and application setup out of this PR.

```kotlin
val existing = Endpoint(Method.GET, "health", case(Status.NoContent))
val fluent = Endpoint.get("health").returns(Status.NoContent)
```

Merge when both values infer `Endpoint<Unit, Nothing, Unit>`, encode equivalent
requests and return an empty 204. Cover a JSON POST and a typed failure as well.
Reject an integer status, overlapping success and error statuses, and a body on
204 at the same boundaries as today. Pin the OpenAPI output and verify the current
[example](../example/test/ApiTest.kt) still compiles without edits.

## Module ownership

Each row names the modules a consumer selects. Add new modules to `project.yaml`
in the change that first exercises them. The proposed names below apply to new
modules. Existing engine and processor names stay in place.

| Module | Owns | Direct dependencies relevant to the move |
| --- | --- | --- |
| `http` | Endpoint and group values, typed failures, client binding, stream adapters, HTTP exchange hooks and asset helpers | Existing dependencies only |
| `http-ksp`, `http-checker` | Client generation and Kotlin diagnostics respectively | Compiler tools only. Generated API modules need just `http` at runtime |
| `http-openapi` | Documentation from ordinary operations, including grouped operations | Existing `http` and `http-json-schema` |
| **`http-engine`** | `Engine<Binding>`, listener port selection and replaceable outbound client acquisition | `http`, Arrow FX |
| `http-netty`, `http-fetch` | Concrete engine factories alongside the existing low-level APIs | `http-engine` and platform libraries |
| **`observability`** | Typed attributes, spans, counters, tracer and meter interfaces, error classification | Kotlin standard library |
| **`http-app`** | `Application`, `Routes`, `serve`, resource lifetime, readiness, installation and the Raise bridge | `http-engine`, `observability`. JVM process support in `src@jvm` |
| **`http-app-test`** | In-memory host, route tests, fake upstreams, typed traces and failure diagnostics | `http-app`, test libraries. Consumer test dependency only |
| **`http-app-oidc`** | Application clock and client conveniences for sessions and login | `http-app`, `http-oidc` and its OAuth dependency |
| **`http-otel`**, **`http-micrometer`** | Optional JVM adapters with backend-specific context and resource handling | `http-app` and the selected SDK only |

Keep `http.Server`, connection metadata and request primitives in
[http](../http/src/Engine.kt). The small engine module lets an adapter and the
application depend on the same host contract without depending on each other.
Selecting `http-app` alone must bring in no Netty, OIDC, exporter or test runtime.

## Implementation order

After the first PR, work on the endpoint and host tracks independently. Land each
number as a reviewable change with its own tests. The storefront joins the two tracks.

### Endpoint track

- [ ] **E1. Paths and groups.** Add capture-aware builders, optional `by`, explicit
  `.id(...)` and nested `Group()` inventories. Keep top-level `val` and `val by`
  usable without KSP. Preserve examples when supplying an ID. Check each operation
  appears once in the group and in the OpenAPI document. Exercise zero through
  nine captures, transformed captures and custom parameter blocks.
- [ ] **E2. Secured contracts.** Keep security, credentials, principals and declared
  failures distinct. Implement the [handler decision below](#handler-decision)
  before publishing signatures. Exercise 401, 404 and 409 independently, including
  `attempt` recovering only expiry. Reuse `Output.select` for examples and the
  existing authentication path for challenges, scope checks and step-up. A rejected
  caller must never trigger request body decoding.
- [ ] **E3. Clients.** Register the client processor beside the parts and cases
  processor. Extend [GeneratorTest](../http-ksp/test/GeneratorTest.kt) and
  [MisuseTest](../example/test/MisuseTest.kt) with generated source and call-site
  fixtures. Public clients expose public operations. `office.with(buyer.token)`
  adds the protected operations. Test credential renewal, isolation between two
  buyers, no credential on public calls and a raw transport giving no extra access.
  Reject different credential types in a group during generation. Check distinct
  same-type schemes at construction before invoking a provider.
- [ ] **E4. Streams and assets.** Move [asFlow and server(stream)](../experiments/night-tide/http/Streams.kt)
  into `http`. Test fresh exchanges on repeat collection, captured input, early
  cancellation, typed fallback and transport failure. Keep the scoped streaming
  client for decisions that must precede sending a status. Move asset helpers and
  response policies separately. Retain the shared directory resolver, explicit
  overrides and the generated media table's source, license and regeneration test.

**Path compatibility.** The [prototype patch](../experiments/night-tide/http/paths.patch)
changes `Path<F>` from a parameter function shape to a default input type. Keep
the existing public meaning in E1. Build on `Captures<F, T>` and the concrete
arity classes first. Compile old explicit `Path<F>` declarations, constructor
calls and imports alongside the new DSL. If the alias still merits a breaking
migration, review that change separately with before and after source examples.
Check [capture](../http-checker/src/CaptureChecks.kt), [body](../http-checker/src/BodilessChecks.kt)
and [stream](../http-checker/src/StreamChecks.kt) diagnostics on both syntaxes.

### Host track

- [ ] **H1. Lifetime.** Add `http-engine`, portable instrument descriptions and
  `http-app` with disabled instruments. Accept a fixed route set, `serve { … }`
  alone and `application { … }` wrapping a reusable service. Use an in-memory
  binding first. Acquire the outbound transport before application resources.
  Start one supervised worker scope per run. Mark ready only after binding.
  On shutdown clear readiness, optionally drain, close the binding, cancel and
  join workers, then release application resources and finally the transport.
  Test failed setup, failed bind, cancellation, a failed child and two concurrent
  runs. Assert each finalizer runs exactly once. See [30](30-server-app.md).
- [ ] **H2. Tests and engines.** Add `http-app-test` with direct tests of a single
  route, a route set and an application. Inject a clock and outbound handler.
  Supply business dependencies using ordinary Kotlin construction. Reuse the
  production host and report worker failures after cleanup. Add the Netty factory
  and run a real in-flight shutdown with the [engine suite](../http-engine-tests).
  Then prove a Node listener and a Fetch callback can use the same service.
  Keep caller-owned coroutine structure in handlers. No request scope or new
  test scheduler is needed.
- [ ] **H3. Health and identity.** Mount [health](32-health.md) explicitly and
  test slow checks, recovery and draining. Keep the [session store and verifier](../http-oauth/src/Sessions.kt)
  in `http-oauth`. Require a store. Test the contextual in-memory factory, the
  explicit clock override and the migration from no-argument construction outside
  a clock context. Keep issuer discovery and token checks in `http-oidc`. Exercise
  both anonymous browsing and protected writes with one store through the app adapter.
- [ ] **H4. Observation.** Add the smallest HTTP completion hook shared by
  [logging](31-request-logging.md), [metrics](33-metrics.md) and the recorder.
  Test one terminal event for misses, success, failure and cancellation, including
  a disconnect after headers. Keep the existing structured exchange lifetime.
  Distinguish application errors from observer failures. A failed exporter must
  never turn a completed booking into a retryable failure. Verify disabled overhead
  against the same workload. Add `record` and typed failure snapshots before
  connecting an SDK.

### Handler decision

The [current prototype](../experiments/night-tide/festival/src/Storefront.kt)
keeps one spelling for ordinary handlers and handlers that call another service.
The binding opts into exposing access failures to the handler. This is a candidate
for discussion before publishing any signatures.

```kotlin
val sessions = sessions<Buyer>(InMemorySessions(), lifetime = 25.minutes)
val buyers = sessions.authentication(Unauthorized).propagateAccessErrors()

reserve.server(buyers) { buyer, order ->
    office.with(buyer.token).holds.reserve(order)
}
```

The store and verifier have different jobs. The listing can read an optional session
and login can create one. A protected write needs a principal or an explicit refusal.
An `Output<A>` describes how to encode that refusal and cannot generally invent an
`A`. Keep the low-level pieces available. Before adding a convenience, show the full
listing, callback, logout and three writes together. Require one store, one definition
of the missing-session policy and no repeated clock or client plumbing.

The [handler tests](../experiments/night-tide/night/test/HandlerTest.kt)
exercise the following Kotlin 2.5 choices on the JVM.

| Binding | Handler | Consequence |
| --- | --- | --- |
| Ordinary authentication | `suspend Raise<E>.(P, I) -> O` | A release handler can raise `Missing`. The [negative fixture](../experiments/night-tide/checks/Rejected.kt) rejects both `raise(Unauthorized)` and calling a client that needs that extra context. |
| Opt-in on authentication | `suspend context(Raise<A>, Raise<E>) (P, I) -> O` | A handler can propagate an upstream 401 and can also raise the access error itself. Separate shared and operation errors work with the same binding. |

The [runnable comparison](../experiments/night-tide/handlers/README.md)
checks five variants with the same handler calls. Both raw Raise signatures
allow an upstream 401 to become a local 404 when Kotlin finds a matching
business error. A [regression fixture](../experiments/night-tide/handlers/CollisionTest.kt)
reproduces this with a single local `Raise<Unit>` satisfying two arguments.
Distinct types per endpoint alone cannot prevent accidental matches across
endpoints.

**Open decision.** A [fourth variant](../experiments/night-tide/handlers/roles.patch)
gives the handler `suspend context(Access<A>) Raise<E>.(P, I) -> O` and the
client `suspend context(Access<A>, Raise<E>) (I) -> O`. This allows matching
upstream calls without granting the handler `raise(Unauthorized)`. It also
means standalone clients must supply access explicitly. The [proxy tests](../experiments/night-tide/handlers/RoleTest.kt)
preserve two and three bodyless error roles even when all are Unit. Review
the cost of the additional split roles and reference overload before publishing.
Keep the ordinary handler narrow until we decide.

The [open status experiment](../experiments/night-tide/handlers/status/README.md)
adds typed singleton errors to the fourth variant. It includes a custom reason
phrase, HTTP/1.1 and OpenAPI tests, [compiler checks](../experiments/night-tide/handlers/status/Probe.kt)
and [JVM measurements](../experiments/night-tide/handlers/status/results.csv).
With this option, migrate the Unit shorthand for errors to explicit
`.errors(case(status))`. The current `.returns(Status.NoContent)` stays Unit.
Review source and binary compatibility, the cost of the numeric table on each
target, and which unregistered conventions to include before adopting it.

A no-input route can take just the principal, including when its business error
is `Nothing`. Two bare error statuses both give `Unit`. In the opt-in handler
Kotlin cannot choose between two implicit `Raise<Unit>` values. Prefer distinct
domain types. An explicit function reference taking the two `Raise` arguments
in access then business order also works. Kotlin resolves a contextual reference
at the point of reference, so call such a function inside a lambda instead.

## Integration and release

- [ ] **I1. Move the sample incrementally.** Register the contract, portable services
  and JVM host as separate example modules. Move the [browser resources](../experiments/night-tide/night/resources)
  with the host. For each merged feature remove its copy or patch from
  [run.py](../experiments/night-tide/run.py). Update links to point at the new sources.
  Keep the existing `example` as a
  compatibility consumer. Retire the temporary build when a clean root build runs
  the sample, all positive tests and the agreed compiler failures.
- [ ] **I2. Prove the complete flow.** Run login, reserve, concurrent buyers, live
  updates, expiry, confirmation, release and logout over actual sockets. Match
  declared errors and examples to the wire and OpenAPI, including [form examples](../http-openapi/test/FormExampleTest.kt).
  Verify browser assets, redaction and shutdown. Publish compiled snippets in
  [docs-samples](../docs-samples) and the migration notes with the new API.
- [ ] **I3. Optional integrations.** Add the JVM adapters independently. Check
  coroutine context restoration across dispatch, agent coexistence, bounded metric
  labels and SDK ownership. Chain [configuration inspection](29-config-commands.md)
  and the [distributions](34-server-distributions.md) on top. Keep the
  [middleware backlog](../experiments/night-tide/README.md#middleware-planning)
  independent. Defer nominal security identities and multi-credential clients.

For each change, run the affected module tests first. The first PR starts with
`./kotlin test -m http -p jvm`, then `docs-samples`, `example` and `http-openapi`.
Run the root `./kotlin test` before marking a roadmap item complete. Cover JVM,
macOS, JS, Wasm/JS and WASI on modules that declare those targets. Verify Arrow FX
and the host on each new target before advertising it. A portable build alone
does not establish that a listener runs on that platform.

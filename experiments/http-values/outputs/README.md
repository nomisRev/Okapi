# Composing shared and operation-specific errors

[Error types](Failures.kt) · [Endpoint declarations](Orders.kt) · [Runtime](Outputs.kt) · [KSP and HTTP patch](outputs.patch) · [Tests](OutputTest.kt) · [Rejected calls](Wrong.kt)

A missing hold (404) and a quota rejection (429 with `Retry-After`) mean the
same thing across three operations. Two writes can also return 409, each
for a different reason. The bearer verifier owns the 401 on all three.

| Operation | Handler can raise | Business cases | Meaning of 409 |
| --- | --- | --- | --- |
| Lookup | `Shared` | 404, 429 | Undeclared |
| Confirm | `ConfirmFailure` | 404, 429, 409 | `Expired` |
| Cancel | `CancelFailure` | 404, 429, 409 | `AlreadyUsed` |

## Use an output as a named branch

```kotlin
@Cases sealed interface ConfirmFailure
@Cases sealed interface CancelFailure
@Cases sealed interface Shared : ConfirmFailure, CancelFailure

@Serializable data class Missing(val key: Int) : Shared
data class Limited(val retryAfter: Int) : Shared
data object Expired : ConfirmFailure
data object AlreadyUsed : CancelFailure
```

The direction matters. Any shared failure is valid when confirming or
cancelling. If `ConfirmFailure` extended `Shared`, a lookup could raise
`Expired`.

```kotlin
val shared = Cases.Shared(missing = missing, limited = limited)

val confirmation = Cases.ConfirmFailure(
    shared = shared,
    expired = case(Status.Conflict),
)

val cancellation = Cases.CancelFailure(
    shared = shared,
    alreadyUsed = case(Status.Conflict),
)
```

The existing `@Cases` processor rejects a sealed subclass. The experimental
processor accepts an `Output<T>` for each value-bearing branch. An object
keeps the existing `Case<Unit>` shorthand. A single `Case<T>` already is
an `Output<T>`. The generated exhaustive `when` chooses an encoder. The
decoder selects the declared branch by status within the operation.
Duplicated statuses or multiple malformed policies in a composition are
rejected at construction. The aggregate carries the original descriptions,
headers and body codecs into OpenAPI.

The fluent endpoint API stays the same. Use `.errors(shared)` on lookup
and `.errors(confirmation)` on confirm. The business result is one ordinary
Kotlin type for each operation. The earlier bearer adapter still handles
authentication separately.

## Workflow composition

```kotlin
context(_: Raise<Unauthorized>, _: Raise<ConfirmFailure>)
suspend fun OrdersClient.buy(key: Int): Ticket {
    val hold = lookup(key)
    return confirm(hold.key to Order(2))
}
```

Because `Raise` is contravariant, `Raise<ConfirmFailure>` also handles the
lookup's `Shared`. The same rule lets both server handlers call a common
`findHold` that requires only `Raise<Shared>`.

With both `Raise<ConfirmFailure>` and `Raise<CancelFailure>` in the same
context, a standalone lookup is ambiguous. A JVM probe rejected that
call. Name the intended context and use `context(confirm) { api.lookup(key) }`
or put the lookup in a workflow like `buy` that requires only one of them.

## Alternatives and limits

- **Without KSP**, `output(first, second) { error -> when (error) { … } }`
  lets the caller supply the exhaustive split. The `Either` appears in the
  encoder implementation only. The handler and client keep the sealed type.
  See [manualConfirm](Failures.kt). Unlike the generated version this
  allocates a branch tag on encoding and relies on the caller's mapping.
- **Across modules**, Kotlin's sealed hierarchy means the shared declaration
  must know its direct parents. An independent consumer can wrap the whole
  imported family once with `shared.transform(::Remote, Remote::reason)`
  and translate its errors with `withError(::Remote)`. The [consumer test](OutputTest.kt)
  exercises this without modifying the imported model.
- **A generic plus operator** could infer a common supertype, but that
  type might admit a third failure for which neither operand has a codec.
  The generated constructor requires every direct branch by name and
  keeps `Output` invariant.
- A Kotlin value that matches two sibling encoders would silently take
  the first branch. The patched generator checks the sealed descendants
  of each direct branch and rejects a [shared descendant](Ambiguous.kt)
  inside the same constructor. This check is limited to declared sealed
  hierarchies. Open interfaces can overlap outside of that graph.
  Reusing a branch across different constructors remains valid.

## Reproduce

Run `python3 experiments/http-values/outputs/run.py` from the checkout.
The script patches a disposable copy. It compiles the handwritten model
without KSP, then builds a KMP error model, an API and a consumer. This
toolchain put generated declarations in platform sources. Common code
could not see the generated constructors in the same module, so the API
consumes the compiled error model. The real HTTP and KSP modules stay
unchanged.

# Combining three write conditions into one request part

Run `python3 -B experiments/conditional-endpoints/run.py --conditions` from the repository root.
[The two endpoints](AggregateRoutes.kt) are alternate implementations of the same PUT.
Mount one at a time.

```kotlin
val required = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.RequiredEdit(id, conditions(ifMatch = ifMatch()), json())
}

val optional = Endpoint(Method.PUT, path, ok(json<Product>()), failures) { id ->
    Parts.OptionalEdit(id, conditions(ifMatch = ifMatch().optional()), json())
}
```

[WriteConditions.kt](WriteConditions.kt) composes the individual tag and date parts
with `Parts.Triple(…).transform(…)`. This reuses their parser, writer, documentation
and error accumulation. A single argument makes the choice of If-Match policy
visible at the endpoint. Both forms also accept If-None-Match and If-Unmodified-Since.

```kotlin
fun <M : EntityTags?> conditions(
    ifMatch: Part<M, InRequest>,
    clock: Clock = Clock.System,
): Part<WriteConditions<M>, InRequest>
```

| Expression | Type Kotlin infers |
| --- | --- |
| `required` | `Endpoint<RequiredEdit, RenameError, Product>` |
| `optional` | `Endpoint<OptionalEdit, RenameError, Product>` |
| `required.client(http)` | `suspend Raise<RenameError>.(RequiredEdit) -> Product` |
| `required` handler's `input.conditions.ifMatch` | `EntityTags` |
| `optional` handler's `input.conditions.ifMatch` | `EntityTags?` |

[The inputs](AggregateInputs.kt) expose the cost of the type parameter.
`RequiredEdit` contains `WriteConditions<EntityTags>`. `OptionalEdit` contains
`WriteConditions<EntityTags?>`. At the client call site Kotlin infers the argument.

```kotlin
val save = required.client(http)
val edit = RequiredEdit(id, WriteConditions(EntityTags(tag)), body)
val updated = save(edit) // in Raise<RenameError>
```

`WriteConditions(null)` can be used in an optional edit. Passing it to
`RequiredEdit` fails at compile time. Covariance lets a single handler helper
consume either version when it only needs the write decision.

```kotlin
store.rename(id, body.name, conditions::allowsWrite)
```

The store must call the predicate with the current validators while holding the
same lock as the update. The aggregate delegates to the shared write evaluator.
If-Match takes precedence over the date, and If-None-Match may still veto a write.
The date part ignores invalid and repeated dates. A missing last-modification time
also leaves the date ineffective. See [RFC 9110 §13.1.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.4)
and [§13.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.2).

## What the Kotlin type can prove

[Tests](AggregateTest.kt) cover typed round trips, header documentation,
date precedence and rejection of malformed tags. A missing required If-Match
yields 428. Alongside a malformed If-None-Match, both problems yield 400.
Both examples share a declared error contract, so even the optional example
advertises 428. A public API could remove that unused alternative.

* `conditions(ifMatch = ifNoneMatch())` compiles. It fails **at run time when
  constructing the part** because the documented header name differs.
* A custom part can convert absence to a wildcard, e.g.
  `ifMatch().optional().transform({ it ?: EntityTags.Any }, { it })`.
  It passes the header-name check and returns a non-nullable value even when
  no field was sent. The test deliberately demonstrates this pitfall.
* The ordinary zero-argument `conditions()` remains the permissive read part.
  It cannot safely replace strict tag decoding on these writes.

For a library API I would prefer fixed aggregate constructors if custom If-Match
decoders have no concrete use case. Keep the individual parts when an application
needs to choose its fields or translate candidates to a storage predicate.

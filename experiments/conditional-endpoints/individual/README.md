# Individual fields on a product edit

These are alternative descriptions of the same PUT. Mount one per router.
Both use the staged shared `EntityTags` value and `Conditions.allowsWrite`.

| Policy | Generated input | Inferred client from `.client(http)` |
| --- | --- | --- |
| Require If-Match, as in the staged `writes.change` | `Change(id, expected, body, excluded = null)` | `suspend Raise<RenameError>.(Change) -> Product` |
| Allow omission, as in [individual.edit](EditRoute.kt) | [`Edit(id, body, expected = null, excluded = null, unmodifiedSince = null)`](Edit.kt) | `suspend Raise<RenameError>.(Edit) -> Product` |

```kotlin
Parts.Change(id, ifMatch(), json(), ifNoneMatch().optional())

Parts.Edit(
    id = id,
    body = json(),
    expected = ifMatch().optional(),
    excluded = ifNoneMatch().optional(),
    unmodifiedSince = ifUnmodifiedSince(),
)
```

In the first case Kotlin requires an `EntityTags` argument. A missing field
on the wire produces 428. The second gives the handler two `EntityTags?`
values and an `Instant?`. Malformed tag syntax still gives 400. We reuse
`RenameError` to compare the handlers. This overstates the optional route's
documented errors by a 428 it never emits.

The [date part](UnmodifiedSince.kt) has a nullable result because a repeated
or invalid date must be ignored. If-Match overrides the date, which is why the
required endpoint can omit it. If-None-Match can veto either update. See
[RFC 9110 §13.1.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.4)
and [§13.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.2).

```kotlin
val send = edit.client(http)
send(Edit(id, NewProduct("Split keyboard"), expected = EntityTags(tag)))
```

Individual parts let the application keep the version predicate beside
the other input fields, including direct access to candidates for a SQL
predicate. To apply all three fields, [the handler](EditRoute.kt) rebuilds
`Conditions` and passes a predicate to storage. The [test store](IndividualTest.kt)
reads the version and modification time, checks the predicate and writes
under one mutex. The test advances time one second per edit. Same-second
changes can escape date checks, so prefer a strong tag for lost-update protection.

**What can go wrong?** Swapping the two optional tag parts compiles. The
[test](IndividualTest.kt) sends a correctly typed edit through the swapped
encoder and a correctly wired server. The server sees If-None-Match instead
of If-Match and returns 412 where the intended request succeeds. Named
arguments make that mistake visible to a reader. An aggregate can centralize
the mapping and spare each handler from rebuilding it.

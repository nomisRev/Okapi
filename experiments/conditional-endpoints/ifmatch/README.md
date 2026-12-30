# Conditional writes using a typed request header

Run `python3 -B experiments/conditional-endpoints/run.py --wasm` at the repository root.
The [original PUT](../products/ProductRoutes.kt) takes a nullable header string,
parses one revision and passes it into one SQL statement. This experiment
accepts HTTP entity tags without teaching the header parser how products are stored.

## The endpoint declares the policy

From [ChangeRoute.kt](ChangeRoute.kt) and [Change.kt](Change.kt):

```kotlin
val change = Endpoint(Method.PUT, "products" / Path.long("id"), ok(json<Product>()), failures) { id ->
    Parts.Change(id, ifMatch(), json(), ifNoneMatch())
}
```

Kotlin infers `Endpoint<Change, RenameError, Product>`. The generated constructor
assembles a path capture, two headers and a JSON body. A client passes values
inside a `Raise<RenameError>` context. It can reuse a tag obtained from a GET.

```kotlin
val send = change.client(http)
val product = send(Change(id, IfMatch(tag), NewProduct("Split keyboard")))
```

| API in [IfMatch.kt](IfMatch.kt) | Purpose and composition |
| --- | --- |
| `ifMatch(): IfMatchPart` | A required `Part<IfMatch, InRequest>`. Documents the header, reads all field lines, writes one line. The client cannot omit the argument. |
| `ifMatch().optional(): Part<IfMatch?, InRequest>` | Opt into a route where omission means something. Only absence decodes to null. A malformed present field still fails before the handler. |
| `IfMatch(first, vararg more)`, `IfMatch.Any`, `IfMatch.None` | A list of tags, the wildcard and the empty list. A weak-only list has zero strong candidates. It cannot grant an unconditional write. |
| `expected.matches(current: Validators?): Boolean` | Check a current representation while holding a lock. Null means missing. `Validators()` means present without a tag, which satisfies only the wildcard. |
| `expected.fold(onAny, onStrongTags)` | Map the condition to a storage predicate when one SQL UPDATE suffices. The wildcard has its own branch. The other receives a copy of the strong candidates, possibly empty. |
| `ifNoneMatch(): Part<EntityTags?, InRequest>` | Companion field for the mixed-header case. After If-Match succeeds, `excluded?.weaklyMatches(current)` can still veto the PUT. |

The header part reports missing and malformed inputs. The endpoint maps those
problems through `failures.malformed`. The repository decides whether an
actual update occurred and the handler raises the declared mismatch on failure.

| Input on PUT | Result for an existing product with tag `"v1"` |
| --- | --- |
| No If-Match | 428 on this required route |
| `v1` or `"v1", *` | 400, invalid syntax |
| `W/"v1"`, `"v01"` or an empty list | 412 |
| `"a,b", W/"v1"` plus a second line `"v1"` | 200 |
| `*` | 200 for an existing product, 412 for a missing one in this store |
| `"v1"` plus If-None-Match `*` or `W/"v1"` | 412 |

[Common tests](IfMatchTest.kt) cover parsing, writing, optionality and
comparison. A syntactically valid but nonmatching tag is a failed
precondition. See [RFC 9110 §5.6.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-5.6.1),
[§13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1),
[§13.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.2.2)
and [RFC 6585 §3](https://www.rfc-editor.org/rfc/rfc6585#section-3).

## Who owns the write?

[LockedChangeTest.kt](LockedChangeTest.kt) runs two strategies against H2.

* **Locked read and update.** The Netty handler passes a version predicate
  into `Changes.rename`. The store uses `SELECT … FOR UPDATE`, checks both
  headers, then writes and commits on the same connection. Two writers
  with the same original candidates produce one winner and one typed
  mismatch. This costs a lookup and holds a row lock.
* **One UPDATE for If-Match alone.** The SQL test translates strong candidates
  into canonical product versions for `WHERE id = ? AND version IN (?, …)`.
  Values are bound parameters. The wildcard uses only the ID. An empty set
  affects zero rows. This example returns the row count. The full route
  also needs to enforce If-None-Match and return the updated product.

The predicate signature cannot enforce transaction ownership. Calling it
before acquiring a lock and writing later reintroduces the lost update.

## Open choices

The [staging script](stage.py) exposes the parsed tag list internally in the
temporary checkout so the write path reuses the existing parser. The extra
`IfMatch` wrapper distinguishes the empty list from the existing wildcard
representation. Sharing one richer tag type across reads and writes could
remove it. The current `EntityTags` used for the optional exclusion also
has reference equality, so compare match behavior on decoded values.

The sample's `.malformed` maps every other decoding problem to Invalid,
including unrelated body errors. An API needing distinct 413 or 415 errors
would preserve those in its own mapping. The required header policy lives
in the part and the error contract. A route with auth or existence policies
that must run before handling missing conditions could choose the optional
part and raise 428 in its handler. This PUT example covers tag conditions only.

# Can request parts declare their own errors?

The [previous comparison](../current/README.md) exposes a hole. Leave off
`.errors(missingMatch)` and the handler is still protected, but a client gets
`UnexpectedStatus` for 428 and OpenAPI omits it. Option C asks the parts to
supply this information as they compose. This is a separate question from
the older deferred rendering experiment for reads.

There are three different counts. A rename can fail with **five statuses**.
A client might need **two recovery paths**. A single request can contain
**four invalid fields**. Changing one count need not change the others.

## Start with the grouped contract (C2)

```kotlin
val put = Endpoint.put { "products" / long("id") }
val payload = json<NewProduct>().limit(128)

val reported = put
    .checkedParameters { id -> Parts.Rename(id, requiredMatch(), payload) }
    .errors(Status.PreconditionFailed)
    .returns(ok(json<Product>()))
```

[This declaration](src/Grouped.kt) uses the existing generated constructors.
`id` is a path part for `Long`. The nested [fixed aggregate](../conditions/FixedParts.kt)
requires If-Match and accepts an optional If-None-Match. The handler gets a
`Rename` with decoded values. The equivalent longer spelling is
`.parameters { … }.reportProblems()`. Both spellings opt into a JSON contract.

```kotlin
val route = reported.server { edit ->
    store.rename(edit.id, edit.body.name, edit.conditions::allowsWrite)
        ?: raise(Status.PreconditionFailed)
}

val send = reported.client(http)
// Inferred callable signature
// suspend context(Raise<RequestProblems>, Raise<Status.PreconditionFailed>)
//     (Rename) -> Product
```

The [example store](../current/contract/Contract.kt) checks the selected
representation during the mutation. A missing required header is a 428 before
the handler. A syntactically valid tag which fails that check gives 412.
A wildcard can satisfy If-Match when a representation exists. Requiring a
specific revision would be a further policy. See [RFC 9110 §13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1)
and [RFC 6585 §3](https://www.rfc-editor.org/rfc/rfc6585.html#section-3).

[Reports.kt](http/Reports.kt) derives the statuses at declaration time. It
adds one piece of metadata to a tag part in the staged tree, the status for
a missing required field. The generated record already collects field metadata.
The body contributes 413 and 415, these inputs admit 400, and a required tag
adds 428 once. Making all conditions optional drops 428 from the declared
responses. Both clients have the same request error type.

One `oneOf` output supplies all these cases, one `.malformed` callback builds
the report, and one `Raise<RequestProblems>` receives it. This consumes one
independent error slot. The client checks that the status agrees with the
issues and that their kinds are allowed by the endpoint. A contradictory
report fails decoding with `Rejected`. The handler also sees this error type
in its Raise context because these are ordinary endpoint errors.

## Keep every status independent (C1 and C3)

```kotlin
val rename = put.request { id ->
    Parts.Rename(id, requiredFields(), payload.input())
}

val strict = rename.independent(plain)
    .errors(Status.PreconditionFailed)
    .returns(ok(json<Product>()))

val send = strict.client(http)
// suspend context(Raise<InvalidRequest>, Raise<LargeRequest>,
//     Raise<UnsupportedMedia>, Raise<MatchRequired>, Raise<Status.PreconditionFailed>)
//     (Rename) -> Product
```

[C1](src/Independent.kt) keeps the current UTF-8 text responses. Kotlin can
check that callers handle 428, and can infer its absence for the optional
variant. Adjacent messages in one string lose their field structure.

C3 changes only `.independent(plain)` to `.independent(detailed)`. Now
400 raises `InvalidFields` and 428 raises `MissingFields`, both carrying
`List<InputIssue>`. 413 and 415 retain text. [The scoped exchange](test/CompositionTest.kt)
recovers only `MissingFields` and lets the others propagate. Mixed failures
reach `InvalidFields` even if one of the issues is a missing precondition.

The existing builder permits one global malformed-input mapper. C3 adds
[a per-status mapper](http/RejectionCase.kt) in the scratch copy and adjusts
OpenAPI for its media types. A global mapper takes precedence. Declaring a
business 400 alone does not opt into rendering bad inputs. A production
version would need to preserve the mapping through output decorators,
check the payload against the status on decode and prevent competing mappers.

### Where inference works and where it stops

* Ordinary `Part<A, InRequest>` carries the decoded type and direction.
  By the time `.parameters` returns `EndpointInput<K, I>`, the individual
  fields are gone from its type. Runtime metadata cannot add a new
  compile-time context parameter to that value.
* [InputField](http/Fields.kt) carries two covariant markers, one for the
  body errors and one for the required condition. For each marker,
  `Nothing` means absent. A [generated sibling constructor](generator.kt.txt)
  infers common marker types across all fields. The same marker on two
  fields contributes one case. Nesting works the same way.
* `Collected` freezes those types invariantly. Four overloads pick one
  of four existing error descriptions. An explicit annotation can widen
  a marker and claim a phantom 428. A declaration-time check compares
  the chosen cases with the metadata and refuses this.
* There is one extra generated constructor per nonempty record. With
  this approach, n independently optional groups can require 2ⁿ finishing
  overloads. Adding another field from a known group costs no overloads.
  An open set of user-defined errors would require a different design.
* The marker experiment covers literal paths and one capture, whole bodies
  and selected field adapters. All nested parts must participate. Ordinary
  and marked constructors cannot be mixed freely. The grouped version
  reuses existing paths and constructors, including transformations.

### Several business errors in one call

```kotlin
val business = errors(Status.NotFound)
    .errors(Status.Conflict)
    .errors(Status.PreconditionFailed)

val edit = put.checkedParameters { id -> Parts.Rename(id, requiredMatch(), payload) }
    .errors(business)
    .returns(Status.NoContent)
```

[Both variants](test/CompositionTest.kt) expose 400, 413, 415, 428, 404, 409
and 412. The grouped version takes four slots, the independent version seven.
An explicit second 428 fails when composing the descriptions. Different
business and decoding errors sharing 400 would need a single agreed wire
schema or a discriminator. Two decoders selected by the same status are
ambiguous. Authentication retains its own context.

The current finishers allow nine independent errors. Four automatic cases
leave five more. The [negative fixture](Rejected.kt.txt) checks that the
tenth fails at `.returns`. The diagnostic points at the deprecated integer
overload and gives poor guidance. It also checks that a marked field cannot
silently flow into legacy `.parameters` and that the required client cannot
be called without handling `MatchRequired`.

## Several failures in one request

[Batch](inputs/Batch.kt) deliberately requires both If-Match and If-None-Match
to exercise duplicate statuses. This is a decoder stress test. The rename
endpoint requires only If-Match. The tests alter encoded requests because
a typed client always supplies required fields.

| What arrives | HTTP | Issues in the grouped response |
| --- | --- | --- |
| Both required headers missing | 428 | MissingCondition twice, with distinct names |
| Missing Count and broken JSON | 400 | Invalid twice, header then body |
| Both tags missing, bad Count and broken JSON | 400 | MissingCondition twice, Invalid twice |
| Missing If-Match and unsupported media | 400 | MissingCondition, UnsupportedMedia |
| Unsupported media alone | 415 | UnsupportedMedia |
| Oversized body with invalid headers | 413 | TooLarge alone, before record decoding |
| Invalid credentials and missing If-Match on the secured example | 401 | No input report |

[Record.read](../../../http/src/Record.kt) reads independent parts in sequence
and collects their rejections. [The current router](../../../http/src/Readings.kt)
selects the shared status when all agree and 400 for mixed statuses. The
experiments keep that local policy. No promise is made to inspect every JSON
property, collect errors after the body limit or execute dependent business
checks on invalid input. A status is deduplicated in the declaration. Each
failure remains in the list, in record order.

A report carries location, name, kind, a missing flag and safe guidance.
The example deliberately avoids echoing decoder messages or input values.
[The recovery test](test/MultipleTest.kt) handles a pure 428 and propagates
the entire mixed report so the caller can show every issue. Handling just
the first missing header would hide unrelated failures.

## What to keep

Try the grouped contract first for APIs that want a structured report.
Keep explicit independent errors for callers with distinct recovery needs
or an existing text contract. The grouping and the JSON format are separate
choices. The prototype couples them for the comparison. A library API should
let the endpoint choose its representation.

Before promotion, give parts explicit rejection metadata independent of
documentation, centralize status selection, define how custom kinds and
unknown peer issues decode, and specify a bound on report size. The prototype
recognizes only its four request statuses and whole requests. Its enum and
metadata assumptions are unsuitable for arbitrary custom parts. Domain
validation after successful decoding can use its own accumulation strategy.

## Reproduce from the repository root

```sh
python3 -B experiments/conditional-endpoints/contributions/run.py --wasm
python3 -B experiments/conditional-endpoints/contributions/run.py --grouped-only
```

The [runner](run.py) stages the previous experiment against `26a04b3` in a
temporary copy. The first command runs JVM, browser WasmJS and the three
JVM compiler checks. Omit `--wasm` for JVM only. The second isolates C2 with
unchanged KSP, router and OpenAPI code. The earlier Netty test still covers
the explicit baseline. The new cases exercise real in-process routes and
clients, including [authentication](test/GroupedTest.kt).

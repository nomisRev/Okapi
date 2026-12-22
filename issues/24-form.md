# 24. URL-encoded form bodies

**Design for review, 2026-12-22.** Shares [validation](27-validation.md) with query parameters. The [runnable experiment](../experiments/forms/README.md)
changes a temporary copy only. [Issue 25](25-multipart.md) reuses the same text fields for uploads.

## One value in the handler and the client

A form is one request body. Each field has the same scalar conversions, defaults and multiplicity as
a query parameter. A query and a form can even have the same name without reading each other's values.

```kotlin
@Parts
data class Draft(val title: String, val tags: List<String>, val copies: Int, val note: String?)

val title = Field.string("title")
val draft = form(Parts.Draft(
    title = title,
    tags = Field.string("tag").list(),
    copies = Field.int("copies").default(1),
    note = Field.string("note").nullable(),
))

val save = Endpoint(POST, "drafts", ok(text())) { draft }
val route = save.server { value -> repository.save(value) }
val submit = save.client(http)
val id = submit(Draft("Café + A&B=~*", listOf("", "x,y"), 1, null))
```

The body is `title=Caf%C3%A9+%2B+A%26B%3D%7E*&tag=&tag=x%2Cy`. The client sends
`Content-Type: application/x-www-form-urlencoded`. Neither the omitted default nor the absent note
occupies a field. An empty tag and a tag containing a comma survive the round trip.

For one field use `form(Field.string("code"))`. For two, no generated class is needed.

```kotlin
val tokenRequest = form(Parts.Pair(Field.string("grant_type"), Field.string("code")))
val update = Endpoint(POST, "drafts" / Path.int("id"), noContent()) { id ->
    Parts.Pair(id, draft.limit(32_768))
}
```

The token request illustrates wire names only. The OAuth module will choose the fields for each flow.
For [Compose HTML](20-compose-html.md), the same `title.name` can supply the input's name.
This is the explicit alternative to the earlier `form<NewTodo>()` sketch. A serializer-based shorthand
would need conventions for nested values, collections, missing fields and defaults. Start with the
existing scalar and record rules. Decide on shorthand after trying the OAuth and HTML examples.

## Keep the field in its body

The problem with making `Field` another `Query` is that a bare field would fit any endpoint input.
The experiment widens only the generic machinery shared by records and their members.

```kotlin
sealed interface Place
sealed interface InRequest : Place
sealed interface Anywhere : InRequest
sealed interface InMultipart : Place
sealed interface InForm : InMultipart

interface Part<A, out W : Place> // same read, write and docs
object Field : Parameters<InForm>(In.Field)
fun <A> form(fields: Part<A, InForm>): FormBody<A>
fun <A> multipart(fields: Part<A, InMultipart>): FormBody<A>
// FormBody<A> is a Part<A, InRequest> with limit(bytes).
```

`Part` is covariant in its location. `InForm` fits both encodings. A file fits only `InMultipart`.
An endpoint still requires `InRequest`, a response still requires `Anywhere`. Mixing a header and
a field infers the common supertype `Place`, which fits neither wrapper. The compiler rejected each
of these in the [negative test](../experiments/forms/Misuse.kt).

```kotlin
form(Field.file("scan"))
form(Query.string("title"))
val bare: Part<String, InRequest> = Field.string("title")
multipart(Parts.Pair(Field.file("photo"), Header.string("X-Trace")))
```

This costs a wider bound in [Part.kt](../http/src/Part.kt), [Record.kt](../http/src/Record.kt)
and the [KSP generator](../http-ksp/src/PartsProcessor.kt). The same generated constructor works
inside and outside a form. No new annotation or getter is required. The diagnostics mention
`InForm` or `InMultipart` and sometimes also report inference failures. Test with the FIR checker
and existing misuse suite before accepting that cost. An alternative is to keep the current bounds
and check a record's locations at run time, when `form(...)` is built. That leaves bare fields usable
as endpoint inputs unless more checks are added.

Expose one outer `Doc(In.Body, ...)` with child field docs. This preserves the existing check against
two bodies, the receiver's byte limit and the rule that a body owns its content type. Duplicate field
declarations fail at run time when building the record. [OpenAPI](4-openapi.md) can describe an object
with required properties and arrays for repeated names under the request body's media type.
Keep field information structured through transformations. Never infer schema from display strings.

## How to read and write it

- Follow [WHATWG URL 5.1 and 5.2](https://url.spec.whatwg.org/#application/x-www-form-urlencoded).
  Split bytes at `&`, skip empty segments and split each remaining segment at the first `=`.
  A bare name has an empty value. Replace `+` with space before percent decoding. Preserve malformed
  escapes literally and use replacement decoding for invalid UTF-8. Write UTF-8 bytes with space as
  `+`, literal plus as `%2B`, `*` unchanged and `~` as `%7E`. The URL target encoder differs here.
- Use an ordered sequence of pairs. Match names case-sensitively. A scalar takes one occurrence.
  A list takes all occurrences in order without splitting commas. An absent list is empty.
  Optional and default apply only to absence. Ignore undeclared fields for a typed record.
- Parse once after the existing bounded receiver has assembled the bytes. Its default is one MiB.
  With the form content type, zero bytes means zero fields, even when an engine supplies `Content.Empty`.
  This lets an all-default form round-trip. Without a type, keep the current fallback for bytes and
  report a missing body for `Content.Empty`. Verify both cases on real engines.
- A wrong media type or explicitly incompatible charset gets 415. The proposed first version reads
  UTF-8. Too many bytes gets 413. Missing, duplicate or invalid field values are `Problem(In.Field, ...)`
  with the wire name. Accumulate independent failures and reuse the endpoint's `malformed` policy
  or default 400. A domain error raised by the handler remains a separate declared case.
- For a browser form with invalid numbers, the original text may matter. The current `malformed`
  callback gets problems only. Decide separately whether to offer raw ordered pairs for applications
  that want to redisplay invalid input. Avoid echoing a whole submitted form in diagnostics.

The earlier local comparisons informed the choice. http4s `UrlForm.scala` groups multiple values per key
and uses query encoders. http4k `lens/webForm.kt` binds typed form fields and filters empty strings in
its field lens. Here `Field.string` keeps the empty value so a browser can distinguish clearing an input
from leaving a control out.

## Implementation after review

1. Decide on `Field`, the location hierarchy and a request-only `FormBody`. If accepted, widen the
   bounds together and run KSP and FIR regression tests. Keep form-specific storage off unrelated
   requests. The experiment reuses an isolated query builder for text fields as a shortcut.
2. Add the byte codec, nested documentation and error mapping to `http`. Add the URL Standard rows
   to [standards.md](../docs/standards.md) with the implementation. No platform dependency is needed.
3. Exercise the [prototype cases](../experiments/forms/Main.kt) on all targets and live engines. Add
   empty names, missing content type, malformed UTF-8, cut escapes, exact limits, repeated keys
   interleaved with other keys, same-named query and field, and a custom scalar. Compare bytes
   with `URLSearchParams` and submit a plain HTML form. Verify body limits with chunked input.
4. Use this representation in the OAuth example and a Post/Redirect/Get example. File controls
   belong to the [multipart design](25-multipart.md).

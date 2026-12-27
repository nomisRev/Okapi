# Typed request and response examples

Give an endpoint the values one would pass to its client and return from its handler.
The application supplies the story. The endpoint already knows how to put it on the wire.

```kotlin
val created = UserApi.save.example(
    SaveUser(42, "rev-A", NewUser("Ada Example")),
    Saved.Created(User(42, "Ada Stored"), "/users/42"),
    name = "created",
)

val request = UserApi.save.requestExample(SaveUser(17, null, NewUser("Grace")))
val updated = UserApi.save.responseExample(Saved.Updated(User(17, "Grace")))
val invalid = UserApi.save.errorExample(ApiError.Invalid(["name is blank"]), name = "invalid")
```

These are ordinary extensions on `Endpoint<I, E, O>`. All four compile in the private
build. The [probe](Examples.kt) returns a detached sample and adds it to the generated
document with `openApi(info, [UserApi.save]).add(created)`. The [library API](../../docs/openapi.md#typed-examples)
now returns an endpoint directly, so use `openApi(info, [created])` there.
Separate names keep `requestExample("hello")` and `responseExample("hello")` unambiguous
on an echo endpoint. Making every argument optional with `null` defaults would lose
the distinction between an absent example and an explicit JSON null.

| Supplied value | Where the example lands on `PUT /users/{id}` |
|---|---|
| `SaveUser` | Path `id` gets the number `42`, header `If-Match` gets `rev-A`, JSON request gets `{"name":"Ada Example"}` |
| `Saved.Created` | Only the 201 response gets `Location: /users/42` and JSON `{"id":42,"name":"Ada Stored"}` |
| `Saved.Updated` | Only the 200 response gets the updated user |
| `ApiError.Invalid` | Only the 422 response gets the error body |

The [tests](ExamplesTest.kt) also send the created request through an in-memory server
and compare its decoded input and encoded response with the example. No handler has to
run to generate the document. Pairing two values does not prove a handler returns one for
the other.

## What other frameworks do

Paths below are relative to the [source checkouts and revisions](../../research-frameworks/README.md).

| Framework | What an author writes | What we can reuse |
|---|---|---|
| [TypeSpec](https://typespec.io/docs/standard-library/examples/) | `@opExample` with optional `parameters` and `returnType` | Closest fit. Split a whole operation into parameters, body and responses by status and media. See `typespec/packages/compiler/lib/std/decorators.tsp:646` and `typespec/packages/openapi3/src/examples.ts:44`. |
| Tapir | `.example(t)` or named examples on a typed input or output | Encode with the same codec. See `tapir/core/src/main/scala/sttp/tapir/EndpointIO.scala:128` and `tapir/docs/apispec-docs/src/main/scala/sttp/tapir/docs/apispec/package.scala:30`. |
| [http4k](https://www.http4k.org/ecosystem/http4k/reference/contracts/) | `receiving(bodyLens to value)` and `returning(status, bodyLens to value)` | Build messages through the lens. Our output variant already selects the status. See `http4k/core/api/openapi/src/main/kotlin/org/http4k/contract/routeMeta.kt:83`. |
| ZIO HTTP | Named values on codecs, optional fallback from schema defaults | Reuse names. Defaults alone cannot capture business scenarios. See `zio-http/zio-http/shared/src/main/scala/zio/http/codec/HttpCodec.scala:313` and `endpoint/openapi/OpenAPIGen.scala:145` under the same HTTP directory. |
| Ktor | Media type and operation builders accept document values and named Example Objects | Good targets for generation. See `ktor/ktor-shared/ktor-openapi-schema/common/src/io/ktor/openapi/MediaType.kt:78` and adjacent `Operation.kt:1583`. |
| [FastAPI](https://fastapi.tiangolo.com/tutorial/schema-extra-example/) | `openapi_examples` on a parameter or request body | Keep examples local to the operation, separate from reusable schema annotations. See `fastapi/fastapi/openapi/utils.py:211,244`. |

### Why keep the two sides independent?

[census.py](census.py) counted 81,651 operations in 1,547 OpenAPI 3 files from the
2026-12-03 OpenAPI-kt corpus. Of 23,317 operations with explicit examples, 13,061 had
only response examples, 4,848 only request examples and 5,408 both. 2,250 included
a 4xx or 5xx body. Of 4,116 with examples on both bodies, 2,930 shared at least one
name. A shared key can be as generic as `default`. It does not establish a causal link.

This counts `example` and `examples` on path-level and operation parameters and on
request and response media types. It follows local references and counts fixed methods
under `paths`. It skips schema-only examples, parameter content, response headers,
external references and additional operations. It does not reconcile parameter overrides.

## What the library could derive

1. Use [Part.write](../../http/src/Part.kt) with `Outgoing`, the same path as
   [Endpoint.encode](../../http/src/Endpoint.kt), while captures still have names.
   This preserves `a/b` before path escaping, repeated enum query values and omitted
   defaults. Convert scalar text to schema values with the existing default conversion
   in [Values.kt](../../http-json-schema/src/Values.kt). The probe only handles simple
   primitives and arrays.
2. Use [Output.response](../../http/src/Middleware.kt) on `output` or `errors`. This
   already selects status, headers, body and representation. Parse the actual buffered
   JSON or text once. The test preserved a custom `via` discriminator and explicit JSON
   `null`. No new KSP work, reflection or parallel serializer is needed.
3. Use the default representation unless the author selects one. The same string can
   pass the text branch and fail the JSON branch. Never copy a value across all media.
4. For a library version, return a copy of the endpoint with immutable example data on
   its documentation. Keep it through `documented`, `given` and `secured`. Build examples
   directly in [Parameters.kt](../../http-openapi/src/Parameters.kt) and
   [Content.kt](../../http-openapi/src/Content.kt). Avoid retaining mutable messages,
   credentials or application objects. Only include documented fields and exclude
   authentication material. Start with buffered JSON, text, parameters and response
   headers. Leave cookies, multipart, binary and streams for separate designs.

**Validation has three layers.** In a separate compile probe Kotlin rejected `NewUser`
where `SaveUser` was expected, `User` for `Saved`, and `Saved.Updated` for `ApiError`.
At run time the encoder checks the chosen representation. But a positive-only query
transform could write `-1` and reject it on read. A two-byte body limit let `"large"`
through both part directions and the server rejected it with 413. Check read-side rules
and byte limits for valid requests before publishing them. An error response example
can stand alone even when no valid typed request can express the failure.

## OpenAPI 3.2 and viewers

Use named [Example Objects](https://spec.openapis.org/oas/v3.2.0.html#example-object)
with `dataValue` on each parameter, header and media type. A shared name is a convention.
Viewers can select each example independently. Keep the shared JSON Schema untouched.
Use `serializedValue` when exact serialized text is needed. The legacy `value` cannot
coexist with `dataValue` on one Example Object.

[Chrome probe](viewers.mjs) with the generated page, local assets and intercepted requests
for the single `created` example, including a distinct request and response name field.

| Viewer | Native `dataValue` | Using `value` instead |
|---|---|---|
| Scalar 1.89.0 | Displayed both and sent the correct PUT | Same |
| Swagger UI 5.36.0 | Neither body populated. Execute stopped at missing required ID | Displayed both and sent the correct PUT |
| Redoc CE 3.4.2 | Displayed both, read-only | Same |

A seventh run used Swagger UI's `wrapActions.updateJsonSpec` to translate just those
Example Objects in memory. It sent the same path, header and JSON as Scalar using the
original 3.2 document. The [production adapter](../../http-openapi/src/SwaggerExamples.kt)
also visits components and additional operations. The browser test now exercises
the generated page and checks that schema examples and nested payload fields are untouched.

## Reproduce from the repository root

```sh
sh experiments/openapi-examples/run.sh
work=build/typed-examples.XXXXXX  # substitute the directory printed above
# Once for the official schemas and pinned viewer assets. Requires Chrome and Docker.
sh scripts/test-openapi.sh --viewers
uv run --no-project --with jsonschema==4.25.1 python experiments/openapi-examples/check.py "$work"
node experiments/openapi-examples/viewers.mjs "$work"
python3 experiments/openapi-examples/census.py ~/Developer/OpenAPI-kt/exploration/build/census-2026-12-03/specs
```

Six JVM tests passed. [check.py](check.py) checked five generated OpenAPI documents
and separately validated 24 example placements against their schemas, including
the created example in both the standalone and combined documents.

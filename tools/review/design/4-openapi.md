# 4. OpenAPI from the endpoints

**Implemented.** [Generate an OpenAPI document](../../../docs/openapi.md) describes the API and its limits.
See the [example document](../../../examples/example/testResources/openapi.json) and [verification](#verification).
The original proposal below records the design. The implementation uses serialization descriptors
directly for maps and nullable types, and keeps the public scheme types alongside `OAuth2`.
Forms and multipart use their existing field descriptions. Event streams describe parsed events,
with the encoded payload in the data field. The [shared JSON Schema module](../../../documentations/http-api-description/src)
owns value and serializer derivation, constraints, references and definitions. OpenAPI supplies
the reference location and discriminator mapping. A document generator can select Draft 7,
the basis of the [AsyncAPI Schema Object](https://www.asyncapi.com/docs/reference/specification/v3.1.0#schemaObject),
without depending on `http-openapi`.

## Problem

An endpoint is a value, so the API can describe itself the way Tapir's `OpenAPIDocsInterpreter` does.
Most of what an OpenAPI document needs is already there:

- `Operation` (`http/src/Endpoint.kt`) has `method` and `path`. `Path.captures` gives the captures.
- `Endpoint.input.docs` (`List<Doc>`, `http/src/Part.kt`) gives the location, the name, whether it is required, the media types, the limit and `streamed` of each part.
- `Output.cases` (`List<CaseDoc>`, `http/src/Output.kt`) gives one status and its docs for each success and each error.
- `Secured` (`http/src/Security.kt`) gives the scheme (bearer, basic, apiKey, or oauth2 with its `OAuthFlow`s) and the scopes.

Two things are missing:

1. **Schemas.** `Doc.type` is a string for people (`"integer"`, `"application/json"`). A body has no JSON Schema, and a parameter has no `format`.
2. **What a person writes.** An endpoint or a part has no summary, description, tag, operationId or deprecated flag.

## Decisions

- **The metadata is a builder on the value, as in Tapir:** `Endpoint(…).documented(summary = …, tags = […])`. There is no KDoc read by KSP and no separate map.
  It is called `documented` because `describe(): String` is taken, and `info` means something else in OpenAPI.
- **OpenAPI 3.2, as JSON.** 3.2 keeps the JSON Schema 2020-12 of 3.1, so nullability is `type: [x, "null"]`. There is no YAML.
  3.2 is chosen for what 3.1 cannot say:
  - the `query` field of a path item, for `QUERY` (#1);
  - `additionalOperations`, for any other method that an open `Method` allows;
  - `itemSchema`, for a body that is a stream of values: `lines()` and `events()`.
- **No Redoc or Swagger UI for now.** This issue makes the document and nothing that serves it. A page can come later as its own issue: it needs only `openApiJson(…)` and two `GET` endpoints, and Redoc's and Swagger UI's support for 3.2 is to be checked then.
- **The core gets a schema model and no JSON dependency.** Rendering lives in a new module, `http-openapi`.
- **The document is a `JsonObject`, not a typed OpenAPI model.** That is less code, and golden tests pin the output.
- **The routes that serve the documentation are not in the document they serve**, as in Tapir.

## Design

### Core `http`: a schema model

A new file, `http/src/Schema.kt`, holds a small model of JSON Schema that does not depend on how it is written:

```kotlin
sealed interface Schema {
    data class Primitive(val type: Type, val format: String? = null) : Schema   // Type: enum String, Integer, Number, Boolean
    data class Enumeration(val values: List<String>) : Schema
    data class Array(val items: Schema, val unique: Boolean = false) : Schema
    data class Map(val values: Schema) : Schema
    data class Nullable(val schema: Schema) : Schema
    /** A body of kotlinx.serialization: `http-openapi` walks the descriptor. */
    class Described(val descriptor: SerialDescriptor) : Schema
    data object Binary : Schema   // bytes, a stream of bytes
    data object Any : Schema      // a Body(mediaType, encode, decode) of your own
}
```

- **`Scalar` gets `val schema: Schema`.** Each scalar of the standard library has its own:

  | Scalar | Schema |
  |---|---|
  | int | `integer`, format `int32` |
  | long | `integer`, format `int64` |
  | uint, ulong | `integer` with `minimum: 0` |
  | float | `number`, format `float` |
  | double | `number`, format `double` |
  | uuid | `string`, format `uuid` |
  | instant | `string`, format `date-time` |
  | duration | `string`, format `duration` |
  | enum | `Enumeration` |

  `Scalar.transform` keeps the schema. The public constructor `Scalar(type, parse, render)` takes a `schema`, which defaults to `Primitive(String)`.
- **`Doc` gets `schema`, `description` and `default`.** `type` stays: `describe()` and the checks in `Described.init` use it. `notRequired()` copies the new fields.
- **`Parameter.list()`** has the schema `Array(scalar.schema)`. **`set()`** adds `unique = true`. **`default(value)`** records the rendered value.
- **Bodies.** `Wire` gets `descriptor: SerialDescriptor?`, and `Codec.wire(serializer)` keeps `serializer.descriptor`. Each body has a schema:
  - `json<User>()` is `Described(…)`.
  - `text()` is a string.
  - `bytes()` and `stream()` are `Binary`.
  - `lines()` and `events()` (`http/src/Stream.kt`) carry the schema of their element. In 3.2 that is the `itemSchema` of the media type (`application/jsonl`, `text/event-stream`), and not a `schema`.
- **Descriptions on parts:** `Parameter.description(text)`, `Capture.description(text)`, `Body.description(text)` and `Case.description(text)`. Each returns a value of the same kind, so `optional()` and `default()` can still follow.
- **The documentation of an endpoint:**
  ```kotlin
  class Documentation(val summary: String?, val description: String?, val tags: List<String>, val id: String?, val deprecated: Boolean)

  fun <I, E, O> Endpoint<I, E, O>.documented(
      summary: String? = null, description: String? = null, tags: List<String> = [], id: String? = null, deprecated: Boolean = false,
  ): Endpoint<I, E, O>
  ```
  `Operation` gets `val documentation: Documentation`, and `Described` holds it. `Secured.documentation` is that of its endpoint, so `documented(…)` can come before or after `secured(…)`.
- **What a scheme is:** `Bearer`, `Basic` and `ApiKey` are private, so `http-openapi` cannot tell them apart. They become public, read-only subclasses of the sealed `Security`: `Security.Bearer`, `Security.Basic(realm)`, `Security.ApiKey(key)`, next to the `OAuth2` that is public already. `http-openapi` reads them with a `when`. Their `read`, `write` and `challenge` stay internal, and `Security.bearer()` and the other functions stay the way to make one.
- **The template of a path:** `/users/{id}`. `Path.show()` writes it already. It becomes public as `Path.template`.

### The `http-openapi` module (kmp/lib: jvm, macosArm64, wasmJs)

`module.yaml` follows that of `http-fetch`: it depends on `../http` (exported), has serialization enabled, `CollectionLiterals`, and Kotlin 2.5.0. It is added to `project.yaml`.

```kotlin
class ApiInfo(val title: String, val version: String, val description: String? = null)

fun openApi(info: ApiInfo, operations: List<Operation>, servers: List<Origin> = []): JsonObject
fun openApiJson(info: ApiInfo, operations: List<Operation>, servers: List<Origin> = [], json: Json = Json { prettyPrint = true }): String
```

- **Paths:** operations with the same template are one path item.
- **Parameters:** each `Doc` in `Path`, `Query` or `Header` becomes `{name, in, required, schema, description}`. A capture is always `required: true`.
- **The request body:** the body's `Doc` becomes `requestBody.content[mediaType].schema`, and `required` is that of the doc. A body in more than one media type (`json or cbor`) has one entry for each, with the same schema.
- **Responses:** each `CaseDoc` becomes `responses[code]`. Its header docs go in `headers`, and its body doc goes in `content`. We always write a description, using the case's own, else `status.reason`, else `""`. [OpenAPI 3.2, 4.17](https://spec.openapis.org/oas/v3.2.0.html#response-object) makes the description optional.
  - **What the library answers by itself:** a request that cannot be read gets a `400 text/plain`, unless `malformed` makes it one of the errors. A body that is too large gets a 413, and one of another media type a 415. These go in the document when the errors do not declare them.
  - **A `Secured` operation:** it gets a `401` unless one is declared, with `WWW-Authenticate` when the scheme has a challenge.
- **Security:** the distinct schemes go in `components.securitySchemes`. `Security` already has `equals`, so two endpoints with the same scheme share one entry. The names are `bearer`, `basic`, `apiKey_<name>` and `oauth2`. The types:

  | Scheme | Type in OpenAPI |
  |---|---|
  | bearer | `http`, scheme `bearer` |
  | basic | `http`, scheme `basic` |
  | apiKey | `apiKey` in a header or the query |
  | oauth2 | `oauth2`, with `flows` from `OAuthFlow` |

  Each `Secured` operation has `security: [{name: scopes}]`.
- **JSON Schema** (`src/JsonSchema.kt`): a `SerialDescriptor` is walked by its `kind`:
  - `CLASS` and `OBJECT` are objects. A property is required unless `isElementOptional`, and it is nullable when `isNullable`.
  - `LIST` is an array, and `MAP` is `additionalProperties`.
  - `ENUM` is an `enum` of the names of its elements.
  - An inline class (`isInline`) is what it holds.
  - `SEALED` is a `oneOf` of its subclasses. `discriminator.propertyName` is the `classDiscriminator` of the format's `Json` (`"type"` by default), and each subclass has that property as a `const`.
  - `CONTEXTUAL` and `OPEN` are any value.
  - Every class with a name goes in `components.schemas` under the last segment of its `serialName`, with a number added when two collide, and is used as a `$ref`. A class that is being walked is a `$ref` too, so a type that contains itself ends.
  - Nullable is `type: [x, "null"]`, and for a `$ref` it is `oneOf: [$ref, {type: "null"}]`.
- **Methods:** each method has its own field in the path item (`get`, `put`, …, `query`). A method without one goes in `additionalOperations` under its name.
- **operationId:** `documentation.id`, else the method and the words of the path in camel case: `getUsersId`. Two operations with the same id are refused when the document is made.

## Order

Each step is green before the next one starts.

1. **A bare document.** `http-openapi` with `openApi()`: the methods, the paths, the statuses and their reasons. A golden test of an API of two endpoints.
2. **Parameters.** `Scalar.schema` and `Doc.schema`; captures, query parameters and headers; `list`, `set`, `optional` and `default`.
3. **Bodies.** The descriptor in `Wire` and `JsonSchema.kt`: components and `$ref`, sealed types, nullability, a type that contains itself, more than one media type, streams.
4. **Errors, and what the library answers by itself.** The cases of the errors, `malformed`, and the 400, 413 and 415.
5. **Security.** `securitySchemes`, `security` with its scopes on each operation, and the 401.
6. **What a person writes.** `documented(…)`, `description(…)`, the operationId, tags and deprecated.
7. **Documentation.** `docs/openapi.md` describes what becomes what in OpenAPI, and the limits: only a body of kotlinx.serialization has a schema of its own, and a `Body(mediaType, …)` of your own is any value unless it is given one.

## Things to settle before starting

- **Settled: the name is `documented`.**
- **Settled: OpenAPI 3.2.**
- **Settled: the schemes become public subclasses of `Security`.** `@GeneratedApi` is the opt-in marker for what the KSP processor's generated code calls, and the documentation is no such code. An `internal` API with a friend module may not work across Amper modules.
- **Settled: no Redoc or Swagger UI in this issue.**
- **The order with #2.** `MediaType` changes `Doc.mediaTypes`. If #2 lands first, the document reads `MediaType.toString()`. If not, it reads the strings as they are, and #2 changes one place.
- **The order with #1.** Before #1, `Method` is an enum and `additionalOperations` is never needed. After it, a `QUERY` endpoint goes under `query`, and an unregistered method goes in `additionalOperations`.

## Affected

- Core: `http/src/Part.kt` (Scalar, Doc, Parameter), `http/src/Format.kt` (Wire, Codec, Body), `http/src/Stream.kt`, `http/src/Path.kt` (template, `Capture.description`), `http/src/Output.kt` (`Case.description`), `http/src/Endpoint.kt` (Documentation, Described), `http/src/Security.kt` (public scheme subclasses, `Secured.documentation`), and the new `http/src/Schema.kt`.
- The new module: `documentations/http-openapi/module.yaml`, `documentations/http-openapi/src/{OpenApi.kt, JsonSchema.kt}`, `documentations/http-openapi/test/`, and `project.yaml`.
- The example: `examples/example/src/Api.kt` (`documented(…)` and descriptions), and `examples/example/module.yaml`, which gets `../http-openapi` for its test.

## Verification

### What the current tests check

Run `tack test http-openapi` and `tack test example OpenApiTest` while editing. Run `./kotlin test` before committing.

- [OpenApiTest](../../../documentations/http-openapi/test/OpenApiTest.kt) compares a complete two-operation document
  and exercises metadata, server priority and both JSON entry points.
- [PathTest](../../../documentations/http-openapi/test/PathTest.kt) checks literal escaping against known bytes and
  an expanded template against the client's request target. The path supplies the template,
  while the input record supplies the parameters in its own order. A query field named `id`
  must never stand in for `{id}`. The nine-capture case uses a path from the API Guru corpus.
  The DSL captures whole segments only. A string such as `files/{id}.json` is literal.
- [OperationTest](../../../documentations/http-openapi/test/OperationTest.kt) gives each method and path combination
  a different status so that swapping two operations fails. It checks every code from 100 to
  599 against `Status.reason` and independently pins representative descriptions. Both success
  and error cases count. An empty `oneOf` is possible through `@GeneratedApi` even though KSP
  refuses a sealed type with no subclasses. An empty Responses Object is invalid.
- [The example test](../../../examples/example/test/OpenApiTest.kt) reads the same routes as the server, including
  generated records and sums. Review changes to the fixture against the route definitions.
  A declared 401 can appear on an unsecured operation because it shares `apiError`.
  Check the security requirements to see which operations use credentials.
- [ParameterTest](../../../documentations/http-openapi/test/ParameterTest.kt) and [BodyTest](../../../documentations/http-openapi/test/BodyTest.kt)
  compare wire values with their schemas. They cover defaults, repeated values, alternate
  discriminators, recursive references, nulls, forms and streams.
- [ResponseTest](../../../documentations/http-openapi/test/ResponseTest.kt) and [SecurityTest](../../../documentations/http-openapi/test/SecurityTest.kt)
  send requests through the in-memory server to verify automatic statuses and challenges.
- [DocumentationTest](../../../documentations/http-openapi/test/DocumentationTest.kt) checks IDs across operations
  and metadata before and after applying security or shared parameters.
- [JsonSchemaTest](../../../documentations/http-api-description/test/JsonSchemaTest.kt) checks recursive references,
  name reuse, both drafts, field descriptions and stream payloads without an OpenAPI document.
- [JsonConfigurationTest](../../../documentations/http-openapi/test/JsonConfigurationTest.kt) compares serializer
  behaviour and the schemas for aliases, coercion, implicit nulls, enum lookup and map keys.
  [WireTest](../../../documentations/http-openapi/test@jvm/WireTest.kt) sends the examples through in-memory
  handlers in the JVM suite.

### Independent check when the fixture changes

Run `sh scripts/test-openapi.sh` from the root with `uv` and `curl`. The
[OpenAPI conformance workflow](../../../.github/workflows/openapi.yml) runs the same command.
The first run downloads the four published OpenAPI schemas and the pinned Python validator.
The ordinary Kotlin tests stay offline. Each independent run prints a fresh directory
under `build/` containing the generated document, requests, responses and rejected inputs.

The [example test](../../../examples/example/test/OpenApiTest.kt) compares the current routes to the
stored fixture on each run. [The independent validator](../../../scripts/check-openapi.py) checks the fixture and
the generated documents against the [OpenAPI 3.2 base schema](https://spec.openapis.org/oas/#schema-iterations).
For server-sent events it parses the response in `feed.sse`, checks each event against
`itemSchema` and validates the JSON from its combined data lines against `contentSchema`.
[ExchangeTest](../../../documentations/http-openapi/test@jvm/ExchangeTest.kt) supplies an incoming event with
aliases, its canonical reply, a transformed query and responses selected by content negotiation
or a read failure. The validator checks the status and media type actually returned.
It checks each JSON pair in `WireTest` against the embedded OpenAPI schemas and again against standalone
Draft 2020-12 and Draft 7 schemas. Each standalone schema must pass its own meta-schema.
All three runs cover accepted and rejected requests, real responses, invalid response
examples and swapped payloads where the two directions differ.
Add a call in `WireTest` to cover a new representation. Include an invalid input that the
server rejects or an invalid response in the Python checks so an unconstrained schema
cannot pass unnoticed.

The base schema cannot tell that a parameter named `other` does not match `/users/{id}`.
That correspondence still needs a separate test.

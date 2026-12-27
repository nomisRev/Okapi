# OpenAPI from endpoint values

Add `http-openapi` to the module that builds the document. It exports `http` and runs on JVM,
macOS and Wasm. Give it the operations you want to publish. If you have a list of routes, use
`routes.map { it.operation }` as in the [example test](../example/test/OpenApiTest.kt).
Building the document never calls a handler, checks a credential or reads a stream.

```kotlin
import http.*
import http.openapi.*

val read = Endpoint(
    Method.GET, "users" / Path.int("id").description("User ID"),
    ok(text()), case(Status.NotFound).description("Unknown user"),
).secured(Security.bearer())
    .documented(summary = "Find a user", tags = ["Users"], id = "findUser")

val document = openApiJson(
    ApiInfo("Directory", "1"), [read], [Origin("https://api.example.com")],
)
```

`openApiJson` returns pretty-printed OpenAPI 3.2 JSON. Pass `json = Json` for compact JSON.
Use `openApi` for a `JsonObject`. The [example document](../example/testResources/openapi.json)
shows the routes in the [example server](../example/src/Server.kt).

## Operations

An operation ID defaults to the method and words of the path, such as `getUsersId`.
Give public operations explicit IDs if clients rely on stable names. Lowercase and mixed-case
extension methods get an `additional_` prefix to distinguish them from standard methods.
`QUERY` uses `query`. Methods without a fixed field keep their spelling under `additionalOperations`.

At document generation time, duplicate IDs and duplicate method/path pairs fail with
`IllegalArgumentException`. Methods can share a path if they use the same capture names.
For example, use `users/{id}` throughout. Changing a capture's type cannot distinguish two
otherwise identical operations. Literal braces are escaped. A capture occupies a whole segment.

`documented` accepts a summary, description, tags, ID and deprecated flag. It works before or
after `given` and `secured`. Calling it again keeps fields you leave out. Call `description`
on the capture, parameter, body or case before applying `optional`, `default` or repetition.

## What becomes a schema

| Endpoint part | Document |
|---|---|
| Capture, query, header | Parameter with its wire type, format, description and required flag. A capture is always required. |
| `given` or a security's extra inputs | Additional query and header parameters. OpenAPI ignores the request headers Accept, Content-Type and Authorization. |
| `optional()` or `default(x)` | An optional parameter. A default is rendered through the scalar, with numbers and booleans written as JSON values. |
| `list()` or `set()` | An array. Counts constrain the array, scalar constraints apply to each item and a set has `uniqueItems`. |
| `form`, `multipart` or `multipartStream` | Object properties for declared fields. Repeated files are arrays of binary values. |
| `text()`, `bytes()`, `stream()` | Text is a string. Whole bytes and a byte stream have the binary format. |
| `json<T>()` or `(json or cbor)<T>()` | The serialization descriptor supplies the schema for each media type. |
| `json.lines<T>()` or `json.events<T>()` | An `itemSchema` for each line or parsed event. Event data is a string with a media type and a `contentSchema`. |

A transform keeps the original wire type. A custom scalar defaults to a string and can supply
a `Schema`. Numeric bounds, Unicode lengths, patterns and collection sizes become JSON Schema
constraints. Arbitrary Kotlin predicates, byte ceilings and stream lifetimes remain runtime
checks. A custom `Body` without a serializer has an unconstrained schema.

Classes and objects share named entries in `components.schemas`. References can point back to
the enclosing type. A collision of short names gets a numeric suffix. Lists use `items`, maps
use `additionalProperties`, enums use serialized names and inline classes use their underlying
value. Inherited fields appear on the record that serializes them. `JsonElement` accepts
any JSON value. The other JSON tree types describe their own shapes.

The JSON naming strategy determines property names. A property with a default may be absent,
as may a nullable property when `explicitNulls = false`. Records reject unknown fields unless
the codec or class allows them. Components are reused when the serialization settings agree.

### Polymorphic bodies

Use the ordinary body, for example `json<Source>()`. The serializer supplies the alternatives
for a sealed hierarchy. The format's module supplies static contextual and open polymorphic
registrations. The request describes what the server reads and the response what it writes.

| JSON representation | Generated schema |
|---|---|
| Tagged object | `oneOf` with an explicit discriminator mapping. Each branch uses `allOf` to combine the record with a required, constant tag. A hierarchy's `@JsonClassDiscriminator` overrides the global name. |
| Array polymorphism | `oneOf` of two-item arrays. `prefixItems` fixes the tag and payload for each case. |
| `classDiscriminatorMode = NONE` | Untagged responses use `anyOf` because two cases can have identical fields. The polymorphic decoder still requires a tag, so it cannot read those responses back. |
| `classDiscriminatorMode = ALL_JSON_OBJECTS` | A directly declared record also writes its own tag. Its ordinary decoder still expects just the record fields. |

`x-schema-warning` marks the untagged response above. It also explains why a schema is
unconstrained when alternatives are unknown, a contextual serializer is unresolved or a
dynamic provider can supply other cases. Generation never calls those providers.
Check the wire separately for custom encodings, aliases, decoder coercions and non-JSON
formats. A descriptor cannot describe arbitrary decisions made by a serializer.

## Responses and credentials

Every declared case contributes its status, headers and content. A case description takes
precedence over the status reason. A shared error type can include statuses that a particular
handler never returns.

The generator includes 400 for unreadable inputs, 415 for unsupported body media types and
413 for bodies with read limits. An unmatched capture misses the route. An unbounded byte
stream has no implicit read ceiling. With `malformed`, the declared errors handle read failures.
An explicit response takes priority over an automatic response with the same status.

Equivalent bearer, basic, API key and OAuth 2 schemes share a component. Each operation lists
its own scopes. OAuth flows list the union requested by those operations. Optional credentials
add an anonymous alternative. Required credentials add a 401 and schemes with a challenge
describe the WWW-Authenticate header. An API key has no challenge.

The document describes the operations supplied to it. Middleware, a server's custom
`unauthenticated` handler and routes supplied by the router such as implicit HEAD are outside
that list. The [verification guide](../issues/4-openapi.md#verification) explains the independent
schema check and the tests against real requests.

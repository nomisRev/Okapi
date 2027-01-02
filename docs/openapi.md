# OpenAPI from endpoint values

Add `http-openapi` to the module that builds the document. It runs on JVM, macOS
and Wasm and exports both `http` and `http-api-description`. Give it the operations you want to publish. If you have a list of routes, use
`routes.map { it.operation }` as in the [example test](../examples/example/test/OpenApiTest.kt).
Building the document never calls a handler, checks a credential or reads a stream.
The [binary schema guide](asyncapi.md#binary-messages) covers CBOR, Protobuf and byte bounds.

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
Use `openApi` for a `JsonObject`. The [example document](../examples/example/testResources/openapi.json)
shows the routes in the [example server](../examples/example/src/Server.kt).

## Typed examples

Give an endpoint the values its client sends and its handler returns or raises.
Here `user` is the path `"users" / Path.int("id")` and `User` is the serializable
class from [Getting started](start.md).

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:examples"
```

`example` gives the path parameter and the 200 body the same name. The two sides
can also be supplied separately. The error case selects the 404 response and its
text representation. Each call returns a new endpoint. Add examples before
`secured` or `given` so they need only the ordinary input. They survive `documented`.

The name defaults to `"default"`. Use a different name for each example on the same
parameter, header or media type of a response or request. Viewers can select each
example independently. A missing optional field or omitted default contributes no
example. A JSON body containing `null` does.

The Kotlin compiler checks the types. At run time, attaching an example writes it,
checks the byte limit and reads it back through the same part. This can throw
`Rejected` even if writing alone succeeds. The handler never runs. To check that a
specific input actually produces that response, test the handler too.

For a choice of representations, the first is used by default. Pass
`accept = ["application/json"]` to `requestExample`, `responseExample` or
`errorExample` to select JSON. Only the chosen representation gets the example.
Use buffered JSON, text, URL-encoded forms, text-only multipart or framed JSON streams.
Cookies and authorization headers are omitted. Use fictitious data for all other
fields, including custom headers, since it becomes part of the published document.

The document uses OpenAPI 3.2 `examples` with `dataValue` on parameters, response
headers and media types. Shared schemas stay unchanged. The Swagger UI page
translates these objects to `value` in memory for the pinned viewer version.

### Form examples

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:form-examples"
```

Both examples describe an object with a string `title` and an integer array `copies`.
The URL-encoded example also includes the exact `serializedValue`,
`title=Ada+%2B+tea&copies=2&copies=7`. The multipart boundary changes on each
write, so only the object is published. You can omit an optional file. Attaching
an example with an actual file, a binary body or a multipart stream fails at run time.

Swagger UI's form editor has no example selector. It opens with the example named
`default` or the first available example. Repeated text values are separate fields.
In Scalar, check which optional multipart fields are enabled before sending.

### Stream examples

Use `exampleFlow` wherever the endpoint takes a `Flow`, including a field of a
record. Here one named example describes a team ID, an NDJSON request and an SSE
response. Each side uses its own codec.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:stream-examples"
```

`exampleFlow` copies the list. When you attach it with `example`, `requestExample`,
`responseExample` or `errorExample`, the endpoint checks the surrounding fields and
transforms, writes each record and reads it back. The same item predicates, counts
and framing limits apply as on the network. A minimum applies to the whole sample.
Keep samples small since the entire sequence becomes part of the document.

The document includes both the parsed array in `dataValue` and the exact text in
`serializedValue`. With `json.serverSentEvents<User>()`, use
`exampleFlow([ServerSentEvent(User(42, "Ada"), event = "created", id = "17")])`.
The parsed events inherit the latest ID and retry delay just as the client does.
Swagger UI sends the serialized text when you try a framed request.

The compiler checks the element type. At run time, the framed writer must receive
the finite flow directly. Ordinary flows, including `flowOf` and the result of a
`map` on a flow, are refused without collection. Transform the list before calling
`exampleFlow`. Raw byte streams and non-JSON payload codecs are unsupported.

## Interactive documentation

Give `documentation` the routes you want to publish. With `import http.*` and
`import http.openapi.*`, a server with a Scalar page for the `get` endpoint from the
[endpoint guide](endpoint-as-a-value.md) looks like this.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:viewers"
```

Open `/docs` for the page and `/docs/openapi.json` for the OpenAPI document. The mount follows
the same path rules as an endpoint. Use `"help/docs"` to nest it, or `""` for the root.
The document describes only `api`. Building the server alone exposes neither route.

To share an existing document across viewers, generate it once with `openApi`.

```kotlin
val spec = openApi(ApiInfo("Users", "1.0"), api.map { it.operation })
val reference = documentation("reference", spec, Viewer.Redoc)
val interactive = documentation("try", spec, Viewer.SwaggerUI)
val server = routes(api + reference + interactive)
```

To restrict access, wrap the whole list with `docs.around { accessPolicy }`, where
`accessPolicy` is your `Middleware`. This also covers Swagger UI's OAuth2 callback at
`/docs/oauth2-redirect.html` when mounted at `docs`. The browser must have access to the
document when it loads the page. A same-origin session cookie works. Authenticating an API
call in the viewer is a separate step.

### OAuth2 with Keycloak

For an endpoint secured with `Security.oauth2(authorizationCode(...))`, register a public
client in Keycloak. Enable the standard flow, require S256 PKCE and allow the page's origin
under Web origins. For a page at `https://example.com/team/api/docs`, register the exact
redirect URI for the viewer you serve.

| Viewer | Valid redirect URI |
|---|---|
| Scalar | `https://example.com/team/api/docs` |
| Swagger UI | `https://example.com/team/api/docs/oauth2-redirect.html` |

Use the public client ID in the viewer, leave the client secret empty and select the scopes
the operation needs. After sign-in, the viewer exchanges the code and sends the access token
with the request. The [browser test](../documentations/http-openapi/viewers/grant.mjs) exercises both
flows against a disposable Keycloak realm.

### Behind a proxy

Suppose the browser requests `/team/api/users/7` and the server receives `/users/7`.
Pass `serverPrefix = "/team/api"` to `documentation("docs", info, api, ...)`,
`openApi` or `openApiJson`. The browser loads the page at `/team/api/docs`, follows a
relative link to the document and sends API calls under `/team/api`. Leave the prefix out
when the route already includes it.

The prefix is decoded path text, like an endpoint path. With no explicit origins the server
URL is relative to the document's origin. With `servers = [Origin("https://example.com")]`
the same prefix produces `https://example.com/team/api`. It applies to every origin in order.

### Browser files and static export

The default page loads a pinned release from jsDelivr. To serve the files yourself, pass
`assets = "/assets"` or a relative URL such as `"./assets"` and serve the files there with
`staticFiles` or your web server. Use a trusted directory. These scripts run on your origin.

| Viewer | npm package | Files to copy into the asset directory |
|---|---|---|
| `Viewer.Scalar` (default) | `@scalar/api-reference@1.89.0` | `dist/browser/standalone.js` |
| `Viewer.SwaggerUI` | `swagger-ui-dist@5.36.0` | `swagger-ui-bundle.js`, `swagger-ui.css`, `oauth2-redirect.js` |
| `Viewer.Redoc` (read-only) | `redoc@3.4.2` | `bundles/redoc.standalone.js` |

Keep the filenames and drop the package directories. Redoc CE also tries to fetch an
attribution logo and continues if offline. See the [browser comparison](../documentations/http-openapi/viewers/README.md)
for how the viewers render streams and polymorphic schemas.

For static hosting, write `Viewer.Scalar.render(spec)` to `index.html` and `spec.toString()`
to `openapi.json` beside it. With Swagger UI, write `Viewer.SwaggerUI.redirectPage()` to
`oauth2-redirect.html` alongside them for OAuth2. Serve the directory over HTTP.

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
| `json.lines<T>()` | An `itemSchema` for each line. |
| `json.events<T>()` | An `itemSchema` for each parsed event. Its required `data` string contains JSON with the schema of `T`. |
| `json.serverSentEvents<T>()` | The same `data` field plus optional `event` and `id` strings and a non-negative integer `retry` in milliseconds. |

A transform keeps the original wire type and the constraints declared before it.
Rules added after a transform run on the mapped value, which can use different units.
For example, a minimum of 101 after adding 100 on read permits 1 on the wire.
The generator leaves those later rules to the runtime. Each body in `a or b` keeps
its own wire constraints. If two codecs offer the same media type, the first wins.

A custom scalar defaults to a string and can supply a `Schema`. Numeric bounds, Unicode
lengths, patterns and collection sizes become JSON Schema constraints. Arbitrary Kotlin
predicates, byte ceilings and stream lifetimes remain runtime checks. A custom `Body`
without a serializer has an unconstrained schema.

Classes and objects share named entries in `components.schemas`. References can point back to
the enclosing type. Different records get distinct names with numeric suffixes even if
they share a full serial name. Lists use `items`, maps
with simple keys use `additionalProperties`, enums use serialized names and inline classes use their underlying
value. Inherited fields appear on the record that serializes them. `JsonElement` accepts
any JSON value. The other JSON tree types describe their own shapes.

### Server-sent events

For `text/event-stream`, [OpenAPI 3.2](https://spec.openapis.org/oas/v3.2.0.html#special-considerations-for-server-sent-events)
applies `itemSchema` after parsing an event. Multiple `data` lines form one string.
Its `contentMediaType` tells a reader how to decode it. Check the decoded value against
`contentSchema` separately, since JSON Schema validators skip that check by default.

An event named `updated` can carry several variants of a sealed type. The JSON
discriminator and its `oneOf` belong inside the data schema. The sender chooses
the event name independently and can omit it entirely.

### A schema without an OpenAPI document

Add `http-api-description` and import `http.jsonschema.*` to describe a single value.
Given the [User from the first example](start.md), these two calls return self-contained
schemas as `JsonObject` values.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:schema"
```

`Direction.Decode` describes what a reader accepts and `Direction.Encode` describes
what a writer emits. Pass the same `Json` instance as the application, or pass a
`Doc` from the body to keep its format and validation rules. For a framed stream
the schema describes one payload. Draft 2020-12 uses `$defs` and Draft 7 uses `definitions`.

For several payloads in one document, create one `JsonSchemas`. Call `describe` for
each value and `describeFields` for a record such as message headers. Then embed
the result of `definitions()` at the location used by `referenceTo`. The
[OpenAPI renderer](../documentations/http-openapi/src/OpenApi.kt) chooses `#/components/schemas/…`
and adds the discriminator mapping. The shared code checks the tag in each branch.

### JSON requests and responses

The request describes what the server reads and the response what it writes. For example,
given `@JsonNames("name") val fullName: String`, the default decoder accepts
`{"name":"Sam"}` or `{"fullName":"Sam"}`. The encoder writes `{"fullName":"Sam"}`.
The request schema uses `anyOf` to require at least one spelling. The response schema
declares only the canonical name. The same rules apply inside nested records.

| Setting | Effect on the schema |
|---|---|
| `namingStrategy` and `useAlternativeNames` | The strategy transforms canonical property names. Aliases stay literal. Disabling alternative names normally removes them from requests. The serializer still consults its alias table for fields with a naming strategy and for case-insensitive enums. |
| `ignoreUnknownKeys` or `@JsonIgnoreUnknownKeys` | Records accept additional properties. Other records are closed. |
| `explicitNulls = false` | A nullable property may be absent. An explicit null is accepted on input and omitted on output. |
| `coerceInputValues = true` | A property with a default can receive null. An unknown enum string can select the default or an implicit null. Required enum values without either fallback remain constrained. |
| `decodeEnumsCaseInsensitive = true` | ASCII names and aliases use a pattern on input. Non-ASCII names use a string with `x-schema-warning` because Unicode case conversion depends on the decoder. Responses keep the declared enum names. |
| `allowStructuredMapKeys = true` | A map keyed by records becomes a flat array such as `[{"id":1},"Sam"]`. The schema fixes the first key and value, then checks each remaining item against either type. A warning explains that the decoder checks alternation. Primitive and enum keys still produce objects. |

With structured map keys disabled, the JSON codec rejects even an empty map keyed by
records. The schema uses `not: {}` and a warning. A nullable map still allows null.

JSON `Byte` and `Short` values carry their integer bounds. A `Char` occupies one UTF-16
code unit. For maps, `propertyNames` checks enum spellings and the syntax of integer keys.
The decoder still checks the numeric range and whether an exponent yields an integer.

Properties with defaults stay optional. The descriptor does not expose the default value
or every property-level override of `encodeDefaults`. Formatting, parser extensions such
as comments and trailing commas, nesting limits and diagnostic settings are outside the
schema of a parsed JSON value. Special floating-point literals such as `NaN` are outside JSON.

### Polymorphic bodies

Use the ordinary body, for example `json<Source>()`. The serializer supplies the alternatives
for a sealed hierarchy. The format's module supplies static contextual and polymorphic
registrations, including concrete children registered under a sealed base with an abstract
branch. Components are shared when their layouts and serialization settings agree.

| JSON representation | Generated schema |
|---|---|
| Tagged object | `oneOf` with an explicit discriminator mapping. Each branch uses `allOf` to combine the record with a required, constant tag. A hierarchy's `@JsonClassDiscriminator` overrides the global name. |
| Array polymorphism | `oneOf` of two-item arrays. `prefixItems` fixes the tag and payload for each case. |
| `classDiscriminatorMode = NONE` | Untagged responses use `anyOf` because two cases can have identical fields. The polymorphic decoder still requires a tag, so it cannot read those responses back. |
| `classDiscriminatorMode = ALL_JSON_OBJECTS` | A directly declared record also writes its own tag. Its ordinary decoder still expects just the record fields. |

`x-schema-warning` marks the untagged response above. It also explains why a schema is
unconstrained when alternatives are unknown, a contextual serializer is unresolved or a
dynamic provider can supply other cases. Generation never calls those providers.
Check the wire separately for custom encodings and non-JSON formats. A descriptor cannot
describe arbitrary decisions made by a serializer.

## Responses and credentials

Every declared case contributes its status, headers and content. A case description takes
precedence over the status reason. A shared error type can include statuses that a particular
handler never returns.

The generator includes 400 for unreadable inputs, 415 for unsupported body media types and
413 for bodies with read limits. An unmatched capture misses the route. An unbounded byte
stream has no implicit read ceiling. With `malformed`, the declared errors handle read failures.
When both use the same status, the declared description stays and the content lists
both media types. For example, a declared JSON 400 can also carry a plain text read error.

Equivalent bearer, basic, API key and OAuth 2 schemes share a component. Each operation lists
its own scopes. OAuth flows list the union requested by those operations. Optional credentials
add an anonymous alternative. Required credentials add a 401 and schemes with a challenge
describe the WWW-Authenticate header. Operations with scopes also describe the 403
challenge for insufficient scope. The challenge is optional if the handler can return
its own 403. A cookie credential on an unsafe method adds a plain text 403 for a
cross-site request. An API key has no challenge.

The document describes the operations supplied to it. Middleware, a server's custom
`unauthenticated` handler and routes supplied by the router such as implicit HEAD are outside
that list.

## Verify the generated document

Run `sh scripts/test-openapi.sh` with `uv` and `curl` available. The first run downloads
the published OpenAPI schemas. The script prints the directory under `build/` where
you can inspect the generated documents, requests, responses and rejected inputs.
Add `--viewers` for the [interactive viewer checks](../documentations/http-openapi/viewers/README.md).

The [validator](../scripts/check-openapi.py) checks the OpenAPI 3.2 document and
compares schemas with actual exchanges. For a new representation, include a case
that must fail as well as a valid example. A schema that accepts every input
would pass a check using only valid examples. Test path parameter names separately,
since the base schema cannot tell whether a parameter matches a path capture.

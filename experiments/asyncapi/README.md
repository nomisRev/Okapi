# Deriving AsyncAPI from typed-http

**Start with the existing HTTP stream contracts.** Give the generator the same list of
operations as OpenAPI. A JSON stream in the input means the application receives
messages. A JSON stream in a success case means it sends them. Each record supplies
one logical payload. OpenAPI remains the place to see HTTP framing, status codes,
data-line syntax and a complete exchange.

For WebSockets the missing fact is the type of the messages in each direction.
Put that information in the socket the handler actually uses. The [experiment](ProbeTest.kt)
compiles in a private copy. No public API has changed.

## Two declarations

An ordinary streaming endpoint supplies everything needed for this example.

```kotlin
val feed = Endpoint(GET, "books" / Path.int("shelf").min(1) / "feed",
    ok(format.serverSentEvents<Update>().items(min = 1)),
) { shelf -> Parts.Pair(shelf, Query.int("after").min(0)) }
    .example(12 to 0, exampleFlow(updates.map { ServerSentEvent(it, "changed", "17", 1200) }), "changes")
    .documented(id = "updates", summary = "Watch a shelf", tags = ["books"])
    .secured(Security.bearer())
```

The two events share `changed` and carry different variants. The channel at
`/books/{shelf}/feed` has one `Update` message with a tagged `oneOf` and two payload
examples. Its `updates_send` operation references the channel's message and carries
a bearer requirement and HTTP query binding. The path example is the string `"12"`.
The lower bound on `after` survives. The one on `shelf` has no standard slot in an
[AsyncAPI 3.1 address parameter](https://www.asyncapi.com/docs/reference/specification/v3.1.0#parameterObject).

The new syntax explored for a WebSocket is one call.

```kotlin
val socket = WebSocketEndpoint("chat" / Path.int("room")).messages(
    receive = json<Command>().validate("positive book number") { it.id > 0 },
    send = format<Update>(),
)

val handler = routes(socket.server { room ->
    val command = requireNotNull(receive())
    send(Update.Removed(command.id))
})
```

[Socket.kt](Socket.kt) uses the same `Body` for JSON text frames, schema selection
and runtime validation. The in-memory upgrade test exercises the existing route
and session. It checks the renamed `book_id`, rejects a zero ID and a wrong key,
then checks the emitted `kind` discriminator. An arbitrary Kotlin predicate remains
a runtime check. The handler never runs to generate documentation.

## What other frameworks actually read

I inspected the implementations directly at the revisions in the
[checkout index](../../research-frameworks/README.md). Links below use the same source paths.

| Framework | Evidence and implication |
|---|---|
| Tapir | The [interpreter](https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/docs/asyncapi-docs/src/main/scala/sttp/tapir/docs/asyncapi/EndpointToAsyncAPIDocs.scala#L17-L38) selects WebSocket endpoints and reuses the schema registry. It gets [both messages and examples](https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/docs/asyncapi-docs/src/main/scala/sttp/tapir/docs/asyncapi/MessagesForEndpoints.scala#L30-L56) from codecs and [handshake fields](https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/docs/asyncapi-docs/src/main/scala/sttp/tapir/docs/asyncapi/EndpointToAsyncAPIWebSocketChannel.scala#L24-L48) from the endpoint. This is the closest design match. Its publish/subscribe layout differs from the top-level operations in v3. |
| FastStream | [Registered subscribers and publishers](https://github.com/airtai/faststream/blob/3045ce7d080d51ac60a5325f71dec81be79c79a9/faststream/specification/asyncapi/v3_0_0/generate.py#L209-L319) provide channels, message references and [receive/send actions](https://github.com/airtai/faststream/blob/3045ce7d080d51ac60a5325f71dec81be79c79a9/faststream/specification/asyncapi/v3_0_0/schema/operations.py#L59-L91). The HTTP handler branch creates an empty message map with a method binding. Typed streams let us go further here. |
| Springwolf | A [method parameter extractor](https://github.com/springwolf/springwolf-core/blob/3b4954d524ab5604bcdcfe1d478699a4864a3b3b/springwolf-core/src/main/java/io/github/springwolf/core/asyncapi/scanners/common/payload/PayloadMethodParameterService.java#L13-L22) determines a payload type. A [listener scanner service](https://github.com/springwolf/springwolf-core/blob/3b4954d524ab5604bcdcfe1d478699a4864a3b3b/springwolf-core/src/main/java/io/github/springwolf/core/asyncapi/scanners/common/operation/SpringAnnotationOperationService.java#L28-L50) gets the channel and binding separately. Our `Doc` already contains the relevant serializer information for streams. |
| Ballerina | Its [WebSocket mapper](https://github.com/ballerina-platform/asyncapi-tools/blob/52142d36bf0213fef8b4428b0e1d599e42407f44/asyncapi-generator/src/main/java/io/ballerina/asyncapi/generator/ws/asyncspec/mapper/AsyncApiRemoteMapper.java#L297-L427) uses typed remote functions and dispatcher values. This [request and response mapping](https://github.com/ballerina-platform/asyncapi-tools/blob/52142d36bf0213fef8b4428b0e1d599e42407f44/asyncapi-generator/src/main/java/io/ballerina/asyncapi/generator/ws/asyncspec/mapper/AsyncApiRemoteMapper.java#L405-L518) describes a client sending requests and receiving responses. Our proposal describes the server. An arbitrary socket lambda has no such typed dispatch contract. |

## Derivation boundary

| Existing value | What can be reused | What remains a decision |
|---|---|---|
| [Operation](../../http/src/Endpoint.kt), `Given`, `Secured` | Path template, method, summary, description, tags, explicit ID, extra inputs | Name anonymous operations deterministically and fail on collisions. The probe uses method and path, then appends the action. |
| [Doc and Schema](../../http/src/Part.kt) | A framed request implies `receive`. A framed success implies `send`. HTTP query fields feed `describeFields`. | Skip ordinary HTTP bodies, streamed multipart and raw byte streams. Treat streamed errors and multiple success representations explicitly. A duplex endpoint alone establishes no reply or correlation rule. |
| [JsonSchemas](../../http-json-schema/src/Values.kt) | Use `Draft.Draft07`, `Direction.Decode` for incoming and `Direction.Encode` for outgoing. Reference `#/components/schemas/…`. Reuse serializer settings, names, constraints and tagged unions. | Use the existing tag constants and `oneOf`. The [AsyncAPI discriminator](https://www.asyncapi.com/docs/reference/specification/v3.1.0#schemaObject) is a property name. OpenAPI's mapping object cannot be copied. |
| [MessageExample](../../http/src/Examples.kt) | NDJSON array entries are already payloads. Parse the JSON in each SSE `data` string. Pick examples by status and media type. Keep a name plus an index. | A name, ID or retry hint observed on one event does not define a topic or an application header. Item counts and predicates still apply to the original sample on attachment. |
| [Security](../../http/src/Security.kt) | Underlying scheme, extra fields, required flag and scopes are available. The fixture checks required bearer. | [AsyncAPI security](https://www.asyncapi.com/docs/reference/specification/v3.1.0#securitySchemeObject) puts scopes on schemes and uses `httpApiKey` for HTTP keys. Distinguish operations with different scopes. Handle optional authentication and DPoP deliberately. |
| [WebSocketEndpoint](../../http/src/WebSocketEndpoint.kt) | The handshake operation has the path and security. A route exposes it as `operation`. | The existing endpoint keeps it internal and the raw session knows only text or binary. Retain the typed contract on a route if generation must work from `routes.map { it.operation }` alone. |
| [Origin](../../http/src/Message.kt) | Authority includes non-default ports. Choose HTTPS and WSS for a secure origin. | Supply deployment origins and mount path once. The sample fixes the prefix at `/team/api` and uses two server references. |

The [HTTP binding 0.3.0](https://www.asyncapi.com/docs/reference/bindings/http) supports method
and query on an operation. It has no field describing line delimiters or SSE metadata.
This experiment deliberately models a logical application message per record, using
`application/json` as its content type. It cannot reconstruct an HTTP streaming client from
that document alone. Keep OpenAPI for the full exchange. HTTP headers belong in the
HTTP binding when applicable. [Application headers](https://www.asyncapi.com/docs/reference/specification/v3.1.0#messageObject)
have a different meaning.

The [WebSocket binding 0.1.0](https://www.asyncapi.com/docs/reference/bindings/websockets)
describes one connection as one channel. The fixture uses the GET handshake.
The binding cannot express extended CONNECT. Socket query and header bindings are
possible when the endpoint actually declares those inputs.

## Why the number of messages matters

The [channel rule](https://www.asyncapi.com/docs/reference/specification/v3.1.0#channelObject)
requires each message to match exactly one entry. The [operation](https://www.asyncapi.com/docs/reference/specification/v3.1.0#operationObject)
references a subset of those entries. Two operations do not require two entries.

| Fixture | Action from the application | Messages on the channel |
|---|---|---|
| GET SSE feed | send | One tagged `Update` carrying two example variants |
| POST NDJSON import | receive | One `Update` with two examples |
| POST NDJSON to SSE | receive and send | One shared `Update` when the examples and schemas agree |
| Chat socket | receive and send | `Command` in and `Update` out, distinguishable by required fields |
| Echo socket | receive and send | One string shared by both operations |

Duplicating the echo entry produced **zero parser errors**, yet `"hello"` matched both
definitions. [check.py](../../scripts/check-asyncapi.py) independently counts matches. This is a counterexample
to treating parser acceptance as proof of unique dispatch. The probe merges identical
definitions and rejects different examples for the same payload. For production,
merge distinct examples under unique names. Different schemas can overlap too.
Check known payloads, keep a tagged union together and reject ambiguous fixtures.
A few passing examples cannot prove arbitrary schemas disjoint.

## Recommendation and reproduction

1. Build `http-asyncapi` over `http` and `http-json-schema`. Share operation unwrapping,
   fallback IDs, deployment path normalization and API info with OpenAPI. Keep the two
   binding and security renderers separate. Generate a server view from the supplied
   operations. No annotations, reflection, KSP, handler execution or new stream DSL.
2. Add typed WebSocket messages at the socket declaration if they should be enforceable
   by the client and server. The server-only text prototype reserves null for closure.
   Resolve nullable payloads, binary messages, secured sockets and client-side inversion
   before promoting it. A raw socket cannot supply those message contracts automatically.

Run `sh experiments/asyncapi/run.sh`. The script copies revision `32796e7` under `build/`
and adds the adapter to that private copy of `http`. [Projection.kt](Projection.kt)
runs in the JSON Schema test module with no OpenAPI dependency. The output directory
contains `asyncapi.json` and the in-memory handler's `socket.json`. Node, npm, uv and the
Kotlin toolchain are required. The first run downloads the parser and published schema.

The JVM run passed the nine shared schema tests and three probe tests.
[parse.cjs](../../scripts/parse-asyncapi.cjs) used `@asyncapi/parser` 3.6.6 to resolve five channels and eight
operations. The [published schema](https://github.com/asyncapi/spec-json-schemas/blob/469c2b2bf5ed88e0cdf1e48975b93a87c710d229/schemas/3.1.0.json)
and independent Draft 7 payload checks passed. This tests a selected set of contracts
in memory. It does not test broker delivery, a network WebSocket engine or a generated client.

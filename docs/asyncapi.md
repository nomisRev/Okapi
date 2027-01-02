# AsyncAPI from endpoint values

Add `http-asyncapi` to the module that publishes the document. It exports `http` and
`http-api-description`. The example also uses `http-openapi` to publish both views of the same API.

```kotlin
--8<-- "examples/docs-samples/src/AsyncApi.kt:contracts"
```

[OpenAPI](openapi.md) describes all three HTTP paths, including the opening GET for
`/chat`. AsyncAPI 3.1 describes two channels. For `/updates` the server sends an
`Update` per event. For `/chat` it receives a `Watch` and sends an `Update`.
The two socket operations describe directions. They make no promise about the order
or number of messages.

Use `asyncApiJson(info, operations)` for a string. Given installed routes, pass
`routes.map { it.operation }`. Neither generator opens a connection or calls a handler.

## One codec in each direction

```kotlin
--8<-- "examples/docs-samples/src/AsyncApi.kt:socket"
```

Declare `receive` and `send` from the server's perspective. The client sees them
in reverse. Both types can be nullable. For example, `json<Update?>()` includes
JSON null in the payload schema. A Close frame carries no application value.

The session supplies `Raise<SocketEnd>` to both `send` and `receive`. The client
gets `SocketResult.Value(update)` when the block returns and `SocketEnd` when
the connection ends first. Use `read()` to branch on each result yourself, or
collect `incoming` to process a [flow of messages](engines.md#websocket-lifetime).

Each WebSocket message carries one complete value. Use `json<A>()`, `text()` or another
string format for text messages. Byte bodies, binary formats and custom byte codecs
use binary messages. Pick one media type per direction. A message has no HTTP
`Content-Type` header for negotiation. Both peers apply the declared validation rules.
A wrong frame kind or an unreadable value raises `Rejected`. The engine enforces
`maxMessageBytes` while assembling a message. An explicit body limit is checked on read.

Use `.secured(...)` before or after `.messages(...)`. The ordinary WebSocket client
and server still handle credentials, trusted origins and both versions of the handshake.
Middleware sees the GET or CONNECT operation with its security. The WebSockets binding
describes the GET handshake.

## What appears in the document

| Endpoint value | AsyncAPI view |
|---|---|
| JSON lines or SSE request | A `receive` operation |
| JSON lines or SSE success response | A `send` operation |
| `exampleFlow` in a request or response example | One payload example per record, with SSE data decoded |
| Typed WebSocket | Both operations, with the socket's input and output codecs |
| Buffered HTTP, raw bytes streamed over HTTP, multipart or a raw socket route | No channel |

A sealed JSON hierarchy stays one tagged union. Plain text uses a string schema.
Stream length, SSE event names, IDs, retries, HTTP error responses and complete wire
examples belong to the OpenAPI view. Kotlin predicates run in the codec and cannot be
inferred as schema constraints.

A channel uses the operation ID, for example `getChat`. Override it with
`.documented(id = "chat")`. IDs must be unique and use letters from A to Z in either
case, digits, dots, hyphens or underscores. Operation keys end in `_receive` or
`_send`, with a status suffix for multiple streamed success responses.
Identical payloads share one message and merge their examples. If distinct schemas
could match the same value, the generator uses separate channel keys at the same
address. Follow each operation's channel and message references.

Pass `servers = [Origin("https://api.example.com")]` and `serverPrefix = "/team/api"`
to advertise HTTPS and WSS under the same public mount. With no origin, the prefix
goes on each address. Address parameters carry string examples. HTTP query fields
retain their schemas. Optional credentials appear in `x-optional-security` and
deprecated operations carry `x-deprecated`.

## Binary messages

The configured serializer selects the representation. A media type alone cannot
identify the codec. Both generators use the same description.

| Codec | What appears in the document |
|---|---|
| kotlinx.serialization CBOR | A schema for the JSON-compatible decoded value, including ordinary records and maps with string keys |
| kotlinx.serialization Protobuf | Inline proto2 source in an AsyncAPI Multi Format Schema Object or in the OpenAPI media type's `x-protobuf-schema` |
| Raw bytes | The media type and explicit `byteSize` bounds in `x-minBytes` and `x-maxBytes` |

CBOR has more data types than JSON. For example, a numeric map key differs from
a string containing its digits. A CBOR byte string differs from an array of numbers.
For unsupported representations the generator emits `x-schema-warning` and leaves
the payload shape unspecified. A nullable nested record can be written as an empty
map by kotlinx.serialization. The schema includes that representation.

Protobuf generation uses kotlinx.serialization's experimental
[`ProtoBufSchemaGenerator`](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-protobuf/kotlinx.serialization.protobuf.schema/-proto-buf-schema-generator/).
Its restrictions on defaults, polymorphism and contextual serializers also apply here.
Use a message type at the root. The generator reports a warning if it cannot produce
a native schema. The documentation modules depend on the CBOR and Protobuf libraries.

## Check the generated document

Run `sh scripts/test-asyncapi.sh` with the Kotlin toolchain, Node, npm and uv.
It generates a document, resolves its references with the AsyncAPI parser, validates
it against the published schema and checks actual messages against their alternatives.
The binary check independently decodes a CBOR request, compiles the advertised
proto2 schema and uses it to read the WebSocket reply. The first run downloads
the parser, schema and Python dependencies.

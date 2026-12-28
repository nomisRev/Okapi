# Does one WebSocket need two channels?

The [WebSockets binding](https://www.asyncapi.com/docs/reference/bindings/websockets)
models the connection as a channel. The [v3 migration guide](https://www.asyncapi.com/docs/migration/migrating-to-v3)
allows different channel IDs to use the same address. That permission by itself
does not tell a client generator to open one connection.

AsyncAPI 3.1 requires exactly one match in the [channel](https://www.asyncapi.com/docs/reference/specification/v3.1.0#channelObject)
and in the [operation](https://www.asyncapi.com/docs/reference/specification/v3.1.0#operationObject).
The server already knows the direction. At issue is what a consumer of the
document can infer about messages on the connection.

## Other generators

| Implementation inspected | What decides identity and direction |
|---|---|
| [Tapir](https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/docs/asyncapi-docs/src/main/scala/sttp/tapir/docs/asyncapi/EndpointToAsyncAPIWebSocketChannel.scala#L35-L49) | One path, with operations for the request and response codecs. This uses the older publish and subscribe layout. It has no v3 channel message map to disambiguate. |
| [Ballerina](https://github.com/ballerina-platform/asyncapi-tools/blob/52142d36bf0213fef8b4428b0e1d599e42407f44/asyncapi-generator/src/main/java/io/ballerina/asyncapi/generator/ws/asyncspec/mapper/AsyncApiRemoteMapper.java#L281-L365) | Dispatch information comes from the actual service and payload. The [service mapper](https://github.com/ballerina-platform/asyncapi-tools/blob/52142d36bf0213fef8b4428b0e1d599e42407f44/asyncapi-generator/src/main/java/io/ballerina/asyncapi/generator/ws/asyncspec/mapper/AsyncApiServiceMapper.java#L114-L141) records a dispatcher key. This is a useful precedent for real sealed tags. Adding a direction field to an existing payload would change its protocol. |
| [Springwolf](https://github.com/springwolf/springwolf-core/blob/3b4954d524ab5604bcdcfe1d478699a4864a3b3b/springwolf-core/src/main/java/io/github/springwolf/core/asyncapi/channels/ChannelMerger.java#L26-L70) | Merges by channel ID, then message name. A duplicate name keeps the first entry. This accounts for identity, with no check that different names imply disjoint payloads. |
| [FastStream](https://github.com/airtai/faststream/blob/3045ce7d080d51ac60a5325f71dec81be79c79a9/faststream/specification/asyncapi/v3_0_0/generate.py#L209-L281) | Separate subscriber and publisher passes use generated keys and channel-local references. Duplicate keys warn and overwrite. Its broker model does not establish connection sharing for WebSockets. |

These are source comparisons. The following measurements concern our own fixtures.

## Reproduce

Run `sh scripts/test-asyncapi.sh` once for the pinned schema and parser. Then run
`uv run --no-project --with jsonschema==4.25.1 python experiments/asyncapi/duplex/check.py`.
The eight documents are under `build/duplex`.

[check.py](check.py) uses two contracts. In one the server receives integers and
sends numbers. In the other it receives objects requiring a name and sends objects
requiring an ID, with extra fields allowed. It checks every value in each direction
against the original contract and counts ambiguous matches per channel.

| Layout | Channels per document | Ambiguous values across the two fixtures | Wrong directional decisions |
|---|---:|---:|---:|
| Original messages in one channel | 1 | 2 | 0 |
| Separate directions at the same address | 2 | 0 | 0 |
| One shared anyOf | 1 | 0 | 3 |
| Three disjoint alternatives | 1 | 0 | 0 |

All eight passed the published schema and [the parser](parse.cjs). Neither check
alone detects the two ambiguous values or the three incorrectly allowed calls.

## A single connection with precise directions

For two JSON payload schemas A and B, use the following message entries only
when they may overlap. The terms in the table are JSON Schema operations.

| Message | Payload | Referenced by |
|---|---|---|
| Input only | `allOf(A, not(B))` | receive |
| Shared | `allOf(A, B)` | receive and send |
| Output only | `allOf(B, not(A))` | send |

Any value in either set satisfies exactly one entry. No extra field travels on the wire.
With integers in and numbers out the input-only set is empty. A generator can
elide a branch known to be empty. It should preserve the original component
references and only attach an example to a branch if it can place that example
correctly. A JSON Schema validator or a more restricted derivation is needed for
that last step. Code generators may give the synthetic alternatives awkward types.

**Recommendation for a follow-up prototype.** Keep identical schemas shared and
provably disjoint schemas separate on one channel. Recognize mutually exclusive
required discriminator constants before attempting set operations. Try the
three alternatives for two overlapping JSON schemas in generated clients. Keep
the existing separate-channel fallback for opaque formats and larger groups
until connection reuse and example assignment are verified. No change to the
generator's channel strategy is made by this experiment.

# 56. Where to extend compression and WebSockets

Research against `fd48442`. The notes below describe the initial experiments.
For the resulting behavior see [compression](46-compression.md), [precompressed
files](54-multiplatform-files.md), [typed WebSockets](55-websocket-clients.md)
and [Node HTTP/2](52-node-websocket.md).
The [source index](../research-frameworks/README.md) records the revisions inspected
directly. Paths to third-party sources below are relative to `tools/review/research-frameworks/`.

## 1. Fix the Worker boundary first

The [Worker example](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/cloudflare-worker/README.md) passed SSE and WebSocket
tests on a machine that already had `ws` in `build/node_modules`. A clean release build
compiled, then Wrangler failed to bundle it. It tried to resolve the literal
`import('ws')` in [NodeWebSocketClient.kt](../../../engines/http-fetch/src/NodeWebSocketClient.kt)
even though the Worker never opens a Node socket.

Using a function that takes the module name, as [Servers.kt](../../../engines/http-fetch/src/Servers.kt)
already does, let Wrangler bundle the same application without installing `ws`.
Keep both Node imports behind that boundary. Test the bundle from a clean checkout
without a parent `node_modules`, as well as running the Node and Deno suites with
the pinned package installed.

### Wire results

Tested with Kotlin Toolchain 0.15.0, local Wrangler 4.176.1, the example's
compatibility date 2026-12-01 and Node 22.22.2 as an independent reader.
No deployment. The test added the optional codec modules to the Worker, served
`"up"` at `/health` and inspected bytes with `node:http`. Fetch transparently
decodes responses, which would hide part of the result.

| What the client sent | What went wrong | Result with both changes below |
|---|---|---|
| `gzip` | With gzip alone, the body needed two gunzips | One gzip layer, then `up` |
| `br` | With Brotli alone, the body needed two decodes | One Brotli layer, then `up` |
| `zstd` | The application saw `br, gzip` and omitted Zstd | One Zstd frame, then `up` |
| `gzip;q=0.1, zstd;q=1` | The application lost the weights | Zstd |
| `identity` or no header | The runtime supplied its own preferences | No coding |
| All three and identity at weight zero | Measured after restoring the header | Application 406, local HTTP client 415 |

1. Use [the original field](https://developers.cloudflare.com/workers/runtime-apis/request/)
   from `request.cf.clientAcceptEncoding` for negotiation when present, preserving an
   empty value. Fall back to the incoming field when that metadata is absent. Keep
   this in the Worker adapter. Test a service binding separately so an explicitly
   changed request retains its own preferences.
2. Set [`encodeBody: "manual"`](https://developers.cloudflare.com/workers/runtime-apis/response/)
   when returning already encoded bytes from [Js.kt](../../../engines/http-fetch/src/Js.kt). Otherwise
   Workers applies gzip or Brotli again. Include precompressed files in the regression
   tests, and leave responses without a coding to the host.

For the combined probe the handler used `api.with(compression(brotli(), zstd(), gzip()))`.
The prototype set manual mode on all ordinary responses. Narrowing that to encoded
responses is a proposed refinement that needs its own test.
Both the Worker and the reader logged status and coding. The 406 to 415 change happened
after the Worker returned. Confirm on the deployed edge before treating that as a
production behavior. The same local build passed the independent SSE and socket checks.

The [Workers zlib API](https://developers.cloudflare.com/workers/runtime-apis/nodejs/zlib/)
describes gzip and Brotli. This workerd also exposed working Zstd through
`process.getBuiltinModule("node:zlib")`. A separate streaming probe flushed
21, 8 and 14 bytes for gzip, Brotli and Zstd respectively after writing `first`.
Node decoded each finished stream to `firstsecond`. Zstd emitted window
descriptor `0x68` (8 MiB). Probe capabilities on each host. A Wasm target alone
cannot guarantee a codec.

## 2. Keep the existing browser fallback

Headless Chromium 146 here accepted `CompressionStream("gzip")` and rejected
`"brotli"` and `"zstd"`. The same constructors on workerd accepted gzip and
Brotli. [Compression Streams](https://compression.spec.whatwg.org/) leaves flush
timing to the host. A successful constructor alone gives no control over the
[HTTP Zstd window](https://www.rfc-editor.org/rfc/rfc9659.html#section-3).

Use the platform encoders when available. For static assets, the next portable
option is precompressed variants negotiated with the original content type,
`Vary: Accept-Encoding` and variant-specific validators. No browser encoder is
needed. Keep event streams out of automatic compression so events arrive promptly.

Two alternatives checked by hand were `kompressor/kompressor-js/src/wasmJsMain/kotlin/com/ensody/kompressor/js/JsInterop.wasmJs.kt`,
which uses the same host API, and `kzstd/api/kzstd.klib.api`, which accepts complete
byte arrays. Neither adds a streaming encoder with window control.

## 3. Own the native declarations and keep the existing libraries

The [Brotli](50-brotli.md) and [Zstd](51-zstd.md) modules import generated
declarations from a Kompressor internal package. Its public `SliceTransform`
has a finish flag. The Zstd factory takes a level and dictionary. The encoders
need to flush without finishing and set the Zstd window independently.
See `kompressor/kompressor-core/src/commonMain/kotlin/com/ensody/kompressor/core/SliceTransform.kt`
and `kompressor/kompressor-zstd--nativelib/src/nonJsMain/kotlin/com/ensody/kompressor/zstd/Zstd.nonjs.kt`.

The following experiment passed both macOS Arm64 tests on Toolchain 0.15.0.

1. Remove the two Kompressor dependencies. Keep the existing NativeBuilds static
   libraries. Their declarations are in `native-builds/nativebuilds/build.gradle.kts`.
2. Put one [definition file](https://kotlinlang.org/docs/native-definition-file.html)
   per module in `cinterop@macosArm64/`. Give each its own package and update the
   imports in production and test code. The Toolchain recognizes an adjacent
   `include/` directory, as described in
   `kotlin-toolchain/docs/src/user-guide/advanced/native-interop.md`.
3. Use `zstd/lib/zstd.h` from v1.6.0 and `brotli/c/include/brotli/` from
   v1.2.1. For the latter, use the opaque state declarations shown in
   `kompressor/kompressor-brotli--nativelib/src/nativeMain/cinterop/lib.def`.
4. Run `tack test http-compression-zstd,http-compression-brotli -p macosArm64`.
   Both round trips passed with the matching headers and no system include path.

Prefer provisioning the exact headers with the pinned binaries. If checking
headers into the module, retain their licenses and record the upstream revision.
The maintenance cost is now updating a small binding and testing the pair.
The common coding API and the compressor implementations can stay as they are.

## 4. Share WebSocket request preparation

[HttpClient.webSocket](../../../http/src/Client.kt) goes straight to the engine.
`client.with(middleware)` and `client.with(bearer) { token() }` do not authorize a
socket. The latter only applies to endpoints declared with that security value.
The existing `Call.send` returns an HTTP response and can be invoked repeatedly.
A successful socket runs a user block whose side effects cannot be replayed.

Let a socket declaration select its security explicitly. Resolve the destination
before deciding whether to attach credentials. Share the request-writing part
of a security value and call it once per handshake. Keep HTTP retries and
response middleware outside the open session. Ktor prepares a request before
entering its socket block in
`ktor/ktor-client/ktor-client-core/common/src/io/ktor/client/plugins/websocket/builders.kt`.

Until then an explicit request works on transports that accept headers.

```kotlin
val request = Request(Method.GET, ["events"], headers = ["Authorization" to "Bearer $token"])
client.webSocket(request) { receive() }
```

In browsers the [WebSocket constructor](https://websockets.spec.whatwg.org/#the-websocket-interface)
accepts a URL and subprotocols. It cannot attach that header. Prefer a same-origin
session with the existing server Origin checks when available. Keep unsupported
headers an explicit error. Test refusal, destination changes, cancellation
during authentication and that a failed block is never run twice.

## 5. Keep HTTP/2 explicit where the engine needs a choice

| Transport | Recommendation and evidence |
|---|---|
| Netty | Keep HTTP/2 over TLS and h2c. A peer must advertise [extended CONNECT](https://www.rfc-editor.org/rfc/rfc8441.html#section-3). Only consider an opt-in HTTP/1.1 fallback before sending a handshake when the setting is absent. Never retry a refused handshake as another protocol. |
| JDK and OkHttp | Use Netty when a JVM caller requires HTTP/2 WebSockets. The [JDK 25 handshake](https://github.com/openjdk/jdk25u/blob/master/src/java.net.http/share/classes/jdk/internal/net/http/websocket/OpeningHandshake.java) requests HTTP/1.1. OkHttp 5.5.1 selects `ONLY_HTTP1` in `okhttp/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/ws/RealWebSocket.kt`. |
| Node and Deno compatibility | Keep `ws@8.23.4` pinned. Isolate opening an existing HTTP/2 stream in one adapter shared by the client and listener. Keep one session per client call until measurements justify pooling. |
| Browser, Deno.serve and Workers | Delegate negotiation to the host. Chromium chose CONNECT with Netty. Use Deno's Node compatibility path for explicit HTTP/2. The local Worker test exercised an HTTP/1.1 upgrade. |

`ws/doc/ws.md` documents `handleUpgrade` for HTTP GET and
`createWebSocketStream` for turning an existing socket into a stream. Neither
attaches a codec to an already accepted CONNECT stream. `ws/lib/websocket.js`
marks `setSocket` private and uses `_isServer` to choose masking. Although
`ws/wrapper.mjs` exports Sender and Receiver, using them directly would put
ping, close handling and flow control back in our adapter. Keep the version pin
and test both peers independently on upgrades, including masking and a
concurrent HTTP request. A public upstream stream constructor would be the
cleanest replacement.

Finally, the default 64 KiB limit applies after reassembly on the Web API and
OkHttp. See `okhttp/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/ws/WebSocketReader.kt`.
Keep the bounded Web API queue. Peak memory can exceed the delivery limit.
Prefer Netty when the transport itself must bound fragments.

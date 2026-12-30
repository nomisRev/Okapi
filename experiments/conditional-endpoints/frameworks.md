# Which part of a conditional request is automatic?

Consider a catalogue service. One GET returns a product and a validator. A later GET may return 304. Two editors race to PUT a name using that validator. We want to know what we can delegate, which work still executes, and who can stop the losing write.

## The same questions for each framework

| API | What happens automatically after opting in? | What stays in the application? |
| --- | --- | --- |
| http4s | Typed header selection. Caching middleware adds policy. StaticFile can decide 304 when given a request. | For a database product, choose the tag, compare conditions, select the response and enforce atomic writes. |
| ZIO HTTP | Header codecs compose into the endpoint input and output. File serving sets validators. | The published example adds its own conditional GET aspect. The database operation owns the write check. |
| Effect HTTP 4 | HttpStaticServer checks preconditions for files. HttpApi derives header decoding and client types from schemas. | A dynamic route supplies the header schema, validator, comparison and persistence policy. |
| Ktor | ConditionalHeaders can replace an outgoing response using its versions. HttpCache separately manages client reuse. | Supply versions and freshness. Test the precondition while mutating state. |
| typed-http experiment | The endpoint transformation declares the contract. `conditions.respond` chooses a read outcome before invoking the renderer. | Authorize, select the representation, supply metadata, define what each version means and choose atomic write semantics. |

“Auto” here describes a specific step. Setting Cache-Control does not compare a validator. Decoding If-Match does not make an update atomic. A server that sends 304 has already received a request. Only an eligible fresh client or intermediary cache can avoid that trip.

**Evidence.** I inspected the source checkouts in `research-frameworks/` directly. Links below identify the source path and revision. The Scala and TypeScript snippets show signatures or short compositions read from source, without running those frameworks. Ellipses omit unrelated options, environment constraints or overloads. The Kotlin probes are executable. A missing feature below means I found no such facility on the named API path. No inference about third-party extensions or all releases is intended.

## http4s · series/0.23 · 473f5b7

Sources under `research-frameworks/http4s/`. Start with [HttpRoutes](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/HttpRoutes.scala#L35-L80), [Headers](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/Headers.scala#L40-L72) and [Message](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/Message.scala#L175-L191).

```scala
HttpRoutes.of[F[_]: Monad](
  pf: PartialFunction[Request[F], F[Response[F]]]
): HttpRoutes[F]

headers.get[A](implicit ev: Header.Select[A]): Option[ev.F[A]]
headers.getWithWarnings[A](implicit ev: Header.Select[A]):
  Option[Ior[NonEmptyList[ParseFailure], ev.F[A]]]
response.putHeaders(headers: Header.ToRaw*): Self
```

**Why these exist.** The route is a partial request handler. A selected header gives an application a typed value. `get` keeps the parsed value and drops diagnostics. `getWithWarnings` preserves failure information, useful when missing and malformed inputs have different status codes. `putHeaders` returns the updated message.

```scala
val expected = req.headers.getWithWarnings[`If-Match`]
val previous = req.headers.get[`If-None-Match`]
val response = Response[F](Status.NotModified).putHeaders(ETag(tag))
```

[If-Match](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/headers/If-Match.scala#L26-L62) and [If-None-Match](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/headers/If-None-Match.scala#L36-L65) each have `parse(s: String): ParseResult[...]` and `apply(first: EntityTag, rest: EntityTag*)`. Their field value is `Option[NonEmptyList[EntityTag]]`. An inner None is wildcard. An outer missing header means the field was absent. [EntityTag](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/EntityTag.scala#L26-L68) retains the opaque string and weakness. This structure makes it possible to pass candidate tags to a store. The selector does not choose the comparison rule.

**Policy and file automation.** [Caching](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/middleware/Caching.scala#L73-L97) wraps an HTTP service. Its [configurable variant](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/middleware/Caching.scala#L142-L192) accepts predicates over method and status, then adds a cache directive and expiry.

```scala
Caching.publicCache[G[_]: Temporal, F[_]](
  lifetime: Duration, http: Http[G, F]
): Http[G, F]

StaticFile.fromPath[F[_]: Files: MonadThrow](
  f: Path, req: Option[Request[F]] = None
): OptionT[F, Response[F]]
```

[StaticFile](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/StaticFile.scala#L163-L215) takes the request explicitly. Use `StaticFile.fromPath(path, Some(req)).getOrElseF(NotFound())` inside a route. The longer overload takes `etagCalculator: Path => F[String]`. It [checks before constructing the file body](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/StaticFile.scala#L250-L275). In this snapshot the [private check](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/core/shared/src/main/scala/org/http4s/StaticFile.scala#L300-L322) uses equality over listed tags and combines available tag and date checks with AND. That is a file-specific implementation. Copying it into a general evaluator would miss wildcard and weak comparison and the precedence of If-None-Match over dates.

**Client.** [Client.run](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/client/shared/src/main/scala/org/http4s/client/Client.scala#L45-L101) returns `Resource[F, Response[F]]` from a `Request[F]`. Use `run(req).use(...)` when the caller must inspect 304 and headers during the resource lifetime. `expect[A](req)(implicit d: EntityDecoder[F, A]): F[A]` is for the decoded value. Supplying or retaining a cached body is a separate concern.

## ZIO HTTP · 6b9359c

Sources under `research-frameworks/zio-http/`. The closest analogue to a typed request part is a [HeaderCodec](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/codec/HeaderCodecs.scala#L330-L358). The [header type](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/Header.scala#L4487-L4536) parses and renders the value.

```scala
HeaderCodec.ifMatch: HeaderCodec[Header.IfMatch]
HeaderCodec.ifNoneMatch: HeaderCodec[Header.IfNoneMatch]
HeaderCodec.etag: HeaderCodec[Header.ETag]
Header.IfMatch.parse(value: String): Either[String, IfMatch]

endpoint.header[A](codec: HeaderCodec[A])(implicit c: Combiner[Input, A]):
  Endpoint[PathInput, c.Out, Err, Output, Auth]
endpoint.implement[Env](f: Input => ZIO[Env, Err, Output])(implicit trace: Trace):
  Route[Env, Nothing]
```

**Why these exist.** The [endpoint](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L429-L481) combines the decoded header with the input accumulated so far. A composition looks like `put.header(HeaderCodec.ifMatch).in[NewProduct]`. The [body](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L750-L755) is another input. On the way out, [outHeader](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L1184-L1187) combines values, while [outCodec and outError](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L1104-L1136) add alternatives. The effect supplied to implement handles the resulting input and typed error. `implementScoped` supplies request scope to manage finalizers. The [client executor](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/EndpointExecutor.scala#L77-L111) consumes an invocation of that endpoint. Its unauthenticated overload returns `ZIO[ReqEnv, E, B]`.

**Where control lives.** [HeaderGetters](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/internal/HeaderGetters.scala#L35-L46) offers `header(t): Option[t.HeaderValue]`. [headerOrFail](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/internal/HeaderGetters.scala#L125-L130) preserves `Option[Either[String, t.HeaderValue]]`. The latter separates absence and parser failure. A codec can also be [optional](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/codec/HttpCodec.scala#L2522-L2538). In this revision IfMatch is Any or ETags of `NonEmptyChunk[String]`. It splits on commas, so an input like `"red,blue"` is a good reason to keep our quote-aware parser. A typed header can still contain strings needing validation.

**What is automatic for files?** The [guide](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/docs/guides/serve-static-files-with-caching-headers.md#L21) says serveDirectory supplies ETag and Last-Modified. The [complete example](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http-example/src/main/scala/example/staticcaching/CompleteExample.scala#L47-L80) defines two aspects itself. One adds policy. The other compares If-None-Match with the response ETag for eligible GETs and substitutes a 304. They compose as `site @@ cacheHeaders @@ conditionalGet`.

```scala
Middleware.intercept(
  fromRequestAndResponse: (Request, Response) => Response
): HandlerAspect[Any, Unit]
```

[intercept](https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/HandlerAspect.scala#L592-L597) sees an existing response. It can remove a body, but the handler has run. It cannot retroactively guard a write or skip work the handler already performed.

## Effect HTTP · effect 4.2.2 · ca5495d

Sources under `research-frameworks/effect/packages/effect/src/`. The checkout's [package manifest](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/package.json) identifies the version. These are Effect 4 APIs marked unstable in source. Effect 3's @effect/platform examples use different constructors.

**Static files.** [Etag.Generator](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/Etag.ts#L83-L146) produces validators from file metadata. Its strong and weak layers let the platform choose a policy. [HttpPlatform](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpPlatform.ts#L90-L133) uses that service to set the header. [HttpStaticServer.make](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpStaticServer.ts#L75-L89) builds a request handler, while [layer](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpStaticServer.ts#L261-L284) registers it on a router. Module qualifiers shortened below.

```ts
type Etag = Weak | Strong
fromFileInfo(info: FileSystem.File.Info): Effect<Etag>

make(options: { root: string, index?: string, spa?: boolean,
                cacheControl?: string, mimeTypes?: Record<string, string> }):
  Effect<Effect<HttpServerResponse, HttpServerError, HttpServerRequest>,
         PlatformError, FileSystem | Path | HttpPlatform>

layer(options: StaticOptions & { prefix?: string }):
  Layer<never, PlatformError, HttpRouter | FileSystem | Path | HttpPlatform>
```

Here `StaticOptions` abbreviates the same inline options as make. For example, `HttpStaticServer.layer({ root: "./public", prefix: "/assets", cacheControl: "public, max-age=60" })` combines routing and policy. The handler [gets the file response and checks conditions before ranges](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpStaticServer.ts#L121-L155). [Matching](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpStaticServer.ts#L456-L476) distinguishes strong and weak comparison. The [evaluator](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpStaticServer.ts#L520-L546) orders the checks, choosing 412 or 304. It is module-private. It is not a public conditional operation for database models. [Compression](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/internal/compression.ts#L28-L45) can weaken an existing strong tag and add Vary when it actually encodes. That separate behavior does not establish that a dynamic route validated the final variant.

**Dynamic endpoints.** [HttpApiEndpoint.make](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiEndpoint.ts#L1280-L1313) produces the [get and put constructors](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiEndpoint.ts#L1766-L1793). `headers`, `payload`, `success` and `error` are schemas or schema fields. For example, with the application's own schemas:

```ts
const rename = HttpApiEndpoint.put("rename", "/products/:id", {
  params: { id: Schema.String },
  headers: { "if-match": Schema.String },
  payload: NewProduct,
  success: Product,
  error: VersionMismatch
})
```

`Schema.String` requires text. It does not interpret tags, lists, wildcards or the reason for a 428. An optional field plus an explicit missing case or a custom schema is a separate choice. [HttpApiSchema.status](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiSchema.ts#L148-L178) associates a schema with a status. `HttpApiSchema.Empty(code: number): Schema.Void` describes a bodyless alternative.

The [builder's handle](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiBuilder.ts#L362-L377) binds an endpoint identifier to a [handler](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiEndpoint.ts#L759-L777). Its relevant shape is:

```ts
type Handler<Endpoint extends Constraint, E, R> =
  (request: Simplify<Endpoint["~Request"]>) =>
    Effect<SuccessType<Endpoint["~Success"]> | HttpServerResponse,
           Endpoint["~Error"]["Type"] | PayloadError<Payload<Endpoint>> | E, R>
```

A handler can return the declared value or a complete response. [HttpServerResponse.empty](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpServerResponse.ts#L136-L144) accepts options including status. [setHeader](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http/HttpServerResponse.ts#L554-L564) has both direct and curried forms. This gives control over a 304 and its fields. A raw response alone does not teach a generated client about a new outcome. `handleRaw` is a different choice about reading the request payload.

**Client.** [HttpApiClient.make](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiClient.ts#L661-L678) builds a client from the API, HTTP client service and middleware. A [typed request](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiEndpoint.ts#L651-L691) can opt into [three modes](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiClient.ts#L624-L633) at the point of use:

| Mode | Purpose |
| --- | --- |
| `decoded-only` | Use the decoded endpoint result. |
| `decoded-and-response` | Obtain a decoded result together with the response, e.g. to read its ETag. |
| `response-only` | Bypass endpoint decoding and inspect the response directly. |

These modes control decoding. They neither revalidate nor provide a missing body on 304. The useful precedent is one contract with distinct projections.

## Ktor · 5adf9f7

Sources under `research-frameworks/ktor/`. The [official guide](https://ktor.io/docs/server-conditional-headers.html) and the [pinned plugin](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-conditional-headers/common/src/io/ktor/server/plugins/conditionalheaders/ConditionalHeaders.kt#L22-L55) show the application and route option.

```kotlin
val ConditionalHeaders: RouteScopedPlugin<ConditionalHeadersConfig>
fun version(provider: suspend (ApplicationCall, OutgoingContent) -> List<Version>)
suspend fun ApplicationCall.versionsFor(content: OutgoingContent): List<Version>
interface Version {
    fun check(requestHeaders: Headers): VersionCheckResult
    fun appendHeadersTo(builder: HeadersBuilder)
}
```

**Why these exist.** Install the plugin to make version handling a policy across routes. The defaults read versions from outgoing content and headers. An application can add a provider via `version { call, content -> … }`. Individual [version objects](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-http/common/src/io/ktor/http/content/Versions.kt#L179-L264) expose the checks. The [send hook](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-conditional-headers/common/src/io/ktor/server/plugins/conditionalheaders/ConditionalHeaders.kt#L92-L123) may substitute status-only content after the handler ran. This can save a response body. It cannot undo a write. See [slides 102–104](https://nomisrev.github.io/intro-to-ktor-session/#/102) and [105–107](https://nomisrev.github.io/intro-to-ktor-session/#/105).

The [client HttpCache plugin](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-client/ktor-client-core/common/src/io/ktor/client/plugins/cache/HttpCache.kt#L187-L276) independently chooses reuse and revalidation. It can supply If-None-Match and combine a 304 with a saved body. Installing a server plugin does not give a client that state.

## What we can use

1. Follow **http4s** in preserving typed opaque tags and distinguishing malformed input from absence.
2. Follow **ZIO HTTP** in composing typed headers into an endpoint input while keeping the handler's effect and typed errors intact. Keep quote-aware parsing.
3. Borrow **Effect**’s client choice over how much response data to retain. Give file handlers their own defaults.
4. Borrow **Ktor**’s idea of sharing a version policy across routes. For expensive renderers, run the decision inside the application's resource scope. Keep mutation guards inside the write.

For the comparison on one Kotlin endpoint, see the [design review](review.md).

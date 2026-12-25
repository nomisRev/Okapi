# Which part of HTTP is a value?

I inspected the implementations and examples in [research-frameworks](../../research-frameworks/README.md)
directly. The links below pin the files and lines I read. This is a source comparison,
without running the other frameworks. The [Kotlin comparisons](README.md) run against our HTTP code.

## Describe one exchange

| Source | What you can reuse | Consequence for our design |
|---|---|---|
| Tapir · Scala · [endpoint][tapir] · [inputs][tapir-in] · [errors][tapir-error] · [output][tapir-out] | A partial endpoint. Adding an input combines types through `ParamConcat`. Security input has its own slot. | A fluent chain earns its place if you can share a meaningful prefix. Repeating the same four calls on every endpoint saves little. |
| ZIO HTTP · Scala · [definition][zio] · [invocation][zio-call] · [implementation][zio-server] | A description with separate path input, input, error, output and auth. Applying input produces an invocation. Attaching a handler produces a route. | We already use `endpoint(input)` for a suspending client call. Keep a deferred invocation a separate explicit choice if we ever need one. |
| endpoints4s · Scala · [algebra][endpoints] · [interpreters][interpreters] | An abstract endpoint built from a request, a response and docs. Interpreters supply concrete types for clients, servers and OpenAPI. | Try sharing a response description when several unrelated paths have identical results. Our concrete `Endpoint` can already be interpreted more than once. |
| http4k · Kotlin · [example][http4k-example] · [route][http4k] | A path and metadata bind to a verb and then to a handler. The resulting contract route is itself an HTTP handler. | Keep the point where a server handler enters the design visible. The frontend should be able to depend on just the description. |
| Ktor Resources · Kotlin · [resource][ktor] · [client][ktor-client] · [server][ktor-server] | A serializable resource value supplies the path and parameters. A child points to a parent instance. The HTTP verb is selected separately. | A nested Kotlin type alone cannot supply an outer capture. Pass a typed parent path explicitly. |
| ktor-typed-endpoint · Kotlin · [contracts][ktor-typed] | Verb-specific contract classes add request and response types to a Ktor resource. GET defaults to 200 and POST to 201. | Both box office POSTs use 200. Keep success cases explicit even with method syntax. |
| Swift URL Routing · Swift · [router][swift] · [example][swift-example] | A parser/printer connects a request with an enum case. The enum names alternatives and contains their inputs. | Bidirectional routing is useful on its own. A ticket operation also needs to tie the input to a particular response and refusal type. |

## Name and group a contract

**Tapik** is the closest Kotlin example. [Books][books] combines an object, delegated
properties and fluent calls. Its [delegate][ready] turns a draft into a ready endpoint,
derives its ID from the API ID and property name and registers it. The [API][api]
enumerates endpoints in declaration order. [Inclusion][include] registers a child API,
with [checks][registration] for cycles, repeated instances and duplicate IDs.
Our fourth sketch uses only the registration idea. A rename changes a local catalogue
key. The operation retains its identity and any explicit documentation ID.

**Effect** separates a group identifier, client placement and a URL prefix.
The [client][effect-client] puts a function under the group identifier or directly on the client.
The [group implementation][effect-group] maps prefix and middleware over the endpoints
already present. Consequently, adding A, prefixing and then adding B affects only A.
In Kotlin, construct a group with its root to remove this ordering question.

**ts-rest** uses nested router objects. [Applying options][ts-rest] recursively prefixes
paths, merges headers and spreads common responses before the individual responses.
The individual response wins on a repeated status. This approach makes sense for a
tree of data. With `Endpoint<I, E, O>`, introducing a new failure may change `E`.
A later walk over `List<Operation>` cannot update the types of existing properties.

**oRPC** lets a [contract builder][orpc] contribute errors and metadata to every
procedure under a router. A useful Kotlin analogue is passing a typed error output
into a group constructor. It also makes it possible to review the error type before
binding handlers.

**Servant** expresses the API as a record parameterized by mode. Its
[outer record][servant], [per-movie capture][movies] and [leaf operations][movie]
show three distinct decisions. A field supplies a name, a literal segment supplies a
prefix, and a captured movie ID leads to another named group. This is the most useful
model here for a client shaped like the API. Kotlin needs a way to interpret the
fields to obtain that client. Ordinary nesting alone gives us qualified values.

## Compose an implemented server

| Source | What a group does | Where it fits here |
|---|---|---|
| Hono · TypeScript · [route][hono] · [client][hono-client] | Mounts another app, merging the path into the schema. The proxy client is typed from the app. | A server can be the source of a client type. A shared Kotlin contract should also work before the server exists. |
| Elysia · TypeScript · [group type][elysia-type] · [implementation][elysia] | A callback builds a child instance. The parent imports its routes with the prefix. | A callback reads nicely for installing routes. Local variables in a Kotlin callback give the caller no named endpoint properties. |
| Axum · Rust · [nest][axum] · [merge][merge] · [layers][layers] | A router value supports nesting under a path, merging siblings and applying layers. | A good fit for composing already bound routes. A server-only prefix can put a shared client out of sync. |
| http4s · Scala · [router][http4s] | Static mounts try longer prefixes first. A dynamic segment can pass a decoded value to context routes. | A captured parent is input to preserve on the client as well. See the [venue test](ValuesTest.kt). |

## What survives translation into Kotlin

A Kotlin property already gives an endpoint a name. An ordinary constructor gives a
group a root. A catalogue is useful for documentation, coverage and duplicate checks.
Only the catalogue needs a mechanism for discovering members. The strongest reason to
add syntax to an individual endpoint is to reuse something *typed* across declarations.
A prefix with a capture and a response with a shared domain error are good tests of that claim.

[tapir]: https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/core/src/main/scala/sttp/tapir/Endpoint.scala#L52-L63
[tapir-in]: https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/core/src/main/scala/sttp/tapir/Endpoint.scala#L124-L136
[tapir-error]: https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/core/src/main/scala/sttp/tapir/Endpoint.scala#L152-L160
[tapir-out]: https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/core/src/main/scala/sttp/tapir/Endpoint.scala#L281-L289
[zio]: https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L77-L85
[zio-call]: https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L145-L151
[zio-server]: https://github.com/zio/zio-http/blob/6b9359c6dc67fe514e9fe48a6434407bc3f4f38b/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala#L461-L470
[endpoints]: https://github.com/endpoints4s/endpoints4s/blob/b96923fe116601951e933661469b9200868f24ab/algebras/algebra/src/main/scala/endpoints4s/algebra/Endpoints.scala#L25-L56
[interpreters]: https://github.com/endpoints4s/endpoints4s/blob/b96923fe116601951e933661469b9200868f24ab/documentation/manual/src/main/paradox/algebras-and-interpreters.md#L1-L15
[http4k-example]: https://github.com/http4k/http4k/blob/b3014036f99a8fbc54883cad3b87285d0c848e1e/core/api/openapi/src/test/kotlin/org/http4k/contract/ContractRouteTest.kt#L38-L45
[http4k]: https://github.com/http4k/http4k/blob/b3014036f99a8fbc54883cad3b87285d0c848e1e/core/api/openapi/src/main/kotlin/org/http4k/contract/ContractRoute.kt#L28-L48
[ktor]: https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-shared/ktor-resources/common/src/io/ktor/resources/Resource.kt#L13-L46
[ktor-client]: https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-client/ktor-client-plugins/ktor-client-resources/common/src/io/ktor/client/plugins/resources/Resources.kt#L56-L70
[ktor-server]: https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-resources/common/src/io/ktor/server/resources/Routing.kt#L37-L47
[ktor-typed]: https://github.com/HayatoYagi/ktor-typed-endpoint/blob/8c0a7c8ba32c49f231d35dddfd4b96577c7e707e/core/src/commonMain/kotlin/io/github/hayatoyagi/ktortyped/EndpointContract.kt#L12-L38
[swift]: https://github.com/pointfreeco/swift-url-routing/blob/e4be32147fdb64006583bcea94dba7375a16a67f/Sources/URLRouting/Router.swift#L1
[swift-example]: https://github.com/pointfreeco/swift-url-routing/blob/e4be32147fdb64006583bcea94dba7375a16a67f/README.md#L34-L69
[books]: https://github.com/makiftutuncu/tapik/blob/faa2a13424b76b8ad590224ffbd1174aee95f88b/example-contract/src/main/kotlin/com/example/library/contract/Books.kt#L12-L17
[ready]: https://github.com/makiftutuncu/tapik/blob/faa2a13424b76b8ad590224ffbd1174aee95f88b/core/src/commonMain/kotlin/Endpoints.kt#L156-L173
[api]: https://github.com/makiftutuncu/tapik/blob/faa2a13424b76b8ad590224ffbd1174aee95f88b/core/src/commonMain/kotlin/Api.kt#L13-L42
[registration]: https://github.com/makiftutuncu/tapik/blob/faa2a13424b76b8ad590224ffbd1174aee95f88b/core/src/commonMain/kotlin/Api.kt#L221-L250
[include]: https://github.com/makiftutuncu/tapik/blob/faa2a13424b76b8ad590224ffbd1174aee95f88b/core/src/commonMain/kotlin/ApiComposition.kt#L39-L58
[effect-client]: https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiClient.ts#L705-L718
[effect-group]: https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiGroup.ts#L326-L349
[ts-rest]: https://github.com/ts-rest/ts-rest/blob/3d572e3336bd998b0c33a9d65b12292b158d0aec/libs/ts-rest/core/src/lib/dsl.ts#L454-L494
[orpc]: https://github.com/unnoq/orpc/blob/2b2e28cf6ee44de396cdb894e9ce312c58c4a292/packages/contract/src/builder.ts#L85-L153
[servant]: https://github.com/haskell-servant/servant/blob/854e7bfb6ce5f118efc2bd30d1b27d46ca2fb54f/doc/cookbook/named-routes/NamedRoutes.lhs#L168-L171
[movies]: https://github.com/haskell-servant/servant/blob/854e7bfb6ce5f118efc2bd30d1b27d46ca2fb54f/doc/cookbook/named-routes/NamedRoutes.lhs#L193-L196
[movie]: https://github.com/haskell-servant/servant/blob/854e7bfb6ce5f118efc2bd30d1b27d46ca2fb54f/doc/cookbook/named-routes/NamedRoutes.lhs#L219-L223
[hono]: https://github.com/honojs/hono/blob/d21b2d8711dc2f88e45d86bf0fdbc0d910288965/src/hono-base.ts#L217-L247
[hono-client]: https://github.com/honojs/hono/blob/d21b2d8711dc2f88e45d86bf0fdbc0d910288965/src/client/client.ts#L151-L164
[elysia-type]: https://github.com/elysiajs/elysia/blob/80f63b9ec0d32f5ba85b2ec15c840347073e2dcd/src/index.ts#L3847-L3865
[elysia]: https://github.com/elysiajs/elysia/blob/80f63b9ec0d32f5ba85b2ec15c840347073e2dcd/src/index.ts#L3978-L4037
[axum]: https://github.com/tokio-rs/axum/blob/b04b2988591c79793d964ebdac2b50e88eccc648/axum/src/routing/mod.rs#L207-L221
[merge]: https://github.com/tokio-rs/axum/blob/b04b2988591c79793d964ebdac2b50e88eccc648/axum/src/routing/mod.rs#L340-L355
[layers]: https://github.com/tokio-rs/axum/blob/b04b2988591c79793d964ebdac2b50e88eccc648/axum/src/routing/mod.rs#L378-L400
[http4s]: https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/Router.scala#L35-L81

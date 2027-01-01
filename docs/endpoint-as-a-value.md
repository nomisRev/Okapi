# Endpoint as a value

In Okapi, an HTTP endpoint is a _value_.
In this page we're going to look at what that means, and what it buys us.

Every snippet on this page is compiled and tested as part of the build, in [`docs-samples`](../examples/docs-samples/src/Concepts.kt).

!!! note "To write: why"
    <!-- SIMON: your own take goes here. Why a value, and not annotations on a controller or a route in a DSL?
    How it compares to Tapir, http4k and Ktor. -->

## An endpoint describes, it does not run

An `Endpoint` says _what_ crosses the wire: the method, the path, the input and the responses.
It doesn't say what happens on either side, so the same value can be read by a server, a client, or a document generator.

Since it's an ordinary Kotlin value, everything we know about values applies.
For example, a path is a value too, so the endpoints of one resource share it.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:path"
```

The capture `id` is declared once, in `user`, and both `get` and `delete` take an `Int` as their input.

## A status-only response still has a value

`case(Status.NoContent)` carries `Status.NoContent`. A handler must return that
value, and its client receives it. An error declared as `case(Status.NotFound)`
uses `Raise<Status.NotFound>`, so forwarding an unrelated status requires an
explicit translation. Adding a description preserves the type.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:status-values"
```

`fixed(Released)` says that an empty response represents our domain object.
It also checks the value when writing. Headers and bodies still use
`case(status, part)` with the value type of their codec.

Custom singleton statuses extend `Status` with a numeric code. Equality compares
codes; decoding a declared case recovers its own singleton. `Status(499)` looks
up a numeric status and does not discover an application's custom objects.
For a numeric status or an intentional Unit result, declare the value explicitly,
such as `case(Status(299), fixed(Released))` or `case(Status.NoContent, fixed(Unit))`.

## Independent errors on a builder

A fluent endpoint keeps each declared error in its own `Raise` context.
`.errors(x, y)` and `.errors(x).errors(y)` describe the same alternatives;
`errors(x, y)` creates a reusable description. Bare statuses and payload codecs
can be mixed. The library supplies adapters for zero through nine business
errors, plus one independent authentication error.

```kotlin
--8<-- "examples/docs-samples/src/Errors.kt:independent-errors"
```

Authentication runs before decoding the request body. The handler receives its
principal as the first argument; the client supplies credentials through
`HttpClient.with`. Both handler and client retain the authentication error
context. Use Arrow's `arrow.core.raise.context.raise` in a context-based handler.
A lambda can call a named context-based function, as above.

Omitting parameters on a literal path creates a no-argument call. Explicit
`.parameters { fixed(Unit) }` retains a `Unit` argument. A public zero-error
operation needs no `Raise` context at all.

Use `recover({ call() }) { error: OneError -> ... }` to handle one error while
leaving the other contexts required. The optional compiler checker rejects
known overlapping error types and explains the nine-error limit when a
larger declaration is finished. It does not prove that unrelated interfaces
cannot share a value.

The finished value retains its real input, success and error codecs for
examples and documents. Select an error example with
`.errorExample(using = declaredCodec, value = error)`. A streaming success is
read within `endpoint.streaming(http).call { value -> ... }`, or a scoped
`endpoint(...) { value -> ... }` call with the client in context.

## Recovering a streamed error

An error response may itself be a stream. Use `exchange` to recover and collect
it while its response is open:

```kotlin
--8<-- "examples/docs-samples/src/ScopedExchange.kt:scoped-declaration"
```

```kotlin
--8<-- "examples/docs-samples/src/ScopedExchange.kt:scoped-recovery"
```

Supply a client configured with `http.with(bearer) { token }`. Authentication
and `NotFound` remain independent errors for this function's caller. They can
also be recovered inside the same callback.

`exchange` sends the request and passes a typed response to its callback, for
both success and error responses. The `Raise` contexts are required by
`response.decode()`. The callback can deliberately leave the body unread;
cleanup then discards it. A decoded stream is not buffered implicitly.

A shared field uses the same scoped form:

```kotlin
--8<-- "examples/docs-samples/src/ScopedExchange.kt:scoped-given"
```

Omitted input gives `exchange(http) { ... }`. Explicit Unit gives
`exchange(http, Unit) { ... }`. A `given` endpoint adds `given = { value }`,
evaluated once for each exchange.

Recover a live streamed error inside the callback. Recovering it outside,
returning the stream, or retaining the response handle does not extend the
body's lifetime: late collection fails at runtime. Cancellation, exceptions,
early collection and unread responses release remaining resources before
the exchange returns. A fully consumed body may release its transport at EOF.

Value-returning clients and callbacks that receive only the success value
cannot recover a streamed error before their exchange ends. They reject such
error codecs before sending and point to `exchange` instead. The optional FIR
checker checks error-type overlap at exchange bindings and decode calls;
it does not statically prove that a stream stays inside its response scope.

## The input is a block

When an endpoint needs more than its captures, we describe the input in a block, as the last argument of `Endpoint`.
Each property of our own class gets the _part_ of the request it comes from.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:input"
```

`@Parts` asks `http-ksp` to generate `Parts.Search`, a function with one parameter for each property of `Search`.
A missing `q` is an error in the request, while a missing `page` is `1`.

When the path has captures, it hands them to the block, and we say which property each of them fills.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:capture"
```

The input of `rename` is a `Rename`: the `id` from the path, and the `NewName` from the JSON body.

## What the compiler cannot see is checked once

Most mistakes are type errors: a capture of type `Int` cannot fill a property of type `String`.
Some are not, like a block that forgets one of the captures of its path.
`Endpoint` checks those when the value is created, so they fail at the start of the program, not at the first request.

## Reading the value

Since the endpoint only describes the request, anything can read it.
A client _encodes_ an input as a request:

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:encode"
```

That `request` is a plain value as well:

```text
Request(method=GET, path=[users], query=[q=ada, page=2], headers=[Accept: application/json], body=Empty, origin=null)
```

`describe()` reads the endpoint as text, which is handy in a log or a test.

```text
GET /users
  query q: string
  query page: integer (optional)
  -> 200 body: application/json
```

And `http-openapi` reads a list of endpoints as an OpenAPI 3.2 document.

```kotlin
--8<-- "examples/docs-samples/src/Concepts.kt:openapi"
```

The server, the client and the document are three readers of the same value, so none of them can drift from the others.
[OpenAPI](openapi.md) goes into the details of the document.

## What is not an endpoint

An endpoint holds no server logic, no client configuration, and no credentials.

- **The handler** is given to `server { }`, where the endpoint is turned into a route.
- **The engine**, Netty or `fetch`, is an `HttpHandler` that the client or server is given.
- **Security** is described as a value with `secured(bearer)`, but _how_ a credential is verified is written on the server, once for each scheme.

That separation is what lets one endpoint live in a module that both the server and its clients depend on.

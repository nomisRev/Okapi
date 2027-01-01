# Getting started

In this guide we're going to describe our first endpoint, serve it, and call it.
First in memory, without any network, and then over Netty.
At the end we'll give the endpoint a typed error, and see how the server and the client share it.

Every snippet on this page is compiled and tested as part of the build, in [`docs-samples`](../examples/docs-samples/src/Start.kt).

## Setup

!!! warning "Not published yet"
    Okapi is not on Maven Central yet.
    Until it is, depend on the modules of this repository from a [Kotlin Toolchain](https://kotlin-toolchain.org) project.

A module that uses Okapi needs Kotlin 2.5.0 with _companion blocks_ enabled, since that is how `import http.Method.*` brings `GET` into scope.
_Collection literals_ are optional, but all the docs use them to write a list as `[a, b]`.

```yaml title="module.yaml"
--8<-- "examples/docs-samples/module.yaml:module"
```

The KSP processor `http-ksp` is only needed for `@Parts` and `@Cases`, which we'll meet at the end of this guide.

## Describing an endpoint

An endpoint has a method, a path, and what it answers with.
Let's describe one that finds a user by its id.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:describe"
```

`"users" / Path.int("id")` is the path `/users/{id}`, where `{id}` is a _capture_ of type `Int`.
`ok(json<User>())` says that the endpoint answers `200 OK` with a `User` in JSON.
Since the path captures an `Int` and nothing else, that `Int` is the _input_ of the endpoint.

So `getUser` is an `Endpoint` from `Int` to `User`, and that is all there is to it.
No server, no client, no framework: just a value that describes the endpoint.

## Serving it

To serve the endpoint we give it a function from its input to its output.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:serve"
```

`getUser.server { }` is a _route_: it decodes the request, calls our function with the `Int` from the path, and encodes the `User` as the response.
`routes` turns a list of them into an `HttpHandler`, which is nothing more than a `suspend` function from `Request` to `Response`.

## Calling it

A client reads the same endpoint the other way around: it encodes the `Int` into a request, and decodes the response into a `User`.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:call"
```

`HttpClient(app)` calls our server in memory, without a socket in between.
That makes it a great fit for tests, but the endpoint doesn't know or care.

When we want to go over the network, we only swap the `HttpHandler`.
The Netty server and client are _resources_, and `resourceScope` closes both when the block ends.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:netty"
```

The endpoint, the route and the call are exactly the same as before.

## Typed errors

So far our handler throws when it doesn't know the user, and a server engine answers that with `500 Internal Server Error` ([Engines](engines.md), S4).
The client has no way of telling a missing user apart from a bug.
Let's describe the error instead, as a value of our own type.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:errors"
```

`@Cases` asks `http-ksp` to generate `Cases.UserError`, with one parameter for each subtype.
There we say that `NotFound` is answered with `404 Not Found` and a JSON body.

The server can now _raise_ the error with Arrow's `Raise`, just like it would anywhere else in our code.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:raise"
```

On the client, the endpoint can be called as a function when an `HttpClient` and a `Raise<UserError>` are in its _context_.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:context"
```

`shout(9)` raises the very same `UserError.NotFound(9)` that the server raised, so `either { shout(9) }` is `Left(NotFound(9))` on the client.

## Fluent declarations

For GET and POST, you can build the same endpoint one step at a time.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:fluent"
```

Both health checks have type `Endpoint0<InputAbsent, Unit, Status.NoContent>`.
Passing a status to `returns` or `errors` is shorthand for `case(status)`:
it carries no body and retains the exact status type. A health handler returns
`Status.NoContent`, and its client receives that same value.

The lookup takes an integer in the request body and returns a user or raises a
`UserError`. With no captures or `parameters`, the input is `Unit`. Omit `errors` for a `Nothing` error.
Finish with `returns` to get an endpoint you can serve or call.

## Paths and groups

A path can be shared across operations. Here `find` takes the captured ID directly,
and `rename` combines it with a name in the request body.

```kotlin
--8<-- "examples/docs-samples/src/Start.kt:groups"
```

Without `parameters`, one capture gives its value, two give a `Pair`, three a
`Triple` and four through nine an Arrow tuple in path order. A custom
`parameters` block takes the captures in that same order. For example,
`Api.users.rename` has type `Endpoint<Pair<Int, String>, UserError, User>`.

Use `val find by` to take the property's name as the OpenAPI operation ID, even
at the top level. An explicit `.id("ping")` wins. A plain `val` leaves the ID
alone. In a `Group`, only delegated declarations enter the inventory.
Pass `Api.operations` to [OpenAPI](openapi.md) to include the nested operations
in declaration order. Paths, delegation and groups work without a code generator.

## Next steps

- [Endpoint as a value](endpoint-as-a-value.md) explains the ideas behind what we just did.
- [Forms and file uploads](forms.md) and [Validation](validation.md) cover request bodies beyond JSON.
- [OpenAPI](openapi.md) generates an OpenAPI 3.2 document from the endpoints we wrote.
- [Engines](engines.md) says what every engine does, from the lifecycle of a request to structured concurrency.

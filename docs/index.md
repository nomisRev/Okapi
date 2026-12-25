---
hide:
  - navigation
---

# Endpoint as a value

endpoint4k describes an HTTP endpoint _once_, as a plain Kotlin value.
The server, the client and the OpenAPI document are all read from that same value, so they cannot drift apart.

```kotlin
--8<-- "docs-samples/src/Start.kt:describe"
```

`getUser` is not an annotation on a controller, and not a route hidden inside a DSL.
It is a `val`, so we can pass it around, share it between modules, and put it in a library that both the server and the client depend on.

## One value, read in every direction

A server reads the endpoint to decode a request, and runs our function with the `Int` it found in the path.

```kotlin
--8<-- "docs-samples/src/Start.kt:serve"
```

A client reads the _same_ endpoint the other way around, and becomes a `suspend` function from `Int` to `User`.

```kotlin
--8<-- "docs-samples/src/Start.kt:call"
```

Neither side is generated from the other, and there is no string to keep in sync.
If we change the path or the type of the body, the compiler tells both sides at once.

## What you get

- **Typed errors with Arrow's `Raise`.** An error is a value of our own type, and the client gets back the same value that the server raised.
- **Kotlin Multiplatform.** The core runs on the JVM, Wasm and macOS. Netty serves and calls on the JVM, `fetch` on Wasm, and the clients of the JDK and OkHttp call too.
- **Standards first.** Every behaviour that an RFC decides cites its section, next to the code and in the [standards](standards.md) table.
- **OpenAPI from the endpoints.** The [OpenAPI 3.2 document](openapi.md) is generated from the values we already wrote.

<div class="grid cards" markdown>

- **[Getting started](start.md)**: describe an endpoint, serve it, and call it, in five minutes.
- **[Endpoint as a value](endpoint-as-a-value.md)**: what it means that an endpoint is a value, and what that buys us.

</div>

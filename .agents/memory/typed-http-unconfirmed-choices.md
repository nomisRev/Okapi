---
name: typed-http-unconfirmed-choices
description: Names and choices in typed-http that are mine and that Simon has not confirmed; never present them as his
metadata:
  type: project
---

- **Capitalised `Path`, `Query`, `Header`, `Parts` and `Cases`.** A lowercase object next to a class of the same name breaks on macOS's case-insensitive file system.
- **`json()` without a `body(...)` around it, and `case(401)` for an object subclass.**
- **The run-time rule that a capture in a generated record has the name of its property.**
- **The name `transform(to, from)`**, after `Column.transform` of Exposed.
- **Deleting the five `@Deprecated(ERROR)` guidance overloads of `Endpoint(`.** His words were "Feel free to fix them", after he had also written that they can stay.
- **Wasm before Kronos as the second engine.**
- **`Request.origin`, with the peer in `connection()`, and the name `Origin`.**
- **The names `HttpClient`, `exchange`, `Streaming` and `streaming(http)`.**
- **`given` and `Given`.** He had "no strong preference".
- **What the 401 default sends**: the route answers with a 401 and the `WWW-Authenticate` of the scheme, without a body and without an error of the API.
- **Everything in `experiments/app-edge`** (2026-12-21), until he answers: `serverApp` in a module of its own; the call `UserApi.get(9)` as an `operator fun invoke` on `Endpoint` with `HttpClient` and `Raise<E>` in the context, next to `client(http)`; `client.with(bearer) { … }` for a credential that a client is given once, where a missing one fails when the call runs; engines with `context(_: ResourceScope)` in place of the receiver; `tracer.server()`, `tracer.client()` and `span { }` on the Java types of OpenTelemetry, as a JVM module; `operation()` for a client's middleware. The rule "what makes a thing takes parameters, what uses it takes contexts", and not wiring by type as ZLayer does, are mine too.
- **Not answered by him**: my claim that the slot of a secured endpoint is told apart by who gives it and who takes it (a client once, a server before the handler), not by what it holds.

**Why:** he decides the design, and a choice of mine passed off as his would skip that.
**How to apply:** when one of these comes up, say it is my choice and ask, or offer the alternative.

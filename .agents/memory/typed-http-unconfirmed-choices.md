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
- **What is left of `experiments/app-edge`** (2026-12-21) that he has not answered: `serverApp` in a module of its own, and the module names `http-app` and `http-otel`; `tracer.server()`, `tracer.client()` and `span { }` on the Java types of OpenTelemetry, as a JVM module; `operation()` for a client's middleware. The rule "what makes a thing takes parameters, what uses it takes contexts", and not wiring by type as ZLayer does, are mine too.
- **The call `UserApi.get(9)` with the client in the context** (2026-12-21). He proposed `Users.get(parameters)` and answered the questions that follow from it, and never said yes to the shape itself: an `operator fun invoke` on `Endpoint` and `Secured` with `context(http: HttpClient, raise: Raise<E>)`, next to `client(http)`. Mine as well, in what I built for his answers:
  - `Secured.client(http)` without a credential was not added, so that `client(http)` without one stays a compile error. Only the call reads what the client was given.
  - A security that is `optional()` sends the credential of the security inside it when the client was given that, and else none.
  - A `given` endpoint has no call with the client in the context.
  - The context parameter of an engine is named `resources`, and a scope that is not the nearest is named with `context(outer) { nettyClient(url) }`.
  - The checker also refuses `client(http)` for a response with a stream inside another type. He agreed to the check for the call; this one is from `PLAN.md`.
- **Not answered by him**: my claim that the slot of a secured endpoint is told apart by who gives it and who takes it (a client once, a server before the handler), not by what it holds.

**Why:** he decides the design, and a choice of mine passed off as his would skip that.
**How to apply:** when one of these comes up, say it is my choice and ask, or offer the alternative.

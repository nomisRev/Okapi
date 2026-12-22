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
- **Where the parent of a span comes from** (2026-12-22). He asked whether `span` is "typed to the request by explicit types", and then whether `server { }` with `context(Tracer, Raise<E>, ...)` is not a good option. I recommended the sketch: the `Tracer` typed, the span of the request in the coroutine context, as otel4s and zio-telemetry have it. His answer was to that comparison, not to the three options: "Yes, and these are kind-of popular in this functional design space iirc". Reading it as a yes to the sketch is mine. What a trial in a scratch project showed, on the JVM:
  - His shape needs no type of ours: `server` gives the handler OpenTelemetry's `Tracer` at the span of its request, a `Tracer` that sets the parent of each `spanBuilder`. Functions keep `context(_: Tracer)`. The handler's tracer wins over one of an outer context.
  - It buys one case: a span made in handler code that runs in another `CoroutineScope` stays under the request. A call without a span around it there is still a trace of its own, since a client's middleware reads the coroutine context. A scope that is given the context of the request as a coroutine element fixes both, without his shape.
  - `http`'s own `server` cannot name the type: OpenTelemetry's API is Java, and `http` is also for Wasm and macOS. A `server` of the same name in another module is refused when both are imported, "Overload resolution ambiguity". So it would be `loud.server(traced { … })` or `loud.traced { … }` in the JVM module.
  - On which API: "it will almost definitely be otel-kotlin underneath" (his words, 2026-12-22), so `io.opentelemetry.kotlin` and not the Java API. Version 0.12.0 is for JVM, Android, iOS, tvOS, JS and Linux: of our targets the JVM alone, macOS is asked for in its issue 1860, Wasm is not. The sketch's three functions ran on it over the Java SDK (`compat`), with the parent in a plain coroutine element of ours; its own `context-coroutines` is a `ThreadContextElement`, JVM and Android only. `core` is in its docs and was last published as 0.10.0.
- **The call `UserApi.get(9)` with the client in the context** (2026-12-21). He proposed `Users.get(parameters)` and answered the questions that follow from it, and never said yes to the shape itself: an `operator fun invoke` on `Endpoint` and `Secured` with `context(http: HttpClient, raise: Raise<E>)`, next to `client(http)`. Mine as well, in what I built for his answers:
  - `Secured.client(http)` without a credential was not added, so that `client(http)` without one stays a compile error. Only the call reads what the client was given.
  - A security that is `optional()` sends the credential of the security inside it when the client was given that, and else none.
  - A `given` endpoint has no call with the client in the context.
  - The context parameter of an engine is named `resources`, and a scope that is not the nearest is named with `context(outer) { nettyClient(url) }`.
  - The checker also refuses `client(http)` for a response with a stream inside another type. He agreed to the check for the call; this one is from `PLAN.md`.
- **`kmp-jwt`** (2026-12-22, issue 26): `algorithms` after `type` in `Jwt.verifier`; `Jwks(issuer)` handing the document on as text; tvOS and watchOS left out of the platforms; `rsa: Algorithm = RS256` in the place of a set (I changed it for RFC 8725, 3.1 after the review; he answered "We don't care about breaking changes right now", which is no word on the shape); the names `read` and `readOrThrow` of the read that he asked for, and its rules (every call is a request whatever the age of the keys, it is not one of the `attempts`, and a request that is under way answers it); the name `attempts` for the bucket that he asked for; a `kid` that is not known after a read that failed is `KeysUnavailable`, not `UnknownKey`; a key set where no key has a `kid` is not read again for a `kid`, and one with keys of both kinds is; an `oct` key in a fetched set is kept, and `Jwks(issuer)` keeps wanting a JSON media type (both left as they were, with the reason in issue 26); and where `Jwks` is not `JwkProvider` though he said "model it after JwkProvider": the document gets old after `refresh`, an empty bucket is `UnknownKey` or `KeysUnavailable` and no exception, a read has a `timeout`, and a caller whose key is known does not wait.
- **Not answered by him**: my claim that the slot of a secured endpoint is told apart by who gives it and who takes it (a client once, a server before the handler), not by what it holds.

**Why:** he decides the design, and a choice of mine passed off as his would skip that.
**How to apply:** when one of these comes up, say it is my choice and ask, or offer the alternative.

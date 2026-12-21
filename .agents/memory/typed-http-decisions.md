---
name: typed-http-decisions
description: Design decisions Simon made for typed-http, with his words, for when a change touches them
metadata:
  type: project
---

The code shows each of these, and this note keeps who decided and why. All are from 2026-12-18 to 2026-12-20.

- **The endpoint.** The method is a separate argument. The input block comes last, so it can be a trailing lambda: "The lambda should be moved as last parameter". The input is always that block, also for a path without captures: "Yes go ahead with your recommendation". `@Parts` and `@Cases` come from KSP: "(small) compiler plugin or KSP is also acceptable".
- **Captures.** There are at most nine, as counted in the corpus, and the message of the limit invites an issue ([[openapi-kt-corpus]]).
- **Checks.** A FIR checker is part of the feature set: "Lets consider a FirChecker". One compiler plugin in place of KSP plus the checker: "Postpone".
- **The algebra of `Part`.** It is tested in `PartTest`, with tests named as behaviours and no `LawTest`. The function that maps both ways has a name a KotlinConf audience knows, not `imap`.
- **Formats and streaming.** A format is a value called with a type. A streamed body is a `Flow`: "Flow for streaming is fine".
- **Security.**
  - `Secured` is its own type, and security comes in three layers: `http`, `http-jwt` and `http-oauth`.
  - `http-jwt` is our own, on cryptography-kotlin: "Agreed, build http-jwt ourselves". He knows that library's author.
    The alternatives, measured on Kotlin 2.5.0: Appstractive `jwt-kt` 1.3.2 has defects in its key-set handling. A rotated key stays rejected, Microsoft's keys without `alg` fail, RSA keys from a key set fail on wasmJs, and its hmac and ecdsa modules do not link together on wasmJs and native. Touchlab `kjwt` 0.1.0 fetches no key set and reports with exceptions.
  - `secured` is only for security: "I am fine with 'secured' if it's specific to security". A part without a credential gets a neutral verb.
  - A credential that must be there and one that may be missing are different types: "We need to distinct between mandatory non-null principals and nullable ones".
  - The principal is the handler's first parameter, and `with` chains are flat.
  - `unauthenticated` is a lambda ("Lambda is fine"), and leaving it out answers 401: "can we assign a default here".
- **The client.** A response is read whole, or inside a block: "C looks great with blocks for Flow's."
- **Experimental features that users must turn on too.** `CompanionBlocks` stays although every caller of `Method.GET` needs the flag (2026-12-20): "This is a new experiment, and those and value classes will stabalise super fast so we can use them to our full desire and writing futureproof code not only helps test the features so we can create issue reports but it also saves us the time of refactoring it soon and potentially also breaking the binaries." Do not offer a plain-Kotlin fallback (companion object, top-level constants) for that reason alone ([[value-classes-and-2-5-features]]).
- **Media types** (2026-12-20, issue 2).
  - Matching that requires every parameter of the expected type to be present was rejected: "This is ridicolous I don't think I know a single framework that works like this". A missing parameter is allowed; a different value of one that both name is a conflict, kept after a comparison with http4s and Spring, which ignore parameters.
  - `MediaType("…")` through `operator fun invoke` with `@JvmName("parse")` and a private constructor was his idea. A type that normalises gets that; a type that only checks keeps a public constructor (`Method`, `Status`).
  - The constants are grouped as in Ktor (`MediaType.Image.Png`), with every media type that Ktor or http4k names. Shorter call sites come from imports, or later from DSL overloads.
  - Questions like this are answered by comparing Ktor, http4k, http4s, zio-http, Spring, ASP.NET and Go from their sources: he asks for that comparison before deciding.
  - An unknown charset is a 415; `iso-8859-1` is real ISO-8859-1 (as the server frameworks read it), not windows-1252 (as browsers do).
- **Headers** (2026-12-20, issue 3).
  - The names `Headers` and `QueryParameters`, next to the part constructors `Header` and `Query`: "Agreed", after he saw that http4k has the same split. He had considered one `Query` for both.
  - The flat list stays after a benchmark that he asked for, with allocation and memory: "I'd like to have a strongly typed representation like http4s.. can you compare some solutions with a benchmark!" The results are in `experiments/headers/README.md`. Before it he said: "I find the flat list a bit odd though but both http4k and http4s do it.. So lets keep it." Neither of them uses a flat list of strings; both keep an object per header.
  - "We should always try to minimise these cost on the hot path."
  - **Superseded on 2026-12-21 (issue 19)**, after a comparison with http4k, Ktor, Spring, Go and ASP.NET Core: `Headers` strips
    nothing and `addUnsafe` is gone, the Netty client sends a body with `GET`, and `.` and `..` are segments. "let the
    limitation live in the engine". A bearer token stays token68 on both sides: "follow Ktor/Spring here and refuse. RFC also
    says to refuse". The three lines on the strip and `addUnsafe` below are how it was:
  - CR and LF in a header are stripped as http4k does, not refused: "I guess we'll do the same follow http4k behavior" (issue 5).
  - He trusts http4k and http4s "for strong engineering and correctness": compare them from their sources.
  - Engines add what their decoder read without the strip, through `Headers.Builder.addUnsafe`: kept for the hot path, after `addDecoded` got "it's a horrible name. Maybe `addStripped` and `addUnsafe` or something?". The stripping one stays plain `add` (my choice, from his two).
  - He asked whether the strip was a regex, and for tests on every platform "to verify no differences in regex behavior". It is a loop and `indexOf`, and the tests run on JVM, Wasm and macOS.
  - No opt-in annotation on `addUnsafe`: "The `Unsafe` is already in the name, that is sufficient."
- **Laws for engines** (issue 6). He wants the engine suite to verify behaviour "generically ... against all engines we or 3rd parties implement", with kotest-property: "only kotest Arb/Exhaustive is fine, and maybe fuzzy testing". He pointed at flow-codec (Jazzer fuzzing) and asked to compare http4s's law testing too. Then he rejected kotest-property because it brings in `kotest-framework-engine` ("Oh, I don't like that... we don't want to include engine"), and doubted that generated inputs were worth it ("I'm unsure about it's usefulness now"). He chose a table of awkward inputs in the contract, with no dependency ("Go for C").
  - `Request` turns the path `[""]` into `[]`: both are the target `/`, so one target has one path ("Your suggestions sound good to me! Agreed."). `Request` is no longer a data class because of this.
- **Engines.** Boundary questions are decided from more than one engine. `docs/engines.md` specifies the lifecycle and structured concurrency, as he asked. "Complete Request, and clearly document connection and Workers style runtime limitations".
- **Routing** (2026-12-20). When two paths match, a word beats a capture at the first segment where they differ, whatever the order of the routes: `/users/me` over `/users/{name}`, as OpenAPI says. Asked with the code and the corpus count (379 of 2,516 APIs have such overlaps): "Yes, that makes sense to me". Then, on capture types: "the most specific pattern wins" is the goal; a plain `String` capture goes after a typed one ("Let's reorder"), and two types that take the same segment, `Int` and `Long`, are refused when the routes are made ("with a long/Int we should throw? That's kind of fishy"). The limits of that check were accepted as listed ("That sounds good!"): only the numbers and `Char` are known to share a segment, a scalar of your own is taken to share none and keeps the order given, and a narrowed `String` still counts as `String`. A capture that does not parse, with no other route to answer, stays a 404 with an empty body, not a 400 as in Tapir: the type is part of the address, the fall-through to `/users/{name}` depends on that, and a 400 would have to be documented on every operation (asked with the reasons and the code of 404, 404 with a text body, and 400: "Yes"). A text body naming the capture can come later without changing the status. `RoutesTest` pins it; `experiments/routing` measures the tree router.
- **`HEAD` and 405** (2026-12-20, issue 10). A `HEAD` that no route answers is answered by the route of `GET`, on by default, and the handler sees a `GET`; a path with routes for other methods gets 405 with `Allow` in the order of each method's first route. Confirmed after the RFC 9110 text (9.1, 9.3.2, 15.5.6) and the comparison with http4k (405 without `Allow`, no fallback) and http4s (404, `DefaultHead` opt-in): "I guess the fallback GET the handler is fine. That all sounds correct".
- **Cloudflare Workers** (2026-12-20, issue 9). The bindings reach the app as in `example.app(issuer)`: "1A) I like this proposal", a `worker<Env> { env -> app(…) }` that makes the app once, typed by the user's `external interface Env`. Work after the response through an `afterResponse` in `http` on every engine: "I am unsure on the behavior between normal engine and worker. Not sure we want to pollute core modules with this". Offered next: a function type that `worker` hands the app next to `env`, nothing in `http`. Then he raised a `SuspendApp`-like edge ("WorkerApp"), and stopped there: "I don't think we want to do anything except write down our findings / thoughts/ open questions". Issue 9 is notes and open questions; build nothing for it until he reopens it.
- **Middleware.** "Looks good to me", said after he read the code. `response(value, accept)` takes only the `Accept` header: "lets reduce scope to just accept".
- **The roadmap.**
  - Form, Multipart, Cookie and `http-oauth`: "Yes, we need to build all of these".
  - OpenAPI first, then AsyncAPI and Redoc.
  - WebSockets, static files and runtimes of our own: yes.
  - A benchmark of io_uring through Panama: "for later".
- **A JWT must expire (2026-12-20).** A token without `exp` is refused (`JwtProblem.NoExpiry`) unless the verifier says `requireExpiry = false`. Asked whether to require it: "I think B." He asked whether `exp` is required by the spec (it is not, RFC 7519 4.1; RFC 9068 and OIDC require it) and how auth0 compares: the table is in `issues/8-jwt-hardening.md`.
- **JWT claims after comparing libraries (2026-12-20).** An `iat` in the future is refused ("Yes, iat in future needs to be refused"); one leeway for every claim ("Sounds good"); `issuers` and `audiences` are sets, any one of them matches ("Let's do it now"). He asked to rethink requiring `exp` after seeing that auth0, golang-jwt, go-jose, jwx and jwt-scala all accept a token without one, then kept it: "let's keep it since oidc also requires it means modern standards use it so turning it off is sufficient". The same reasoning holds for refusing an `aud` when no audience is named. `issuers = ["…"]` is fine with him.
- **HTTP versions (2026-12-20).** TLS is built for HTTP/1.1 only; "we eventually need 2 and 3". In the plan after timeouts.

- **Full duplex clients (2026-12-20).** A client keeps sending its request while the response is read: "we want to stream back at cost of background job". The sending is held by the response, not a child of the call (C2, C3 in docs/engines.md).
- **Follow the RFCs, and record which (2026-12-20, issue 12).** On a required security answering a broken credential with 401: "We should fix and respect RFC (listing RFCs for certain behavior is probably a good thing to record)". So a credential that cannot be read is a 400 (RFC 9110, 15.5.1), with `Bearer error="invalid_request"` (RFC 6750, 3.1), and `docs/standards.md` indexes behaviour → section → code; AGENTS.md asks for a row with each new one. When a choice is between our convenience and what an RFC says, take the RFC, or list it under "Departures" with the reason.

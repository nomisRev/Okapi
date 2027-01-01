# Issue inventory and commit evidence

Canonical local numbers 1–92 identify work items, not GitHub issue numbers. Source paths and original import markers remain traceable through aliases.json. A source change may only record a decision.

| Local issue | Work item | Main commits | Other refs |
| --- | --- | ---: | ---: |
| [1](#local-1) | Support extension HTTP methods | 2 | 0 |
| [2](#local-2) | Represent media types as typed values | 4 | 0 |
| [3](#local-3) | Add efficient Headers and QueryParameters types | 4 | 0 |
| [4](#local-4) | Generate OpenAPI from endpoint descriptions | 19 | 0 |
| [5](#local-5) | Record header stripping and its later reversal | 4 | 0 |
| [6](#local-6) | Test malformed and unusual exchanges across engines | 6 | 0 |
| [7](#local-7) | Prevent OAuth authentication from dropping required scopes | 2 | 0 |
| [8](#local-8) | Fix issuer-key refresh and JWT validation failures | 7 | 0 |
| [9](#local-9) | Record Cloudflare request-context and binding research | 9 | 0 |
| [10](#local-10) | Support HEAD and return 405 with Allow | 2 | 0 |
| [11](#local-11) | Fix engine contract violations | 16 | 0 |
| [12](#local-12) | Make HTTP value parsing consistent | 14 | 0 |
| [13](#local-13) | Fix KSP generation and compiler-checker edge cases | 9 | 0 |
| [14](#local-14) | Align documentation with implemented behavior | 1 | 0 |
| [15](#local-15) | Accept and document repeated capture parsing in middleware | 3 | 0 |
| [16](#local-16) | Add TLS to Netty, Node and Deno engines | 4 | 0 |
| [17](#local-17) | Keep request streaming correct when responses arrive early | 5 | 0 |
| [18](#local-18) | Delegate header-value handling to engine runtimes | 4 | 0 |
| [19](#local-19) | Remove unnecessary validation from the HTTP core | 5 | 0 |
| [20](#local-20) | Render server-side HTML with Compose | 2 | 0 |
| [21](#local-21) | Expose engine configuration and timeouts | 7 | 0 |
| [22](#local-22) | Design and integrate a Cloudflare Workers module | 3 | 7 |
| [23](#local-23) | Add HTTP/2 server and client support | 22 | 0 |
| [24](#local-24) | Support typed URL-encoded form bodies | 1 | 0 |
| [25](#local-25) | Support typed multipart forms and uploads | 8 | 0 |
| [26](#local-26) | Separate JWT verification from HTTP and resolve remaining design choices | 29 | 0 |
| [27](#local-27) | Validate HTTP values, fields and streams | 7 | 0 |
| [28](#local-28) | Load typed configuration in common Kotlin | 2 | 0 |
| [29](#local-29) | Inspect application configuration before startup | 0 | 0 |
| [30](#local-30) | Own application resources and server lifecycle | 0 | 0 |
| [31](#local-31) | Add structured request logging and completion events | 0 | 0 |
| [32](#local-32) | Add liveness and readiness endpoints | 0 | 0 |
| [33](#local-33) | Add HTTP metrics | 0 | 0 |
| [34](#local-34) | Package runnable server distributions | 0 | 0 |
| [35](#local-35) | Complete OAuth and OpenID Connect client integration | 47 | 0 |
| [36](#local-36) | Add CORS middleware | 3 | 0 |
| [37](#local-37) | Serve interactive OpenAPI documentation | 6 | 0 |
| [38](#local-38) | Load configuration from secret managers | 1 | 0 |
| [39](#local-39) | Protect against cross-site requests | 5 | 0 |
| [40](#local-40) | Resolve path patterns while keeping origin policies separate | 2 | 0 |
| [41](#local-41) | Verify URL, origin and header parsing against standards | 15 | 0 |
| [42](#local-42) | Add property tests, fuzzing and mutation checks for URL handling | 4 | 0 |
| [43](#local-43) | Complete the documentation site and API reference | 12 | 0 |
| [44](#local-44) | Require token claims and support step-up authentication | 5 | 0 |
| [45](#local-45) | Support routes with empty segments and escaped slashes | 1 | 0 |
| [46](#local-46) | Negotiate and stream response compression | 4 | 0 |
| [47](#local-47) | Support scoped WebSocket server connections | 6 | 0 |
| [48](#local-48) | Serve static files from a public directory | 1 | 0 |
| [49](#local-49) | Support server-sent event metadata | 2 | 0 |
| [50](#local-50) | Add optional Brotli response compression | 1 | 0 |
| [51](#local-51) | Add optional Zstandard response compression | 0 | 0 |
| [52](#local-52) | Support WebSocket upgrades on Node | 2 | 0 |
| [53](#local-53) | Support WebSockets over HTTP/2 | 1 | 0 |
| [54](#local-54) | Serve files and embedded assets across platforms | 2 | 0 |
| [55](#local-55) | Support scoped WebSocket clients across engines | 7 | 0 |
| [56](#local-56) | Record compression and WebSocket extension research | 1 | 0 |
| [57](#local-57) | Support DPoP proofs at WebSocket handshakes | 10 | 0 |
| [58](#local-58) | Run Kotlin/JS and WASI engine contracts | 54 | 0 |
| [59](#local-59) | Propagate request IDs | 0 | 0 |
| [60](#local-60) | Handle trusted proxies and forwarded requests | 0 | 0 |
| [61](#local-61) | Define access logging and redaction | 0 | 0 |
| [62](#local-62) | Propagate request deadlines | 0 | 0 |
| [63](#local-63) | Add rate limiting | 0 | 0 |
| [64](#local-64) | Limit concurrency and shed excess load | 0 | 0 |
| [65](#local-65) | Add conditional endpoints and a private client cache | 3 | 0 |
| [66](#local-66) | Bound request bodies | 0 | 0 |
| [67](#local-67) | Define application handling of unexpected failures | 0 | 0 |
| [68](#local-68) | Add outbound client resilience | 0 | 0 |
| [69](#local-69) | Integrate Night Tide contracts and application modules | 0 | 0 |
| [70](#local-70) | Share conditional GET and freshness calculations | 1 | 0 |
| [71](#local-71) | Define conditional response behavior before rendering | 0 | 0 |
| [72](#local-72) | Establish the repository, development conventions and research index | 24 | 1 |
| [73](#local-73) | Build the routing tree and preserve parsed path captures | 17 | 0 |
| [74](#local-74) | Add JDK and OkHttp client engines with scoped streaming | 6 | 0 |
| [75](#local-75) | Call endpoints and credentials within application-owned resource scopes | 11 | 0 |
| [76](#local-76) | Explore portable application hosting, tracing and typed test observations | 25 | 0 |
| [77](#local-77) | Derive shared JSON Schema from actual serialization layouts | 4 | 0 |
| [78](#local-78) | Generate AsyncAPI documents for framed streams and typed sockets | 6 | 0 |
| [79](#local-79) | Carry response trailers across engines and verify proxy interoperability | 4 | 0 |
| [80](#local-80) | Decide which exchange-lifetime optimizations to adopt | 10 | 19 |
| [81](#local-81) | Run HttpArena suites against the project | 1 | 0 |
| [82](#local-82) | Improve Netty response metadata and connection handling | 3 | 0 |
| [83](#local-83) | Record and reverse the Netty request-body memory limit | 2 | 0 |
| [84](#local-84) | Review event-controlled coroutine and engine tests | 0 | 1 |
| [85](#local-85) | Explore typed errors and secured endpoint handlers | 10 | 0 |
| [86](#local-86) | Compare endpoint descriptions and generated typed clients | 5 | 0 |
| [87](#local-87) | Exercise conditional reads and atomic product updates | 7 | 0 |
| [88](#local-88) | Explore coordinated issuer-key refresh across WASI guests | 6 | 0 |
| [89](#local-89) | Add default browser security response headers | 1 | 0 |
| [90](#local-90) | Keep dependency reproduction projects for manual upstream review | 1 | 0 |
| [91](#local-91) | Record native server feasibility and resource-lifetime findings | 4 | 0 |
| [92](#local-92) | Provide a default 401 response for missing credentials | 1 | 0 |

<a id="local-1"></a>
## Local 1: Support extension HTTP methods

Source: [issues/1-method-is-open.md](../issues/1-method-is-open.md). At snapshot: committed.

Primary historical commits:

- `a2b7afdfd5` Make `Method` an open set (main)
- `1da6df851c` Note that callers need companion blocks (main)

Other commits referencing or editing this document: `b963dc74c0`, `6803d218ff`.

<a id="local-2"></a>
## Local 2: Represent media types as typed values

Source: [issues/2-media-type.md](../issues/2-media-type.md). At snapshot: committed.

Primary historical commits:

- `5befdf1867` Make media types a `MediaType` instead of strings (main)
- `429e1c48a1` Read text in ISO-8859-1 and windows-1252 (main)
- `9eda11036c` Read `iso-8859-1` as ISO-8859-1, not windows-1252 (main)
- `406bc6464e` Remember the decisions on media types (main)

Other commits referencing or editing this document: `b963dc74c0`.

<a id="local-3"></a>
## Local 3: Add efficient Headers and QueryParameters types

Source: [issues/3-headers.md](../issues/3-headers.md). At snapshot: committed.

Primary historical commits:

- `333d5d6160` Make headers and the query `Headers` and `QueryParameters` (main)
- `89d10abdbe` Measure five ways to hold headers (main)
- `027bf50c19` Remember the decisions on headers (main)
- `d9b57ba092` Name well-known header fields in object HeaderName, as strings (main)

Other commits referencing or editing this document: `b963dc74c0`.

<a id="local-4"></a>
## Local 4: Generate OpenAPI from endpoint descriptions

Source: [issues/4-openapi.md](../issues/4-openapi.md). At snapshot: committed.

Primary historical commits:

- `fceb1e3efc` Generate OpenAPI 3.2 paths and declared responses (issue 4) (main)
- `20031f91b3` Check the example server's installed routes against a reviewed OpenAPI document (main)
- `893cace2d8` Exercise OpenAPI paths, methods and statuses and reject empty responses (main)
- `410a3665be` Carry wire schemas and documentation on HTTP endpoint values (main)
- `4b12f0eb87` Generate and test complete OpenAPI 3.2 operations from typed HTTP endpoints (main)
- `bc2f83e65e` Document OpenAPI generation and close issue 4 (main)
- `7f27f85d6a` Investigate OpenAPI composition from kotlinx.serialization metadata (main)
- `8cc8813a7d` Derive OpenAPI request and response schemas from the active serializers (main)
- `02c9ecebe9` Match OpenAPI fields and map keys to the JSON codec (main)
- `8b9c83eb98` Validate OpenAPI against captured HTTP exchanges in CI (main)
- `b964414321` Describe server-sent event metadata in OpenAPI 3.2 (main)
- `9e665d23b5` Describe built-in forbidden responses and merged HTTP error content (main)
- `00c5c0c98b` Validate negotiated exchanges and the live example in OpenAPI CI (main)
- `fa8ab3b593` Investigate typed HTTP examples from existing endpoint encoders (main)
- `9aa0c1dd8b` Derive typed request, response and error examples from endpoint values (main)
- `8ba6ffbf47` Investigate form, framed stream and binary examples for OpenAPI (main)
- `caabc55fa7` Document typed URL-encoded and text multipart examples in OpenAPI (main)
- `05c257e17e` Probe synchronous NDJSON and SSE examples across OpenAPI and AsyncAPI (main)
- `aee7c1bbd6` Share synchronous framing and validation with typed stream examples (main)

Other commits referencing or editing this document: `b963dc74c0`, `5ae93b0f97`.

<a id="local-5"></a>
## Local 5: Record header stripping and its later reversal

Source: [issues/5-header-validation.md](../issues/5-header-validation.md). At snapshot: committed.

Primary historical commits:

- `44022cd8e1` Plan stripping CR and LF from header fields (main)
- `c8ef486cef` Strip CR, LF and NUL from header names and values (main)
- `c4af0cfa4e` Remember the decision on addUnsafe (main)
- `c2db83c4bd` Remember the decisions on addUnsafe and engine tests (main)

Other commits referencing or editing this document: `6803d218ff`, `924fad1621`, `414ffb11b9`.

<a id="local-6"></a>
## Local 6: Test malformed and unusual exchanges across engines

Source: [issues/6-engine-laws.md](../issues/6-engine-laws.md). At snapshot: committed.

Primary historical commits:

- `7d468b90ad` Send awkward requests through every engine (main)
- `c3b7fc2c44` Make the path [""] the path [] (main)
- `085b853951` Send awkward responses through every engine (main)
- `3a0190ddf7` Cut bodies and break headers in every way through every engine (main)
- `c61be3233b` Let an engine say which methods it carries (main)
- `90572f60f8` Exercise streaming integrity and cancellation across engines (main)

Other commits referencing or editing this document: `81763dde47`, `6803d218ff`, `03cb84c69f`, `414ffb11b9`.

<a id="local-7"></a>
## Local 7: Prevent OAuth authentication from dropping required scopes

Source: [issues/7-oauth-scopes-dropped.md](../issues/7-oauth-scopes-dropped.md). At snapshot: committed.

Primary historical commits:

- `f34c1d59b3` Refuse a verification of OAuth 2 that does not take the scopes (main)
- `b0a9e17d0f` Compare the scopes of a token in the route, with the errors of RFC 6750 (main)

Other commits referencing or editing this document: `9ae139d59f`.

<a id="local-8"></a>
## Local 8: Fix issuer-key refresh and JWT validation failures

Source: [issues/8-jwt-hardening.md](../issues/8-jwt-hardening.md). At snapshot: committed.

Primary historical commits:

- `46baa20d39` Keep verifying with old keys while the issuer does not answer (main)
- `14437789b1` Refuse a token for an audience in a verifier that names none (main)
- `a00ceb83c9` Refuse a token for a key that the platform refuses, without throwing (main)
- `4a647e2598` Keep that Ed25519 refuses S beyond the order of its group (main)
- `c0d200d132` Refuse a token without exp unless the verifier takes one (main)
- `17c3e5a005` Refuse a token issued in the future, and take several issuers and audiences (main)
- `0624718146` Opt in to the test time of coroutines in JwksTest (main)

Other commits referencing or editing this document: `9ae139d59f`, `462baa1c35`, `6803d218ff`, `0639e91a20`.

<a id="local-9"></a>
## Local 9: Record Cloudflare request-context and binding research

Source: [issues/9-workers-env-and-ctx.md](../issues/9-workers-env-and-ctx.md). At snapshot: committed.

Primary historical commits:

- `61fe4f787d` Design how `env` and `ctx` of a Worker reach the app (main)
- `26b0e4f4c2` Hand the app work after the response as a function, not from `http` (main)
- `9934453d68` Note what a coroutine can do while a Worker loads (main)
- `428674b956` Keep issue 9 as findings and open questions, and park it (main)
- `d916cc7e79` Probe in local workerd what requests may share: no lock and no dispatcher queue (issue 9) (main)
- `6d22413a74` Probe what lets requests of a Worker share coroutines: three measures, all needed (issue 9) (main)
- `cc0796e296` Probe requests that unwind one the runtime dropped, so its finally runs (issue 9) (main)
- `b20c86f925` Record how JavaScript on Workers reads the keys of an issuer (issue 9) (main)
- `dd490a42ea` Record how servers in Go, Rust and Spring read the keys of an issuer (issue 9) (main)

Other commits referencing or editing this document: `c6a8e8e86f`, `8032e4a54f`.

<a id="local-10"></a>
## Local 10: Support HEAD and return 405 with Allow

Source: [issues/10-head-and-405.md](../issues/10-head-and-405.md). At snapshot: committed.

Primary historical commits:

- `99e04fd445` Answer HEAD with the route of GET, and a wrong method with 405 (main)
- `a746b88f1f` Remember the decision on HEAD and 405 (main)

Other commits referencing or editing this document: `9ae139d59f`.

<a id="local-11"></a>
## Local 11: Fix engine contract violations

Source: [issues/11-engine-contract-gaps.md](../issues/11-engine-contract-gaps.md). At snapshot: committed.

Primary historical commits:

- `37b2b363c0` See a client leave while its request body is unread (main)
- `81763dde47` Check the length of a stream on fetch, and refuse a body on GET or HEAD (main)
- `763b43f51e` Refuse a target that is not a path on Node and Deno (main)
- `0891e94cbc` Free a Netty client connection when its request is written, not when its sender resumes (main)
- `b54cd8d400` Give grace to exchanges that begin while a server stops (main)
- `4f1ce788fd` Take a service binding of Cloudflare as the fetch of fetchClient (main)
- `cd0de21c4b` Make the engines agree on 205, 1xx, HTTP/1.0 keep-alive and B6 (main)
- `80a4714190` Test the rules of the engine contract that no test checked (main)
- `5e028b886b` Close issue 11: record what was fixed, what is left and the choices to review (main)
- `e82e67f8de` Read a target in the absolute form, with its own host (main)
- `398b5aae42` Keep the read-ahead of 64 KiB, and record how other servers do it (main)
- `39dd8c6ee6` Take the scheme of a target in the absolute form too (main)
- `6f532cd390` Drop work for a Netty loop that has stopped, instead of throwing (main)
- `5fc41e785f` Wait for the body to begin before the test says it was stopped (issue 11) (main)
- `20bd7485bd` Fail in two families: an IOException for the network, an IllegalStateException for a mistake (main)
- `3185dec6c6` Say no Content-Length in a 304 (RFC 9110, 8.6 and 15.4.5) (main)

Other commits referencing or editing this document: `9ae139d59f`, `61382c5a14`, `6803d218ff`, `0c6d17392b`, `03cb84c69f`.

<a id="local-12"></a>
## Local 12: Make HTTP value parsing consistent

Source: [issues/12-reading-values-strictly.md](../issues/12-reading-values-strictly.md). At snapshot: committed.

Primary historical commits:

- `f35cb23dd7` Read a number and a capture in one spelling only (main)
- `60219ca723` Read a credential in one spelling, and tell a broken one from none (main)
- `b353f4cfbf` Refuse a media type with a parameter twice or a control character (main)
- `6e728a0d56` Refuse `.` and `..` as a segment of a path (main)
- `61382c5a14` Refuse a body in a case whose status has none (main)
- `33a986adb6` Negotiate and decode a body in one reading of its media type (main)
- `602f5b338f` End a line of an event stream at a lone CR (main)
- `5fc7bb79b9` Tick issue 12, and record its choices (main)
- `aa23601dc7` Parse a checked number without the screening of toDoubleOrNull (main)
- `8cdab250bf` Answer a credential that cannot be read with 400, as RFC 9110 says (main)
- `8b1ed25746` Remember to follow the RFCs, and correct issue 12 on broken credentials (main)
- `814c50d20e` Refuse a body in a bodiless response when it is written (main)
- `52d167a8d1` Read a UUID with its dashes only, and pin what has more than one spelling (main)
- `4549d8c2f2` Read a number as the platform reads it again (main)

Other commits referencing or editing this document: `9ae139d59f`, `0c6d17392b`.

<a id="local-13"></a>
## Local 13: Fix KSP generation and compiler-checker edge cases

Source: [issues/13-ksp-and-checker-shapes.md](../issues/13-ksp-and-checker-shapes.md). At snapshot: committed.

Primary historical commits:

- `a7e8860f39` Read a capture per branch, through a const val, and to the end of a long path (main)
- `7d3c383dbd` Refuse at the class what the generator cannot serve, and test the generator (main)
- `9e4c65e4f5` Call what the generated code needs through imports, past the parameters (main)
- `c2678d8515` Name a nested class by its qualified name, and double a `_` in file names (main)
- `9d1dd8d5c0` Defer a class whose types do not resolve, instead of crashing KSP (main)
- `d1ec81c8da` Close issue 13: what was fixed, and the choices to review (main)
- `bc05abbb76` Warn at a @Parts or @Cases class whose types never resolve (main)
- `ab11655ab3` Refuse a nested @Parts class when the package has a class named like its holder (main)
- `eefedf05cd` Refuse a stream that no block reads when it is written (main)

Other commits referencing or editing this document: `9ae139d59f`.

<a id="local-14"></a>
## Local 14: Align documentation with implemented behavior

Source: [issues/14-docs-drift.md](../issues/14-docs-drift.md). At snapshot: committed.

Primary historical commits:

- `6803d218ff` Make the documentation say what the code does (issue 14) (main)

Other commits referencing or editing this document: `9ae139d59f`.

<a id="local-15"></a>
## Local 15: Accept and document repeated capture parsing in middleware

Source: [issues/15-around-parses-twice.md](../issues/15-around-parses-twice.md). At snapshot: committed.

Primary historical commits:

- `e82f207c0b` Write down why a route inside around { } parses its captures twice (main)
- `d10ec0783e` Record the prototype of issue 15 and its review (main)
- `33b9aae8ab` Close issue 15: a capture inside around { } is parsed twice, and says so (main)

<a id="local-16"></a>
## Local 16: Add TLS to Netty, Node and Deno engines

Source: [issues/16-tls.md](../issues/16-tls.md). At snapshot: committed.

Primary historical commits:

- `aca7b8f105` Speak TLS on the Netty server and client (main)
- `2da5661f92` Speak TLS on the Node and Deno servers (main)
- `e41527f263` Read the key set of an issuer over https with the Netty client (main)
- `29d20a2828` Fail a TLS connection that is not believed with ConnectionFailed every time (main)

Other commits referencing or editing this document: `6803d218ff`, `aaa499c1d4`.

<a id="local-17"></a>
## Local 17: Keep request streaming correct when responses arrive early

Source: [issues/17-netty-client-stops-sending.md](../issues/17-netty-client-stops-sending.md). At snapshot: committed.

Primary historical commits:

- `21aadfc702` Send a request while its response is read (main)
- `c24aa8b658` Remember that clients are full duplex (main)
- `fdcaa75b32` Fail a call with the exception of its request stream on every engine (main)
- `59e1d2bd60` Send the rest of a request that was answered with a whole 2xx (issue 17) (main)
- `3334075eb0` Hand an answer over at once and let the call wait for the rest of its request (issue 17) (main)

Other commits referencing or editing this document: `aca7b8f105`.

<a id="local-18"></a>
## Local 18: Delegate header-value handling to engine runtimes

Source: [issues/18-header-value-ends-and-non-ascii.md](../issues/18-header-value-ends-and-non-ascii.md). At snapshot: committed.

Primary historical commits:

- `924fad1621` Compare header values at the ends and beyond ASCII with other frameworks (issue 18) (main)
- `11cadcd879` Trim a header value and refuse a character above U+00FF (issue 18) (main)
- `66a6a968db` Pass a header value to the engine as it is (issue 18) (main)
- `4a5b696c77` Answer 500 when Netty refuses a header that a handler wrote (issue 18) (main)

<a id="local-19"></a>
## Local 19: Remove unnecessary validation from the HTTP core

Source: [issues/19-too-strict-in-the-core.md](../issues/19-too-strict-in-the-core.md). At snapshot: committed.

Primary historical commits:

- `ab2dc20a78` Read an empty port as the port of the scheme (issue 19) (main)
- `3e854a49da` Read Basic credentials that are not UTF-8 with U+FFFD (issue 19) (main)
- `0c6d17392b` Take . and .. as segments of a path (issue 19) (main)
- `03cb84c69f` Send a body with GET or HEAD from the Netty client (issue 19) (main)
- `414ffb11b9` Leave a CR, an LF and a NUL in a header to the engine (issue 19) (main)

<a id="local-20"></a>
## Local 20: Render server-side HTML with Compose

Source: [issues/20-compose-html.md](../issues/20-compose-html.md). At snapshot: committed.

Primary historical commits:

- `2e7cc847d0` Design server-rendered Compose HTML pages for typed-http (issue 20) (main)
- `1dcf12a71c` Serve typed HTML documents with an optional Compose renderer (issue 20) (main)

<a id="local-21"></a>
## Local 21: Expose engine configuration and timeouts

Source: [issues/21-timeouts.md](../issues/21-timeouts.md). At snapshot: committed.

Primary historical commits:

- `544a5886d9` Measure what a slow client can hold, and compare timeouts (issue 21) (main)
- `aaa499c1d4` Configure Netty with its own types, and limit a slow client (issue 21) (main)
- `93e8bdf76b` Hand the options of Node and Deno to their servers (issue 21) (main)
- `d6478c7244` Say in the KDoc what the limits and the configuration of each engine do at their edges (main)
- `5f387c2572` Compare the timeouts and the configuration of 19 servers (issue 21) (main)
- `6cc8315352` Close a client that does nothing after 75 s by default, and name the other limit headersTimeout (issue 21) (main)
- `1faa14b08c` Write down when an engine has a default of our own (issue 21) (main)

Other commits referencing or editing this document: `b85b7d5d7f`.

<a id="local-22"></a>
## Local 22: Design and integrate a Cloudflare Workers module

Source: [issues/22-http-cloudflare.md](../issues/22-http-cloudflare.md). At snapshot: committed.

Primary historical commits:

- `fdf0681edd` Run an API of `http` as a Cloudflare Worker, in workerd (main)
- `3d6e47b487` Say the port that the Worker's proxy probe calls (main)
- `c6a8e8e86f` Propose http-cloudflare, a module for Cloudflare Workers (issue 22) (main)
- `4ae1040d5c` Run Kotlin/Wasm HTTP handlers in Cloudflare Workers (other ref only)
- `8032e4a54f` Package a Kotlin Worker and exercise concurrent requests in local workerd (other ref only)
- `85782ccded` Run D1 queries, R2 transfers, queues and cron in Kotlin Workers (other ref only)
- `956123aa73` Try the four Worker bindings together in a Kotlin poster studio (other ref only)
- `47ce8603f1` Abort R2 uploads cancelled during creation and grow part buffers on demand (other ref only)
- `abd0124103` Keep nested background work on its invocation and handle route setup failures (other ref only)
- `3f03a13e5e` Accept saved Afterglow orders during queue outages and reject invalid SVG titles (other ref only)

Other commits referencing or editing this document: `3859cf0acf`, `293fb8ee37`.

<a id="local-23"></a>
## Local 23: Add HTTP/2 server and client support

Source: [issues/23-http2.md](../issues/23-http2.md). At snapshot: committed.

Primary historical commits:

- `8d15f7a33d` Plan HTTP/2 and HTTP/3, and remember the decisions on JWT claims (main)
- `c6570b4000` Write up HTTP/2, with a trial of the Netty server on it (issue 22) (main)
- `fd55843289` Number the issue of HTTP/2 23: 22 is taken (main)
- `0fbc1b8c71` Speak HTTP/2 on the Netty server (issue 23) (main)
- `27a05955f0` Reset a stream when nothing of it is on its way, and leave the number of streams to Netty (issue 23) (main)
- `b208c9643b` Compare the upload windows of HTTP/2 with other servers (issue 23) (main)
- `931f406e72` Give a stream of HTTP/2 a window of 512 KiB (issue 23) (main)
- `ef34a1616f` Measure what HTTP/2 holds for uploads that nobody reads, and what Ktor sets (issue 23) (main)
- `effa9016a8` Run h2spec in Testcontainers, and end a stream that has no request (issue 23) (main)
- `ec02da3568` Fix seven faults of HTTP/2 that a review found (issue 23) (main)
- `4f5270ddb6` Have Netty check the pseudo headers of a request, and test trailers (issue 23) (main)
- `adcb1374ac` Fail h2spec when Docker is not running, and note Simon's answers on the client (issue 23) (main)
- `10835f9ae9` Speak HTTP/2 from the Netty client (issue 23) (main)
- `509d9a7077` Send again a request that an HTTP/2 server did not process (issue 23) (main)
- `4d8d1e303c` Fail the requests that waited for a first HTTP/2 connection that failed (issue 23) (main)
- `50d3f287a6` Let requests to a new origin connect each on its own (issue 23) (main)
- `d01c5e5798` Close the client part of issue 23: what was built, and what Simon decided (main)
- `e0aabf3e8c` Serve HTTP/2 from the Node server, with TLS (issue 23) (main)
- `bc37ed951b` Stop judging the h2spec check that passes or fails by what came first (main)
- `56f4cbdd4f` Say why Netty answers PROTOCOL_ERROR to a second HEADERS frame (main)
- `30f56bdc6b` Verify HTTP/2 shutdown, retries and flow control with concurrent streams (main)
- `52d8689471` Report HTTP/2 first-stream setup failure as ConnectionFailed (main)

<a id="local-24"></a>
## Local 24: Support typed URL-encoded form bodies

Source: [issues/24-form.md](../issues/24-form.md). At snapshot: committed.

Primary historical commits:

- `79dbc76ed8` Forms and uploads against URLSearchParams and FormData of the runtime (main)

Other commits referencing or editing this document: `8470d13e7d`, `c90adff9cc`, `f1b91bfe64`, `b172dfc961`, `e2424fcce0`, `81651ac5c4`, `c6af7a6928`.

<a id="local-25"></a>
## Local 25: Support typed multipart forms and uploads

Source: [issues/25-multipart.md](../issues/25-multipart.md). At snapshot: committed.

Primary historical commits:

- `8470d13e7d` Design form fields and prototype bounded and streamed uploads (issues 24 and 25) (main)
- `b9b960b1eb` Prototype typed multipart endpoints with generated Cases mappings (main)
- `b6f2ee48bb` Design and exercise multipart cardinality for records and streams (main)
- `b172dfc961` Reserve maybe for streamed multipart sections in the prototype (main)
- `e2424fcce0` Support validated URL-encoded and multipart endpoint bodies (main)
- `81651ac5c4` Exercise forms over live engines and document validation and upload lifetimes (main)
- `365b81135d` Make multipart framing limits configurable per body (main)
- `c6af7a6928` Delete experiments/forms, whose checks are tests now (main)

Other commits referencing or editing this document: `c90adff9cc`, `f1b91bfe64`.

<a id="local-26"></a>
## Local 26: Separate JWT verification from HTTP and resolve remaining design choices

Source: [issues/26-jwt-without-http.md](../issues/26-jwt-without-http.md). At snapshot: committed.

Primary historical commits:

- `4da6896bfa` Compare http-jwt with five JWT libraries and the RFCs, and propose its split (issue 26) (main)
- `8d7a7c60e4` Split http-jwt: kmp-jwt holds the tokens and knows no HTTP (issue 26) (main)
- `5e0470769f` Build kmp-jwt for every platform that its cryptography and the toolchain allow (main)
- `32cef49207` Let a verifier name its algorithms, and refuse bytes that are not UTF-8 (main)
- `845f4d0369` Record Simon's answers on kmp-jwt, and what is open after them (issue 26) (main)
- `9c88b193d6` Read the keys of an issuer before a Jwks is handed out (issue 26) (main)
- `99720aaea7` Note how Auth0's JwkProvider and axum-jwks read their keys (issue 26) (main)
- `d1cdd0e298` Revert "Read the keys of an issuer before a Jwks is handed out (issue 26)" (main)
- `3859cf0acf` Record that Jwks stays lazy behind its Mutex, and what a Worker could get (issue 26, 22) (main)
- `eba0171a9c` Ask for the keys again with the next token while none were ever read (main)
- `611e43819b` Note what follows a first read of the keys that fails, here and in JwkProvider (issue 26) (main)
- `32cba0d768` A request for the keys that gives up by its own timeout is a read that failed (main)
- `0639e91a20` Keep the independent review of kmp-jwt, and what was done with each finding (issue 26) (main)
- `0af019a5b8` Refuse a header or claims that are not JSON by the grammar of RFC 8259 (main)
- `732fb7c350` Limit the reads of an issuer's keys with a bucket, as JwkProvider does (main)
- `1d9ab3b892` Use a key with one algorithm, and let a secret as a JWK take the one it is given (main)
- `d192e077fd` Declare what the review found undeclared, and stop splitting a token at four parts (main)
- `01ef4df193` Note Simon's words on the strict JSON check and the bucket, and what I chose around them (main)
- `9d1dc70b0b` Destructure the two pairs of kmp-jwt by position, with brackets (main)
- `293fb8ee37` Read the keys of an issuer when the application asks, with Jwks.read() (main)
- `2c07c056c0` Note that breaking changes cost nothing for now, the read on Jwks, and the parked Worker key set (main)
- `841c498c15` Give a key its thumbprint and let a token carry its key (main)
- `51215dbc3c` Share public ES256 verification cases across JWT test hosts (main)
- `717f5ff938` Share the RFC 7515 RS256 verification example with WASI (main)
- `0a881cdbcd` Bound JWKS reuse to fifteen minutes after a successful read (main)
- `343f08ad85` Support revalidation and single-use JWKS sources (main)
- `19db6a5c3c` Revalidate issuer keys over HTTP within the application age limit (main)
- `287499fd4a` Pace failed JWKS reads and distinguish unchecked keys from confirmed misses (main)
- `91385d7ec5` Measure JWKS rotation and recovery under sustained key misses (main)

Other commits referencing or editing this document: `3825d738eb`, `54fc65c970`, `34481ad17a`.

<a id="local-27"></a>
## Local 27: Validate HTTP values, fields and streams

Source: [issues/27-validation.md](../issues/27-validation.md). At snapshot: committed.

Primary historical commits:

- `c90adff9cc` Prototype shared validation for HTTP values, fields and streams (main)
- `f1b91bfe64` Try maybe for zero or one and Kotlin ranges for inclusive bounds (main)
- `f31a81c917` Validate values, repeated fields and streams in both directions (issue 27) (main)
- `91f3f3a918` Preserve capture types and names through validation (issue 27) (main)
- `e15b6769a4` Check repeated headers against their rendered members (issue 27) (main)
- `ea61404ae8` Measure encoded body size and retain stream rules (issue 27) (main)
- `ead846dab1` Refuse a body in another media type before it is read (RFC 9110, 15.5.16) (main)

Other commits referencing or editing this document: `b172dfc961`, `e2424fcce0`, `81651ac5c4`, `c6af7a6928`.

<a id="local-28"></a>
## Local 28: Load typed configuration in common Kotlin

Source: [issues/28-kmp-config.md](../issues/28-kmp-config.md). At snapshot: committed.

Primary historical commits:

- `d6bbf9ad4f` Explore functional configuration on JVM, Wasm and macOS (main)
- `51026ec7c5` Load typed configuration on JVM, Wasm and macOS (issue 28) (main)

Other commits referencing or editing this document: `8c570c6498`, `535431f21d`.

<a id="local-29"></a>
## Local 29: Inspect application configuration before startup

Source: [issues/29-config-commands.md](../issues/29-config-commands.md). At snapshot: committed.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-30"></a>
## Local 30: Own application resources and server lifecycle

Source: [issues/30-server-app.md](../issues/30-server-app.md). At snapshot: modified-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-31"></a>
## Local 31: Add structured request logging and completion events

Source: [issues/31-request-logging.md](../issues/31-request-logging.md). At snapshot: committed.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-32"></a>
## Local 32: Add liveness and readiness endpoints

Source: [issues/32-health.md](../issues/32-health.md). At snapshot: committed.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-33"></a>
## Local 33: Add HTTP metrics

Source: [issues/33-metrics.md](../issues/33-metrics.md). At snapshot: committed.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-34"></a>
## Local 34: Package runnable server distributions

Source: [issues/34-server-distributions.md](../issues/34-server-distributions.md). At snapshot: modified-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-35"></a>
## Local 35: Complete OAuth and OpenID Connect client integration

Source: [issues/35-oauth.md](../issues/35-oauth.md). At snapshot: modified-at-snapshot.

Primary historical commits:

- `3956bb8ec5` Start http-oauth: client credentials, authorization code with PKCE and refresh (issue 35) (main)
- `e9d7a2eaec` Read an issuer's metadata, send to whole URLs, and keep a token until it runs out (issue 35) (main)
- `cd488d4907` Prototype cookies, a sealed session and the login routes of an OAuth client (issue 35) (main)
- `3442b66dc8` Describe the layers of http-oauth, what other frameworks do, and the choices to review (issue 35) (main)
- `3871e4cabf` Read a cookie that does not open as no cookie on Wasm too (issue 35) (main)
- `81e0efda2d` Apply the review of http-oauth: no open redirect, no token in a problem, no refresh token lost (issue 35) (main)
- `e390c0e244` Read an issuer's metadata at the first use, and ask an API once more after a 401 (issue 35) (main)
- `963e50be78` Keep sessions on the server, and a login the same way (issue 35) (main)
- `5ae031844e` Name the hosts that an issuer may be on without TLS: plainHttp = ["keycloak"] (issue 35) (main)
- `19ea729b45` Type the store of sessions: SessionStore<User> keeps Stored<User> (issue 35) (main)
- `adb26ebb20` Make a cookie a part of a request, in http, and read a session with it (issue 35) (main)
- `dba700a65d` Set cookies with a part of a response: setCookies (issue 35) (main)
- `39bea30f46` Read what issuers answer besides the standard, and refuse their redirects (issue 35) (main)
- `a4d5fe9c5d` Log a user in with OpenID Connect: http-oidc (issue 35) (main)
- `90e268e6b9` Authenticate a client with a key, revoke a token, log in on a device (issue 35) (main)
- `a513bd4692` Fix what the second review found (issue 35) (main)
- `37e30e0f8f` Note which choices of the OAuth and OpenID Connect work are not Simon's (main)
- `62f23d2c95` Check the ID token in OAuthClient, and build the rest of OpenID Connect (issue 35) (main)
- `8f24175978` Record that moving the ID token check was a question of Simon's, not his decision (main)
- `3758b5d0c0` Fix what the third review found in the ID token check and the logouts (issue 35) (main)
- `d38cd83b60` Refuse cross-site requests where a cookie is the credential (issue 35) (main)
- `7664a86fa9` End the sessions that a logout of the provider names (issue 35) (main)
- `78d5e82e9b` Check at_hash and max_age, sign with a client's secret, read a signed UserInfo (main)
- `42fab91cfc` Decrypt an ID token that the provider encrypted for the client (JWE) (main)
- `b9111d3ebe` Note what the security round built, and what Simon decided in it (main)
- `a86bdc58c9` Name the parameters of an OpenID login: prompt, maxAge, acrValues and four more (main)
- `d0892a93d3` Tell the caller why the ID token of a refresh was left out (main)
- `e640d34788` Sessions are kept on the server only (main)
- `8a269c0a55` Compare our OAuth feature set with the sources of other frameworks (main)
- `f8fefdf3f4` Remove the sealed cookie from http-oauth (main)
- `d7b0949636` Ask the issuer about an opaque token (RFC 7662) (main)
- `db327a785a` Say which issuer gives the tokens of an API (RFC 9728) (main)
- `e76bdf0513` Push a login to an issuer that takes it (RFC 9126) (main)
- `9743240648` Say which APIs a token is for (RFC 8707) (main)
- `16e1af2c5d` Bind the tokens of a client to its key (RFC 9449, client) (main)
- `3fb78e02ef` Check the proof of a token that is bound to a key (RFC 9449) (main)
- `2a3ed81544` Ask an API of bound tokens for its name, and write down the choices (main)
- `435d44a236` Read the value of a cookie that another server set as a browser does (main)
- `0bca8641fd` Take a logout token once (main)
- `363aa86310` Say DPoP and a step-up in OpenAPI, and write down the last choices (main)
- `4025185cd1` Run the OAuth 2 and OpenID Connect clients against Keycloak (main)
- `6132d18a79` Never send a request of a DPoP client without its proof, nor a bearer token to an API of bound tokens (main)
- `3abe8cbad2` End a login only at the callback that it was started for (main)
- `004b550654` Hold ID tokens, introspections, resource names and token lives to what their standards say (main)
- `95ac2fed04` Rename the module of the tests against real issuers to http-oidc-tests (main)
- `9077e55ea2` Name an API of http on a host of plainHttp, with the list that a client has for its issuer (main)
- `0f12a19cb4` Prove only one's own tokens, let a failed logout be told again, and the rest of the second review (main)

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-36"></a>
## Local 36: Add CORS middleware

Source: [issues/36-cors.md](../issues/36-cors.md). At snapshot: committed.

Primary historical commits:

- `d84cdf2f9f` Let a page of another origin read the API with a cors middleware (issue 36) (main)
- `a8aa5a0077` Refuse a request of another origin with 403, and let the server's own through (issue 36) (main)
- `d06ac75630` Serve a request of another origin again, and fix what the review of cors found (issue 36) (main)

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-37"></a>
## Local 37: Serve interactive OpenAPI documentation

Source: [issues/37-interactive-docs.md](../issues/37-interactive-docs.md). At snapshot: committed.

Primary historical commits:

- `7175d69541` Compare OpenAPI 3.2 viewers against generated contracts in Chrome (main)
- `544198dcdc` Serve Scalar, Swagger UI and Redoc from shared OpenAPI routes (main)
- `7d289da055` Exercise generated OpenAPI pages under a proxy prefix in Chrome (main)
- `f609f0ed3d` Verify Scalar and Swagger UI authorization code grants against Keycloak (main)
- `0c4550900d` Render OpenAPI 3.2 examples in Swagger UI and exercise all three viewers (main)
- `32796e7552` Send framed examples verbatim from Swagger UI and check their wire text (main)

Other commits referencing or editing this document: `8c570c6498`.

<a id="local-38"></a>
## Local 38: Load configuration from secret managers

Source: [issues/38-vaults.md](../issues/38-vaults.md). At snapshot: committed.

Primary historical commits:

- `535431f21d` Read AWS Secrets Manager, Vault KV v2 and Azure Key Vault at startup (issue 38) (main)

<a id="local-39"></a>
## Local 39: Protect against cross-site requests

Source: [issues/39-cross-origin-protection.md](../issues/39-cross-origin-protection.md). At snapshot: committed.

Primary historical commits:

- `8722604fbe` Refuse a request that a page of another site makes, with Go's rules (issue 39) (main)
- `4c81a5d922` Exempt endpoints from crossOriginProtection, not requests that a function picks (issue 39) (main)
- `0e4a799c62` Trust what cors lets write, and say where crossOriginProtection is not Go (issue 39) (main)
- `8e18cfd238` Say what is left open of an unknown Sec-Fetch-Site (issue 39) (main)
- `99eb8bfdb0` Say which way a later change of an unknown Sec-Fetch-Site goes (issue 39) (main)

<a id="local-40"></a>
## Local 40: Resolve path patterns while keeping origin policies separate

Source: [issues/40-origins-and-path-patterns.md](../issues/40-origins-and-path-patterns.md). At snapshot: committed.

Primary historical commits:

- `331cbab53a` Open issue 40: origins said once to cors and crossOriginProtection, and paths as patterns (main)
- `4513d7c215` Keep the origins of cors and crossOriginProtection apart, as Simon chose (issue 40) (main)

<a id="local-41"></a>
## Local 41: Verify URL, origin and header parsing against standards

Source: [issues/41-text-of-urls-test-plan.md](../issues/41-text-of-urls-test-plan.md). At snapshot: committed.

Primary historical commits:

- `a54e0696dd` Plan the tests of the text of URLs, origins and headers (issue 41) (main)
- `d26101022f` Record the generator and PIT choices of the URL test plan (issue 41) (main)
- `ff3c12175e` Test targets, queries and hosts against web-platform-tests and the RFCs (issue 41, step 1) (main)
- `6e0963a20a` Read a host as a reg-name of RFC 3986, as Simon chose (issue 41) (main)
- `12092f66d9` Note that a host follows RFC 3986 (issue 41) (main)
- `7670d8a494` Keep an origin as WHATWG URL writes it, so two spellings of one host are one origin (issue 41) (main)
- `818577bf12` Tell a configured origin not in ASCII to use its A-label, rather than convert it (issue 41) (main)
- `68c8001d23` Read the parameters of an Accept range outside quotes, and cut every list with members (issue 41) (main)
- `d1042b1777` Refuse a capture name that is empty or holds a brace when the capture is made (issue 41) (main)
- `18d06615f5` Send every server the same bytes that no client of ours sends, and read them alike (issue 41, layer 4) (main)
- `29fa95d640` Read targets beside OkHttp and Netty, and refuse # and \ that they read otherwise (issue 41, layer 3) (main)
- `7a257676fc` Do each job of reading a URL in one place (issue 41, step 5) (main)
- `b2d545e02a` Close the test plan for the text of URLs: PIT finds nothing left to kill (issue 41, step 6) (main)
- `5b6962ef90` Cite the grammar of a target where # and \ are refused, and record Simon's answers (issue 41) (main)
- `b85b7d5d7f` Mark issue 41's choices decided and issue 21's last section built (main)

Other commits referencing or editing this document: `4d4b334558`, `c6af7a6928`.

<a id="local-42"></a>
## Local 42: Add property tests, fuzzing and mutation checks for URL handling

Source: [issues/42-properties-fuzzing-mutation.md](../issues/42-properties-fuzzing-mutation.md). At snapshot: committed.

Primary historical commits:

- `4d4b334558` Open issue 42: properties, fuzzing and mutation testing of the text of URLs (main)
- `7c090ab737` Check laws of targets and origins on generated input, and write a lone surrogate as U+FFFD everywhere (issue 42) (main)
- `aefaa07a97` Check that no reader throws, RFC 3986 equivalences, paths and list headers on generated input (issue 42) (main)
- `d3a1696ccf` Run Jazzer and PIT by hand on the text of URLs, and write the tests PIT found missing (issue 42) (main)

<a id="local-43"></a>
## Local 43: Complete the documentation site and API reference

Source: [issues/43-documentation-site.md](../issues/43-documentation-site.md). At snapshot: committed.

Primary historical commits:

- `62ba9a6187` Add docs-samples: the code of the documentation site, compiled and tested (main)
- `e9435a1494` Add a documentation site with MkDocs: Endpoint as a value (main)
- `d83b4bbd85` Publish the documentation site to GitHub Pages (main)
- `249449b1c1` Issue 43: the documentation site, and why the API reference waits for Dokka (main)
- `455ea4457c` Port Dokka for MkDocs to the Kotlin Toolchain, as two plugins in tools/ (main)
- `104761b5a4` Issue 43: the API reference of http and http-openapi on the documentation site (main)
- `25e9ed6c0c` Memory: the API reference is no longer blocked (main)
- `1a21e5c94f` dokka-mkdocs: kmp modules as common code, modules of this project as sources, and links to other libraries (main)
- `b6651b21ba` Issue 43: the engines, the clients and the JWT modules on the API reference (main)
- `0299a322e0` Allow Dokka modules to opt into common-only documentation (main)
- `9564b2a529` Give the guides and Dokka reference the Okapi identity (main)
- `73a001275f` Match the dark Okapi header to the intro panel (main)

Other commits referencing or editing this document: `2af6527858`.

<a id="local-44"></a>
## Local 44: Require token claims and support step-up authentication

Source: [issues/44-claims-design.md](../issues/44-claims-design.md). At snapshot: committed.

Primary historical commits:

- `2af6527858` Open issue 44: a design of claims, to be designed (main)
- `d6318a8968` Require claims of a token with a named rule on its typed claims (issue 44) (main)
- `b28d936c2f` Step-up on an endpoint: the login a token needs, and what a client is told (RFC 9470) (main)
- `6dbf3106fb` Step-up for a browser session, and the three changes Simon agreed to (main)
- `91c307ab0d` A step-up login cannot send a browser in a circle (main)

<a id="local-45"></a>
## Local 45: Support routes with empty segments and escaped slashes

Source: [issues/45-routes-of-odd-paths.md](../issues/45-routes-of-odd-paths.md). At snapshot: committed.

Primary historical commits:

- `462f2a4d94` Issue 45: a route for a path with an empty segment or an escaped slash (main)

<a id="local-46"></a>
## Local 46: Negotiate and stream response compression

Source: [issues/46-compression.md](../issues/46-compression.md). At snapshot: committed.

Primary historical commits:

- `e9912ba7c2` Issue 46: Negotiate response compression and stream gzip on the JVM (main)
- `6623d11b22` Issues 50 and 51: Add optional JVM Brotli and Zstandard encoders (main)
- `ee10a6038f` Issues 46, 50 and 51: Stream gzip, Brotli and Zstandard on macOS and Wasm (main)
- `2b00be6a01` Honor client compression preferences and already encoded bytes on Workers (main)

<a id="local-47"></a>
## Local 47: Support scoped WebSocket server connections

Source: [issues/47-websockets.md](../issues/47-websockets.md). At snapshot: committed.

Primary historical commits:

- `0db7977fa9` Issue 47: Accept WebSockets on Netty HTTP/1.1 from an HTTP handler (main)
- `683861111b` Serialize simultaneous WebSocket close frames in Netty (main)
- `eeaa2f4388` Share WebSocket lifetime, Raise and Flow across engines (main)
- `4e8a5a8860` Document nullable socket messages and termination (main)
- `9e32e9435f` Respect WebSocket cancellation and release demand on a cancelled handoff (main)
- `b1ec64a482` Check WebSocket framing and close behavior with Autobahn (main)

Other commits referencing or editing this document: `8a3c820c3b`.

<a id="local-48"></a>
## Local 48: Serve static files from a public directory

Source: [issues/48-static-files.md](../issues/48-static-files.md). At snapshot: committed.

Primary historical commits:

- `96228f12a1` Issue 48: Serve a directory of public files under a path prefix (main)

<a id="local-49"></a>
## Local 49: Support server-sent event metadata

Source: [issues/49-server-sent-events.md](../issues/49-server-sent-events.md). At snapshot: committed.

Primary historical commits:

- `d671ecbbf1` Issue 49: Carry event names, IDs and retry hints alongside typed SSE data (main)
- `ca1afe1e7b` Issue 49: Exercise incremental SSE and cancellation on the shared HTTP contract (main)

Other commits referencing or editing this document: `df046b6713`.

<a id="local-50"></a>
## Local 50: Add optional Brotli response compression

Source: [issues/50-brotli.md](../issues/50-brotli.md). At snapshot: committed.

Primary historical commits:

- `bd5049217a` Generate macOS codec bindings from matching upstream headers (main)

Other commits referencing or editing this document: `6623d11b22`, `ee10a6038f`.

<a id="local-51"></a>
## Local 51: Add optional Zstandard response compression

Source: [issues/51-zstd.md](../issues/51-zstd.md). At snapshot: committed.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

Other commits referencing or editing this document: `6623d11b22`, `ee10a6038f`, `bd5049217a`.

<a id="local-52"></a>
## Local 52: Support WebSocket upgrades on Node

Source: [issues/52-node-websocket.md](../issues/52-node-websocket.md). At snapshot: committed.

Primary historical commits:

- `8a3c820c3b` Issue 52: Opt into WebSockets on Node HTTP/1.1 and HTTP/2 (main)
- `ec4b1405f6` Share the Node HTTP/2 WebSocket adapter and defer optional imports (main)

Other commits referencing or editing this document: `bb3f41b4c3`, `bc24256789`, `4e8a5a8860`.

<a id="local-53"></a>
## Local 53: Support WebSockets over HTTP/2

Source: [issues/53-http2-websockets.md](../issues/53-http2-websockets.md). At snapshot: committed.

Primary historical commits:

- `2715509422` Issue 53: Serve WebSockets on a Netty HTTP/2 stream (main)

<a id="local-54"></a>
## Local 54: Serve files and embedded assets across platforms

Source: [issues/54-multiplatform-files.md](../issues/54-multiplatform-files.md). At snapshot: committed.

Primary historical commits:

- `5011548194` Issue 54: Serve public files and embedded bytes from common code (main)
- `390c171028` Negotiate precompressed files on disk and in embedded maps (main)

<a id="local-55"></a>
## Local 55: Support scoped WebSocket clients across engines

Source: [issues/55-websocket-clients.md](../issues/55-websocket-clients.md). At snapshot: committed.

Primary historical commits:

- `5e3f7ed0b2` Issue 55: Give WebSocket client calls a scoped block and shared engine tests (main)
- `e7edf8cd0f` Issue 55: Open WebSockets on Netty, the JDK and OkHttp (main)
- `bb3f41b4c3` Issues 52 and 55: Connect over Wasm and accept Deno and Workers upgrades (main)
- `df046b6713` Issues 49 and 55: Check a local Worker from Chromium and Node (main)
- `fd48442e5f` Document compression, SSE and WebSocket support across engines (main)
- `10171d9434` Coordinate the JDK close reply with session completion (main)
- `844630fb4d` Authenticate typed WebSocket paths over GET and extended CONNECT (main)

Other commits referencing or editing this document: `bb00e772d6`, `d4800671f6`, `d55c9d17c6`, `97907e0516`, `f032023d1a`, `b1acc15cc4`, `3b68dabd58`, `4e8a5a8860`.

<a id="local-56"></a>
## Local 56: Record compression and WebSocket extension research

Source: [issues/56-streaming-limits.md](../issues/56-streaming-limits.md). At snapshot: committed.

Primary historical commits:

- `85deee217a` Issue 56: Record Worker wire behavior and native codec experiments (main)

Other commits referencing or editing this document: `844630fb4d`.

<a id="local-57"></a>
## Local 57: Support DPoP proofs at WebSocket handshakes

Source: [issues/57-websocket-dpop-review.md](../issues/57-websocket-dpop-review.md). At snapshot: committed.

Primary historical commits:

- `bb00e772d6` Prepare WebSocket DPoP proofs for the negotiated method (main)
- `d4800671f6` Sign Netty WebSocket handshakes after transport negotiation (main)
- `d55c9d17c6` Retry a refused DPoP WebSocket once with its challenge nonce (main)
- `97907e0516` Compare the five WebSocket DPoP phases across the research index (main)
- `6e626522e1` Sign OkHttp WebSocket upgrades and test the proof contract across engines (main)
- `3f2699ea13` Sign GET and extended CONNECT on Node and Deno (main)
- `f032023d1a` Record verified WebSocket proof support by transport (main)
- `cc2b0a9778` Release refused OkHttp handshakes before notifying a nonce retry (main)
- `abf36e2399` Require optional DPoP nonces on HTTP and WebSocket routes (main)
- `b1acc15cc4` Document DPoP nonce rotation and deployment requirements (main)

Other commits referencing or editing this document: `3b68dabd58`.

<a id="local-58"></a>
## Local 58: Run Kotlin/JS and WASI engine contracts

Source: [issues/58-js-wasi.md](../issues/58-js-wasi.md). At snapshot: committed.

Primary historical commits:

- `ba2af7eca9` Run the WasmJS engine contracts on Bun through the Node adapter (main)
- `2ae8b8fdd8` Build the HTTP library and OpenAPI for Kotlin/JS and WASI (main)
- `1023ddc0d9` Share Brotli and Zstandard with Kotlin/JS (main)
- `4a227c8132` Link and run JS and WASI tests explicitly on Node (main)
- `08e5e7a064` Serve bounded typed routes from a WASI HTTP component (main)
- `4c0ccaebc8` Record WASI provider registration and OAuth PKCE experiments (main)
- `b7b4b54782` Verify ES256 and hash with a WASI cryptography provider (main)
- `5e7aa0de3a` Resume WASI HTTP handlers on host readiness and stream responses (main)
- `3b68dabd58` Run shared HTTP contracts on JS and WASI (main)
- `aa3f346147` Share the Fetch engine between Kotlin/JS and WasmJS (main)
- `bc24256789` Exercise both Fetch backends on Node, Bun and Deno (main)
- `edb8e83d44` Extract a WASI dispatcher and HTTP adapter and run shared contracts on Wasmtime (main)
- `660a603505` Record Fetch coverage and the experimental WASI engine boundaries (main)
- `14c3152e1f` Stream WASI responses while the request is still uploading (main)
- `27d50c927e` Coordinate streaming contracts across isolated WASI clients and servers (main)
- `108d88ee54` Generate WIT bindings and package both WASI components through Kotlin Toolchain (main)
- `e5db64c6c1` Check WASI binding reproducibility and document the component builds (main)
- `3f98e1bd55` Record the WASI binding reuse probe and Windows runner requirements (main)
- `6fdfeab438` Share WASI HTTP bindings across the demo and contract suite (main)
- `f46ca2ccfb` Exercise one WASI build on Linux, macOS and Windows runners (main)
- `d0240a63ff` Document shared bindings and prebuilt WASI tests (main)
- `48fd7e3040` Exercise a separate WASI app against locally published HTTP libraries (main)
- `e37e85418b` Build and test WASI components on Windows x64 in GitHub Actions (main)
- `77bd92c621` Export an editable WASI app and a standalone Toolchain packaging plugin (main)
- `7d938d138e` Exercise Kotlin Toolchain WASI publications in a standalone Gradle KMP build (main)
- `1694ec91f5` Exercise native Windows launchers and both WASI consumers in CI (main)
- `a2ec3d2454` Rebuild WASI apps without network access and compare their artifacts (main)
- `de3964cc95` Verify WASI publication metadata and isolate Gradle resolution (main)
- `25a4bb7a76` Reproduce the example ZIP and isolate its Kotlin consumer (main)
- `0208d67360` Generate the WASI HTTP entry point for the demo and contracts (main)
- `8aa76936d5` Wire generated WASI sources into Toolchain and Gradle builds (main)
- `5faf685f20` Document default and customized WASI handlers (main)
- `1bd6d9121b` Compare the Kotlin WASI HTTP components across five hosts (main)
- `0ac5935fb4` Run the shared WASI HTTP suites on Wasmtime and Spin (main)
- `e992b0ea4f` Exercise Spin on Linux and macOS with the same WASI artifacts (main)
- `3716ea404e` Run WASI HTTP contracts on the local wasmCloud development host (main)
- `8a27ab1ebc` Add Linux and macOS wash jobs and compare host HTTP behavior (main)
- `fde9dc2ccf` Isolate jco method casing and HTTP stream lifetime failures (main)
- `eb6700fe8d` Document jco startup and HTTP differences with standalone probes (main)
- `9dc2be5564` Isolate WasmEdge request target handling with a minimal WASI guest (main)
- `4858d0763b` Separate WasmEdge interpreter timing from duplex test client behavior (main)
- `1449db1c58` Keep WASI duplex test uploads on the original connection (main)
- `8fdc7f3cdd` Distinguish jco client cancellation from server response disposal (main)
- `c20e0a3aa2` Record corrected WASI host results and WasmEdge release criteria (main)
- `3825d738eb` Enable WASI authentication targets with an opt-in verification provider (main)
- `28808afc47` Protect a WASI route with typed OAuth bearer authentication (main)
- `2aad3dedc7` Package the WASI verification backend as an optional add-on (main)
- `70709f94c9` Export one protected WASI application for Kotlin Toolchain and Gradle (main)
- `991e055b52` Check the exported WASI provider across hosts and clean builds (main)
- `c0e0a5bf0f` Verify RS256 with the opt-in WASI provider and RustCrypto (main)
- `8ecffaf625` Exercise RS256 from the exported Toolchain and Gradle applications (main)
- `7660949ac0` Check WASI bearer tokens against keys fetched by http-jwt (main)
- `632b32def5` Exercise a controlled JWKS issuer on the WASI runtimes (main)
- `f87208db06` Record WASI guest lifetime and JWKS rotation measurements (main)

Other commits referencing or editing this document: `0a881cdbcd`, `19db6a5c3c`.

<a id="local-59"></a>
## Local 59: Propagate request IDs

Source: [issues/59-request-ids.md](../issues/59-request-ids.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-60"></a>
## Local 60: Handle trusted proxies and forwarded requests

Source: [issues/60-trusted-proxies.md](../issues/60-trusted-proxies.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-61"></a>
## Local 61: Define access logging and redaction

Source: [issues/61-access-logging.md](../issues/61-access-logging.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-62"></a>
## Local 62: Propagate request deadlines

Source: [issues/62-request-deadlines.md](../issues/62-request-deadlines.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-63"></a>
## Local 63: Add rate limiting

Source: [issues/63-rate-limits.md](../issues/63-rate-limits.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-64"></a>
## Local 64: Limit concurrency and shed excess load

Source: [issues/64-concurrency-limits.md](../issues/64-concurrency-limits.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-65"></a>
## Local 65: Add conditional endpoints and a private client cache

Source: [issues/65-client-cache.md](../issues/65-client-cache.md). At snapshot: committed.

Primary historical commits:

- `34481ad17a` Describe conditional reads as endpoint values and cache private GETs (main)
- `de894c5374` Add optional Caffeine and Cache4k storage modules (main)
- `cec2c02a37` Show explicit conditions and private caching on the same catalogue route (main)

<a id="local-66"></a>
## Local 66: Bound request bodies

Source: [issues/66-body-limits.md](../issues/66-body-limits.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-67"></a>
## Local 67: Define application handling of unexpected failures

Source: [issues/67-unexpected-failures.md](../issues/67-unexpected-failures.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-68"></a>
## Local 68: Add outbound client resilience

Source: [issues/68-client-resilience.md](../issues/68-client-resilience.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-69"></a>
## Local 69: Integrate Night Tide contracts and application modules

Source: [issues/69-http-app.md](../issues/69-http-app.md). At snapshot: untracked-at-snapshot.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-70"></a>
## Local 70: Share conditional GET and freshness calculations

Source: [issues/70-http-revalidation.md](../issues/70-http-revalidation.md). At snapshot: committed.
Historical alias: `issues/26-http-revalidation.md`. Its old number must not be used as the current identity.

Primary historical commits:

- `54fc65c970` Share conditional GET and freshness calculations across typed clients (main)

Other commits referencing or editing this document: `34481ad17a`.

<a id="local-71"></a>
## Local 71: Define conditional response behavior before rendering

Source: [issues/71-conditional-responses.md](../issues/71-conditional-responses.md). At snapshot: untracked-at-snapshot.
Historical alias: `issues/65-conditional-responses.md`. Its old number must not be used as the current identity.

Primary historical commits:

No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.

<a id="local-72"></a>
## Local 72: Establish the repository, development conventions and research index

Draft: [Establish the repository, development conventions and research index](drafts/72-repository-foundations.md).

Closed — Closed — historical foundation and maintenance record. Scope and evidence are in its historical draft.

Primary historical commits:

- `9f273061ae` Describe an HTTP endpoint once, as a value, for server and client (main)
- `b963dc74c0` Add the plan for domain types without allocation (main)
- `682b8924d8` Drop the plan's note about a sketch test that is gone (main)
- `207ffa6d04` Turn the plan into a roadmap with boxes to tick (main)
- `b43d5f68f6` Cover the Kotlin sources with IDE CLI (main)
- `f5d427fc15` Tell coding agents how to build, test and read this project (main)
- `816451163e` Keep what agents learned about this project in the repo (main)
- `9ae139d59f` Write issues for what the review of 2026-12-20 found (main)
- `462baa1c35` Put the done items of the core together, and TLS after http-jwt (main)
- `3f7a4cff78` Index the standards that the library follows (main)
- `4586c54738` Note that no issue is filed in Simon's name (main)
- `8c570c6498` Plan server applications and fill in the missing framework issues (28–37) (main)
- `e3e5616e8d` Move roundTrips out of the library into the two tests that use it (main)
- `9992d0a4c7` Destructure by position with [a, b], and by name with (a, b), in every module (main)
- `ec3f518231` Write lists and sets as [a, b] everywhere (main)
- `1cb1dae5cc` Write the type of every set, and of numbers that are not Int (main)
- `0dfd3f779b` Build a list that is only built up with buildList (main)
- `f236909c1f` Initial commit (other ref only)
- `27947af530` Note: a feature is not questioned by our own use case (main)
- `866c89bb9a` Keep the sources of other frameworks in research-frameworks (main)
- `230d1a6d74` Merge main into oauth (main)
- `9a665ad84a` Memory: read other frameworks from research-frameworks, and a credential that sends its calls (main)
- `ed26f8a0b4` Track the tested scope of compression, WebSockets, files and SSE (main)
- `ee76227c29` Track the new compression modules and WebSocket and static file targets (main)
- `628c618b65` Index the Go and Haskell Okapi references (main)

<a id="local-73"></a>
## Local 73: Build the routing tree and preserve parsed path captures

Draft: [Build the routing tree and preserve parsed path captures](drafts/73-routing-and-captures.md).

Closed — Closed — historical implementation checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `6a62a693d5` Pin how routes(…) picks the route of a request (main)
- `b9ac718df5` Find the route of a request in a tree, not by asking every route (main)
- `be51efcf53` Measure routes(…) on three real route tables (main)
- `b2b1f5345b` Answer with a word before a capture, as OpenAPI does (main)
- `c5aced81df` Remember the decision on routing order (main)
- `8ad9cd4ba4` Remember the decision on the path of the root (main)
- `6a6a2a1c61` Answer with the most specific route, and refuse when none is (main)
- `cf099a58c5` Remember the decision on capture types in routing (main)
- `d4c73ccea9` Remember that the limits of the routing check were accepted (main)
- `07bcb38d32` Keep a 404 for a capture that does not parse, and remember why (main)
- `9788907eec` Match a capture without an exception (main)
- `942465de78` Hold the captures of a match in two arrays, not a LinkedHashMap (main)
- `181cc50826` Parse a capture once: keep the value that matching parsed (main)
- `71e0bb2126` Answer a miss without allocating a list of methods (main)
- `6681f69a52` Measure the routing experiment after the changes to captures (main)
- `9447eab15d` Check that a path matches without keeping its captures (main)
- `93c226f786` Measure routing on native and Wasm (main)

<a id="local-74"></a>
## Local 74: Add JDK and OkHttp client engines with scoped streaming

Draft: [Add JDK and OkHttp client engines with scoped streaming](drafts/74-jdk-okhttp-clients.md).

Closed — Closed — historical implementation checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `975bb6de1d` Note Simon's decision that client engines delegate (main)
- `52ca0a6f5c` Add http-java, a client engine on the JDK's HttpClient (main)
- `5e4725c2b2` Add http-okhttp, a client engine on OkHttp (main)
- `818c119f2e` Read the stream of a request in the context of its call, on the JDK and OkHttp (main)
- `b148abca41` Let OkHttp's client say where it blocks, and send a stream in full duplex over HTTP/2 (main)
- `6fd92abdf7` Build okHttpClient without OkHttp's following of redirects (main)

<a id="local-75"></a>
## Local 75: Call endpoints and credentials within application-owned resource scopes

Draft: [Call endpoints and credentials within application-owned resource scopes](drafts/75-scoped-endpoint-calls.md).

Closed — Closed — historical API and ownership decisions. Scope and evidence are in its historical draft.

Primary historical commits:

- `a4ece6dbee` Remember what Simon decided about apps, the edge of the world (main)
- `0f2be869f7` Remember that Simon wants the app handed a CoroutineScope, not a type of ours (main)
- `d43f16054d` Sketch the edge of a server, and calls with the client in the context (main)
- `5c8e0ce780` Note the directions for the whole experience, and which shapes of the sketch are unconfirmed (main)
- `2103f29297` Call an endpoint as it is, with the client in the context (main)
- `62727fa8f3` Take the resource scope of an engine from the context (main)
- `de204c1ce3` Run the sketch of the edge on the calls of the library (main)
- `d1327cc1c4` Note Simon's answers on the calls, the credential, the engines and the checker (main)
- `baedf340da` Refuse a Job in the context of a server (main)
- `30bb9b54a6` Note that a server refuses a Job in its context by his decision (main)
- `e768b2b047` Let a credential send its own calls, so a token is never read back from a request (main)

<a id="local-76"></a>
## Local 76: Explore portable application hosting, tracing and typed test observations

Draft: [Explore portable application hosting, tracing and typed test observations](drafts/76-application-observation-prototypes.md).

Closed — The portable-hosting and observation prototype checkpoint is recorded. Production adoption remains in 30–34 and 69; closing this experiment does not claim those modules shipped.

Primary historical commits:

- `f8c4b3ea72` Note the trial of a tracer that a handler is given, and Simon's answer to it (main)
- `69380102d0` Note what OpenTelemetry Kotlin has, and that the sketch's tracing runs on it (main)
- `06b6a77104` Park tracing, and keep its port to OpenTelemetry Kotlin with the sketch (main)
- `80a260e180` Prototype a typed application shared by Netty and in-memory tests (main)
- `2645a6c43c` Probe typed spans and HTTP tests without implicit coroutine receivers (main)
- `aafbb3a162` Accept coroutine context on background jobs and reject parent overrides (main)
- `ee0c9843f9` Exercise server-owned coroutines and typed instruments in the application experiment (main)
- `0b2ebf7f93` Try readiness values and portable counters with agent-aware Netty tracing (main)
- `85791af395` Compare inline tracing with typed span descriptions in the app experiment (main)
- `78e3acbba7` Use span values with composable input and result attributes in the experiment (main)
- `d4533b8e4b` Explore typed error policies on span values in the app experiment (main)
- `2f74bb56d9` Share typed error classifiers between spans and counters in the experiment (main)
- `2999219fa5` Derive plain span error fields from the endpoint in the observation experiment (main)
- `1466e78b83` Prototype failure traces for HTTP tests without an OpenTelemetry provider (main)
- `9ac4f7cd58` Pair HTTP observers with tracing and metrics and test typed trace snapshots (main)
- `7d151d5a65` Prototype shared error reasons from declared HTTP cases (main)
- `6dfb7eccce` Prototype application-owned telemetry and operation-specific error labels (main)
- `1d6632adfe` Give the application experiment its own isolated host and HTTP patches (main)
- `cf6db6bd7c` Run one resource-owning application through Netty, tests and trace recording (main)
- `3f01a340a5` Split the application experiment into portable core, test host and JVM modules (main)
- `65efd5abe2` Separate the JVM launcher from Netty and exercise portable hosting with a box office (main)
- `a717df5b7a` Share the engine contract and put the JVM launcher in http-app (main)
- `0dd0ab68a3` Exercise two typed upstreams and OIDC in the ticket storefront (main)
- `81ce9ba806` Prototype method calls and typed clients for shared endpoint objects (main)
- `383aac913e` Check method declarations and document optional client generation (main)

<a id="local-77"></a>
## Local 77: Derive shared JSON Schema from actual serialization layouts

Draft: [Derive shared JSON Schema from actual serialization layouts](drafts/77-shared-json-schema.md).

Closed — Closed — historical implementation checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `0278c93416` Share JSON Schema derivation across document generators (main)
- `5ae93b0f97` Check both standalone schema drafts against the OpenAPI wire examples (main)
- `379d6857c6` Derive sealed cases and JSON value constraints from the actual wire layout (main)
- `da4d7e45b0` Keep wire constraints with each codec across transforms and negotiation (main)

<a id="local-78"></a>
## Local 78: Generate AsyncAPI documents for framed streams and typed sockets

Draft: [Generate AsyncAPI documents for framed streams and typed sockets](drafts/78-asyncapi-generation.md).

Closed — Closed — historical implementation checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `987ca159be` Investigate AsyncAPI 3.1 derivation from HTTP streams and typed sockets (main)
- `143836bbf9` Share HTTP documentation metadata and type WebSocket messages (main)
- `e935e6ff9e` Generate AsyncAPI 3.1 from framed streams and typed sockets (main)
- `f214c03c3c` Document the shared OpenAPI and AsyncAPI operation list (main)
- `73348550af` Derive binary message schemas for OpenAPI and AsyncAPI (main)
- `aa288a8d02` Measure WebSocket termination and compare duplex AsyncAPI contracts (main)

<a id="local-79"></a>
## Local 79: Carry response trailers across engines and verify proxy interoperability

Draft: [Carry response trailers across engines and verify proxy interoperability](drafts/79-trailers-and-proxies.md).

Closed — Closed — historical implementation checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `fc1eecbbe0` Exercise Netty with h1spec and four reverse proxies (main)
- `90d4136e2a` Cover response trailers across Netty clients and all proxy paths (main)
- `719a704353` Add deferred response trailers to HTTP engines (main)
- `b10ca77122` Fix trailer forwarding and middleware ownership (main)

<a id="local-80"></a>
## Local 80: Decide which exchange-lifetime optimizations to adopt

Draft: [Decide which exchange-lifetime optimizations to adopt](drafts/80-exchange-lifetime-performance.md).

Open — Branch-only optimizations still need an adoption decision. Park this issue; the measured experiments do not authorize a merge.

Primary historical commits:

- `96e0a3bf85` Measure coroutine context costs and test the JVM entry and return paths (main)
- `46a1dc38d2` Reproduce residual thread state after a suspended flowOn response (main)
- `4f346b116a` Trace request ownership and dispatch through the HTTP engines (main)
- `c23c7d71d9` Compare three coroutine builders with cancellation and tracing controls (main)
- `418100d16c` Record builder safety limits and the Netty loopback comparison (main)
- `8807cf7c45` Test frame-aware context forwarding in real client exchanges (main)
- `b2d41d8ca5` Document exchange lifetime counterexamples and JVM measurements (main)
- `757b9b85fa` Measure client work that can be skipped inside a structured exchange (main)
- `2a4128c5d2` Record isolated cleanup savings and the inlining tradeoff (main)
- `3cba2015c0` Skip exchange cleanup when all stream collectors have completed (other ref only)
- `b0048f1730` Isolate exchange inlining costs across nine JVM builds (other ref only)
- `c78119c185` Experiment with a direct byte reader inside the client exchange (other ref only)
- `82453f50d9` Compare HotSpot inlining and allocations for whole and typed calls (other ref only)
- `e4eec123de` Isolate handler switches from first suspension and caller changes (other ref only)
- `1ed45d2c49` Document HotSpot traps and paired middleware measurements (other ref only)
- `a33b6189aa` Reuse default headers, literal paths and total client readers (other ref only)
- `f09e9eabdf` Measure individual typed endpoint edits and record allocation sites (other ref only)
- `dfb2b04ef9` Document typed client allocation profiles and five-fork comparisons (other ref only)
- `a30fbb35bc` Prototype lazy exchange tracking and protect queued registrations from cancellation (other ref only)
- `58012215c4` Model exchange interleavings and benchmark eager and lazy trackers (other ref only)
- `d507e24c4b` Document exchange ownership, cancellation and paired benchmark results (other ref only)
- `f9dc7ac7e2` Prototype atomic exchange registration and drain resources in order (other ref only)
- `27e72d7b59` Measure resource handoffs, suspension and concurrent registration (other ref only)
- `c858b7101c` Document atomic handoff safety and allocation trade-offs (other ref only)
- `f3c51c49d0` Prototype a checked flow on the opened stream record (other ref only)
- `31553929f8` Benchmark flow forwarding, checked guards and collection scopes separately (other ref only)
- `4474d2f191` Document guard allocation profiles and cancellation counterexamples (other ref only)
- `85a747293a` Document coroutine boundaries, guarded flows and HotSpot experiments as project skills (main)
- `b8d9e9b2b7` Measure conditional response guards on JVM clients and middleware (other ref only)

<a id="local-81"></a>
## Local 81: Run HttpArena suites against the project

Draft: [Run HttpArena suites against the project](drafts/81-http-arena.md).

Closed — Closed — historical integration checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `5b8120d8a1` Run the suites of HttpArena on this tree (main)

<a id="local-82"></a>
## Local 82: Improve Netty response metadata and connection handling

Draft: [Improve Netty response metadata and connection handling](drafts/82-netty-server-robustness.md).

Closed — Closed — historical implementation checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `56f4124742` Say the time of a response in Date, from a clock that nettyServer is given (RFC 9110, 6.6.1) (main)
- `0595d618b7` Accept connections again after a server ran out of file descriptors (main)
- `be5320fc22` Give a handler the chunks that arrived together as one (main)

<a id="local-83"></a>
## Local 83: Record and reverse the Netty request-body memory limit

Draft: [Record and reverse the Netty request-body memory limit](drafts/83-body-memory-limit-reversal.md).

Closed — The body-memory policy was deliberately reverted; close the historical record as reversed.

Primary historical commits:

- `935dd8b4c1` Limit the memory that nettyServer has for the bodies of requests (main)
- `d6fb770fdf` Revert the limit on the memory for bodies, and say what a heap has to hold (main)

<a id="local-84"></a>
## Local 84: Review event-controlled coroutine and engine tests

Draft: [Review event-controlled coroutine and engine tests](drafts/84-event-controlled-tests.md).

Open — The isolated prototype explicitly leaves its event/gate API and reservation hook open for review before migration to main.

Primary historical commits:

- `39a283284b` Prototype named coroutine events and gates in isolated tests (other ref only)

<a id="local-85"></a>
## Local 85: Explore typed errors and secured endpoint handlers

Draft: [Explore typed errors and secured endpoint handlers](drafts/85-typed-errors-secured-handlers.md).

Open — The secured-handler and typed-error API decision is active under 69; the interpreter remains a prototype and its fixed(Unit) choice is explicitly unresolved.

Primary historical commits:

- `24ff303489` Hand off the E2 error composition and compiler experiments (main)
- `bc5c7ac501` Compare typed status cases and Unit across Night Tide handlers and clients (main)
- `7e1e393f2e` Prototype domain mappings for typed status cases in Night Tide (main)
- `4e09589788` Use fixed parts for Night Tide domain mappings (main)
- `92ed5055d0` Start the E2 handoff with the current domain runner and KSP reproduction (main)
- `177f35552a` Identify Night Tide same-module KSP visibility boundary (main)
- `77ae90087a` Continue E2 with reusable error composition independent of Toolchain (main)
- `fe9ba7cc2c` Use errors consistently for reusable and comma composition (main)
- `84ec398384` Experiment with direct E2 secured interpreters (main)
- `a93d4c0cf2` Extend E2 interpreters across arities and absent input (main)

<a id="local-86"></a>
## Local 86: Compare endpoint descriptions and generated typed clients

Draft: [Compare endpoint descriptions and generated typed clients](drafts/86-endpoint-dsl-exploration.md).

Closed — The API comparison is recorded. Public API decisions continue in 69 and 85; keeping this comparison open would duplicate that work.

Primary historical commits:

- `c624a3621b` Compare five ways to describe and group typed HTTP endpoints (main)
- `ecd9609dbc` Prototype typed paths and generated clients for delegated HTTP groups (main)
- `b415814a87` Compose typed authentication and operation errors in the fluent HTTP experiment (main)
- `64e2da9251` Handle shared access errors once in a generated client session (main)
- `8aaac9047c` Compare Arrow Raise with Kotlin rich errors on the generated HTTP client (main)

<a id="local-87"></a>
## Local 87: Exercise conditional reads and atomic product updates

Draft: [Exercise conditional reads and atomic product updates](drafts/87-conditional-endpoint-examples.md).

Closed — The conditional examples and comparisons are recorded. Production API decisions remain open in 71.

Primary historical commits:

- `c701313896` Compare conditional endpoint interpretations on JVM and WasmJS (main)
- `f3ad3c0832` Compare conditional handlers on existing endpoints and secured streams (main)
- `2f9939575e` Walk through a conditional catalogue over Netty and H2 (main)
- `bcf7015bb1` Show the negotiated handler result and its 406 mapping (main)
- `0f398394a4` Exercise conditional product reads and atomic renames over Netty and H2 (main)
- `352e408491` Exercise versioned reads and typed If-Match writes on one product (main)
- `7c895d27a8` Compare conditional HTTP APIs and document the product edit walkthrough (main)

<a id="local-88"></a>
## Local 88: Explore coordinated issuer-key refresh across WASI guests

Draft: [Explore coordinated issuer-key refresh across WASI guests](drafts/88-jwks-coordination-experiments.md).

Closed — The coordination experiments are recorded. Production adoption and Worker coordination decisions remain open in 26 and 22.

Primary historical commits:

- `21cc41f108` Measure WASI key-value lifetime and atomic operations across hosts (main)
- `f168d87a44` Prototype coordinated JWKS reads across WASI component instances (main)
- `1a6c97bf10` Exercise a transport-independent JWKS sharing contract in Kotlin (main)
- `fc38d14822` Require confirmed JWKS publication and exercise refresh recovery (main)
- `cd3c8f9ad6` Compare JWKS coordination over WIT, WASI HTTP and Spin key-value (main)
- `696574dd9f` Exercise mutual TLS and JWKS coordinator recovery on Spin (main)

<a id="local-89"></a>
## Local 89: Add default browser security response headers

Draft: [Add default browser security response headers](drafts/89-browser-security-headers.md).

Closed — Add securityHeaders with HSTS, nosniff and framing protection defaults. Keep this small delivered middleware visible independently of CORS, cross-origin request protection and the later application work.

Primary historical commits:

- `32b1c9d011` Add securityHeaders: HSTS, nosniff and no frames by default (main)

<a id="local-90"></a>
## Local 90: Keep dependency reproduction projects for manual upstream review

Draft: [Keep dependency reproduction projects for manual upstream review](drafts/90-dependency-reproduction-records.md).

Open — Local dependency/compiler reproduction records await separate human decisions; no upstream filing or technical investigation is authorized by this historical issue.

Primary historical commits:

- `ef2f55187f` Add reproducers for findings in cryptography-kotlin and the Kotlin compiler (main)

<a id="local-91"></a>
## Local 91: Record native server feasibility and resource-lifetime findings

Draft: [Record native server feasibility and resource-lifetime findings](drafts/91-native-server-feasibility-notes.md).

Closed — The recorded research-note deliverable is complete; no native engine is claimed.

Primary historical commits:

- `2ff2997593` Remember the uring-bench prototype and what its benchmarks showed (main)
- `924ad5b93a` Remember the uring review and what detached work does to http-netty's stop (main)
- `b8230b5272` Remember what the SuspendApp example found (main)
- `71d993946f` Note where the uring example and the SuspendApp fixes stand (main)

<a id="local-92"></a>
## Local 92: Provide a default 401 response for missing credentials

Draft: [Provide a default 401 response for missing credentials](drafts/92-default-authentication-response.md).

Closed — Closed — historical implementation checkpoint. Scope and evidence are in its historical draft.

Primary historical commits:

- `1d2d3b35a9` Answer a request without a credential with the plain 401 by default (main)

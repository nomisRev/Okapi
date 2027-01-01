# Reviewed commit mapping

Every captured commit has one primary historical work item. Additional document references are retained separately; they do not imply implementation or completion.

Pinned main: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. All 573 commits assigned; no tentative or unassigned entries.

| Commit | Location | Subject | Primary issue | Other documentary references |
| --- | --- | --- | --- | --- |
| `9f273061ae` | main | Describe an HTTP endpoint once, as a value, for server and client | [local 72](issues.md#local-72) | — |
| `ef2f55187f` | main | Add reproducers for findings in cryptography-kotlin and the Kotlin compiler | [local 90](issues.md#local-90) | — |
| `b963dc74c0` | main | Add the plan for domain types without allocation | [local 72](issues.md#local-72) | 1, 2, 3, 4 |
| `1d2d3b35a9` | main | Answer a request without a credential with the plain 401 by default | [local 92](issues.md#local-92) | — |
| `682b8924d8` | main | Drop the plan's note about a sketch test that is gone | [local 72](issues.md#local-72) | — |
| `207ffa6d04` | main | Turn the plan into a roadmap with boxes to tick | [local 72](issues.md#local-72) | — |
| `b43d5f68f6` | main | Cover the Kotlin sources with IDE CLI | [local 72](issues.md#local-72) | — |
| `f5d427fc15` | main | Tell coding agents how to build, test and read this project | [local 72](issues.md#local-72) | — |
| `816451163e` | main | Keep what agents learned about this project in the repo | [local 72](issues.md#local-72) | — |
| `a2b7afdfd5` | main | Make `Method` an open set | [local 1](issues.md#local-1) | — |
| `1da6df851c` | main | Note that callers need companion blocks | [local 1](issues.md#local-1) | — |
| `5befdf1867` | main | Make media types a `MediaType` instead of strings | [local 2](issues.md#local-2) | — |
| `429e1c48a1` | main | Read text in ISO-8859-1 and windows-1252 | [local 2](issues.md#local-2) | — |
| `9eda11036c` | main | Read `iso-8859-1` as ISO-8859-1, not windows-1252 | [local 2](issues.md#local-2) | — |
| `406bc6464e` | main | Remember the decisions on media types | [local 2](issues.md#local-2) | — |
| `333d5d6160` | main | Make headers and the query `Headers` and `QueryParameters` | [local 3](issues.md#local-3) | — |
| `89d10abdbe` | main | Measure five ways to hold headers | [local 3](issues.md#local-3) | — |
| `44022cd8e1` | main | Plan stripping CR and LF from header fields | [local 5](issues.md#local-5) | — |
| `027bf50c19` | main | Remember the decisions on headers | [local 3](issues.md#local-3) | — |
| `c8ef486cef` | main | Strip CR, LF and NUL from header names and values | [local 5](issues.md#local-5) | — |
| `c4af0cfa4e` | main | Remember the decision on addUnsafe | [local 5](issues.md#local-5) | — |
| `7d468b90ad` | main | Send awkward requests through every engine | [local 6](issues.md#local-6) | — |
| `c2db83c4bd` | main | Remember the decisions on addUnsafe and engine tests | [local 5](issues.md#local-5) | — |
| `6a62a693d5` | main | Pin how routes(…) picks the route of a request | [local 73](issues.md#local-73) | — |
| `fdf0681edd` | main | Run an API of `http` as a Cloudflare Worker, in workerd | [local 22](issues.md#local-22) | — |
| `3d6e47b487` | main | Say the port that the Worker's proxy probe calls | [local 22](issues.md#local-22) | — |
| `b9ac718df5` | main | Find the route of a request in a tree, not by asking every route | [local 73](issues.md#local-73) | — |
| `be51efcf53` | main | Measure routes(…) on three real route tables | [local 73](issues.md#local-73) | — |
| `9ae139d59f` | main | Write issues for what the review of 2026-12-20 found | [local 72](issues.md#local-72) | 7, 8, 10, 11, 12, 13, 14 |
| `61fe4f787d` | main | Design how `env` and `ctx` of a Worker reach the app | [local 9](issues.md#local-9) | — |
| `b2b1f5345b` | main | Answer with a word before a capture, as OpenAPI does | [local 73](issues.md#local-73) | — |
| `c5aced81df` | main | Remember the decision on routing order | [local 73](issues.md#local-73) | — |
| `26b0e4f4c2` | main | Hand the app work after the response as a function, not from `http` | [local 9](issues.md#local-9) | — |
| `c3b7fc2c44` | main | Make the path [""] the path [] | [local 6](issues.md#local-6) | — |
| `8ad9cd4ba4` | main | Remember the decision on the path of the root | [local 73](issues.md#local-73) | — |
| `6a6a2a1c61` | main | Answer with the most specific route, and refuse when none is | [local 73](issues.md#local-73) | — |
| `cf099a58c5` | main | Remember the decision on capture types in routing | [local 73](issues.md#local-73) | — |
| `085b853951` | main | Send awkward responses through every engine | [local 6](issues.md#local-6) | — |
| `3a0190ddf7` | main | Cut bodies and break headers in every way through every engine | [local 6](issues.md#local-6) | — |
| `9934453d68` | main | Note what a coroutine can do while a Worker loads | [local 9](issues.md#local-9) | — |
| `c61be3233b` | main | Let an engine say which methods it carries | [local 6](issues.md#local-6) | — |
| `d4c73ccea9` | main | Remember that the limits of the routing check were accepted | [local 73](issues.md#local-73) | — |
| `07bcb38d32` | main | Keep a 404 for a capture that does not parse, and remember why | [local 73](issues.md#local-73) | — |
| `99e04fd445` | main | Answer HEAD with the route of GET, and a wrong method with 405 | [local 10](issues.md#local-10) | — |
| `a746b88f1f` | main | Remember the decision on HEAD and 405 | [local 10](issues.md#local-10) | — |
| `462baa1c35` | main | Put the done items of the core together, and TLS after http-jwt | [local 72](issues.md#local-72) | 8 |
| `f34c1d59b3` | main | Refuse a verification of OAuth 2 that does not take the scopes | [local 7](issues.md#local-7) | — |
| `9788907eec` | main | Match a capture without an exception | [local 73](issues.md#local-73) | — |
| `46baa20d39` | main | Keep verifying with old keys while the issuer does not answer | [local 8](issues.md#local-8) | — |
| `942465de78` | main | Hold the captures of a match in two arrays, not a LinkedHashMap | [local 73](issues.md#local-73) | — |
| `14437789b1` | main | Refuse a token for an audience in a verifier that names none | [local 8](issues.md#local-8) | — |
| `a00ceb83c9` | main | Refuse a token for a key that the platform refuses, without throwing | [local 8](issues.md#local-8) | — |
| `181cc50826` | main | Parse a capture once: keep the value that matching parsed | [local 73](issues.md#local-73) | — |
| `4a647e2598` | main | Keep that Ed25519 refuses S beyond the order of its group | [local 8](issues.md#local-8) | — |
| `71e0bb2126` | main | Answer a miss without allocating a list of methods | [local 73](issues.md#local-73) | — |
| `6681f69a52` | main | Measure the routing experiment after the changes to captures | [local 73](issues.md#local-73) | — |
| `9447eab15d` | main | Check that a path matches without keeping its captures | [local 73](issues.md#local-73) | — |
| `428674b956` | main | Keep issue 9 as findings and open questions, and park it | [local 9](issues.md#local-9) | — |
| `c0d200d132` | main | Refuse a token without exp unless the verifier takes one | [local 8](issues.md#local-8) | — |
| `93c226f786` | main | Measure routing on native and Wasm | [local 73](issues.md#local-73) | — |
| `e82f207c0b` | main | Write down why a route inside around { } parses its captures twice | [local 15](issues.md#local-15) | — |
| `17c3e5a005` | main | Refuse a token issued in the future, and take several issuers and audiences | [local 8](issues.md#local-8) | — |
| `0624718146` | main | Opt in to the test time of coroutines in JwksTest | [local 8](issues.md#local-8) | — |
| `aca7b8f105` | main | Speak TLS on the Netty server and client | [local 16](issues.md#local-16) | 17 |
| `2da5661f92` | main | Speak TLS on the Node and Deno servers | [local 16](issues.md#local-16) | — |
| `e41527f263` | main | Read the key set of an issuer over https with the Netty client | [local 16](issues.md#local-16) | — |
| `8d15f7a33d` | main | Plan HTTP/2 and HTTP/3, and remember the decisions on JWT claims | [local 23](issues.md#local-23) | — |
| `21aadfc702` | main | Send a request while its response is read | [local 17](issues.md#local-17) | — |
| `c24aa8b658` | main | Remember that clients are full duplex | [local 17](issues.md#local-17) | — |
| `fdcaa75b32` | main | Fail a call with the exception of its request stream on every engine | [local 17](issues.md#local-17) | — |
| `f35cb23dd7` | main | Read a number and a capture in one spelling only | [local 12](issues.md#local-12) | — |
| `60219ca723` | main | Read a credential in one spelling, and tell a broken one from none | [local 12](issues.md#local-12) | — |
| `b353f4cfbf` | main | Refuse a media type with a parameter twice or a control character | [local 12](issues.md#local-12) | — |
| `6e728a0d56` | main | Refuse `.` and `..` as a segment of a path | [local 12](issues.md#local-12) | — |
| `61382c5a14` | main | Refuse a body in a case whose status has none | [local 12](issues.md#local-12) | 11 |
| `33a986adb6` | main | Negotiate and decode a body in one reading of its media type | [local 12](issues.md#local-12) | — |
| `602f5b338f` | main | End a line of an event stream at a lone CR | [local 12](issues.md#local-12) | — |
| `5fc7bb79b9` | main | Tick issue 12, and record its choices | [local 12](issues.md#local-12) | — |
| `aa23601dc7` | main | Parse a checked number without the screening of toDoubleOrNull | [local 12](issues.md#local-12) | — |
| `8cdab250bf` | main | Answer a credential that cannot be read with 400, as RFC 9110 says | [local 12](issues.md#local-12) | — |
| `3f7a4cff78` | main | Index the standards that the library follows | [local 72](issues.md#local-72) | — |
| `8b1ed25746` | main | Remember to follow the RFCs, and correct issue 12 on broken credentials | [local 12](issues.md#local-12) | — |
| `814c50d20e` | main | Refuse a body in a bodiless response when it is written | [local 12](issues.md#local-12) | — |
| `52d167a8d1` | main | Read a UUID with its dashes only, and pin what has more than one spelling | [local 12](issues.md#local-12) | — |
| `4549d8c2f2` | main | Read a number as the platform reads it again | [local 12](issues.md#local-12) | — |
| `29d20a2828` | main | Fail a TLS connection that is not believed with ConnectionFailed every time | [local 16](issues.md#local-16) | — |
| `a7e8860f39` | main | Read a capture per branch, through a const val, and to the end of a long path | [local 13](issues.md#local-13) | — |
| `7d3c383dbd` | main | Refuse at the class what the generator cannot serve, and test the generator | [local 13](issues.md#local-13) | — |
| `9e4c65e4f5` | main | Call what the generated code needs through imports, past the parameters | [local 13](issues.md#local-13) | — |
| `c2678d8515` | main | Name a nested class by its qualified name, and double a `_` in file names | [local 13](issues.md#local-13) | — |
| `9d1dd8d5c0` | main | Defer a class whose types do not resolve, instead of crashing KSP | [local 13](issues.md#local-13) | — |
| `d1ec81c8da` | main | Close issue 13: what was fixed, and the choices to review | [local 13](issues.md#local-13) | — |
| `37b2b363c0` | main | See a client leave while its request body is unread | [local 11](issues.md#local-11) | — |
| `81763dde47` | main | Check the length of a stream on fetch, and refuse a body on GET or HEAD | [local 11](issues.md#local-11) | 6 |
| `763b43f51e` | main | Refuse a target that is not a path on Node and Deno | [local 11](issues.md#local-11) | — |
| `0891e94cbc` | main | Free a Netty client connection when its request is written, not when its sender resumes | [local 11](issues.md#local-11) | — |
| `b54cd8d400` | main | Give grace to exchanges that begin while a server stops | [local 11](issues.md#local-11) | — |
| `4f1ce788fd` | main | Take a service binding of Cloudflare as the fetch of fetchClient | [local 11](issues.md#local-11) | — |
| `cd0de21c4b` | main | Make the engines agree on 205, 1xx, HTTP/1.0 keep-alive and B6 | [local 11](issues.md#local-11) | — |
| `80a4714190` | main | Test the rules of the engine contract that no test checked | [local 11](issues.md#local-11) | — |
| `5e028b886b` | main | Close issue 11: record what was fixed, what is left and the choices to review | [local 11](issues.md#local-11) | — |
| `e82e67f8de` | main | Read a target in the absolute form, with its own host | [local 11](issues.md#local-11) | — |
| `bc05abbb76` | main | Warn at a @Parts or @Cases class whose types never resolve | [local 13](issues.md#local-13) | — |
| `ab11655ab3` | main | Refuse a nested @Parts class when the package has a class named like its holder | [local 13](issues.md#local-13) | — |
| `398b5aae42` | main | Keep the read-ahead of 64 KiB, and record how other servers do it | [local 11](issues.md#local-11) | — |
| `39dd8c6ee6` | main | Take the scheme of a target in the absolute form too | [local 11](issues.md#local-11) | — |
| `6f532cd390` | main | Drop work for a Netty loop that has stopped, instead of throwing | [local 11](issues.md#local-11) | — |
| `6803d218ff` | main | Make the documentation say what the code does (issue 14) | [local 14](issues.md#local-14) | 1, 5, 6, 8, 11, 16 |
| `d10ec0783e` | main | Record the prototype of issue 15 and its review | [local 15](issues.md#local-15) | — |
| `924fad1621` | main | Compare header values at the ends and beyond ASCII with other frameworks (issue 18) | [local 18](issues.md#local-18) | 5 |
| `11cadcd879` | main | Trim a header value and refuse a character above U+00FF (issue 18) | [local 18](issues.md#local-18) | — |
| `66a6a968db` | main | Pass a header value to the engine as it is (issue 18) | [local 18](issues.md#local-18) | — |
| `4a5b696c77` | main | Answer 500 when Netty refuses a header that a handler wrote (issue 18) | [local 18](issues.md#local-18) | — |
| `2ff2997593` | main | Remember the uring-bench prototype and what its benchmarks showed | [local 91](issues.md#local-91) | — |
| `ab2dc20a78` | main | Read an empty port as the port of the scheme (issue 19) | [local 19](issues.md#local-19) | — |
| `3e854a49da` | main | Read Basic credentials that are not UTF-8 with U+FFFD (issue 19) | [local 19](issues.md#local-19) | — |
| `0c6d17392b` | main | Take . and .. as segments of a path (issue 19) | [local 19](issues.md#local-19) | 11, 12 |
| `03cb84c69f` | main | Send a body with GET or HEAD from the Netty client (issue 19) | [local 19](issues.md#local-19) | 6, 11 |
| `414ffb11b9` | main | Leave a CR, an LF and a NUL in a header to the engine (issue 19) | [local 19](issues.md#local-19) | 5, 6 |
| `5fc41e785f` | main | Wait for the body to begin before the test says it was stopped (issue 11) | [local 11](issues.md#local-11) | — |
| `a4ece6dbee` | main | Remember what Simon decided about apps, the edge of the world | [local 75](issues.md#local-75) | — |
| `33b9aae8ab` | main | Close issue 15: a capture inside around { } is parsed twice, and says so | [local 15](issues.md#local-15) | — |
| `544a5886d9` | main | Measure what a slow client can hold, and compare timeouts (issue 21) | [local 21](issues.md#local-21) | — |
| `2e7cc847d0` | main | Design server-rendered Compose HTML pages for typed-http (issue 20) | [local 20](issues.md#local-20) | — |
| `0f2be869f7` | main | Remember that Simon wants the app handed a CoroutineScope, not a type of ours | [local 75](issues.md#local-75) | — |
| `aaa499c1d4` | main | Configure Netty with its own types, and limit a slow client (issue 21) | [local 21](issues.md#local-21) | 16 |
| `93e8bdf76b` | main | Hand the options of Node and Deno to their servers (issue 21) | [local 21](issues.md#local-21) | — |
| `924ad5b93a` | main | Remember the uring review and what detached work does to http-netty's stop | [local 91](issues.md#local-91) | — |
| `d6478c7244` | main | Say in the KDoc what the limits and the configuration of each engine do at their edges | [local 21](issues.md#local-21) | — |
| `5f387c2572` | main | Compare the timeouts and the configuration of 19 servers (issue 21) | [local 21](issues.md#local-21) | — |
| `6cc8315352` | main | Close a client that does nothing after 75 s by default, and name the other limit headersTimeout (issue 21) | [local 21](issues.md#local-21) | — |
| `1faa14b08c` | main | Write down when an engine has a default of our own (issue 21) | [local 21](issues.md#local-21) | — |
| `59e1d2bd60` | main | Send the rest of a request that was answered with a whole 2xx (issue 17) | [local 17](issues.md#local-17) | — |
| `b8230b5272` | main | Remember what the SuspendApp example found | [local 91](issues.md#local-91) | — |
| `3334075eb0` | main | Hand an answer over at once and let the call wait for the rest of its request (issue 17) | [local 17](issues.md#local-17) | — |
| `c6a8e8e86f` | main | Propose http-cloudflare, a module for Cloudflare Workers (issue 22) | [local 22](issues.md#local-22) | 9 |
| `d916cc7e79` | main | Probe in local workerd what requests may share: no lock and no dispatcher queue (issue 9) | [local 9](issues.md#local-9) | — |
| `c6570b4000` | main | Write up HTTP/2, with a trial of the Netty server on it (issue 22) | [local 23](issues.md#local-23) | — |
| `fd55843289` | main | Number the issue of HTTP/2 23: 22 is taken | [local 23](issues.md#local-23) | — |
| `6d22413a74` | main | Probe what lets requests of a Worker share coroutines: three measures, all needed (issue 9) | [local 9](issues.md#local-9) | — |
| `8470d13e7d` | main | Design form fields and prototype bounded and streamed uploads (issues 24 and 25) | [local 25](issues.md#local-25) | 24 |
| `0fbc1b8c71` | main | Speak HTTP/2 on the Netty server (issue 23) | [local 23](issues.md#local-23) | — |
| `cc0796e296` | main | Probe requests that unwind one the runtime dropped, so its finally runs (issue 9) | [local 9](issues.md#local-9) | — |
| `71d993946f` | main | Note where the uring example and the SuspendApp fixes stand | [local 91](issues.md#local-91) | — |
| `27a05955f0` | main | Reset a stream when nothing of it is on its way, and leave the number of streams to Netty (issue 23) | [local 23](issues.md#local-23) | — |
| `b20c86f925` | main | Record how JavaScript on Workers reads the keys of an issuer (issue 9) | [local 9](issues.md#local-9) | — |
| `b208c9643b` | main | Compare the upload windows of HTTP/2 with other servers (issue 23) | [local 23](issues.md#local-23) | — |
| `931f406e72` | main | Give a stream of HTTP/2 a window of 512 KiB (issue 23) | [local 23](issues.md#local-23) | — |
| `ef34a1616f` | main | Measure what HTTP/2 holds for uploads that nobody reads, and what Ktor sets (issue 23) | [local 23](issues.md#local-23) | — |
| `d43f16054d` | main | Sketch the edge of a server, and calls with the client in the context | [local 75](issues.md#local-75) | — |
| `5c8e0ce780` | main | Note the directions for the whole experience, and which shapes of the sketch are unconfirmed | [local 75](issues.md#local-75) | — |
| `2103f29297` | main | Call an endpoint as it is, with the client in the context | [local 75](issues.md#local-75) | — |
| `62727fa8f3` | main | Take the resource scope of an engine from the context | [local 75](issues.md#local-75) | — |
| `eefedf05cd` | main | Refuse a stream that no block reads when it is written | [local 13](issues.md#local-13) | — |
| `de204c1ce3` | main | Run the sketch of the edge on the calls of the library | [local 75](issues.md#local-75) | — |
| `d1327cc1c4` | main | Note Simon's answers on the calls, the credential, the engines and the checker | [local 75](issues.md#local-75) | — |
| `effa9016a8` | main | Run h2spec in Testcontainers, and end a stream that has no request (issue 23) | [local 23](issues.md#local-23) | — |
| `ec02da3568` | main | Fix seven faults of HTTP/2 that a review found (issue 23) | [local 23](issues.md#local-23) | — |
| `4f5270ddb6` | main | Have Netty check the pseudo headers of a request, and test trailers (issue 23) | [local 23](issues.md#local-23) | — |
| `adcb1374ac` | main | Fail h2spec when Docker is not running, and note Simon's answers on the client (issue 23) | [local 23](issues.md#local-23) | — |
| `b9b960b1eb` | main | Prototype typed multipart endpoints with generated Cases mappings | [local 25](issues.md#local-25) | — |
| `10835f9ae9` | main | Speak HTTP/2 from the Netty client (issue 23) | [local 23](issues.md#local-23) | — |
| `f8c4b3ea72` | main | Note the trial of a tracer that a handler is given, and Simon's answer to it | [local 76](issues.md#local-76) | — |
| `dd490a42ea` | main | Record how servers in Go, Rust and Spring read the keys of an issuer (issue 9) | [local 9](issues.md#local-9) | — |
| `509d9a7077` | main | Send again a request that an HTTP/2 server did not process (issue 23) | [local 23](issues.md#local-23) | — |
| `4d8d1e303c` | main | Fail the requests that waited for a first HTTP/2 connection that failed (issue 23) | [local 23](issues.md#local-23) | — |
| `b6f2ee48bb` | main | Design and exercise multipart cardinality for records and streams | [local 25](issues.md#local-25) | — |
| `69380102d0` | main | Note what OpenTelemetry Kotlin has, and that the sketch's tracing runs on it | [local 76](issues.md#local-76) | — |
| `975bb6de1d` | main | Note Simon's decision that client engines delegate | [local 74](issues.md#local-74) | — |
| `4da6896bfa` | main | Compare http-jwt with five JWT libraries and the RFCs, and propose its split (issue 26) | [local 26](issues.md#local-26) | — |
| `50d3f287a6` | main | Let requests to a new origin connect each on its own (issue 23) | [local 23](issues.md#local-23) | — |
| `52ca0a6f5c` | main | Add http-java, a client engine on the JDK's HttpClient | [local 74](issues.md#local-74) | — |
| `c90adff9cc` | main | Prototype shared validation for HTTP values, fields and streams | [local 27](issues.md#local-27) | 24, 25 |
| `06b6a77104` | main | Park tracing, and keep its port to OpenTelemetry Kotlin with the sketch | [local 76](issues.md#local-76) | — |
| `5e4725c2b2` | main | Add http-okhttp, a client engine on OkHttp | [local 74](issues.md#local-74) | — |
| `8d7a7c60e4` | main | Split http-jwt: kmp-jwt holds the tokens and knows no HTTP (issue 26) | [local 26](issues.md#local-26) | — |
| `5e0470769f` | main | Build kmp-jwt for every platform that its cryptography and the toolchain allow | [local 26](issues.md#local-26) | — |
| `f1b91bfe64` | main | Try maybe for zero or one and Kotlin ranges for inclusive bounds | [local 27](issues.md#local-27) | 24, 25 |
| `32cef49207` | main | Let a verifier name its algorithms, and refuse bytes that are not UTF-8 | [local 26](issues.md#local-26) | — |
| `845f4d0369` | main | Record Simon's answers on kmp-jwt, and what is open after them (issue 26) | [local 26](issues.md#local-26) | — |
| `818c119f2e` | main | Read the stream of a request in the context of its call, on the JDK and OkHttp | [local 74](issues.md#local-74) | — |
| `9c88b193d6` | main | Read the keys of an issuer before a Jwks is handed out (issue 26) | [local 26](issues.md#local-26) | — |
| `99720aaea7` | main | Note how Auth0's JwkProvider and axum-jwks read their keys (issue 26) | [local 26](issues.md#local-26) | — |
| `b148abca41` | main | Let OkHttp's client say where it blocks, and send a stream in full duplex over HTTP/2 | [local 74](issues.md#local-74) | — |
| `b172dfc961` | main | Reserve maybe for streamed multipart sections in the prototype | [local 25](issues.md#local-25) | 24, 27 |
| `d1cdd0e298` | main | Revert "Read the keys of an issuer before a Jwks is handed out (issue 26)" | [local 26](issues.md#local-26) | — |
| `3859cf0acf` | main | Record that Jwks stays lazy behind its Mutex, and what a Worker could get (issue 26, 22) | [local 26](issues.md#local-26) | 22 |
| `d6bbf9ad4f` | main | Explore functional configuration on JVM, Wasm and macOS | [local 28](issues.md#local-28) | — |
| `4ae1040d5c` | other ref | Run Kotlin/Wasm HTTP handlers in Cloudflare Workers | [local 22](issues.md#local-22) | — |
| `8032e4a54f` | other ref | Package a Kotlin Worker and exercise concurrent requests in local workerd | [local 22](issues.md#local-22) | 9 |
| `eba0171a9c` | main | Ask for the keys again with the next token while none were ever read | [local 26](issues.md#local-26) | — |
| `611e43819b` | main | Note what follows a first read of the keys that fails, here and in JwkProvider (issue 26) | [local 26](issues.md#local-26) | — |
| `20bd7485bd` | main | Fail in two families: an IOException for the network, an IllegalStateException for a mistake | [local 11](issues.md#local-11) | — |
| `3185dec6c6` | main | Say no Content-Length in a 304 (RFC 9110, 8.6 and 15.4.5) | [local 11](issues.md#local-11) | — |
| `d01c5e5798` | main | Close the client part of issue 23: what was built, and what Simon decided | [local 23](issues.md#local-23) | — |
| `4586c54738` | main | Note that no issue is filed in Simon's name | [local 72](issues.md#local-72) | — |
| `fceb1e3efc` | main | Generate OpenAPI 3.2 paths and declared responses (issue 4) | [local 4](issues.md#local-4) | — |
| `1dcf12a71c` | main | Serve typed HTML documents with an optional Compose renderer (issue 20) | [local 20](issues.md#local-20) | — |
| `f31a81c917` | main | Validate values, repeated fields and streams in both directions (issue 27) | [local 27](issues.md#local-27) | — |
| `85782ccded` | other ref | Run D1 queries, R2 transfers, queues and cron in Kotlin Workers | [local 22](issues.md#local-22) | — |
| `956123aa73` | other ref | Try the four Worker bindings together in a Kotlin poster studio | [local 22](issues.md#local-22) | — |
| `e0aabf3e8c` | main | Serve HTTP/2 from the Node server, with TLS (issue 23) | [local 23](issues.md#local-23) | — |
| `32cba0d768` | main | A request for the keys that gives up by its own timeout is a read that failed | [local 26](issues.md#local-26) | — |
| `0639e91a20` | main | Keep the independent review of kmp-jwt, and what was done with each finding (issue 26) | [local 26](issues.md#local-26) | 8 |
| `8c570c6498` | main | Plan server applications and fill in the missing framework issues (28–37) | [local 72](issues.md#local-72) | 28, 29, 30, 31, 32, 33, 34, 35, 36, 37 |
| `51026ec7c5` | main | Load typed configuration on JVM, Wasm and macOS (issue 28) | [local 28](issues.md#local-28) | — |
| `91f3f3a918` | main | Preserve capture types and names through validation (issue 27) | [local 27](issues.md#local-27) | — |
| `e15b6769a4` | main | Check repeated headers against their rendered members (issue 27) | [local 27](issues.md#local-27) | — |
| `ea61404ae8` | main | Measure encoded body size and retain stream rules (issue 27) | [local 27](issues.md#local-27) | — |
| `535431f21d` | main | Read AWS Secrets Manager, Vault KV v2 and Azure Key Vault at startup (issue 38) | [local 38](issues.md#local-38) | 28 |
| `0af019a5b8` | main | Refuse a header or claims that are not JSON by the grammar of RFC 8259 | [local 26](issues.md#local-26) | — |
| `732fb7c350` | main | Limit the reads of an issuer's keys with a bucket, as JwkProvider does | [local 26](issues.md#local-26) | — |
| `1d9ab3b892` | main | Use a key with one algorithm, and let a secret as a JWK take the one it is given | [local 26](issues.md#local-26) | — |
| `d192e077fd` | main | Declare what the review found undeclared, and stop splitting a token at four parts | [local 26](issues.md#local-26) | — |
| `01ef4df193` | main | Note Simon's words on the strict JSON check and the bucket, and what I chose around them | [local 26](issues.md#local-26) | — |
| `9d1dc70b0b` | main | Destructure the two pairs of kmp-jwt by position, with brackets | [local 26](issues.md#local-26) | — |
| `20031f91b3` | main | Check the example server's installed routes against a reviewed OpenAPI document | [local 4](issues.md#local-4) | — |
| `893cace2d8` | main | Exercise OpenAPI paths, methods and statuses and reject empty responses | [local 4](issues.md#local-4) | — |
| `47ce8603f1` | other ref | Abort R2 uploads cancelled during creation and grow part buffers on demand | [local 22](issues.md#local-22) | — |
| `abd0124103` | other ref | Keep nested background work on its invocation and handle route setup failures | [local 22](issues.md#local-22) | — |
| `3f03a13e5e` | other ref | Accept saved Afterglow orders during queue outages and reject invalid SVG titles | [local 22](issues.md#local-22) | — |
| `d9b57ba092` | main | Name well-known header fields in object HeaderName, as strings | [local 3](issues.md#local-3) | — |
| `d84cdf2f9f` | main | Let a page of another origin read the API with a cors middleware (issue 36) | [local 36](issues.md#local-36) | — |
| `a8aa5a0077` | main | Refuse a request of another origin with 403, and let the server's own through (issue 36) | [local 36](issues.md#local-36) | — |
| `293fb8ee37` | main | Read the keys of an issuer when the application asks, with Jwks.read() | [local 26](issues.md#local-26) | 22 |
| `2c07c056c0` | main | Note that breaking changes cost nothing for now, the read on Jwks, and the parked Worker key set | [local 26](issues.md#local-26) | — |
| `d06ac75630` | main | Serve a request of another origin again, and fix what the review of cors found (issue 36) | [local 36](issues.md#local-36) | — |
| `8722604fbe` | main | Refuse a request that a page of another site makes, with Go's rules (issue 39) | [local 39](issues.md#local-39) | — |
| `4c81a5d922` | main | Exempt endpoints from crossOriginProtection, not requests that a function picks (issue 39) | [local 39](issues.md#local-39) | — |
| `bc37ed951b` | main | Stop judging the h2spec check that passes or fails by what came first | [local 23](issues.md#local-23) | — |
| `56f4cbdd4f` | main | Say why Netty answers PROTOCOL_ERROR to a second HEADERS frame | [local 23](issues.md#local-23) | — |
| `0e4a799c62` | main | Trust what cors lets write, and say where crossOriginProtection is not Go (issue 39) | [local 39](issues.md#local-39) | — |
| `baedf340da` | main | Refuse a Job in the context of a server | [local 75](issues.md#local-75) | — |
| `331cbab53a` | main | Open issue 40: origins said once to cors and crossOriginProtection, and paths as patterns | [local 40](issues.md#local-40) | — |
| `30bb9b54a6` | main | Note that a server refuses a Job in its context by his decision | [local 75](issues.md#local-75) | — |
| `4513d7c215` | main | Keep the origins of cors and crossOriginProtection apart, as Simon chose (issue 40) | [local 40](issues.md#local-40) | — |
| `8e18cfd238` | main | Say what is left open of an unknown Sec-Fetch-Site (issue 39) | [local 39](issues.md#local-39) | — |
| `99eb8bfdb0` | main | Say which way a later change of an unknown Sec-Fetch-Site goes (issue 39) | [local 39](issues.md#local-39) | — |
| `a54e0696dd` | main | Plan the tests of the text of URLs, origins and headers (issue 41) | [local 41](issues.md#local-41) | — |
| `d26101022f` | main | Record the generator and PIT choices of the URL test plan (issue 41) | [local 41](issues.md#local-41) | — |
| `e2424fcce0` | main | Support validated URL-encoded and multipart endpoint bodies | [local 25](issues.md#local-25) | 24, 27 |
| `ff3c12175e` | main | Test targets, queries and hosts against web-platform-tests and the RFCs (issue 41, step 1) | [local 41](issues.md#local-41) | — |
| `81651ac5c4` | main | Exercise forms over live engines and document validation and upload lifetimes | [local 25](issues.md#local-25) | 24, 27 |
| `365b81135d` | main | Make multipart framing limits configurable per body | [local 25](issues.md#local-25) | — |
| `4d4b334558` | main | Open issue 42: properties, fuzzing and mutation testing of the text of URLs | [local 42](issues.md#local-42) | 41 |
| `6e0963a20a` | main | Read a host as a reg-name of RFC 3986, as Simon chose (issue 41) | [local 41](issues.md#local-41) | — |
| `12092f66d9` | main | Note that a host follows RFC 3986 (issue 41) | [local 41](issues.md#local-41) | — |
| `410a3665be` | main | Carry wire schemas and documentation on HTTP endpoint values | [local 4](issues.md#local-4) | — |
| `4b12f0eb87` | main | Generate and test complete OpenAPI 3.2 operations from typed HTTP endpoints | [local 4](issues.md#local-4) | — |
| `bc2f83e65e` | main | Document OpenAPI generation and close issue 4 | [local 4](issues.md#local-4) | — |
| `7c090ab737` | main | Check laws of targets and origins on generated input, and write a lone surrogate as U+FFFD everywhere (issue 42) | [local 42](issues.md#local-42) | — |
| `aefaa07a97` | main | Check that no reader throws, RFC 3986 equivalences, paths and list headers on generated input (issue 42) | [local 42](issues.md#local-42) | — |
| `3956bb8ec5` | main | Start http-oauth: client credentials, authorization code with PKCE and refresh (issue 35) | [local 35](issues.md#local-35) | — |
| `d3a1696ccf` | main | Run Jazzer and PIT by hand on the text of URLs, and write the tests PIT found missing (issue 42) | [local 42](issues.md#local-42) | — |
| `e9d7a2eaec` | main | Read an issuer's metadata, send to whole URLs, and keep a token until it runs out (issue 35) | [local 35](issues.md#local-35) | — |
| `7670d8a494` | main | Keep an origin as WHATWG URL writes it, so two spellings of one host are one origin (issue 41) | [local 41](issues.md#local-41) | — |
| `cd488d4907` | main | Prototype cookies, a sealed session and the login routes of an OAuth client (issue 35) | [local 35](issues.md#local-35) | — |
| `3442b66dc8` | main | Describe the layers of http-oauth, what other frameworks do, and the choices to review (issue 35) | [local 35](issues.md#local-35) | — |
| `3871e4cabf` | main | Read a cookie that does not open as no cookie on Wasm too (issue 35) | [local 35](issues.md#local-35) | — |
| `81e0efda2d` | main | Apply the review of http-oauth: no open redirect, no token in a problem, no refresh token lost (issue 35) | [local 35](issues.md#local-35) | — |
| `818577bf12` | main | Tell a configured origin not in ASCII to use its A-label, rather than convert it (issue 41) | [local 41](issues.md#local-41) | — |
| `56f4124742` | main | Say the time of a response in Date, from a clock that nettyServer is given (RFC 9110, 6.6.1) | [local 82](issues.md#local-82) | — |
| `ead846dab1` | main | Refuse a body in another media type before it is read (RFC 9110, 15.5.16) | [local 27](issues.md#local-27) | — |
| `0595d618b7` | main | Accept connections again after a server ran out of file descriptors | [local 82](issues.md#local-82) | — |
| `be5320fc22` | main | Give a handler the chunks that arrived together as one | [local 82](issues.md#local-82) | — |
| `5b8120d8a1` | main | Run the suites of HttpArena on this tree | [local 81](issues.md#local-81) | — |
| `68c8001d23` | main | Read the parameters of an Accept range outside quotes, and cut every list with members (issue 41) | [local 41](issues.md#local-41) | — |
| `d1042b1777` | main | Refuse a capture name that is empty or holds a brace when the capture is made (issue 41) | [local 41](issues.md#local-41) | — |
| `18d06615f5` | main | Send every server the same bytes that no client of ours sends, and read them alike (issue 41, layer 4) | [local 41](issues.md#local-41) | — |
| `29fa95d640` | main | Read targets beside OkHttp and Netty, and refuse # and \ that they read otherwise (issue 41, layer 3) | [local 41](issues.md#local-41) | — |
| `7a257676fc` | main | Do each job of reading a URL in one place (issue 41, step 5) | [local 41](issues.md#local-41) | — |
| `b2d545e02a` | main | Close the test plan for the text of URLs: PIT finds nothing left to kill (issue 41, step 6) | [local 41](issues.md#local-41) | — |
| `e390c0e244` | main | Read an issuer's metadata at the first use, and ask an API once more after a 401 (issue 35) | [local 35](issues.md#local-35) | — |
| `5b6962ef90` | main | Cite the grammar of a target where # and \ are refused, and record Simon's answers (issue 41) | [local 41](issues.md#local-41) | — |
| `963e50be78` | main | Keep sessions on the server, and a login the same way (issue 35) | [local 35](issues.md#local-35) | — |
| `5ae031844e` | main | Name the hosts that an issuer may be on without TLS: plainHttp = ["keycloak"] (issue 35) | [local 35](issues.md#local-35) | — |
| `19ea729b45` | main | Type the store of sessions: SessionStore<User> keeps Stored<User> (issue 35) | [local 35](issues.md#local-35) | — |
| `adb26ebb20` | main | Make a cookie a part of a request, in http, and read a session with it (issue 35) | [local 35](issues.md#local-35) | — |
| `dba700a65d` | main | Set cookies with a part of a response: setCookies (issue 35) | [local 35](issues.md#local-35) | — |
| `b85b7d5d7f` | main | Mark issue 41's choices decided and issue 21's last section built | [local 41](issues.md#local-41) | 21 |
| `39bea30f46` | main | Read what issuers answer besides the standard, and refuse their redirects (issue 35) | [local 35](issues.md#local-35) | — |
| `a4d5fe9c5d` | main | Log a user in with OpenID Connect: http-oidc (issue 35) | [local 35](issues.md#local-35) | — |
| `e3e5616e8d` | main | Move roundTrips out of the library into the two tests that use it | [local 72](issues.md#local-72) | — |
| `90e268e6b9` | main | Authenticate a client with a key, revoke a token, log in on a device (issue 35) | [local 35](issues.md#local-35) | — |
| `a513bd4692` | main | Fix what the second review found (issue 35) | [local 35](issues.md#local-35) | — |
| `37e30e0f8f` | main | Note which choices of the OAuth and OpenID Connect work are not Simon's | [local 35](issues.md#local-35) | — |
| `9992d0a4c7` | main | Destructure by position with [a, b], and by name with (a, b), in every module | [local 72](issues.md#local-72) | — |
| `ec3f518231` | main | Write lists and sets as [a, b] everywhere | [local 72](issues.md#local-72) | — |
| `1cb1dae5cc` | main | Write the type of every set, and of numbers that are not Int | [local 72](issues.md#local-72) | — |
| `62f23d2c95` | main | Check the ID token in OAuthClient, and build the rest of OpenID Connect (issue 35) | [local 35](issues.md#local-35) | — |
| `8f24175978` | main | Record that moving the ID token check was a question of Simon's, not his decision | [local 35](issues.md#local-35) | — |
| `0dfd3f779b` | main | Build a list that is only built up with buildList | [local 72](issues.md#local-72) | — |
| `3758b5d0c0` | main | Fix what the third review found in the ID token check and the logouts (issue 35) | [local 35](issues.md#local-35) | — |
| `d38cd83b60` | main | Refuse cross-site requests where a cookie is the credential (issue 35) | [local 35](issues.md#local-35) | — |
| `b0a9e17d0f` | main | Compare the scopes of a token in the route, with the errors of RFC 6750 | [local 7](issues.md#local-7) | — |
| `7664a86fa9` | main | End the sessions that a logout of the provider names (issue 35) | [local 35](issues.md#local-35) | — |
| `32b1c9d011` | main | Add securityHeaders: HSTS, nosniff and no frames by default | [local 89](issues.md#local-89) | — |
| `f236909c1f` | other ref | Initial commit | [local 72](issues.md#local-72) | — |
| `78d5e82e9b` | main | Check at_hash and max_age, sign with a client's secret, read a signed UserInfo | [local 35](issues.md#local-35) | — |
| `935dd8b4c1` | main | Limit the memory that nettyServer has for the bodies of requests | [local 83](issues.md#local-83) | — |
| `62ba9a6187` | main | Add docs-samples: the code of the documentation site, compiled and tested | [local 43](issues.md#local-43) | — |
| `e9435a1494` | main | Add a documentation site with MkDocs: Endpoint as a value | [local 43](issues.md#local-43) | — |
| `d83b4bbd85` | main | Publish the documentation site to GitHub Pages | [local 43](issues.md#local-43) | — |
| `249449b1c1` | main | Issue 43: the documentation site, and why the API reference waits for Dokka | [local 43](issues.md#local-43) | — |
| `42fab91cfc` | main | Decrypt an ID token that the provider encrypted for the client (JWE) | [local 35](issues.md#local-35) | — |
| `b9111d3ebe` | main | Note what the security round built, and what Simon decided in it | [local 35](issues.md#local-35) | — |
| `455ea4457c` | main | Port Dokka for MkDocs to the Kotlin Toolchain, as two plugins in tools/ | [local 43](issues.md#local-43) | — |
| `104761b5a4` | main | Issue 43: the API reference of http and http-openapi on the documentation site | [local 43](issues.md#local-43) | — |
| `25e9ed6c0c` | main | Memory: the API reference is no longer blocked | [local 43](issues.md#local-43) | — |
| `a86bdc58c9` | main | Name the parameters of an OpenID login: prompt, maxAge, acrValues and four more | [local 35](issues.md#local-35) | — |
| `1a21e5c94f` | main | dokka-mkdocs: kmp modules as common code, modules of this project as sources, and links to other libraries | [local 43](issues.md#local-43) | — |
| `b6651b21ba` | main | Issue 43: the engines, the clients and the JWT modules on the API reference | [local 43](issues.md#local-43) | — |
| `d0892a93d3` | main | Tell the caller why the ID token of a refresh was left out | [local 35](issues.md#local-35) | — |
| `2af6527858` | main | Open issue 44: a design of claims, to be designed | [local 44](issues.md#local-44) | 43 |
| `d6fb770fdf` | main | Revert the limit on the memory for bodies, and say what a heap has to hold | [local 83](issues.md#local-83) | — |
| `79dbc76ed8` | main | Forms and uploads against URLSearchParams and FormData of the runtime | [local 24](issues.md#local-24) | — |
| `c6af7a6928` | main | Delete experiments/forms, whose checks are tests now | [local 25](issues.md#local-25) | 24, 27, 41 |
| `d6318a8968` | main | Require claims of a token with a named rule on its typed claims (issue 44) | [local 44](issues.md#local-44) | — |
| `27947af530` | main | Note: a feature is not questioned by our own use case | [local 72](issues.md#local-72) | — |
| `b28d936c2f` | main | Step-up on an endpoint: the login a token needs, and what a client is told (RFC 9470) | [local 44](issues.md#local-44) | — |
| `6dbf3106fb` | main | Step-up for a browser session, and the three changes Simon agreed to | [local 44](issues.md#local-44) | — |
| `80a260e180` | main | Prototype a typed application shared by Netty and in-memory tests | [local 76](issues.md#local-76) | — |
| `2645a6c43c` | main | Probe typed spans and HTTP tests without implicit coroutine receivers | [local 76](issues.md#local-76) | — |
| `aafbb3a162` | main | Accept coroutine context on background jobs and reject parent overrides | [local 76](issues.md#local-76) | — |
| `ee0c9843f9` | main | Exercise server-owned coroutines and typed instruments in the application experiment | [local 76](issues.md#local-76) | — |
| `0b2ebf7f93` | main | Try readiness values and portable counters with agent-aware Netty tracing | [local 76](issues.md#local-76) | — |
| `85791af395` | main | Compare inline tracing with typed span descriptions in the app experiment | [local 76](issues.md#local-76) | — |
| `78e3acbba7` | main | Use span values with composable input and result attributes in the experiment | [local 76](issues.md#local-76) | — |
| `91c307ab0d` | main | A step-up login cannot send a browser in a circle | [local 44](issues.md#local-44) | — |
| `d4533b8e4b` | main | Explore typed error policies on span values in the app experiment | [local 76](issues.md#local-76) | — |
| `e640d34788` | main | Sessions are kept on the server only | [local 35](issues.md#local-35) | — |
| `2f74bb56d9` | main | Share typed error classifiers between spans and counters in the experiment | [local 76](issues.md#local-76) | — |
| `866c89bb9a` | main | Keep the sources of other frameworks in research-frameworks | [local 72](issues.md#local-72) | — |
| `8a269c0a55` | main | Compare our OAuth feature set with the sources of other frameworks | [local 35](issues.md#local-35) | — |
| `f8fefdf3f4` | main | Remove the sealed cookie from http-oauth | [local 35](issues.md#local-35) | — |
| `d7b0949636` | main | Ask the issuer about an opaque token (RFC 7662) | [local 35](issues.md#local-35) | — |
| `2999219fa5` | main | Derive plain span error fields from the endpoint in the observation experiment | [local 76](issues.md#local-76) | — |
| `db327a785a` | main | Say which issuer gives the tokens of an API (RFC 9728) | [local 35](issues.md#local-35) | — |
| `e76bdf0513` | main | Push a login to an issuer that takes it (RFC 9126) | [local 35](issues.md#local-35) | — |
| `9743240648` | main | Say which APIs a token is for (RFC 8707) | [local 35](issues.md#local-35) | — |
| `841c498c15` | main | Give a key its thumbprint and let a token carry its key | [local 26](issues.md#local-26) | — |
| `16e1af2c5d` | main | Bind the tokens of a client to its key (RFC 9449, client) | [local 35](issues.md#local-35) | — |
| `3fb78e02ef` | main | Check the proof of a token that is bound to a key (RFC 9449) | [local 35](issues.md#local-35) | — |
| `1466e78b83` | main | Prototype failure traces for HTTP tests without an OpenTelemetry provider | [local 76](issues.md#local-76) | — |
| `9ac4f7cd58` | main | Pair HTTP observers with tracing and metrics and test typed trace snapshots | [local 76](issues.md#local-76) | — |
| `2a3ed81544` | main | Ask an API of bound tokens for its name, and write down the choices | [local 35](issues.md#local-35) | — |
| `7d151d5a65` | main | Prototype shared error reasons from declared HTTP cases | [local 76](issues.md#local-76) | — |
| `435d44a236` | main | Read the value of a cookie that another server set as a browser does | [local 35](issues.md#local-35) | — |
| `0bca8641fd` | main | Take a logout token once | [local 35](issues.md#local-35) | — |
| `363aa86310` | main | Say DPoP and a step-up in OpenAPI, and write down the last choices | [local 35](issues.md#local-35) | — |
| `4025185cd1` | main | Run the OAuth 2 and OpenID Connect clients against Keycloak | [local 35](issues.md#local-35) | — |
| `6dfb7eccce` | main | Prototype application-owned telemetry and operation-specific error labels | [local 76](issues.md#local-76) | — |
| `6132d18a79` | main | Never send a request of a DPoP client without its proof, nor a bearer token to an API of bound tokens | [local 35](issues.md#local-35) | — |
| `6fd92abdf7` | main | Build okHttpClient without OkHttp's following of redirects | [local 74](issues.md#local-74) | — |
| `3abe8cbad2` | main | End a login only at the callback that it was started for | [local 35](issues.md#local-35) | — |
| `004b550654` | main | Hold ID tokens, introspections, resource names and token lives to what their standards say | [local 35](issues.md#local-35) | — |
| `95ac2fed04` | main | Rename the module of the tests against real issuers to http-oidc-tests | [local 35](issues.md#local-35) | — |
| `1d6632adfe` | main | Give the application experiment its own isolated host and HTTP patches | [local 76](issues.md#local-76) | — |
| `cf6db6bd7c` | main | Run one resource-owning application through Netty, tests and trace recording | [local 76](issues.md#local-76) | — |
| `9077e55ea2` | main | Name an API of http on a host of plainHttp, with the list that a client has for its issuer | [local 35](issues.md#local-35) | — |
| `3f01a340a5` | main | Split the application experiment into portable core, test host and JVM modules | [local 76](issues.md#local-76) | — |
| `0f12a19cb4` | main | Prove only one's own tokens, let a failed logout be told again, and the rest of the second review | [local 35](issues.md#local-35) | — |
| `462f2a4d94` | main | Issue 45: a route for a path with an empty segment or an escaped slash | [local 45](issues.md#local-45) | — |
| `65efd5abe2` | main | Separate the JVM launcher from Netty and exercise portable hosting with a box office | [local 76](issues.md#local-76) | — |
| `a717df5b7a` | main | Share the engine contract and put the JVM launcher in http-app | [local 76](issues.md#local-76) | — |
| `0dd0ab68a3` | main | Exercise two typed upstreams and OIDC in the ticket storefront | [local 76](issues.md#local-76) | — |
| `e768b2b047` | main | Let a credential send its own calls, so a token is never read back from a request | [local 75](issues.md#local-75) | — |
| `81ce9ba806` | main | Prototype method calls and typed clients for shared endpoint objects | [local 76](issues.md#local-76) | — |
| `383aac913e` | main | Check method declarations and document optional client generation | [local 76](issues.md#local-76) | — |
| `230d1a6d74` | main | Merge main into oauth | [local 72](issues.md#local-72) | — |
| `9a665ad84a` | main | Memory: read other frameworks from research-frameworks, and a credential that sends its calls | [local 72](issues.md#local-72) | — |
| `c624a3621b` | main | Compare five ways to describe and group typed HTTP endpoints | [local 86](issues.md#local-86) | — |
| `ecd9609dbc` | main | Prototype typed paths and generated clients for delegated HTTP groups | [local 86](issues.md#local-86) | — |
| `b415814a87` | main | Compose typed authentication and operation errors in the fluent HTTP experiment | [local 86](issues.md#local-86) | — |
| `d671ecbbf1` | main | Issue 49: Carry event names, IDs and retry hints alongside typed SSE data | [local 49](issues.md#local-49) | — |
| `e9912ba7c2` | main | Issue 46: Negotiate response compression and stream gzip on the JVM | [local 46](issues.md#local-46) | — |
| `96228f12a1` | main | Issue 48: Serve a directory of public files under a path prefix | [local 48](issues.md#local-48) | — |
| `0db7977fa9` | main | Issue 47: Accept WebSockets on Netty HTTP/1.1 from an HTTP handler | [local 47](issues.md#local-47) | — |
| `ed26f8a0b4` | main | Track the tested scope of compression, WebSockets, files and SSE | [local 72](issues.md#local-72) | — |
| `6623d11b22` | main | Issues 50 and 51: Add optional JVM Brotli and Zstandard encoders | [local 46](issues.md#local-46) | 50, 51 |
| `2715509422` | main | Issue 53: Serve WebSockets on a Netty HTTP/2 stream | [local 53](issues.md#local-53) | — |
| `8a3c820c3b` | main | Issue 52: Opt into WebSockets on Node HTTP/1.1 and HTTP/2 | [local 52](issues.md#local-52) | 47 |
| `5011548194` | main | Issue 54: Serve public files and embedded bytes from common code | [local 54](issues.md#local-54) | — |
| `ee76227c29` | main | Track the new compression modules and WebSocket and static file targets | [local 72](issues.md#local-72) | — |
| `64e2da9251` | main | Handle shared access errors once in a generated client session | [local 86](issues.md#local-86) | — |
| `8aaac9047c` | main | Compare Arrow Raise with Kotlin rich errors on the generated HTTP client | [local 86](issues.md#local-86) | — |
| `ee10a6038f` | main | Issues 46, 50 and 51: Stream gzip, Brotli and Zstandard on macOS and Wasm | [local 46](issues.md#local-46) | 50, 51 |
| `ca1afe1e7b` | main | Issue 49: Exercise incremental SSE and cancellation on the shared HTTP contract | [local 49](issues.md#local-49) | — |
| `5e3f7ed0b2` | main | Issue 55: Give WebSocket client calls a scoped block and shared engine tests | [local 55](issues.md#local-55) | — |
| `e7edf8cd0f` | main | Issue 55: Open WebSockets on Netty, the JDK and OkHttp | [local 55](issues.md#local-55) | — |
| `bb3f41b4c3` | main | Issues 52 and 55: Connect over Wasm and accept Deno and Workers upgrades | [local 55](issues.md#local-55) | 52 |
| `df046b6713` | main | Issues 49 and 55: Check a local Worker from Chromium and Node | [local 55](issues.md#local-55) | 49 |
| `fd48442e5f` | main | Document compression, SSE and WebSocket support across engines | [local 55](issues.md#local-55) | — |
| `85deee217a` | main | Issue 56: Record Worker wire behavior and native codec experiments | [local 56](issues.md#local-56) | — |
| `bd5049217a` | main | Generate macOS codec bindings from matching upstream headers | [local 50](issues.md#local-50) | 51 |
| `390c171028` | main | Negotiate precompressed files on disk and in embedded maps | [local 54](issues.md#local-54) | — |
| `683861111b` | main | Serialize simultaneous WebSocket close frames in Netty | [local 47](issues.md#local-47) | — |
| `10171d9434` | main | Coordinate the JDK close reply with session completion | [local 55](issues.md#local-55) | — |
| `ec4b1405f6` | main | Share the Node HTTP/2 WebSocket adapter and defer optional imports | [local 52](issues.md#local-52) | — |
| `2b00be6a01` | main | Honor client compression preferences and already encoded bytes on Workers | [local 46](issues.md#local-46) | — |
| `844630fb4d` | main | Authenticate typed WebSocket paths over GET and extended CONNECT | [local 55](issues.md#local-55) | 56 |
| `bb00e772d6` | main | Prepare WebSocket DPoP proofs for the negotiated method | [local 57](issues.md#local-57) | 55 |
| `d4800671f6` | main | Sign Netty WebSocket handshakes after transport negotiation | [local 57](issues.md#local-57) | 55 |
| `d55c9d17c6` | main | Retry a refused DPoP WebSocket once with its challenge nonce | [local 57](issues.md#local-57) | 55 |
| `97907e0516` | main | Compare the five WebSocket DPoP phases across the research index | [local 57](issues.md#local-57) | 55 |
| `6e626522e1` | main | Sign OkHttp WebSocket upgrades and test the proof contract across engines | [local 57](issues.md#local-57) | — |
| `3f2699ea13` | main | Sign GET and extended CONNECT on Node and Deno | [local 57](issues.md#local-57) | — |
| `f032023d1a` | main | Record verified WebSocket proof support by transport | [local 57](issues.md#local-57) | 55 |
| `cc2b0a9778` | main | Release refused OkHttp handshakes before notifying a nonce retry | [local 57](issues.md#local-57) | — |
| `abf36e2399` | main | Require optional DPoP nonces on HTTP and WebSocket routes | [local 57](issues.md#local-57) | — |
| `b1acc15cc4` | main | Document DPoP nonce rotation and deployment requirements | [local 57](issues.md#local-57) | 55 |
| `ba2af7eca9` | main | Run the WasmJS engine contracts on Bun through the Node adapter | [local 58](issues.md#local-58) | — |
| `2ae8b8fdd8` | main | Build the HTTP library and OpenAPI for Kotlin/JS and WASI | [local 58](issues.md#local-58) | — |
| `1023ddc0d9` | main | Share Brotli and Zstandard with Kotlin/JS | [local 58](issues.md#local-58) | — |
| `4a227c8132` | main | Link and run JS and WASI tests explicitly on Node | [local 58](issues.md#local-58) | — |
| `08e5e7a064` | main | Serve bounded typed routes from a WASI HTTP component | [local 58](issues.md#local-58) | — |
| `4c0ccaebc8` | main | Record WASI provider registration and OAuth PKCE experiments | [local 58](issues.md#local-58) | — |
| `b7b4b54782` | main | Verify ES256 and hash with a WASI cryptography provider | [local 58](issues.md#local-58) | — |
| `5e7aa0de3a` | main | Resume WASI HTTP handlers on host readiness and stream responses | [local 58](issues.md#local-58) | — |
| `3b68dabd58` | main | Run shared HTTP contracts on JS and WASI | [local 58](issues.md#local-58) | 55, 57 |
| `aa3f346147` | main | Share the Fetch engine between Kotlin/JS and WasmJS | [local 58](issues.md#local-58) | — |
| `bc24256789` | main | Exercise both Fetch backends on Node, Bun and Deno | [local 58](issues.md#local-58) | 52 |
| `edb8e83d44` | main | Extract a WASI dispatcher and HTTP adapter and run shared contracts on Wasmtime | [local 58](issues.md#local-58) | — |
| `660a603505` | main | Record Fetch coverage and the experimental WASI engine boundaries | [local 58](issues.md#local-58) | — |
| `14c3152e1f` | main | Stream WASI responses while the request is still uploading | [local 58](issues.md#local-58) | — |
| `27d50c927e` | main | Coordinate streaming contracts across isolated WASI clients and servers | [local 58](issues.md#local-58) | — |
| `108d88ee54` | main | Generate WIT bindings and package both WASI components through Kotlin Toolchain | [local 58](issues.md#local-58) | — |
| `e5db64c6c1` | main | Check WASI binding reproducibility and document the component builds | [local 58](issues.md#local-58) | — |
| `3f98e1bd55` | main | Record the WASI binding reuse probe and Windows runner requirements | [local 58](issues.md#local-58) | — |
| `6fdfeab438` | main | Share WASI HTTP bindings across the demo and contract suite | [local 58](issues.md#local-58) | — |
| `f46ca2ccfb` | main | Exercise one WASI build on Linux, macOS and Windows runners | [local 58](issues.md#local-58) | — |
| `d0240a63ff` | main | Document shared bindings and prebuilt WASI tests | [local 58](issues.md#local-58) | — |
| `48fd7e3040` | main | Exercise a separate WASI app against locally published HTTP libraries | [local 58](issues.md#local-58) | — |
| `e37e85418b` | main | Build and test WASI components on Windows x64 in GitHub Actions | [local 58](issues.md#local-58) | — |
| `77bd92c621` | main | Export an editable WASI app and a standalone Toolchain packaging plugin | [local 58](issues.md#local-58) | — |
| `7d938d138e` | main | Exercise Kotlin Toolchain WASI publications in a standalone Gradle KMP build | [local 58](issues.md#local-58) | — |
| `1694ec91f5` | main | Exercise native Windows launchers and both WASI consumers in CI | [local 58](issues.md#local-58) | — |
| `a2ec3d2454` | main | Rebuild WASI apps without network access and compare their artifacts | [local 58](issues.md#local-58) | — |
| `de3964cc95` | main | Verify WASI publication metadata and isolate Gradle resolution | [local 58](issues.md#local-58) | — |
| `25a4bb7a76` | main | Reproduce the example ZIP and isolate its Kotlin consumer | [local 58](issues.md#local-58) | — |
| `0208d67360` | main | Generate the WASI HTTP entry point for the demo and contracts | [local 58](issues.md#local-58) | — |
| `8aa76936d5` | main | Wire generated WASI sources into Toolchain and Gradle builds | [local 58](issues.md#local-58) | — |
| `5faf685f20` | main | Document default and customized WASI handlers | [local 58](issues.md#local-58) | — |
| `7f27f85d6a` | main | Investigate OpenAPI composition from kotlinx.serialization metadata | [local 4](issues.md#local-4) | — |
| `1bd6d9121b` | main | Compare the Kotlin WASI HTTP components across five hosts | [local 58](issues.md#local-58) | — |
| `8cc8813a7d` | main | Derive OpenAPI request and response schemas from the active serializers | [local 4](issues.md#local-4) | — |
| `0ac5935fb4` | main | Run the shared WASI HTTP suites on Wasmtime and Spin | [local 58](issues.md#local-58) | — |
| `e992b0ea4f` | main | Exercise Spin on Linux and macOS with the same WASI artifacts | [local 58](issues.md#local-58) | — |
| `02c9ecebe9` | main | Match OpenAPI fields and map keys to the JSON codec | [local 4](issues.md#local-4) | — |
| `8b9c83eb98` | main | Validate OpenAPI against captured HTTP exchanges in CI | [local 4](issues.md#local-4) | — |
| `3716ea404e` | main | Run WASI HTTP contracts on the local wasmCloud development host | [local 58](issues.md#local-58) | — |
| `8a27ab1ebc` | main | Add Linux and macOS wash jobs and compare host HTTP behavior | [local 58](issues.md#local-58) | — |
| `fde9dc2ccf` | main | Isolate jco method casing and HTTP stream lifetime failures | [local 58](issues.md#local-58) | — |
| `eb6700fe8d` | main | Document jco startup and HTTP differences with standalone probes | [local 58](issues.md#local-58) | — |
| `0278c93416` | main | Share JSON Schema derivation across document generators | [local 77](issues.md#local-77) | — |
| `5ae93b0f97` | main | Check both standalone schema drafts against the OpenAPI wire examples | [local 77](issues.md#local-77) | 4 |
| `b964414321` | main | Describe server-sent event metadata in OpenAPI 3.2 | [local 4](issues.md#local-4) | — |
| `9dc2be5564` | main | Isolate WasmEdge request target handling with a minimal WASI guest | [local 58](issues.md#local-58) | — |
| `4858d0763b` | main | Separate WasmEdge interpreter timing from duplex test client behavior | [local 58](issues.md#local-58) | — |
| `1449db1c58` | main | Keep WASI duplex test uploads on the original connection | [local 58](issues.md#local-58) | — |
| `8fdc7f3cdd` | main | Distinguish jco client cancellation from server response disposal | [local 58](issues.md#local-58) | — |
| `c20e0a3aa2` | main | Record corrected WASI host results and WasmEdge release criteria | [local 58](issues.md#local-58) | — |
| `379d6857c6` | main | Derive sealed cases and JSON value constraints from the actual wire layout | [local 77](issues.md#local-77) | — |
| `da4d7e45b0` | main | Keep wire constraints with each codec across transforms and negotiation | [local 77](issues.md#local-77) | — |
| `9e665d23b5` | main | Describe built-in forbidden responses and merged HTTP error content | [local 4](issues.md#local-4) | — |
| `00c5c0c98b` | main | Validate negotiated exchanges and the live example in OpenAPI CI | [local 4](issues.md#local-4) | — |
| `7175d69541` | main | Compare OpenAPI 3.2 viewers against generated contracts in Chrome | [local 37](issues.md#local-37) | — |
| `51215dbc3c` | main | Share public ES256 verification cases across JWT test hosts | [local 26](issues.md#local-26) | — |
| `3825d738eb` | main | Enable WASI authentication targets with an opt-in verification provider | [local 58](issues.md#local-58) | 26 |
| `544198dcdc` | main | Serve Scalar, Swagger UI and Redoc from shared OpenAPI routes | [local 37](issues.md#local-37) | — |
| `7d289da055` | main | Exercise generated OpenAPI pages under a proxy prefix in Chrome | [local 37](issues.md#local-37) | — |
| `28808afc47` | main | Protect a WASI route with typed OAuth bearer authentication | [local 58](issues.md#local-58) | — |
| `2aad3dedc7` | main | Package the WASI verification backend as an optional add-on | [local 58](issues.md#local-58) | — |
| `70709f94c9` | main | Export one protected WASI application for Kotlin Toolchain and Gradle | [local 58](issues.md#local-58) | — |
| `991e055b52` | main | Check the exported WASI provider across hosts and clean builds | [local 58](issues.md#local-58) | — |
| `717f5ff938` | main | Share the RFC 7515 RS256 verification example with WASI | [local 26](issues.md#local-26) | — |
| `c0e0a5bf0f` | main | Verify RS256 with the opt-in WASI provider and RustCrypto | [local 58](issues.md#local-58) | — |
| `8ecffaf625` | main | Exercise RS256 from the exported Toolchain and Gradle applications | [local 58](issues.md#local-58) | — |
| `7660949ac0` | main | Check WASI bearer tokens against keys fetched by http-jwt | [local 58](issues.md#local-58) | — |
| `f609f0ed3d` | main | Verify Scalar and Swagger UI authorization code grants against Keycloak | [local 37](issues.md#local-37) | — |
| `632b32def5` | main | Exercise a controlled JWKS issuer on the WASI runtimes | [local 58](issues.md#local-58) | — |
| `f87208db06` | main | Record WASI guest lifetime and JWKS rotation measurements | [local 58](issues.md#local-58) | — |
| `fa8ab3b593` | main | Investigate typed HTTP examples from existing endpoint encoders | [local 4](issues.md#local-4) | — |
| `96e0a3bf85` | main | Measure coroutine context costs and test the JVM entry and return paths | [local 80](issues.md#local-80) | — |
| `46a1dc38d2` | main | Reproduce residual thread state after a suspended flowOn response | [local 80](issues.md#local-80) | — |
| `4f346b116a` | main | Trace request ownership and dispatch through the HTTP engines | [local 80](issues.md#local-80) | — |
| `9aa0c1dd8b` | main | Derive typed request, response and error examples from endpoint values | [local 4](issues.md#local-4) | — |
| `0c4550900d` | main | Render OpenAPI 3.2 examples in Swagger UI and exercise all three viewers | [local 37](issues.md#local-37) | — |
| `c23c7d71d9` | main | Compare three coroutine builders with cancellation and tracing controls | [local 80](issues.md#local-80) | — |
| `418100d16c` | main | Record builder safety limits and the Netty loopback comparison | [local 80](issues.md#local-80) | — |
| `8807cf7c45` | main | Test frame-aware context forwarding in real client exchanges | [local 80](issues.md#local-80) | — |
| `b2d41d8ca5` | main | Document exchange lifetime counterexamples and JVM measurements | [local 80](issues.md#local-80) | — |
| `8ba6ffbf47` | main | Investigate form, framed stream and binary examples for OpenAPI | [local 4](issues.md#local-4) | — |
| `757b9b85fa` | main | Measure client work that can be skipped inside a structured exchange | [local 80](issues.md#local-80) | — |
| `caabc55fa7` | main | Document typed URL-encoded and text multipart examples in OpenAPI | [local 4](issues.md#local-4) | — |
| `2a4128c5d2` | main | Record isolated cleanup savings and the inlining tradeoff | [local 80](issues.md#local-80) | — |
| `05c257e17e` | main | Probe synchronous NDJSON and SSE examples across OpenAPI and AsyncAPI | [local 4](issues.md#local-4) | — |
| `0a881cdbcd` | main | Bound JWKS reuse to fifteen minutes after a successful read | [local 26](issues.md#local-26) | 58 |
| `aee7c1bbd6` | main | Share synchronous framing and validation with typed stream examples | [local 4](issues.md#local-4) | — |
| `32796e7552` | main | Send framed examples verbatim from Swagger UI and check their wire text | [local 37](issues.md#local-37) | — |
| `343f08ad85` | main | Support revalidation and single-use JWKS sources | [local 26](issues.md#local-26) | — |
| `19db6a5c3c` | main | Revalidate issuer keys over HTTP within the application age limit | [local 26](issues.md#local-26) | 58 |
| `3cba2015c0` | other ref | Skip exchange cleanup when all stream collectors have completed | [local 80](issues.md#local-80) | — |
| `987ca159be` | main | Investigate AsyncAPI 3.1 derivation from HTTP streams and typed sockets | [local 78](issues.md#local-78) | — |
| `628c618b65` | main | Index the Go and Haskell Okapi references | [local 72](issues.md#local-72) | — |
| `287499fd4a` | main | Pace failed JWKS reads and distinguish unchecked keys from confirmed misses | [local 26](issues.md#local-26) | — |
| `b0048f1730` | other ref | Isolate exchange inlining costs across nine JVM builds | [local 80](issues.md#local-80) | — |
| `143836bbf9` | main | Share HTTP documentation metadata and type WebSocket messages | [local 78](issues.md#local-78) | — |
| `e935e6ff9e` | main | Generate AsyncAPI 3.1 from framed streams and typed sockets | [local 78](issues.md#local-78) | — |
| `f214c03c3c` | main | Document the shared OpenAPI and AsyncAPI operation list | [local 78](issues.md#local-78) | — |
| `91385d7ec5` | main | Measure JWKS rotation and recovery under sustained key misses | [local 26](issues.md#local-26) | — |
| `c78119c185` | other ref | Experiment with a direct byte reader inside the client exchange | [local 80](issues.md#local-80) | — |
| `82453f50d9` | other ref | Compare HotSpot inlining and allocations for whole and typed calls | [local 80](issues.md#local-80) | — |
| `0299a322e0` | main | Allow Dokka modules to opt into common-only documentation | [local 43](issues.md#local-43) | — |
| `9564b2a529` | main | Give the guides and Dokka reference the Okapi identity | [local 43](issues.md#local-43) | — |
| `e4eec123de` | other ref | Isolate handler switches from first suspension and caller changes | [local 80](issues.md#local-80) | — |
| `1ed45d2c49` | other ref | Document HotSpot traps and paired middleware measurements | [local 80](issues.md#local-80) | — |
| `21cc41f108` | main | Measure WASI key-value lifetime and atomic operations across hosts | [local 88](issues.md#local-88) | — |
| `f168d87a44` | main | Prototype coordinated JWKS reads across WASI component instances | [local 88](issues.md#local-88) | — |
| `73348550af` | main | Derive binary message schemas for OpenAPI and AsyncAPI | [local 78](issues.md#local-78) | — |
| `aa288a8d02` | main | Measure WebSocket termination and compare duplex AsyncAPI contracts | [local 78](issues.md#local-78) | — |
| `73a001275f` | main | Match the dark Okapi header to the intro panel | [local 43](issues.md#local-43) | — |
| `1a6c97bf10` | main | Exercise a transport-independent JWKS sharing contract in Kotlin | [local 88](issues.md#local-88) | — |
| `a33b6189aa` | other ref | Reuse default headers, literal paths and total client readers | [local 80](issues.md#local-80) | — |
| `f09e9eabdf` | other ref | Measure individual typed endpoint edits and record allocation sites | [local 80](issues.md#local-80) | — |
| `dfb2b04ef9` | other ref | Document typed client allocation profiles and five-fork comparisons | [local 80](issues.md#local-80) | — |
| `eeaa2f4388` | main | Share WebSocket lifetime, Raise and Flow across engines | [local 47](issues.md#local-47) | — |
| `4e8a5a8860` | main | Document nullable socket messages and termination | [local 47](issues.md#local-47) | 52, 55 |
| `fc38d14822` | main | Require confirmed JWKS publication and exercise refresh recovery | [local 88](issues.md#local-88) | — |
| `a30fbb35bc` | other ref | Prototype lazy exchange tracking and protect queued registrations from cancellation | [local 80](issues.md#local-80) | — |
| `58012215c4` | other ref | Model exchange interleavings and benchmark eager and lazy trackers | [local 80](issues.md#local-80) | — |
| `d507e24c4b` | other ref | Document exchange ownership, cancellation and paired benchmark results | [local 80](issues.md#local-80) | — |
| `f9dc7ac7e2` | other ref | Prototype atomic exchange registration and drain resources in order | [local 80](issues.md#local-80) | — |
| `27e72d7b59` | other ref | Measure resource handoffs, suspension and concurrent registration | [local 80](issues.md#local-80) | — |
| `c858b7101c` | other ref | Document atomic handoff safety and allocation trade-offs | [local 80](issues.md#local-80) | — |
| `cd3c8f9ad6` | main | Compare JWKS coordination over WIT, WASI HTTP and Spin key-value | [local 88](issues.md#local-88) | — |
| `54fc65c970` | main | Share conditional GET and freshness calculations across typed clients | [local 70](issues.md#local-70) | 26 |
| `696574dd9f` | main | Exercise mutual TLS and JWKS coordinator recovery on Spin | [local 88](issues.md#local-88) | — |
| `f3c51c49d0` | other ref | Prototype a checked flow on the opened stream record | [local 80](issues.md#local-80) | — |
| `31553929f8` | other ref | Benchmark flow forwarding, checked guards and collection scopes separately | [local 80](issues.md#local-80) | — |
| `4474d2f191` | other ref | Document guard allocation profiles and cancellation counterexamples | [local 80](issues.md#local-80) | — |
| `9e32e9435f` | main | Respect WebSocket cancellation and release demand on a cancelled handoff | [local 47](issues.md#local-47) | — |
| `b1ec64a482` | main | Check WebSocket framing and close behavior with Autobahn | [local 47](issues.md#local-47) | — |
| `85a747293a` | main | Document coroutine boundaries, guarded flows and HotSpot experiments as project skills | [local 80](issues.md#local-80) | — |
| `90572f60f8` | main | Exercise streaming integrity and cancellation across engines | [local 6](issues.md#local-6) | — |
| `30f56bdc6b` | main | Verify HTTP/2 shutdown, retries and flow control with concurrent streams | [local 23](issues.md#local-23) | — |
| `b8d9e9b2b7` | other ref | Measure conditional response guards on JVM clients and middleware | [local 80](issues.md#local-80) | — |
| `fc1eecbbe0` | main | Exercise Netty with h1spec and four reverse proxies | [local 79](issues.md#local-79) | — |
| `90d4136e2a` | main | Cover response trailers across Netty clients and all proxy paths | [local 79](issues.md#local-79) | — |
| `34481ad17a` | main | Describe conditional reads as endpoint values and cache private GETs | [local 65](issues.md#local-65) | 26, 70 |
| `de894c5374` | main | Add optional Caffeine and Cache4k storage modules | [local 65](issues.md#local-65) | — |
| `cec2c02a37` | main | Show explicit conditions and private caching on the same catalogue route | [local 65](issues.md#local-65) | — |
| `24ff303489` | main | Hand off the E2 error composition and compiler experiments | [local 85](issues.md#local-85) | — |
| `bc5c7ac501` | main | Compare typed status cases and Unit across Night Tide handlers and clients | [local 85](issues.md#local-85) | — |
| `719a704353` | main | Add deferred response trailers to HTTP engines | [local 79](issues.md#local-79) | — |
| `7e1e393f2e` | main | Prototype domain mappings for typed status cases in Night Tide | [local 85](issues.md#local-85) | — |
| `b10ca77122` | main | Fix trailer forwarding and middleware ownership | [local 79](issues.md#local-79) | — |
| `4e09589788` | main | Use fixed parts for Night Tide domain mappings | [local 85](issues.md#local-85) | — |
| `92ed5055d0` | main | Start the E2 handoff with the current domain runner and KSP reproduction | [local 85](issues.md#local-85) | — |
| `177f35552a` | main | Identify Night Tide same-module KSP visibility boundary | [local 85](issues.md#local-85) | — |
| `77ae90087a` | main | Continue E2 with reusable error composition independent of Toolchain | [local 85](issues.md#local-85) | — |
| `c701313896` | main | Compare conditional endpoint interpretations on JVM and WasmJS | [local 87](issues.md#local-87) | — |
| `fe9ba7cc2c` | main | Use errors consistently for reusable and comma composition | [local 85](issues.md#local-85) | — |
| `f3ad3c0832` | main | Compare conditional handlers on existing endpoints and secured streams | [local 87](issues.md#local-87) | — |
| `52d8689471` | main | Report HTTP/2 first-stream setup failure as ConnectionFailed | [local 23](issues.md#local-23) | — |
| `2f9939575e` | main | Walk through a conditional catalogue over Netty and H2 | [local 87](issues.md#local-87) | — |
| `bcf7015bb1` | main | Show the negotiated handler result and its 406 mapping | [local 87](issues.md#local-87) | — |
| `0f398394a4` | main | Exercise conditional product reads and atomic renames over Netty and H2 | [local 87](issues.md#local-87) | — |
| `84ec398384` | main | Experiment with direct E2 secured interpreters | [local 85](issues.md#local-85) | — |
| `352e408491` | main | Exercise versioned reads and typed If-Match writes on one product | [local 87](issues.md#local-87) | — |
| `7c895d27a8` | main | Compare conditional HTTP APIs and document the product edit walkthrough | [local 87](issues.md#local-87) | — |
| `a93d4c0cf2` | main | Extend E2 interpreters across arities and absent input | [local 85](issues.md#local-85) | — |
| `39a283284b` | other ref | Prototype named coroutine events and gates in isolated tests | [local 84](issues.md#local-84) | — |

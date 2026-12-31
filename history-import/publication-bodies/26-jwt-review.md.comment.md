<!-- okapi-history-attachment:issues/26-jwt-review.md -->
## Historical attachment: issues/26-jwt-review.md

Original snapshot material; this is not a new review or authorization to apply the patch.

<!--
The report of an independent reviewer, as it was written on 2026-12-22: a second agent that was given `kmp-jwt` and
`http-jwt`, the RFCs and one library each in Rust, Go and Elixir to pick, and none of the conclusions of the session that
wrote the code. It read [issues 8](https://github.com/nomisRev/Okapi/issues/8) and 26 only after its findings were written. Its paths under `scratchpad/libs/` are clones
that are not kept; the commit of each is in section 1.

What was done with it is in [issue 26](https://github.com/nomisRev/Okapi/issues/26), "The independent review": which findings were run, repaired, or wait for a decision.
-->

# Independent review of `kmp-jwt` and `http-jwt`

Reviewed: `kmp-jwt/src/Jwt.kt`, `kmp-jwt/src/Keys.kt`, `kmp-jwt/src/Jwks.kt`, `http-jwt/src/Jwks.kt`, their tests, and the
"Tokens (`kmp-jwt`)" rows and "Departures" of `docs/standards.md`, as the working tree had them on 2026-12-22 (HEAD
`4586c54`, with the uncommitted destructuring edit in `Jwt.kt` and `Keys.kt`, which is not a finding).

Nothing in the repository was created, edited, staged or committed. Run: `tack test kmp-jwt -p jvm` (22 passed, 0 failed)
and `tack test http-jwt -p jvm` (2 passed, 0 failed). Nothing from a clone was built or run. Every "not run" below is
my reading of the source, with the test that settles it.

How the libraries were read: four forks of this reviewer read one ecosystem each and reported `path:line`; I then opened
the load-bearing lines myself. Citations I opened myself are marked **[checked]**; the others are a fork's reading.
Paths are relative to `/private/tmp/claude-501/s/013670560364/scratchpad/libs/`.

---

## 1. Libraries, versions, RFCs

### Libraries

| Ecosystem | Library | Version, commit | Why it is the standard |
|---|---|---|---|
| Rust | `jsonwebtoken` (`review_Keats_jsonwebtoken`) | 12.0.0, `086698c51620` | The most downloaded JWT crate; what axum, actix and the JWKS crates build on. It calls itself passively maintained. |
| Rust, JWKS | `jwt-authorizer` (`review_cduvray_jwt-authorizer`) | 0.15.0, `10a926c25b71` | The axum/tonic layer that adds JWKS and discovery to `jsonwebtoken`. Caveat: last commit 2024-09-03, pins `jsonwebtoken` 9.3. Rust has no single dominant JWKS client, so I read a second one. |
| Rust, JWKS (2nd) | `jwtk` (`review_blckngm_jwtk`) | 0.5.0, `ae77dfc1d261` | `RemoteJwksVerifier`; second data point only. |
| Go | `golang-jwt/jwt` v5 (`review_golang-jwt_jwt`) | main after v5.4.0, `fbcecfe98dc2` | The most imported Go JWT library (successor of `dgrijalva/jwt-go`). |
| Go, JWKS | `MicahParks/keyfunc` v3 (`review_MicahParks_keyfunc`) with `MicahParks/jwkset` (`review_MicahParks_jwkset_v0.11.4`) | v3.9.2, `23955c111530`; jwkset v0.11.4, `949178fb84d8` (the version keyfunc pins) | The JWKS companion that the golang-jwt documentation points to. jwkset HEAD `f93d02504c9a` (`review_MicahParks_jwkset`) has a redesigned client that keyfunc does not use yet; noted where it differs. |
| Go (2nd) | `lestrrat-go/jwx` v4 (`review_lestrrat-go_jwx`), `jwx-go/jwkfetch` (`review_jwx-go_jwkfetch`), `lestrrat-go/httprc` v3 (`review_lestrrat-go_httprc`), `lestrrat-go/dsig` (`review_lestrrat-go_dsig`) | v4.7.2, `656486a6a475`; jwkfetch `d78aeedb3c3b`; httprc `e97f274eedd1`; dsig `a27241ffbb5a` | The full JOSE implementation of Go; second data point, and the only one of the set that reads HTTP caching headers. |
| Elixir | `Joken` (`review_joken-elixir_joken`) | 2.8.0, `e58f24758fc9` | The JWT library of the ecosystem (Guardian builds on its base). |
| Elixir, JWKS | `JokenJwks` (`review_joken-elixir_joken_jwks`) | 1.8.0, `b7608fe08d03` | Joken's own JWKS strategy. |
| Elixir, JOSE | `erlang-jose` (`review_potatosalad_erlang-jose`) | 1.11.13, `4de24ea4b63d` | What Joken signs and verifies with. |
| Dependencies of this code | `kotlinx.serialization` (`review_kotlinx_serialization_1.13.0`), `cryptography-kotlin` (`review_cryptography-kotlin_0.6.0`) | v1.13.0, `0cd830bb43a2`; 0.6.0, `25a3dc4253d4` | The versions `tack dep list` reports for `kmp-jwt`. Read to know what the parser and the PSS verifier really do. |
| Footnote only | `auth0/jwks-rsa-java` (`auth0_jwks-rsa-java`, cloned by another session) | `bbd22a0bde98` | The `JwkProvider` the coordinator's notes mention. Not one of the three ecosystems; used in one note under the table. |

### RFCs judged applicable

Texts in `/private/tmp/claude-501/s/013670560364/scratchpad/rfc/`.

- **RFC 7515** (JWS): compact serialization, header members, `crit`, base64url, JSON validity, duplicate names.
- **RFC 7517** (JWK): members, `use`, `key_ops`, `kid`, JWK Set, what to ignore.
- **RFC 7518** (JWA): algorithms, key sizes, signature encodings, `none`, upper limits.
- **RFC 7519** (JWT): claims, NumericDate, `aud`, validation steps, what a conforming implementation implements.
- **RFC 8037** (OKP, EdDSA) and **RFC 9864** (fully specified algorithms: `Ed25519`, `EdDSA` deprecated).
- **RFC 8725** (JWT BCP; still BCP 225, not obsoleted according to rfc-editor.org on 2026-12-22).
- **RFC 9068** (JWT access tokens): only because `docs/standards.md` and the KDoc cite it.
- **RFC 8414** and **OpenID Connect Discovery 1.0** (`jwks_uri`), **OpenID Connect Core 1.0, 10.1** (rotation): for the remote key set.
- **RFC 9111** (HTTP caching): only to establish that a client has no duty to cache or to honour `max-age`.
- **RFC 8259 / 7159** (JSON), **RFC 3629** (UTF-8), **RFC 4648** (base64url), **RFC 8032, 5.1.7** (Ed25519 verification).
- Not applicable: RFC 7516 (JWE; not implemented and not claimed), RFC 7797 (unencoded payload; refused through `crit`),
  RFC 7638 (thumbprints; not implemented), RFC 6750 (bearer usage is `http`'s concern, not these modules').

### Summary of the result

- I found **no way to get a forged or wrong-algorithm token accepted**. `none`, HMAC with a public key, a token choosing between
  RS256 and PS256, a wrong ECDSA size, a short HMAC secret, a small RSA key, `crit`, padding and non-canonical base64url are
  all refused, and in several of these this code is stricter than all three reference libraries **and has an RFC sentence
  behind it** (finding 19).
- One MUST is violated by default: **JSON that is not JSON is accepted** in a header and in claims (finding 1).
- The remote key set has **three behaviours that are defects or surprises rather than choices** (findings 2, 4, 5) and
  one choice that no library shares (finding 3, the cold start).
- `docs/standards.md` under-reports: no row for the remote key set at all, one row that states something the code does
  not do (RFC 9068), and three undeclared departures (section 4).

---

## 2. Findings, most severe first

Verdict vocabulary: **violates a MUST** / **departs from a SHOULD** / **differs from all three libraries, no standard
decides** / **stricter than any standard or library** / **conforms, undocumented**. "Declared" means: has a row in
`docs/standards.md`.

### 1. A header or claims that are not valid JSON are accepted

- **Standard.** RFC 7515, 5.2 step 3: "Verify that the resulting octet sequence is a UTF-8-encoded representation of a
  completely valid JSON object conforming to RFC 7159" (the steps are MUSTs: "If any of the listed steps fails, then the
  signature or MAC cannot be validated"). RFC 7515, 10.12: "any JSON inputs not conforming to the JSON-text syntax
  defined in RFC 7159 MUST be rejected in their entirety by JSON parsers". RFC 7519, 7.2 steps 4 and 10 say the same
  for the JWT header and the claims set.
- **Libraries.** `serde_json` (Rust), `encoding/json` (golang-jwt), `jsontext` (jwx) and Jason/OTP `json` (Joken) are
  strict parsers and refuse an unquoted word (inferred from the parsers' contracts; not run).
- **This code.** `Jwt.kt:78` and `Jwt.kt:138` parse with `parser.parseToJsonElement`, `parser` being
  `Json { ignoreUnknownKeys = true }` (`Keys.kt:72`). In kotlinx.serialization 1.13.0 the tree reader reads every value
  that does not start with `"`, `{` or `[` with the *lenient* reader, also when `isLenient` is false:
  `review_kotlinx_serialization_1.13.0/formats/json/commonMain/src/kotlinx/serialization/json/internal/JsonTreeReader.kt:79-86`
  **[checked]** (`if (isLenient || !isString) lexer.consumeStringLenient()`), and `consumeStringLenient` takes any run of
  non-delimiter characters (`internal/lexer/AbstractJsonLexer.kt:444-471` **[checked]**). So
  `{"alg":"HS256","note":abc}` is a header, and `{"iss":"joe","exp":1300819380,"note":abc}` are claims.
  `alg` and `kid` are safe (`string()` wants a quoted string, `Keys.kt:74`, `Jwt.kt:87`), and a typed `String` claim is
  safe (the tree decoder wants quotes). What gets through: members nobody reads, and **times**: `time()` (`Jwt.kt:146`)
  takes any non-string primitive whose text `toDoubleOrNull()` accepts. On the JVM that includes `1300819380d`,
  `1300819380f` and hexadecimal floats (from memory of the Kotlin stdlib's JVM grammar, not read here), so the same token
  can be accepted on the JVM and refused on Wasm or Native.
- **Verdict.** Violates a MUST. The content is signed, so only the issuer can produce it; the consequence is a parser
  differential with every other verifier of the same token, not a forgery.
- **Declared?** No. Row 110 cites these very steps, for UTF-8 only.
- **Confidence.** Read in the dependency's source at the tag this module resolves; **not run**. The test, for `JwtTest`:

```kotlin
@Test
fun `a header or claims that are not JSON are refused`() = runTest {
    val signer = SigningKey.secret(Algorithm.HS256, ByteArray(32) { it.toByte() })
    suspend fun signed(header: String, claims: String): String {
        val text = part(header) + "." + part(claims)
        return text + "." + base64.encode(signer.generator.get().generateSignature(text.encodeToByteArray()))
    }
    val header = """{"alg":"HS256"}"""
    val claims = """{"iss":"joe","exp":1300819380,"http://example.com/is_root":true}"""
    val verifier = joes(signer.verifyingKey)
    assertEquals(Either.Right(joe), verifier.read(signed(header, claims)))

    // RFC 8259, 3: a value is an object, an array, a number, a string, false, null or true.
    assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed("""{"alg":"HS256","note":abc}""", claims)), "a header with a word that is no value")
    assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed(header, """{"iss":"joe","exp":1300819380,"http://example.com/is_root":true,"note":abc}""")), "claims with a word that is no value")
    // RFC 8259, 6: a number has no suffix. My reading: the JVM takes this one, and Wasm and Native may not.
    assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed(header, """{"iss":"joe","exp":1300819380,"nbf":1300818000d,"http://example.com/is_root":true}""")), "a time with a suffix")
}
```
  My reading: the last three assertions fail today with `Either.Right(joe)`.

### 2. A fetch that times out by itself throws out of `verify` as a cancellation

- **Standard.** None. **Libraries.** A failed or timed-out fetch is an error value or a logged failure in all of them;
  none turns it into the caller's cancellation.
- **This code.** `Jwks.kt:66-67` rethrows every `CancellationException`. `withTimeoutOrNull` (`Jwks.kt:64`) only swallows
  *its own* timeout. A `fetch` that the application wrote with its own `withTimeout` (the idiom this project's docs give
  for a client call) throws `TimeoutCancellationException`, which is a `CancellationException`: it leaves `again()`,
  `find()` and `JwtVerifier.verify()` although the calling coroutine is not cancelled. The state is not updated (no
  `asked`), so no `retry` gate applies either, and in the warm state the known keys are not used for that call.
  In a request handler an exception of that type is usually taken for "the request was cancelled", so nothing is answered
  and nothing is logged. `http-jwt`'s own `Jwks(issuer: HttpClient, …)` is not affected as far as I read: the project's
  clients use no `withTimeout` internally.
  Related: `catch (e: Exception)` (`Jwks.kt:68`) does not catch a `Throwable` that is no `Exception`; `Keys.kt:121-131`
  explains that a browser throws exactly such a `JsException`, and `refusedAs` handles it there, but `again()` does not.
- **Verdict.** Differs from all libraries, no standard decides; I count it a defect.
- **Declared?** No. **Confidence.** Inferred from the source and from the contract of `withTimeoutOrNull`; **not run**:

```kotlin
@Test
fun `a fetch that gives up by its own timeout is a read that failed`() = runTest {
    val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
    val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { withTimeout(1.seconds) { awaitCancellation() } }, clock = clock)
    assertTrue(verifier.read(Jwt.sign(joe, key)).leftOrNull() is JwtProblem.KeysUnavailable)
}
```
  (`JwksTest`, with `import kotlinx.coroutines.withTimeout`.) My reading: it fails today with a
  `TimeoutCancellationException` thrown from `read`.

### 3. Before the first document is read, every token is a request to the issuer

- **Standard.** None.
- **Libraries.**
  - jwt-authorizer: after a failed load nothing is asked for `retry_interval` = 10 s
    (`jwt-authorizer/src/jwks/key_store_manager.rs:36-50, 140-152` **[checked]**).
  - keyfunc/jwkset: reads at construction; afterwards one unknown-`kid` refresh per 5 minutes
    (`review_MicahParks_jwkset_v0.11.4/http.go:86-112` **[checked]**).
  - joken_jwks: only its timer fetches; a token never does (`lib/joken_jwks/default_strategy_template.ex:207-233` **[checked]**).
  - jwx/jwkfetch: only the background worker fetches.
  - jwtk is the one that behaves like this code: every caller refetches.
- **This code.** `isStale` is true whenever `read == null` (`Jwks.kt:54`), on purpose (KDoc `Jwks.kt:25-26`, test
  `JwksTest.kt:70-73`). Callers that arrive during one request share its answer (`Jwks.kt:86-91`), so one request is
  under way at a time; but every token that arrives after a failure starts the next one. Consequences while the issuer
  (or the configured URL) is wrong or down at start-up: unauthenticated traffic drives outbound requests one after
  another without pause, and every inbound request waits for one of them, up to `timeout` = 10 s, before its
  `KeysUnavailable`.
- **Verdict.** Differs from all three primary libraries, no standard decides. It is a deliberate trade (first token after
  recovery gets in), and it is the opposite end of the one the coordinator's note asks about ("all requests fail for a
  minute?"): here none fails without asking, at the price above. The middle that libraries take is a short gate
  (jwt-authorizer: 10 s) during which callers get the recorded failure at once.
- **Declared?** In the KDoc; no row in `docs/standards.md`. **Confidence.** Read in source and pinned by a passing test.

### 4. A set whose key has no `kid` is read again every `retry` for tokens that name one

- **Standard.** RFC 7517, 4.5: "Use of this member is OPTIONAL." No rule about refetching.
- **This code.** Two functions disagree about a key without `kid`. `Key.signs` (`Keys.kt:254`) says it can have signed any
  token, and `find` returns it (`Jwks.kt:94`). `State.knows` (`Jwks.kt:44`) says a `kid` is known only when a key carries
  exactly that `kid`. So for a token with `kid` and a JWK without one, `isStale` is true as soon as `retry` has passed
  (`Jwks.kt:56-57`), the caller takes the `withLock` branch (`Jwks.kt:86`) because `knows` is false, and **every caller in
  that minute's first moment waits for a request**, although the keys they need are there. With the issuer down, that is
  a stall of up to `timeout` once a minute for tokens that verify fine afterwards.
- **Libraries.** keyfunc reads by `kid` and refreshes on a miss too (limited to one per 5 min); joken_jwks refuses the
  whole set when a key has no `kid` (`default_strategy_template.ex:287-296` **[checked]**); jwx never matches a JWK without
  `kid` by default.
- **Verdict.** No standard decides; an internal inconsistency that costs requests and latency, not correctness.
- **Declared?** No. **Confidence.** Read in source; **not run**:

```kotlin
@Test
fun `a key without a kid that signs a token with one is not a reason to read the document again`() = runTest {
    val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
    val document = buildJsonObject { putJsonArray("keys") { add(JsonObject(key.jwk!!.filterKeys { it != "kid" })) } }.toString()
    var requests = 0
    val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; document }, clock = clock)
    val token = Jwt.sign(joe, key)
    assertEquals(Either.Right(joe), verifier.read(token))
    repeat(3) {
        clock.instant += 2.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
    }
    assertEquals(1, requests)
}
```
  My reading: `requests` is 4 today.

### 5. Once keys are known, a read that fails is invisible, and a rotated key is "unknown" rather than "unavailable"

- **This code.** With `read != null`, `failure` is stored (`Jwks.kt:64, 69`) and never read again: line 93 raises
  `KeysUnavailable` only when no document was ever read. So: the issuer rotates, the refetch for the new `kid` fails
  (one 503, or one 10 s timeout), and every token of the new key is refused with `JwtProblem.UnknownKey` for the next
  `retry` minute, without another request (`Jwks.kt:56`). An application that answers `UnknownKey` with 401 and
  `KeysUnavailable` with 503 (as `SecuredTest` does for the second) tells those clients their token is bad. Nothing
  reports that refreshes are failing: no callback, no log, no accessor.
  This is the case where the answer to "all requests fail for a minute?" is **yes**: all tokens of a `kid` that is not
  in the last good document, for `retry` after a failed read.
- **Libraries.** keyfunc logs every failed refresh through `slog` (`jwkset v0.11.4/http.go:94-99` **[checked]**) and a
  rotated key waits for its limiter; joken_jwks logs and emits telemetry (`default_strategy_template.ex:258-267`
  **[checked]**); jwt-authorizer returns `JwksRefreshError` to the caller that triggered the failed refresh (500), then
  `InvalidKid` for 10 s (`key_store_manager.rs:91-99` **[checked]**); jwx has an error sink that is a no-op by default.
- **Verdict.** No standard decides. Differs from keyfunc and joken_jwks (observable there); same blind spot as jwx's default.
- **Declared?** No. **Confidence.** Read in source; the `UnknownKey` right after a rotation is pinned by `JwksTest.kt:38-42`
  (there for the gate, not for a failed read).

### 6. One caller per refresh waits for the issuer although it has its key

- **This code.** `Jwks.kt:77-85`: when the keys are older than `refresh` and have the token's `kid`, the first caller
  takes the lock and waits for the request; the others go on with the old keys. With a slow or hung issuer that one
  request waits up to `timeout` (10 s), once per `retry` (1 min), before being verified with the keys it already had.
- **Libraries.** keyfunc (ticker goroutine), joken_jwks (GenServer timer) and jwx (worker pool) refresh in the
  background; no request waits. jwt-authorizer and jwtk are worse than this code: they hold one lock across the HTTP
  request for every caller (`key_store_manager.rs:84-86` **[checked]**).
- **Verdict.** Differs from Go and Elixir, better than Rust; no standard decides. It is the price of having no
  background scope, which the project has ruled out; stated as a fact, not as a proposal.
- **Declared?** In the KDoc (`Jwks.kt:29-30`). **Confidence.** Read in source.

### 7. `http-jwt`: what the document's response must look like

No standard binds a client here: RFC 7517, 8.5.1 only registers `application/jwk-set+json`; RFC 8414, 2 and OIDC
Discovery, 3 say what `jwks_uri` is, not how its response is typed.

| Aspect | This code | Rust | Go | Elixir |
|---|---|---|---|---|
| `Content-Type` | Must be `application/json` or `application/jwk-set+json` when present; absent is accepted (`http-jwt/src/Jwks.kt:39-40`, `http/src/Format.kt:77-86`; test `JwksOverHttpTest.kt:55`) | not looked at | not looked at (keyfunc, jwx) | Only those two types are decoded (`lib/joken_jwks/http_fetcher.ex:69` **[checked]**); what happens to another type is inferred: the body stays text and the fetch fails |
| Status | exactly 200 | any that is not 4xx/5xx (`key_store_manager.rs:163` **[checked]**) | exactly 200 (`jwkset v0.11.4/storage.go:266` **[checked]**) | exactly 200 (`http_fetcher.ex:39` **[checked]**) |
| Size | 256 kB (`http-jwt/src/Jwks.kt:22`) | none | none in jwkset v0.11.4 (HEAD: 1 MiB); jwx 10 MB | none |
| Redirects | not followed by the Netty and fetch clients, so a 301 is "undeclared status 301" | followed (reqwest default; inferred) | followed (net/http default; inferred); jwx 5 hops, no https to http | not followed |

- **Verdict.** `Content-Type`: stricter than Rust and Go, same as Elixir, no standard decides. A JWKS served from object
  storage as `binary/octet-stream` or `text/plain` cannot be read with `Jwks(issuer: HttpClient)`; the way out is the
  `Jwks { … }` overload. I did not check live issuers (outside requests were limited to clones and specifications).
  Redirects: differs from Rust and Go. The size limit is a strictness without a standard, with a comment that gives the
  measurement behind it; RFC 7518, 8.6 and common sense support a limit, and jwx and jwkset HEAD have one.
- **Declared?** No row. **Confidence.** Read in source and pinned by `JwksOverHttpTest`; redirect behaviour of the
  engines is from reading `http-fetch`/`http-netty` earlier, **not run**.
- **Scheme.** RFC 8414, 2 and OIDC Discovery, 3: "This URL MUST use the https scheme". That binds the issuer's metadata;
  this code takes an `HttpClient` and never sees a scheme, and none of the libraries enforces https for a configured URL
  either (jwx only for `jku` and for redirects). Conforms by not deciding; undocumented.
- **Default path.** `.well-known/jwks.json` is a convention: the IANA well-known URI registry (fetched 2026-12-22) has
  `openid-configuration` and `oauth-authorization-server` and no `jwks.json`. There is no discovery here (jwt-authorizer
  has it; keyfunc, jwx and joken_jwks do not).

### 8. A token whose `iat` is in the future is refused

- **Standard.** RFC 7519, 4.1.6: `iat` "identifies the time at which the JWT was issued. This claim can be used to
  determine the age of the JWT." No rule to refuse; RFC 8725 has none either.
- **Libraries.** jsonwebtoken: never checks `iat` (`src/validation.rs:281-292` **[checked]**, only `exp` and `nbf`).
  golang-jwt: only with `WithIssuedAt()` (`validator.go:125-130` **[checked]**). Joken: `iat` is generated, never
  validated (`lib/joken/config.ex:277-278` **[checked]**). jwx is the exception: it refuses a future `iat` by default
  (`jwt/validate.go:209-212`).
- **This code.** `Jwt.kt:153`, always on, with `leeway`; no switch.
- **Verdict.** Stricter than any standard and than the three primary libraries; jwx does the same. Under the project's
  own rule ("refuse beyond the platform only with an RFC or a real defect") it needs a justification or a place in
  "Departures".
- **Declared?** No. **Confidence.** Read in source; pinned by `JwtTest` "a token issued in the future is refused".

### 9. One RSA key can verify two algorithms when the caller asks for it

- **Standard.** RFC 8725, 3.1: "each key MUST be used with exactly one algorithm, and this MUST be checked when the
  cryptographic operation is performed." RFC 9864, 7 repeats it for keys.
- **This code.** The default conforms and is stricter than every library: an RSA JWK without `alg` verifies RS256 only
  (`Keys.kt:197`, `274`). But `rsa` is a set: `Key.jwk(key, rsa = setOf(RS256, PS256))` or `Jwks(rsa = …)` makes one key
  verify whichever of them the token names, and a test asserts it.
- **Libraries.** All three are looser by default. jsonwebtoken: one key, any algorithm of its family that the caller
  listed (`src/decoding.rs:361-369` **[checked]**). keyfunc: a JWK without `alg` verifies whatever the token says
  (`keyfunc.go:248-250` **[checked]**). joken_jwks: refuses a set whose key has no `alg` unless `explicit_alg` gives one
  (`default_strategy_template.ex:316-323` **[checked]**), which is the one strict reading. jwx: a JWK without `alg` is
  skipped unless `WithInferAlgorithmFromKey`.
- **Verdict.** Conforms by default; the option, used with more than one algorithm, departs from a MUST of the BCP.
- **Declared?** No: row 109 covers the verifier's `algorithms`, not the key's. **Confidence.** Read in source.

### 10. A symmetric key in a fetched key set is believed

- **Standard.** None says a client must drop `oct` keys from a set. RFC 7517, 9.2 warns that non-public keys in a JWK
  Set need protection, which is about the publisher.
- **This code.** `Key.jwks` keeps an `oct` JWK that says `alg: HS*` and is long enough (`Keys.kt:213-221, 280-284`), also
  when the document came over HTTP. Whoever can read that document can then sign tokens. A public member list is applied
  for the other key types (`Keys.kt:222`), so private RSA/EC members never reach the platform as a verification key,
  which is right.
- **Libraries.** jwkset v0.11.4 keeps them too; jwkset HEAD and jwx's `WithPublicKeysOnly(true)` (opt-in) drop them;
  joken_jwks builds an HS signer from one (inferred); jwt-authorizer has `oct` and `OKP` swapped in its table
  (`jwks/mod.rs:50-51`), a bug of its own.
- **Verdict.** Same as keyfunc's pinned jwkset; no standard decides. It is an issuer's mistake that this code would not
  contain. **Declared?** No. **Confidence.** Inferred from reading `described` and `jwks`; **not run** (test: a document
  `{"keys":[{"kty":"oct","alg":"HS256","kid":"s","k":"<32 bytes>"}]}` given to `Jwks { … }`, and a token signed with
  `SigningKey.secret(Algorithm.HS256, thoseBytes, "s")`; my reading: `Either.Right`).

### 11. A secret as a JWK must say its `alg`, and `SigningKey.jwk` ignores `algorithm` for it

- **Standard.** RFC 7518, 6.4: for `oct`, "alg" is not required; RFC 7517, 4.4: "Use of this member is OPTIONAL."
- **This code.** `Keys.kt:213` refuses an `oct` JWK without `alg`. `SigningKey.jwk(octJwk, Algorithm.HS256)`
  (`Keys.kt:333-341`) passes its `algorithm` only into the RSA choice, so the same refusal comes although the caller
  named the algorithm. The RFC 7515 A.1 key itself has no `alg`; `JwtTest.kt:45` goes around it by taking `k` out by hand.
- **Libraries.** jsonwebtoken, jwx and erlang-jose read an `oct` JWK without `alg`.
- **Verdict.** Stricter than any standard or library, for the signing path; for a *fetched* set it is a sensible
  consequence of finding 9's rule. **Declared?** No. **Confidence.** Read in source; **not run** (test:
  `SigningKey.jwk(Rfc7515.A1_KEY, Algorithm.HS256)`; my reading: `IllegalArgumentException` "a secret says its algorithm").

### 12. `EdDSA` is what is written; RFC 9864 deprecates it

- **Standard.** RFC 9864, 4.1.2 marks "EdDSA" Deprecated; 4.4: a deprecated identifier's replacement "SHOULD be utilized
  in new deployments".
- **This code.** Reads both (`Keys.kt:33`). Writes `alg: "EdDSA"` in a token (`Jwt.kt:224`) and in a published JWK
  (`Keys.kt:368`). A refusal names `EdDSA` for a token that said `Ed25519` (`Jwt.kt:84, 92`).
- **Libraries.** jsonwebtoken and golang-jwt know only "EdDSA" (`src/algorithms.rs:90`, `ed25519.go:31` **[checked]**),
  so writing "Ed25519" would break them; erlang-jose and jwx know both.
- **Verdict.** Departs from a SHOULD, for interoperability that the two main libraries still need. A departure worth
  declaring rather than changing. **Declared?** No: RFC 9864 is cited in `Keys.kt:32` and has no row. **Confidence.** Read.

### 13. `none` is not implemented

- **Standard.** RFC 7519, 8: "only HMAC SHA-256 ("HS256") and "none" MUST be implemented by conforming JWT
  implementations." Against it: RFC 7518, 3.1 lists `none` as "Optional"; 3.6: "Implementations MUST NOT accept Unsecured
  JWSs by default"; RFC 8725, 3.2: "JWT libraries SHOULD NOT consume JWTs using "none" unless explicitly requested".
- **This code.** `Algorithm` has no `none` (`Keys.kt:29-30`); such a token is `AlgorithmNotAllowed`.
- **Libraries.** jsonwebtoken has no `none`; jwx never verifies it; golang-jwt has it behind
  `UnsafeAllowNoneSignatureType` (`none.go:28-41`); erlang-jose behind `unsecured_signing`.
- **Verdict.** Departs from the letter of RFC 7519, 8, as jsonwebtoken does and as the BCP prefers. **Declared?** No; it
  belongs in "Departures". **Confidence.** Read.

### 14. Keys that are known are trusted for as long as the issuer cannot be read

- **This code.** No bound: after a failed refresh the old keys stay (`Jwks.kt:64, 69`), retried every `retry`. A key the
  issuer withdrew because it leaked stays trusted while the issuer's endpoint is unreachable from here.
- **Libraries.** The same in keyfunc, jwt-authorizer, joken_jwks and jwx. Only jwtk stops (errors after `cache_duration`).
- **Verdict.** Same as the primary libraries; no standard decides. **Declared?** KDoc only. **Confidence.** Read; pinned
  by `JwksTest.kt:78-92`.

### 15. HTTP caching headers are not read

- **Standard.** RFC 9111, 1: "Any client or server MAY use a cache". OIDC Core, 10.2.1 asks the *issuer* to send
  `Cache-Control: max-age` ("SHOULD"). A client has no duty.
- **This code.** Fixed `refresh` = 1 h; `fetch` returns text, so no header can reach `Jwks`.
- **Libraries.** Not read by jwt-authorizer, jwtk, jwkset v0.11.4, joken_jwks. Read by jwkset HEAD (max-age minus Age,
  floor 1 min) and by jwx/httprc (max-age, else Expires, clamped to 15 min .. 30 days; `httprc/resource.go:281-319`).
- **Verdict.** Same as the three primary libraries at the versions they ship. **Declared?** No. **Confidence.** Read.

### 16. A token without `kid` is tried against every key; a new key without `kid` is found only after `refresh`

- **Standard.** RFC 7515, 4.1.4: `kid` is OPTIONAL. OIDC Core, 10.1: "If there are multiple keys in the referenced JWK
  Set document, a kid value MUST be provided in the JOSE Header" (binds the issuer).
- **This code.** `Key.signs` (`Keys.kt:254`): every key is a candidate; each one that has the token's algorithm is tried
  (`Jwt.kt:91-94`). `knows(null)` is true for any non-empty set (`Jwks.kt:44`), so a rotation by an issuer that uses no
  `kid` is seen only when the document is `refresh` old: up to an hour of `BadSignature`.
- **Libraries.** keyfunc tries all keys (`keyfunc.go:235-237, 277-296` **[checked]**); jwt-authorizer takes the first key
  of the algorithm (`key_store_manager.rs:101-104`); joken_jwks and jwx (default) and jwtk (default) refuse a token
  without `kid`.
- **Verdict.** No standard decides; same as keyfunc. **Declared?** KDoc of `KeySource.find`. **Confidence.** Read.

### 17. Claims: small things, none against a MUST

- `exp`, `nbf`, `iat` that are JSON `null` count as absent (`Jwt.kt:145`); a string is `Malformed`, which is what
  RFC 7519, 4.1.4 asks ("MUST be a number"). jwx accepts strings by default; golang-jwt and Joken refuse.
- `aud` array elements that are not strings are dropped, not refused (`Jwt.kt:163`); jwx refuses the token. With a
  verifier that names an audience and a token without `aud`: refused here, in golang-jwt (`validator.go:130-135`
  **[checked]**) and in jwx; accepted by jsonwebtoken unless `aud` is made required (`validation.rs:326-352` **[checked]**).
- A fraction is kept to the millisecond (`Jwt.kt:147`); golang-jwt truncates, jsonwebtoken rounds. Conforms to RFC 7519, 2.
- `iss` is checked only when the verifier names issuers (`Jwt.kt:154`). RFC 8725, 3.8 puts a MUST on the *application*
  ("the application MUST validate that the cryptographic keys … belong to the issuer"); all libraries leave it opt-in
  too. Worth a sentence in the KDoc: `exp` and `aud` are strict by default and `iss` is not.
- `typ` is checked only when `type` is given (`Jwt.kt:136`); the same everywhere. `mediaType()` (`Jwt.kt:111`) lowercases
  the whole value; fine for the comparison it is used in.
- `token.split('.')` (`Jwt.kt:75`) allocates one string per period before the count is checked. golang-jwt changed
  exactly this (`parser.go:205-230` **[checked]**, "malicious input could contain additional delimiters"). Bounded by
  whatever limits the header size; no token size limit here or in any library.
- A JWK's RSA exponent and an EC point's being on its curve are left to the platform (`Keys.kt:196, 201-204` check
  presence and length). jwx checks both at parse. See section 5.

### 18. Default strictness compared (no finding; for the record)

| | This code | jsonwebtoken | golang-jwt | Joken | jwx |
|---|---|---|---|---|---|
| `exp` required | yes (declared departure) | yes | no | generated config validates it | no |
| leeway | 30 s | 60 s | 0 | 0 | 0 |
| `nbf` checked | yes | no (opt-in) | yes | yes | yes |
| future `iat` refused | yes | never | opt-in | never | yes |
| token has `aud`, verifier names none | refused | refused (`validation.rs:334-339` **[checked]**) | accepted | default config wants `"Joken"` | accepted |
| verifier must name algorithms | no (keys say) | yes (`decoding.rs:357-359` **[checked]**) | no | signer has one | key or `alg` says |

### 19. Where this code is stricter than the libraries and an RFC is behind it (conforms; mostly undocumented)

Each of these refuses what at least one reference library accepts, and each has a sentence to cite. Rows exist only for
the first two and for `crit`.

- HMAC secret at least as long as the hash: RFC 7518, 3.2 "A key of the same size as the hash output … or larger MUST be
  used". None of the libraries enforces it (jsonwebtoken, jwx, golang-jwt: only empty is refused; `hmac.go:58-81`).
  `Keys.kt:167-170, 219`. Declared (row 107).
- RSA 2048 bits or more: RFC 7518, 3.3 and 3.5 "A key of size 2048 bits or larger MUST be used". golang-jwt and
  erlang-jose have no check. `Keys.kt:194`. Declared (row 107).
- RSA at most 16384 bits: RFC 7518, 8.6 "Implementations should set and enforce upper limits on the key sizes they
  accept." The code comment cites the JDK, not the RFC (`Keys.kt:79-80`). **Undeclared.**
- `crit` refused: RFC 7515, 4.1.11. golang-jwt and erlang-jose **ignore** `crit`, which the RFC calls invalid;
  jsonwebtoken 12 refuses (`src/header.rs:267-282` **[checked]**). `Jwt.kt:86`. Declared (row 102). Note: an *empty* or
  non-array `crit` is refused too, which the RFC allows ("Producers MUST NOT use the empty list "[]" as the "crit"
  value. Recipients MAY consider the JWS to be invalid … if any other constraints on its use are violated").
- base64url without padding, without foreign characters, with zero trailing bits: RFC 7515, 2 and 5.2 step 2; RFC 4648,
  3.5. golang-jwt accepts non-zero trailing bits unless `WithStrictDecoding` (`parser.go:233-254` **[checked]**);
  erlang-jose accepts padding; jwx accepts four alphabets on its key-set path. `Keys.kt:71`. **Undeclared.**
- ECDSA signature exactly 2 x coordinate size, and ES256 only with P-256 and so on: RFC 7518, 3.4 ("MUST be a 64-octet
  sequence"). jwx binds curve and algorithm only with `WithStrictECDSA`. `Keys.kt:114, 199-205`. **Undeclared.**
- EC coordinates of the full size: RFC 7518, 6.2.1.2 ("MUST be the full size of a coordinate"). `Keys.kt:201-204`. **Undeclared.**
- HMAC compared in constant time: RFC 7518, 3.2 "The comparison of the computed HMAC value to the JWS Signature value
  MUST be done in a constant-time manner to thwart timing attacks." `Keys.kt:136-149`, with the reason the platform's own
  verifier is not used. **Undeclared.**
- PSS salt as long as the hash: RFC 7518, 3.5. cryptography-kotlin's default
  (`review_cryptography-kotlin_0.6.0/…/algorithms/RSA.kt:250-259`); golang-jwt verifies with `PSSSaltLengthAuto`
  (`rsa_pss.go:98-103` **[checked]** for the option plumbing). `Keys.kt:151`. **Undeclared.**
- Not UTF-8 refused: RFC 7519, 7.2; RFC 8725, 3.7. Declared (row 110).
- Duplicate member names: the last one wins, in the header, in the claims and in a JWK
  (`JsonTreeReader.kt:36`), which is the second of the two options RFC 7515, 4 allows ("or use a JSON parser that returns
  only the lexically last duplicate member name"). jwx and jsonwebtoken refuse instead. **Undeclared.**
- A JWK of no use is left out and the others are kept: RFC 7517, 5 ("SHOULD ignore JWKs … that use "kty" values that are
  not understood by them, that are missing required members, or for which values are out of the supported ranges").
  joken_jwks fails the whole set for a key without `kid` or `alg`; jwkset fails it for a malformed key. Declared (row 108).
- Algorithm from the key, never from the token alone, and the verifier's allow-list before the key lookup: RFC 8725, 3.1.
  Declared (row 109).

---

## 3. The remote key set, behaviour by behaviour

Rust = jwt-authorizer 0.15.0 (jwtk 0.5.0 where it differs). Go = keyfunc v3.9.2 with jwkset v0.11.4 (jwx v4 with
jwkfetch where it differs). Elixir = joken_jwks 1.8.0. Defaults throughout.

| Behaviour | Rust | Go | Elixir | This code |
|---|---|---|---|---|
| First read | Lazy, at the first token. | At construction, blocking, 1 min timeout. jwx: at `Register`, blocking until the first success. | Asynchronous: the first poll is 60 s after start, unless `first_fetch_sync`. | Lazy, at the first token (`Jwks.kt:54`). |
| First read fails | The caller gets `JwksRefreshError` (500); for the next 10 s others get `InvalidKid` (401) without asking. jwtk: every caller asks again. | Logged, storage stays empty, start-up goes on (`NoErrorReturnFirstHTTPReq`). jwx: `Register` returns "not ready" and retries in the background. | `:no_signers_fetched` for every token until a poll succeeds. | `KeysUnavailable`; the next token asks again at once; callers during one request share its answer (finding 3). |
| Refresh by age | Not by default (`KeyNotFound` strategy); `Interval` strategy: 600 s. jwtk: 300 s. | Background ticker, 1 h. jwx: background, from headers, 15 min floor. | None: a poll every 60 s fetches only when a token missed its `kid` or the last fetch failed. | After 1 h, driven by a request (`Jwks.kt:57`). |
| HTTP caching headers | No. | No (jwkset HEAD: `max-age` minus `Age`). jwx: `max-age`, else `Expires`. No conditional requests anywhere. | No. | No (finding 15). |
| Unknown `kid` (rotation) | Refetch, with `?kid=…` added to the URL, only when the last load is older than 600 s. jwtk: cooldown 30 s. | Refetch; limiter of one per 5 min; the caller waits for the limiter up to 1 min or fails at once. jwx: no refetch; fails until the next background refresh. | That request fails `:kid_does_not_match`; the refetch is at the next 60 s poll. | Refetch at once, at most once per `retry` (1 min); the caller waits for it (`Jwks.kt:56-57, 86-91`). |
| Made-up `kid`s | At most one request per 600 s. | At most one per 5 min. | At most one per 60 s. | At most one per 1 min once keys are known; **no limit before the first document** (finding 3). |
| Retry after a failed read | Fixed 10 s. jwtk: none. | None until the next tick or unknown-`kid` refresh (jwkset HEAD: backoff from 10 s). jwx: 15 min, no backoff. | Tesla retries 10 x 500 ms inside one fetch, then the next 60 s poll. | Keys known: after 1 min. No keys: the next token. |
| Timeout of one read | None set (reqwest default; a new client per refresh). | 1 min. jwx: 30 s total. | The adapter's defaults. | 10 s (`withTimeoutOrNull`), `INFINITE` allowed; a timeout inside `fetch` escapes (finding 2). |
| Concurrent callers | One mutex held across the HTTP request: everybody waits. | No lock across the request and no shared pending request; ticker and unknown-`kid` refresh can overlap; callers with a known `kid` never wait. | Reads never wait (ETS); one fetch at a time in the GenServer. | One request at a time; waiters share its answer; callers with a known `kid` do not wait, but for the one that refreshes (finding 6) and for the `kid`-less case (finding 4). |
| Keys while the issuer is down | Kept without bound. jwtk: errors after `cache_duration`. | Kept without bound. | Kept without bound. | Kept without bound, retried every minute (finding 14). |
| A read that succeeds with no usable key | An error; the old keys stay. | Replaces: the set is empty. | Replaces, logs "NO VALID SIGNERS FOUND!". | Replaces: every token is `UnknownKey` (`JwksTest.kt:100-101`). |
| Key removed by the issuer | Gone at the next successful refresh, which by default only an unknown `kid` causes. | Gone at the next refresh (1 h at most). | Gone at the next successful fetch, which only an unknown `kid` causes. | Gone at the next refresh (1 h at most); pinned by `JwksTest.kt:54-59`. |
| Failed refresh visible? | Returned to the triggering caller; `tracing` warnings. | `slog` error per failure. jwx: silent by default. | Logger and telemetry. | No, once keys are known (finding 5). |
| Token without `kid` | First key of the algorithm. jwtk: refused. | All keys tried. jwx: refused. | Refused. | All keys tried (finding 16). |
| Status, media type, size, redirects | Not 4xx/5xx; type not checked; no limit; redirects followed. | 200; type not checked; no limit (jwx 10 MB); redirects followed. | 200; JSON types only; no limit; no redirects. | 200; JSON types only when said; 256 kB; no redirects on Netty and fetch (finding 7). |
| Scheme, discovery | No https rule; discovery supported, `jwks_uri` taken without comparing the issuer. | No https rule (jwx: for redirects and `jku`); no discovery. | No https rule; no discovery. | The `HttpClient` decides; no discovery. |

Footnote, the Java `JwkProvider` the coordinator's notes name (`auth0_jwks-rsa-java` at `bbd22a0bde98`, read by me:
`UrlJwkProvider.java:176-205`, `GuavaCachedJwkProvider.java`, `RateLimitedJwkProvider.java`, `JwkProviderBuilder.java:36-44`).
First read lazy. A failed read is an exception and is **not** remembered: the next request asks again, until a bucket of
10 requests is empty, which refills by one per minute; then `RateLimitReachedException`. An unknown `kid` fetches the whole
set again under `synchronized`, so callers queue and each does its own request (no shared answer). A known `kid` is cached
10 h; the set itself is never refreshed by age, only by an unknown `kid`. No timeout unless configured. So its answer to
"all requests fail for a minute?" is: no, ten of them ask again first.

---

## 4. `docs/standards.md`: claims I could not confirm, or found wrong

Confirmed as written: rows 102 (`crit`), 103 (`typ` and `application/`), 104 (fraction of a second), 105 (audience), 107
(sizes), 108 (unusable key left out), 109 (verifier's algorithms), 110 (UTF-8), and the departure on `exp`.

1. **Row 106, "An access token says `typ: at+jwt` and has `exp` | RFC 9068, 2.1 and 2.2", is not a behaviour of the
   code.** Nothing in `kmp-jwt` knows what an access token is: `typ` is checked only when the caller passes
   `type = "at+jwt"` (`Jwt.kt:136`), and `exp` is required for every token by the departure below it. The sections are
   the issuer's side; what a verifier must do is RFC 9068, 4: "The resource server MUST verify that the "typ" header
   value is "at+jwt" or "application/at+jwt" and reject tokens carrying any other value", and 2.2 makes `iss`, `exp`,
   `aud`, `sub`, `client_id`, `iat` and `jti` REQUIRED, of which the code can require only `exp`. As a row it reads as
   "we enforce RFC 9068", and the code enforces it only as far as the caller configures `type`, `issuers` and `audiences`.
2. **Row 110 cites RFC 7519, 7.2 steps 4 and 10 for UTF-8 and the same sentence is not met for JSON validity** (finding 1).
3. **Row 107 cites RFC 8037 for "the algorithms"**; RFC 9864 is what the code cites for `Ed25519` (`Keys.kt:32`) and has no row.
4. **No row at all for the remote key set** (`kmp-jwt/src/Jwks.kt`, `http-jwt/src/Jwks.kt`): OIDC Core, 10.1.1 ("The
   verifier knows to go back to the jwks_uri location to re-retrieve the keys when it sees an unfamiliar kid value") is
   the one standard sentence the unknown-`kid` refetch implements, and RFC 7517, 8.5.1 is cited in `http-jwt/src/Jwks.kt:38`.
5. **Missing from "Departures"**: a future `iat` is refused (finding 8); `none` is not implemented against RFC 7519, 8
   (finding 13); `EdDSA` is written although RFC 9864 deprecates it (finding 12); an `oct` JWK needs `alg` (finding 11).
6. **Conforming behaviours with an RFC sentence and no row** (finding 19): RSA upper limit, base64url strictness, ECDSA
   size and curve binding, EC coordinate size, constant-time HMAC, PSS salt, last duplicate name wins, `kid` must be a
   string (RFC 7515, 4.1.4), `aud` as a string or an array (RFC 7519, 4.1.3), `nbf` and leeway (RFC 7519, 4.1.5).

---

## 5. What I did not get to

- **No run of any proposed test.** Findings 1, 2, 4, 10 and 11 are readings; the tests above settle them.
- **Platforms other than the JVM**: tests ran on the JVM only (the brief allowed no more). The platform divergence in
  finding 1 (`1300819380d`) is from memory of the Kotlin stdlib, not from its source.
- **Whether each cryptography provider checks that an EC point is on its curve and that an RSA exponent is sane.** This
  code checks length and presence only and passes the JWK on. I read cryptography-kotlin only for the PSS salt.
- **Live issuers**: which `Content-Type`, status and redirects real issuers answer with (finding 7) was not measured.
- **Redirect behaviour of this project's engines** was read in `http-fetch` and `http-netty`, not run, and `http-java`'s
  was not read.
- **jwt-authorizer is stale** (2024-09) and pins `jsonwebtoken` 9.3; Rust has no single current JWKS client, so the Rust
  column is weaker evidence than the Go and Elixir ones.
- **Fork citations not marked [checked]** were not re-opened by me: among them erlang-jose's base64url and EC checks,
  golang-jwt's `hmac.go`, `none.go`, `types.go`, jwtk, and all of jwx.
- **Wasm specifics of `again()`**: that a `JsException` from a user's `fetch` escapes `catch (e: Exception)` is inferred
  from the comment at `Keys.kt:121-122`, not run.
- **Parameter validation** of `refresh`, `retry`, `timeout` (zero, negative) was not examined.

---

## 6. Against `issues/26-jwt-without-http.md` and `issues/8-jwt-hardening.md`

Both were opened once, after sections 1 to 5 were written; nothing above was changed afterwards.

### Each finding: recorded there, or new

| # | Finding | |
|---|---|---|
| 1 | JSON that is not JSON is accepted | **New.** [Issue 26](https://github.com/nomisRev/Okapi/issues/26) quotes the same sentence, repairs it for UTF-8 and calls the row repaired. |
| 2 | A fetch's own timeout escapes as a cancellation; `catch (e: Exception)` in `again()` | **New.** [Issue 8](https://github.com/nomisRev/Okapi/issues/8), built 3, records the `JsException` hazard and its fix in `Keys.kt`; `Jwks.kt:68` did not get it. |
| 3 | Cold start: every token is a request | **Already recorded** ([issue 26](https://github.com/nomisRev/Okapi/issues/26), the last table of "Lazy after all", and "Still open" 1: "today nothing stops them"). New data: what the three ecosystems do instead. |
| 4 | A `kid`-less key is refetched every `retry` | **New.** |
| 5 | A failed read is invisible once keys are known; a rotated key is `UnknownKey` for a minute | **New.** [Issue 26](https://github.com/nomisRev/Okapi/issues/26) wants "The answer stays a 401" for made-up `kid`s; it does not consider a real new key whose read failed. |
| 6 | One caller per refresh waits | **Already recorded** ([issue 8](https://github.com/nomisRev/Okapi/issues/8), fix 1: "the first caller pays"; [issue 26](https://github.com/nomisRev/Okapi/issues/26), "What a later read does"). |
| 7 | `http-jwt`: media type, status, size, redirects, scheme, default path | Default path, discovery and https: **already recorded** ([issue 26](https://github.com/nomisRev/Okapi/issues/26), with four live issuers answering 404 or 403 at the default path). `Content-Type` and redirects against the libraries: **new**. |
| 8 | Future `iat` refused | **Already recorded as Simon's decision** ([issue 8](https://github.com/nomisRev/Okapi/issues/8): "iat in future needs to be refused", with go-jose, jwx and java-jwt as precedent). New: it is not in "Departures", and jsonwebtoken, golang-jwt (default) and Joken do not refuse. |
| 9 | One RSA key, two algorithms on request | **Already recorded** ([issue 26](https://github.com/nomisRev/Okapi/issues/26), RFC table and "Still open" 3). |
| 10 | An `oct` key of a fetched set is believed | **New.** |
| 11 | An `oct` JWK must say `alg`; `SigningKey.jwk` ignores `algorithm` for it | **New.** |
| 12 | `EdDSA` is written | **Already recorded** ([issue 26](https://github.com/nomisRev/Okapi/issues/26), RFC table). New: no row in `docs/standards.md`. |
| 13 | `none` against RFC 7519, 8 | The refusal is recorded; **the sentence that says `none` MUST be implemented is new**. |
| 14 | No bound on how long old keys are trusted | The behaviour is recorded; **the missing bound is not discussed**. |
| 15 | HTTP caching headers | **New.** |
| 16 | Token without `kid`; rotation without `kid` | **New.** |
| 17 | Small things in claims; key validation left to the platform | **New**, but for the signature probes of [issue 8](https://github.com/nomisRev/Okapi/issues/8), 5. |
| Section 4 | `docs/standards.md` row 106 on RFC 9068 | [Issue 26](https://github.com/nomisRev/Okapi/issues/26) states it correctly ("when asked", "nothing asks for all of them at once"); **that the row in `docs/standards.md` overstates is new**. |

### What those documents state that my reading contradicts or qualifies

1. **[Issue 8](https://github.com/nomisRev/Okapi/issues/8), "No library refuses a token without `exp` by default."** `jsonwebtoken` does: `exp` is in its required claims
   by default (`review_Keats_jsonwebtoken/src/validation.rs:119-121` **[checked]**). True of the libraries that issue read;
   not true as a general sentence, and it is precedent for the declared departure.
2. **[Issue 8](https://github.com/nomisRev/Okapi/issues/8) and [issue 26](https://github.com/nomisRev/Okapi/issues/26) list `aud` without an audience as "accepted" by every other library.** `jsonwebtoken` refuses it,
   quoting the same RFC sentence (`src/validation.rs:326-339` **[checked]**). Again precedent for the choice made here.
3. **[Issue 26](https://github.com/nomisRev/Okapi/issues/26), "`retry` is left for a `kid` that is not known and for old keys that cannot be read again, where there are
   keys to go on with."** For a `kid` that is not known there is no key to go on with: after a rotation and one failed
   read, the tokens of the new key are refused for the whole `retry`, as `UnknownKey` (finding 5). So the answer to
   "all requests fail for a minute?" was changed for the cold start and still stands for this case.
4. **[Issue 26](https://github.com/nomisRev/Okapi/issues/26), RFC table, first row: "Repaired".** The sentence quoted there asks for "a completely valid JSON object";
   the UTF-8 half is repaired and the JSON half is not met (finding 1).
5. **[Issue 26](https://github.com/nomisRev/Okapi/issues/26), "`EdDSA` is written, which every verifier knows today."** Holds for the four I read (jsonwebtoken and
   golang-jwt know only `EdDSA`; erlang-jose and jwx both). It contradicts the same document's library table, which says
   Touchlab's kjwt reads only `Ed25519`. I did not read that library.
6. **[Issue 26](https://github.com/nomisRev/Okapi/issues/26), "Go, `jwkset` (under `keyfunc`) … `RequireFirstFetch` fails the start."** `RequireFirstFetch` exists only in
   the redesigned client of jwkset HEAD (`review_MicahParks_jwkset/jwksclient/client.go`); keyfunc v3.9.2 pins jwkset
   v0.11.4, where the option is `NoErrorReturnFirstHTTPReq` and keyfunc's default sets it, so the start goes on
   (`review_MicahParks_jwkset_v0.11.4/http.go:98-103`, `storage.go:192-193, 326` **[checked]**).
7. Everything those documents say about `JwkProvider` agrees with what I read at `bbd22a0bde98` (they read 0.24.3), and
   their quotations of RFC 7519, 8725, 9864, 8414 and OIDC Core match the texts.

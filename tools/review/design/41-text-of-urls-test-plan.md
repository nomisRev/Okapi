# 41. A test plan for the text of URLs, origins and headers

**Status (2026-12-23): built.** Every step of the order below is done. The WPT and RFC tables ([`WptTest`](../../../http/test/WptTest.kt),
[`RfcTextTest`](../../../http/test/RfcTextTest.kt)), laws on generated input ([issue 42](42-properties-fuzzing-mutation.md)), other readers
([`OthersTest`](../../../http/test@jvm/OthersTest.kt)), the same bytes through every engine
([`BytesContract`](../../../engines/http-engine-tests/src/BytesContract.kt)) and PIT. Every choice at the end is decided. The inventory below was made by reading every `src` folder.

Every request that reaches a server goes through a few functions that read text: `requestOrNull`, `unescaped` and
`originOrNull`. Every client call goes through `target()`/`escaped`. Today they are tested through about 40 hand-picked
examples (`EngineTest`, `PathTest`, `NettyServerTest`) and the round trip of the engine contracts. The goal is that each is
checked against an oracle that we did not write, that none throws on any input, and that every engine reads the same bytes
into the same `Request`.

## What is under test

| Area | Functions | Tested today |
|---|---|---|
| Percent-encoding | `escaped`, `unescaped`, `hex` (http/src/Engine.kt:77-136) | through `target()` and `requestOrNull` only; no `%00`, control characters, raw non-ASCII, lone surrogates |
| Request target | `requestOrNull`, `Request.target()` (Engine.kt:138-180) | ~25 examples; no `#`, raw space, `//x`, absolute form with odd authorities |
| Paths | `words`, `Path.match`/`matches`, `render`, `template` (Path.kt) | examples; capture names and literal words are never validated |
| Origins | `Origin`, `validHost`, `originOrNull` (Message.kt:106-180), `Scheme.of`, `Port.valid` | ~12 cases; brackets are not checked against the grammar of IPv6 |
| Header text | `members`, `normalise` (MediaType.kt), `preferred`/`weight` (Format.kt), `Authorization` reading, `Basic.read` | examples |
| Engines | Netty's `Host`, Node's own absolute-form regex (engines/http-fetch/src/Servers.kt:56-69), Deno and Workers through WHATWG `URL`, the three clients that build `origin + target()` (Java, OkHttp, fetch) | the engine contracts, from our own client only |

Duplicated jobs found: the absolute form is parsed twice (`requestOrNull` and the Node regex); comma lists are split by
`members` and by a plain `split(',')` in `cors` (Cors.kt:96, 132); a range of `Accept` by a plain `split(';')` (Format.kt:37);
IPv6 brackets in `Origin.authority` and `Connection.toString`; the framing headers in `http.framing`, and in private, differing
sets in http-java (Java.kt:133) and http-okhttp (OkHttp.kt:292). The form codec was an experiment then, and is `http/src/Form.kt` now.

## Layer 1: oracles we did not write

Test tables from the standards' own suites, turned into Kotlin test data by a script and checked in, so that they run on JVM,
Wasm and macOS alike (Wasm and native have no test resources that we read today).

- **WHATWG URL, web-platform-tests**: `url/resources/urltestdata.json` (parsing, ~900 cases), `percent-encoding.json`,
  `url/urlencoded-parser.any.js` (the query and form rules), `toascii.json` (hosts). BSD-3 licence. We do not implement the URL
  standard, so each case is either expected to agree, or listed as a difference with its reason (a URL with a fragment, a
  relative reference, a `\`, which a request target never is).
- **RFC 3986**: the grammar of section 3 as a generator of valid and invalid strings for `pchar`, `query`, `authority`,
  `IPv6address` and `port`; the comparison rules of 6.2.2 and 6.2.3 (case of the scheme and host, `%7e` is `~`, the default
  port) for `Origin` equality.
- **RFC 9112, 3.2**: the four forms of a request target, each with valid and invalid examples.
- **RFC 9110**: `token`, `#rule` lists (5.6.1, with its own examples of empty elements), quoted strings (5.6.4), `qvalue`
  (12.4.2), `media-type` (8.3.1).

## Layer 2: laws, on generated input

For any input, with a seeded generator whose seed is printed on failure:

1. `requestOrNull(m, r.target())` gives `r` again, for any segments and query pairs, `""`, `/`, `%`, `+`, `?`, `#`, `&`, `=`,
   and any Unicode scalar values (not lone surrogates, which UTF-8 cannot carry: `target()` must refuse them, as it is the
   client's input).
2. `escaped` writes only unreserved characters and `%XX` with capitals; `unescaped(escaped(s)) == s`.
3. No function in the table above throws for any string: it answers or gives `null`. Ten thousand random strings per run, and
   all strings of up to four characters from a small alphabet of the troublemakers (`% / ? # [ ] : @ + . \` space, DEL, NUL, é).
4. `Origin(o.toString()) == o`, `originOrNull(o.scheme, o.authority) == o`, and two spellings that RFC 3986, 6.2 calls equal
   give equal origins.
5. A path renders to a target that it matches again (`Path.matches(render(...))`), and `template` equals `target()` for the
   same captures (today only in http-openapi).
6. `members` of a list joined with `, ` gives the list back, for members with quotes and commas inside quotes.

## Layer 3: other implementations, on the same input

On the JVM, in tests only: `java.net.URI`, OkHttp's `HttpUrl` and Netty's `QueryStringDecoder` read the same targets and
origins; on Wasm, the runtime's `URL`. Each disagreement is either a defect here or a row in a table of differences, as
issue 39 did for Go. This is what found the port and case rows of `crossOriginProtection`.

## Layer 4: every engine reads the same bytes the same way

A contract in http-engine-tests that sends raw bytes over a socket, not through our client, and compares the `Request` that
each server engine (Netty, Node, Deno; Workers where it runs) makes of it. Corpus: the layer 1 targets plus bytes no client of
ours sends: raw UTF-8 and Latin-1 bytes in the target, `#`, a space, control characters, `/./`, `/%2e%2e/`, `\`, `//x`, an
IDN `Host`, `Host` with a default port or capitals. Today only our own client talks to the engines, so it never sends these.
Where an engine's runtime decides (WHATWG `URL` on JS), the difference goes into docs/engines.md, as 8.1 already does for dot
segments.

## Layer 5: how strong the tests are

Mutation testing of `Engine.kt`, `Message.kt`, `Path.kt`, `MediaType.kt`, `Format.kt` and `Part.kt` on the JVM target, with
PIT on the compiled classes, and a target of no surviving mutant that a test could kill. Earlier mutations by hand (CORS) were
three; this makes it every operator.

## Expected to fail first

Each is checked before anything is changed, and changed only with a standard or a real defect behind it
(`.agents/memory/strictness-needs-a-standard.md`), or left to the engine if it already refuses it (docs/engines.md):

- ~~`validHost` takes in brackets what is not an IPv6address of RFC 3986, 3.2.2 (`[:::]`, `[0::0::0]`, `[::1.2.]`): found in step 1.~~
  Fixed (2026-12-23): brackets are read by the IPv6 parser of the URL Standard, 3.5.
  `a..b`, `-x` and `999.1.1.1` are not defects: each is a `reg-name` of RFC 3986, 3.2.2; only DNS is stricter.
- `requestOrNull` takes `#`, a space and control characters, which are not `pchar` (RFC 3986, 3.3); whether Netty already
  refuses them decides whether we must. Layer 4 (2026-12-23): every engine refuses a space and control characters. Layer 3
  (2026-12-23): OkHttp and Netty's QueryStringDecoder cut at `#`, OkHttp makes `\` a `/`, where Go and Node keep both, so
  `requestOrNull` refuses both (RFC 9112, 3.2), as Tomcat and Spring Security do. `"{}|^`` ` `` reach the handler, as on Go,
  Netty and Node: no reader reads them otherwise, and a browser sends `|` as it is. **To review.**
- ~~Netty may hand a raw UTF-8 target over as Latin-1 characters, which `unescaped` would read as other text (unverified).~~
  Found by layer 4 and fixed (2026-12-23): `cafÃ©`. Netty's target is read as UTF-8, as Go and Deno read it.
- Found by layer 4: `nodeServer` read the target from WHATWG's URL of the `Request` it made, so dot segments, a fragment and
  `\` were changed before the handler, unlike Netty. Fixed (2026-12-23): it reads the target as Node gives it.
- ~~`preferred` splits a range of `Accept` on every `;`, even inside a quoted parameter.~~ Fixed (2026-12-23): `members(range, ';')`.
- ~~`cors` splits `Access-Control-Request-Headers` and `Vary` with `split(',')`, not `members`.~~ Not a defect: both are lists of
  tokens, which hold no quote. Changed anyway (2026-12-23), so that one function cuts every list.
- `cors` compares the parsed origin and echoes the header as it came. Not a defect: Fetch, 3.2.5 (CORS check), compares
  `Access-Control-Allow-Origin` byte for byte with the origin the browser serialised and sent, so echoing it is what passes.
- ~~A capture name or a literal word may hold `/`, `{`, `?` or a space, which `template` writes as it is.~~ A literal is escaped by
  `template`. A capture name holds anything but `{` and `}`, and is not empty, as OpenAPI 3.2, 4.8.2, has it (2026-12-23).

## Step 1: what it found

`scripts/wpt-url.py` turns web-platform-tests at commit `470579a5ef711257b81a5f9893810274db40dc39` (BSD-3, its notice is in
the generated file) into `http/test/WptData.kt`: 497 URLs of `http` and `https`, 87 hosts of `toascii.json` and 35 queries of
`urlencoded-parser.any.js`. For a target, the script also writes what Python's `unquote_to_bytes` and a strict UTF-8
decoder make of it. To update: download the three files of a newer commit and run the script again.

- **Targets: no difference.** Every path and query that WHATWG writes reads as its decoded form, ~280 cases.
- **Queries**: the only differences are WHATWG's keeping of `%` that is no escape and its U+FFFD for bytes that are not UTF-8;
  a target is read in one spelling only (issue 12), so these are unreadable here.
- **Hosts**: every difference was one of nine (six since 2026-12-23), each in `WptTest` with its reason, and a new one fails the test, as does a
  difference that no case shows any more:

| Difference | Why |
|---|---|
| userinfo is refused | not in `Host` (RFC 9110, 7.2), must not be sent (RFC 9110, 4.2.4) |
| a host not in ASCII is refused | names are read in the DNS form only (`xn--…`); WHATWG applies IDNA |
| ~~an escape in a host is kept as written~~ | decoded since 2026-12-23, as WHATWG does; one of a byte that is not ASCII is refused, as a host not in ASCII is |
| `"`, `` ` ``, `{`, `}` are refused | RFC 3986, 3.2.2 does not have them; WHATWG takes them. `!$&'()*+,;=` are taken, as in Go's server |
| `0x7f.1`, `1.2.3.4.5`, `foo.09` are names | RFC 3986, 3.2.2: what is not an IPv4address is a reg-name; WHATWG reads them as IPv4 or refuses them |
| ~~IPv6 is kept as written~~ | written in RFC 5952's form since 2026-12-23, as WHATWG writes it (Simon: "Yes, please do") |
| port 0 is refused | no request goes to port 0 |
| ~~**defect**: a port of more than five digits is refused~~ | fixed 2026-12-23: leading zeros are read, as RFC 3986, 3.2.3, and WHATWG do |
| ~~**defect**: brackets are not checked~~ | fixed 2026-12-23 |

Three mutations by hand (the digits `a` to `f` of an escape, `+` as a space in a path, an empty port) each failed the new tests.

## Order

1. ~~The script that turns the WPT and RFC tables into Kotlin, and layer 1 for percent-encoding, targets and origins.~~ Done.
2. Layer 2, with the generator: [issue 42](42-properties-fuzzing-mutation.md), with Jazzer and layer 5.
3. ~~Fix what 1 and 2 found, one commit each, with the standard cited.~~ Done 2026-12-23, but for what layer 4 decides.
4. ~~Layer 4, the raw-bytes contract, then layer 3.~~ Done 2026-12-23. Layer 4: `BytesContract`, on Netty, Node and Deno.
   Layer 3: `http/test@jvm/OthersTest.kt`, OkHttp and Netty's QueryStringDecoder on 20,000 generated targets, and OkHttp on
   20,000 spellings of origins, each disagreement one of eight named differences. `java.net.URI` was left out: it follows
   RFC 2396 and refuses most of what a browser sends. WHATWG `URL`, on Wasm, is the oracle of `WptTest` already.
5. ~~One place for each duplicated job, under the tests of 1 to 4.~~ Done 2026-12-23: Node's absolute form is read by
   `requestOrNull`, comma lists and the parameters of `Accept` by `members`, IPv6 brackets by `bracketed`, and the headers of the
   framing by `framing` in both JVM clients (the JDK's client sent a caller's `Keep-Alive`). The form codec was
   left to the work on forms.
6. ~~Layer 5, and tests for what survives.~~ Done 2026-12-23. After steps 3 to 5, PIT on `PartKt`, `CorsKt`, `EngineKt`
   and `FormatKt`: 375 mutants, 326 killed. Every mutant of `members` is killed. What survives is equivalent: boundaries of
   `requestOrNull` on an index that cannot be 0, the empty-collection shortcut of an inlined `any` or `all` (line numbers past
   the end of `Cors.kt` and `Engine.kt`), `1.` read by `toDouble()` in `weight`; or out of scope as in issue 42 (optional and
   default parts, the uncalled copy of the inline `orElse`). `Message.kt` and `Origin` were run on 2026-12-23 with the new hosts.

## Decided (Simon, 2026-12-22)

- **A generator of our own**, not kotest-property: "Kotest dependency sadly brings in a lot".
- **PIT by hand on the JVM**, not in `./kotlin test`.
- **Jazzer by hand on the JVM** next to PIT: it finds inputs, PIT finds missing tests; what Jazzer finds becomes a case that
  every platform runs.

## Choices, to review

Decided (Simon, 2026-12-23): 1. Netty reading raw UTF-8 is kept: "falls under engine specific behavior which we don't generally
fix". 2. `#` and `\` refused: "Fine", with RFC 9112, 3.2 and 3.2.1, and RFC 3986, 3.3 and 3.5, cited. 3. Deno's differences
stay documented: engine-specific. 4. `cors` echoing `Origin`: "Sounds good". So every choice below is decided.

- **The WPT files are converted, not read at run time**, because Wasm and native tests read no files today.
- ~~**IPv6 kept as written**~~: decided otherwise. An origin is kept as WHATWG URL writes it, so that two spellings of one host are
  one origin, as in the `Origin` that a browser sends (Simon, 2026-12-23: "Okay so we follow whatwg, no? Makes little sense
  going against it?", then "Yes, please do" to IPv6 in RFC 5952's form and escapes decoded).
- **A raw UTF-8 target is read as UTF-8 on Netty** (`caf\xC3\xA9` is `café`), as Go and Deno read it. Refusing every byte past
  ASCII, as Node does, is what RFC 9112, 3.2 asks for; reading it serves curl and other clients that do not escape.
- **`#` and `\` in a target are refused** (RFC 9112, 3.2), as Tomcat and Spring Security do, since OkHttp, Netty and WHATWG
  read them as a fragment and a `/`, where Go and Node keep them. **`"{}|^`` ` `` are taken**, as on Go, Netty and Node.
- **Deno's differences are documented, not fixed**: `Deno.serve` gives a WHATWG URL only, so dot segments, a fragment and `\`
  are changed, an IDN `Host` made an A-label and userinfo dropped before the handler (docs/engines.md, 8.1).
- **A capture name holds anything but `{` and `}`**, `/` too, as OpenAPI 3.2, 4.8.2, allows.

Decided after step 1: a host follows RFC 3986, 3.2.2 (Simon: "Yes"), as Go's `ValidHostHeader` does; two `Host` that a
runtime joined hold a space, which is still refused.

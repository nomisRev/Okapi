# 18. Spaces at the ends of a header value, and characters beyond ASCII

The two questions that issue 5 left out, compared with what other frameworks and runtimes do (2026-12-20). The
comparison was read from the source of each, and run where a runtime was installed: Go 1.27, Node 22.22 (undici 6.24),
Deno 2.9, h11 0.16 with Starlette 0.50, and our Netty engine. A row marked "not run" is from the source alone.

## What our engines do today

A probe through `nettyServer` and `nettyClient`, and through a raw socket for the bytes on the wire:

| Value written | Netty client writes it | Netty server writes it |
|---|---|---|
| `"a "` | sent as is; the server reads `a` | sent as is (`X: a `); the client reads `a` |
| `" a"`, `"  a\t"` | `IllegalArgumentException: Validation failed for header 'X'` | **the connection is closed without a response**; the client gets `ConnectionFailed` |
| `"é"` | one byte, `E9` | one byte, `E9` |
| `"日本"`, `"😀"` | **`??`, without an error** | **`??`, without an error** |

| Bytes read | Netty reads |
|---|---|
| `X:   b\t ` | `b` |
| `X: <E9>` | `é` (Latin-1) |
| `X: <C3 A9>` (UTF-8 `é`) | `Ã©` |

Netty refuses a value that starts with a space or a tab (`HttpHeaderValidationUtil.java:152`, after RFC 7230, 3.2) and
takes one that ends with one. It writes a value with `AsciiString.c2b`, which gives a character above U+00FF as `?`.

The `fetch` engines (Node, Deno, browsers) build a `Headers` of `fetch`: it trims both ends, and refuses a character
above U+00FF with a `TypeError` (WebIDL ByteString). So the same handler, given the same value, answers on one engine,
drops the connection on another, and sends `??` on a third.

## What the standards say

- **RFC 9110, 5.5:** "A field value does not include leading or trailing whitespace. When a specific version of HTTP
  allows such whitespace to appear in a message, a field parsing implementation MUST exclude such whitespace prior to
  evaluating the field value."
- **RFC 9112, 5.1:** OWS "before the first non-whitespace octet of the field line value, or after the last
  non-whitespace octet of the field line value, is excluded by parsers".
- **RFC 9110, 5.5:** `field-vchar = VCHAR / obs-text`, `obs-text = %x80-FF`. "Historically, HTTP allowed field content
  with text in the ISO-8859-1 charset … Specifications for newly defined fields SHOULD limit their values to visible
  US-ASCII octets (VCHAR), SP, and HTAB. A recipient SHOULD treat other allowed octets in field content (i.e.,
  obs-text) as opaque data."
- **Fetch, "normalize"** (in `Headers.set` and `append`): "remove any leading and trailing HTTP whitespace bytes".
  A header value "has no leading or trailing HTTP tab or space bytes".
- **WebIDL, ByteString:** "If the value of any element of x is greater than 255, then throw a TypeError."

## What others do

Writing is what an application sets. Reading is what arrives on the wire.

| | Write `"  a\t"` | Read spaces at the ends | Write `é` | Write `日本` | Read bytes 0x80–0xFF |
|---|---|---|---|---|---|
| Netty, reactor-netty, Ktor on Netty, Tapir on Netty | refused at the start, sent at the end | trimmed | Latin-1 | `??` | Latin-1 |
| Ktor CIO | sent | trimmed | UTF-8 | UTF-8 | UTF-8 |
| http4s Ember | sent | trimmed | Latin-1 | `??` (JDK) | Latin-1, and says why (below) |
| http4k, Spring | left to the engine | engine | engine | engine | engine |
| Go `net/http` | **trimmed** | trimmed | UTF-8 | UTF-8 | bytes |
| hyper, axum (`http` crate) | sent | trimmed | **refused** (`from_str` takes ASCII) | refused | bytes; `to_str` fails |
| ASP.NET Core Kestrel | sent | trimmed | **refused** (ASCII by default) | refused | **400** unless UTF-8 |
| FastAPI (uvicorn, h11) | **refused, connection closed** | trimmed | Latin-1 | `UnicodeEncodeError` | Latin-1 |
| Node `http` (and Effect on it) | sent | trimmed | Latin-1, or UTF-8 when the body is a string | **refused** (`ERR_INVALID_CHAR`) | Latin-1 |
| Hono, Deno, browsers, Workers (`fetch` `Headers`) | **trimmed** | trimmed (undici 6 keeps the trailing ones) | Latin-1 | **refused** (`TypeError`) | Latin-1 |
| Servant (Warp) | not run | not run | UTF-8 (not run) | UTF-8 (not run) | 400 unless UTF-8 (not run) |

What stands out:

- **Reading is settled.** Every parser trims both ends, as RFC 9112, 5.1 asks. Ours do too.
- **Writing spaces at the ends has three answers.** Go and every `fetch` `Headers` trim; h11 and Netty (at the start
  only) refuse; the rest send them. Nobody refuses with an error that the handler sees: h11 and our Netty server
  close the connection.
- **Writing beyond U+00FF has three answers too.** Refuse (Node, `fetch`, hyper, Kestrel, Starlette), UTF-8 (Go, Ktor
  CIO), or `?` without an error (Netty, Ember). Node truncated such characters to a byte until CVE-2018-12116, which
  let a CR and an LF be smuggled into a request: losing them silently is the one answer with an advisory against it.
- **Reading beyond ASCII is Latin-1** nearly everywhere, ours included. Ember says why in a comment
  (`Parser.scala:144-148`): decoding UTF-8 would make bytes into characters such as U+212A, KELVIN SIGN, which
  `equalsIgnoreCase` folds to `k`, so a value could slip past the checks on the framing headers.

## Options

### Spaces at the ends of a value that is written

1. **Trim them in `stripped`**, with CR, LF and NUL. Go and the Fetch standard do this. The Netty server stops closing
   the connection, and every engine sends the same value. The check is two comparisons at the ends of the text, so
   a text without CR, LF or NUL is still returned without a copy.

   ```kotlin
   Headers.of("X" to "  a\t")["X"]   // "a"
   ```

2. **Keep them, and let each engine do what it does.** Netty keeps refusing a leading space, so its server needs to
   answer 500 instead of closing the connection.

### Characters beyond ASCII in a value that is written

1. **U+0080 to U+00FF as one byte each (Latin-1), and above that refused** with an `IllegalArgumentException` when the
   `Headers` is made: a handler fails with a 500, as for any other bug. This is what `fetch` already does on three of
   our engines, and what Node does. Netty stops sending `??`.

   ```kotlin
   Headers.of("X" to "é")       // sent as E9
   Headers.of("X" to "日本")    // IllegalArgumentException
   ```

2. **Encode as UTF-8 everywhere**, as Go and Ktor CIO do. Netty needs its own encoder for values, and `fetch` cannot do
   it at all: a `Headers` of `fetch` takes no character above U+00FF, so the engine would have to pass the UTF-8 bytes
   as Latin-1 characters, and a reader would see `Ã©` for `é`.
3. **Keep them, and make Netty refuse** above U+00FF as `fetch` does: the same outcome as option 1, decided in the
   engine instead of in `Headers`.

Reading stays as it is: Latin-1, which RFC 9110, 5.5 calls opaque data, and which every engine of ours gives already.

## Recommendation

Option 1 for both: trim in `stripped`, and refuse above U+00FF when the `Headers` is made. Each follows a standard
(RFC 9110, 5.5 and the Fetch standard), each matches what most of the frameworks above do, and together they make
the engines agree.

Issue 5 chose to strip and refuse nothing. Trimming follows that. Refusing above U+00FF departs from it, because
nothing can be stripped from `日本` that keeps what it means: the other answers are `??`, which loses it silently,
and UTF-8, which `fetch` cannot send.

Each gets a row in `docs/standards.md` and a contract test in `http-engine-tests` with the values
of the probe.

## Not decided here

- A value that the engine read with `addUnsafe` is not scanned for either, as in issue 5.
- `Content-Disposition` and other fields that carry non-ASCII text have their own encoding (RFC 8187, `filename*=`).
  It belongs with multipart bodies.

## Decision (2026-12-21)

Option 1 for both, as recommended: "Yes, go ahead. Properly document the difference with other frameworks."

## Done (2026-12-21)

- `fieldValue` in `http/src/Headers.kt` makes every value that `Headers.of`, `Builder.add` and `plus` take: CR, LF and
  NUL stripped, spaces and tabs at the ends trimmed, and a character above U+00FF refused with an
  `IllegalArgumentException` that names the character and not the value (it may be a credential). Names are only
  stripped, as before.
- **`nodeServer` wrote its head as UTF-8.** `flushHeaders()` sends the head joined to an empty string, which Node
  writes as UTF-8, so `é` went out as `C3 A9`. It now writes an empty `Uint8Array`, which sends the head as Latin-1
  and still before the first chunk. The new contract test found it: Netty, Deno and the browser passed.
- Rule H3 in `docs/engines.md`, and the contract test `a header value arrives without spaces at its ends and with its
  characters of Latin-1`, on Netty, in a browser, and on Node 22 and Deno 2.9 through `http-fetch-live`.
- `docs/standards.md`, "Header values": the behaviour, the table of other frameworks, and what changes for code that
  moves here.
- **Cost** (`experiments/headers`, JDK 25, M4 Max): `respond`, four short fields, went from 6.4–6.8 ns to 7.4–7.5 ns
  with no allocation. A long value costs more: a token of 907 characters took 110 ns to strip with three `indexOf`,
  and takes 540 ns now. No `indexOf` can ask for a character above U+00FF, so it is a loop of about 0.6 ns a
  character. Tried and left: a branchless loop (780 ns), the loop inside `fieldValue` (930 ns), and a copy to a
  `CharArray` with an OR over it (338 ns, but 1.8 KB allocated for each value).

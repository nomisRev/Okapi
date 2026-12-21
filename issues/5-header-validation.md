# 5. Header names and values are checked when they are made

**Undone on 2026-12-21 (issue 19).** `Headers` keeps what it is given, `Builder.addUnsafe` is gone, and the runtime of the
engine refuses a CR, an LF or a NUL (H4 in `docs/engines.md`). The rest of this page is how it was.

## Problem

A header is a line of text on HTTP/1.1: `Name: value\r\n`, and an empty line ends the headers. A name or a value that holds a CR or an LF therefore ends its line early, and what follows is read as another header, or as the body:

```kotlin
// The handler puts what the user sent into a header.
Response(Status.Found, ["Location" to "/login?next=$next"])
// next = "x\r\nSet-Cookie: session=attacker"
// On the wire:
//   Location: /login?next=x
//   Set-Cookie: session=attacker
```

That is header injection, and with `\r\n\r\n` it is response splitting: the attacker writes a body of their choice, and a cache in between can store it as the answer for that URL. The same thing in a client request is request smuggling towards the server behind it. RFC 9110, 5.5: "Field values containing CR, LF, or NUL characters are invalid and dangerous". A name is a token (RFC 9110, 5.1, 5.6.2): the same characters as a method, so a name with a space, a colon or a CR is not a name.

`Headers` (issue 3) accepts any `String` today. What stops a bad field depends on the engine, and happens only when the engine writes it:

| Engine | Bad name | CR, LF or NUL in a value |
|---|---|---|
| Netty (server and client) | `IllegalArgumentException` from `DefaultHttpHeaders` | the same: `DefaultHttpHeaders()` validates values as well, in 4.2 |
| `fetch` (client, Deno server) | `TypeError` from the `Headers` constructor | `TypeError` |
| Node server | `ERR_INVALID_HTTP_TOKEN` from `appendHeader` | `ERR_INVALID_CHAR` |
| In-memory, as in the tests | accepted | accepted |
| Kronos, or an engine still to come | whatever it does | whatever it does |

So a handler that works in the tests can fail in production. The failure comes after the handler returned, as a different exception on each engine. An engine that forgets the check sends the injected header.

## What others do

- **http4k** strips CR and LF from names and values when a header is set (`sanitizeHeader` in `core/Headers.kt`). The value changes without anyone being told. Names are not checked.
- **http4s** replaces CR, LF and NUL with a space when a value is rendered (`Writer.sanitize`). `Header.Raw.isNameValid` exists, and a bad name "may be dropped by the backend".
- **Netty** refuses, with an `IllegalArgumentException`.

## Options

1. **Refuse when the value is made.** `Headers.Builder.add` and `Headers.of` `require` a valid name and value: an `IllegalArgumentException` at run time when the `Headers` is created. That is where the bad value is written, in the handler, so the stack trace points at it, and the handler fails as any other handler fails: a 500 that the server answers. This is the rule of `PLAN.md` for a type that checks its value (`Method`, `Status`). `Headers.validName(…)` and `Headers.validValue(…)` go in the companion, for an engine and for a caller who wants to check first.
2. **Replace** CR, LF and NUL with a space, as http4s does. RFC 9110 allows a recipient to do that. But here we are the sender, and the handler's value would change without anyone being told.
3. **Leave it to the engines** and add a contract test that each one refuses. That is the table above, with one row less missing.

## Decision

Follow http4k (2026-12-20): strip CR and LF from a name and a value when the field is added, in `Headers.Builder.add` and `Headers.of`. Nothing is refused, and the stripped field is what every engine sends, the in-memory one included. Names are not checked further: a name that is not a token still fails in the engine that writes it, as in http4k.

Option 1 was recommended, and option 2 is what http4s does.

Settled in the work (2026-12-20):
- **NUL is stripped too**, as RFC 9110 names it next to CR and LF.
- **No regex.** One pass looks for the first of the three, and a text without any is returned as it is, without a copy. Below 32 characters it is a loop. From 32 up it is three `String.indexOf(Char)`, which the JVM compiles to instructions that compare many characters at once. The tests run on the JVM, Wasm and macOS, both sides of 32 included. They also check that a tab, `é`, an emoji, `\u000B`, `\u0085` and `\u2028` stay: some regex engines take the last three for line ends.
- **What a decoder read is not scanned.** `Headers.Builder.addUnsafe` adds a field as it is, and the Netty and `fetch` engines use it for what they read from the wire. Netty's decoder refuses every control character but a tab in a value, and is left on its default, which validates. A `Headers` of `fetch` cannot hold CR, LF or NUL (the Fetch standard).
- **Measured** with `experiments/headers`, `flat`:

  | | copy of a request | respond (8 short strings) | exchange |
  |---|---|---|---|
  | no strip | 37 ns | 5.2 ns | 120 ns |
  | a loop, everywhere | 401 ns | 30 ns | 488 ns |
  | `indexOf`, everywhere | 162 ns | 34 ns | 263 ns |
  | as built: loop below 32, `indexOf` above, decoded fields not scanned | 38 ns | 6.5 ns | 117 ns |

  No row allocates more than another, except that `exchange` allocates 24 B more in the two rows that scan the copy.

## Cost on the hot path

The check reads every character of every name and value once. Two paths differ:

- **What a handler or a part writes**: a few headers per response. Checking them is cheap and is the point.
- **What an engine copies from the wire**: every header of every request. Netty's decoder has already refused a bad name and a CR or an LF in a value (`HttpObjectDecoder` splits on them), and Node and `fetch` have as well. A second check here pays for nothing.

Settled in the work: the engine path uses `Headers.Builder.addUnsafe`, which adds a field as it is, and everything else strips. The table under "Decision" measures both.

## Left out of this issue

Neither is decided, and neither blocks what this issue built. Both are in [issue 18](18-header-value-ends-and-non-ascii.md), with what other frameworks do.

- **Whitespace around a value.** RFC 9110, 5.5 excludes leading and trailing spaces and tabs from a value, and `fetch` trims them. Refuse, trim, or keep? Today they are kept, and an engine may trim them (issue 6, "What an engine may change").
- **Non-ASCII characters in a value** (obs-text). RFC 9110 allows them for old reasons. `fetch` and Netty take them, but they are not text on the wire: we send UTF-8 bytes. Today they are kept.
- **The query** needs no such check. The engine escapes it when it writes the target (`Request.target`), so no value can end the line.

## Affected

- `http/src/Headers.kt`: `stripped`, used by `Builder.add` and `of`, and `Builder.addUnsafe` for what a decoder read.
- The engines: whatever comes from the wire is checked or trusted, as decided above.
- `http-engine-tests`: a contract test that a CR and an LF in a request header and in a response header do not make another header.

## Done when (done 2026-12-20)

- A CR, an LF or a NUL in a name or a value is stripped when the `Headers` is made, on every platform.
- The contract test is green on Netty, Node, Deno and in-memory.

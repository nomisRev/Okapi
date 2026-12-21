# 12. A value is read in one spelling only

The review of 2026-12-20 found places where `http` reads a value from a request in more than one way. Either several
texts mean one value, or one text means two values. Each was reproduced with a probe on the JVM. The scalars and
the security were also run on macOS, with the same results.

The first group matters most. A rule in front of the server matches the raw text: a deny rule in a proxy, a cache key,
an audit log. If two texts reach the same resource, that rule can be bypassed.

## Scalars in a path and a query (`http/src/Part.kt`)

1. **An integer has many spellings.** `toIntOrNull` and its siblings accept a leading `+`, leading zeros and any
   Unicode digit. `/users/12`, `/users/012`, `/users/+12` and `/users/١٢` all answer for user 12.
2. **A double accepts what is not a number.** `NaN`, `Infinity`, `1d`, `1f`, `0x1p3` (= 8.0) and `" 1"` all parse.
   `NaN` reaches a handler and breaks every comparison, and JSON cannot carry it back.
3. **An empty segment is a string.** `/users/` matches `users/{name}` with `name = ""`, while it is 404 for `users`.

Fix: a scalar reads only the text that it writes. For numbers: ASCII digits, an optional `-`, no leading zero, and
for a double the grammar of a JSON number. A string capture refuses an empty segment. Alternative: check
`render(parse(s)) == s`, which fixes the rule for every scalar, one of your own included.

## Media types and content negotiation (`http/src/MediaType.kt`, `Format.kt`)

4. **A parameter given twice is read three ways.** For `text/plain; charset=utf-8; charset=iso-8859-1`:
   - `parameter("charset")` answers the first;
   - `accepts` compares the last;
   - `without` removes only the last.

   A body can pass `accepts` as UTF-8 and then be decoded as ISO-8859-1. Fix: a media type with a parameter twice is
   not a media type (`MediaType.valid` is false).
5. **`q` is not bounded.** `q=Infinity` wins over every other type in `Accept`, and `q=NaN` is taken too. RFC 9110,
   12.4.2: `0` to `1`, three decimals at most. A value outside that is ignored. Also, `Accept` is split on every `,`,
   one inside a quoted parameter included.
6. **A quoted parameter may hold control characters.** `MediaType.valid("text/plain; a=\"x\r\ny\"")` is true.
   The wire is safe, because `Headers` strips CR and LF (issue 5), but `valid` says yes to what RFC 9110 refuses.
7. **`text()` refuses UTF-8 labels other than `utf-8`.** `text(MediaType("text/plain; charset=utf8"))` throws, though
   `Charset.kt` reads `utf8` as UTF-8.
8. **A `Format` body ignores `charset`.** `application/json; charset=utf-16` is decoded as UTF-8 and fails as a 400.
   `text()` answers an unknown charset with 415 (issue 2). A format should do the same.
9. **A wildcard can be declared and never matches.** `bytes(MediaType("image/*"))` builds, and an `image/png` upload is
   a 415. Either refuse `*` in a declared type, or let `image/*` accept every image.

## Responses that cannot be read (`http/src/Output.kt`)

10. **A bodiless status can be declared with a body.** `case(Status.NoContent, json<String>())` builds, and so does
    its encode. The engine drops the body. The typed client then reads the real 204 as `Rejected: body: missing`.
    Fix: `case(…)` refuses a body part for a bodiless status, at run time when the value is created. Or at compile
    time, if `Status.NoContent` gets a type of its own. Netty does not count 205 as bodiless (issue 11).

## Server-sent events (`http/src/Stream.kt`)

11. **A line that ends in a lone CR is not a line.** The event-stream format allows CR, LF and CRLF.
    `"data: 1\r\rdata: 2\r\r"` gives no event.
12. **An event whose data is empty is sent on.** `"data\n\n"` gives one event `""`. The WHATWG standard drops an
    event with an empty data buffer, and `events<T>()` then fails to decode `""`.

## Paths that a client sends (`http/src/Engine.kt`)

13. **`.` and `..` go out as segments.** `Request(GET, ["files", "..", "secret"]).target()` is `/files/../secret`, and
    a WHATWG URL (the `fetch` engine), a proxy or a server that normalises makes it `/secret`. Escaping does not help,
    because `%2e` is a dot to a URL too. Fix: refuse `.` and `..` as a segment.

## Credentials (`http/src/Security.kt`)

14. **Basic credentials are decoded lossily.** `decodeToString()` replaces bad UTF-8 with U+FFFD, so the password
    bytes `0xFF` and `0xFE` become the same string. Fix: `throwOnInvalidSequence = true`, and a credential that is not
    UTF-8 is no credential.
15. **A bearer token may hold spaces.** `Bearer a b c` reads as the token `a b c`. RFC 6750 allows only token68
    characters.
16. **An optional security reads a malformed credential as none.** With `bearer().optional()`, two `Authorization`
    headers or Basic credentials that are not base64 make the caller anonymous. That fails closed, but a broken
    client is never told. Fix: tell "absent" from "present and unreadable", and answer the second as a request that
    cannot be read. Not reproduced: read in the code.

## Order

1 to 3 and 14 to 15 first: these are the ones that a rule in front of the server can trip on. Then 4, 10 and 13.
The rest is small and can go one at a time.

## Done (2026-12-20)

Every item but 12 is fixed, with a test for each, in seven commits from `f35cb23` to `602f5b3`. Choices made along the way, to review:

- **1–2:** a grammar for each scalar, not `render(parse(s)) == s`. A double is written `1.0` on the JVM and `1` on Wasm, so that check would refuse on one platform what the other writes. A double reads any JSON number, so `1`, `1.0` and `1e0` are still one value.
- **1–2, undone (2026-12-20):** numbers are read by the platform again (`toIntOrNull`, `toDoubleOrNull`). No standard gives a number in a path one spelling, and none of 12 frameworks does: Tapir, http4s, http4k, Ktor, Spring, axum, Go, ASP.NET Core, FastAPI, Hono with zod, Effect and Servant all read `012` and `+12` as 12, and most read `NaN` and `Infinity`. No CVE was found for it. The empty capture (item 3) stays.
- **3:** an empty segment is no capture for every scalar, one of your own included, and a client refuses to write one.
- **13, undone (2026-12-21, issue 19):** `.` and `..` are segments, and only the `fetch` client refuses them. Before: `.` and `..` are refused in the constructor of `Request`, so a server engine answers such a target with a 400 too.
- **14, undone (2026-12-21, issue 19):** bytes that are not UTF-8 are read as U+FFFD, and the credentials are verified.
- **15:** a client refuses to send a bearer token that is not token68.
- **16:** an `Authorization` header of another scheme is no credential for a bearer, not a broken one. A credential that cannot be read is a 400 for a required security too (RFC 9110, 15.5.1), with `Bearer error="invalid_request"` (RFC 6750, 3.1): decided after review, "fix and respect RFC".
- **9:** a wildcard is refused when a body is made. `image/*` accepting every image can come later.
- **10:** at run time, when the case is made. 205 is refused there without changing `Status.bodiless`, which the engines read.
- **12 is not changed:** by the WHATWG algorithm (9.2.6), a `data` line that is empty adds a line feed, so the buffer is not empty and the event `""` is dispatched. Only an event with no `data` line is dropped, and that was already so.

Not in this issue, and the same kind: `uuid` reads upper case and the form without dashes, and `instant` reads offsets and fractions of a second, so each has more than one spelling.

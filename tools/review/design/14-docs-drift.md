# 14. Documentation that no longer says what the code does

Found in the review of 2026-12-20. Each item is a small edit, with no decision needed.

- **`docs/engines.md`, section 1 and the model near line 336** show `Response(status: Int, …)`,
  `Origin(scheme: String, …, port: Int)` and `Connection(address, port: Int)`. The code has `Status`, `Scheme` and
  `Port` (`http/src/Message.kt`, `http/src/Engine.kt`).
- **`nettyClient("https://…")`** in the KDoc of `http/src/Client.kt`, in `docs/engines.md` (client section) and in
  `examples/example/src/Main.kt`. The Netty client refuses it with "TLS is not built yet" (`engines/http-netty/src/Client.kt`). Use
  `http://` until TLS is built.
- **`tools/review/design/5-header-validation.md`:**
  - "Cost on the hot path" still says that `Headers.Builder.fromWire` is "to decide".
  - "Affected" names `validName`, `validValue` and "the check in `Builder.add`". None of them exists: the code has
    `add`, which strips, and `addUnsafe`.
  - "Also to decide" (whitespace, obs-text) is open in an issue whose box is ticked.
- **`PLAN.md`, "Domain types without allocation" → "Next"** lists issues 1 to 3 as next, and the core list ticks them.
- **`http/src/Headers.kt`, near line 79**, says "Fields of a `Headers` are stripped already". That is not so for a
  `Headers` built with `addUnsafe`. Say that a decoder's fields hold no CR, LF or NUL either.
- **`tools/review/design/6-engine-laws.md`** says that `fetch` "sends none" for a body on `GET`. It fails with `ConnectionFailed`
  (issue 11, item 4).
- **`docs/engines.md`, 8.3** says that a service binding is "a function". It is an object with a `fetch` method
  (issue 11, item 6).

## Done (2026-12-20)

- Fixed here: the model in `docs/engines.md` (sections 2 and 7), issue 5, "Next" in `PLAN.md`, and the comment in
  `http/src/Headers.kt`.
- Fixed before: issue 6 and `docs/engines.md`, 8.3, in the work of issue 11.
- No longer wrong: `nettyClient("https://…")`. The Netty client speaks TLS since issue 16.

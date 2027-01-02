# WebSocket conformance

Run `scripts/test-autobahn.sh` with Docker and Python 3. The first run downloads
a pinned linux/amd64 [Autobahn Testsuite](https://github.com/crossbario/autobahn-testsuite)
image. The Kotlin tool starts a Netty echo server on loopback and runs the Netty,
JDK and OkHttp clients against the suite's own server. Each run writes HTML, JSON
and the exact configuration to a fresh directory under `build/autobahn.*`.

Groups 1 through 7 cover framing, ping and pong, reserved bits and opcodes,
fragmentation, UTF-8 and closing handshakes. Each agent runs 246 cases over
HTTP/1.1. The echo endpoints allow messages up to 256 KiB for case 7.1.6.
Compression and throughput tests are outside this run. The shared engine
contract tests extended CONNECT and the library's message limits separately.

The checker compares both message behaviour and close behaviour. It requires
all four agents and matching case lists. It reports NON-STRICT and INFORMATIONAL
separately. Timing can change how much the peer echoes before closing.
New failures fail the command. `scripts/test-autobahn.sh --strict` also fails
on the following observed differences.

| Agent | Cases | Observation |
|---|---|---|
| JDK | 2.10 | The suite expects ten Pongs. RFC 6455, 5.5.3 allows combining replies to pending Pings. The checker verifies the payloads are in order and include the final one. |
| JDK | 7.7.8 | Unclean shutdown when the server sends 1010. RFC 6455, 7.4.1 reserves that code for the client. |
| OkHttp | 7.1.5 | Unclean shutdown on a Close between fragments. |
| OkHttp | [75 text cases](okhttp-utf8.txt) and 7.5.1 | Invalid UTF-8 in text and a Close reason reaches the listener as decoded strings. The suite expects rejection under RFC 6455, 8.1. |

OkHttp 5.5.1 supplies strings to `onMessage` and `onClosing`. An application
cannot distinguish a replacement character introduced by decoding from a
legitimate U+FFFD in the message. Keep the report for the affected engine.
Do not filter valid strings in the adapter.

Recheck a saved run with `python3 tools/verification/autobahn/check.py build/autobahn.NAME`.
Read the per-case report before changing an expectation. Remove an entry once
the underlying behaviour is fixed.

## Lifetime and mutation tests

The usual `./kotlin test` runs the seeded schedules in `SocketRaceTest` and
the competing JVM callbacks in `SocketContentionTest`. A failing schedule
prints its seed and event order. Use `sh scripts/test-live.sh` for the live
JavaScript and WasmJS clients and servers.

To measure which lifetime changes the JVM tests detect, run

```sh
bash scripts/mutate.sh 'http.SocketSessionKt*,http.TypedWebSocket,http.TypedWebSocket$*,http.WebSocketInbox*,http.Session'
```

Open `build/mutate/index.html`. Use the status column of `mutations.csv`
to distinguish KILLED from TIMED_OUT. The default PIT summary groups both as
detected. Coroutine state machines generate branches and calls such as
`throwOnFailure` that may map back to the same source line.

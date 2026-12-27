# Reading an invalid UTF-8 request target turns a malformed GET into a 500

Observed on Linux ARM64 with the proposed [WasmEdge HTTP server](https://github.com/WasmEdge/WasmEdge/pull/5170)
at [0ea572b](https://github.com/WasmEdge/WasmEdge/commit/0ea572b7d750a3f554358d7c0de0e61e59e64d10)
using the interpreter built with `-O2`. Local draft only.

A GET for `/caf` followed by the single byte `e9` produces a 500 when the
handler calls `incoming-request.path-with-query`. The same handler returns
200 if it skips that call. The [guest](target.wat) never examines the result.
The host logs the following error.

```text
execution failed: function signature mismatch, Code: 0x402
    host value does not match its type: string
```

The [HTTP parser](https://github.com/WasmEdge/WasmEdge/blob/0ea572b7d750a3f554358d7c0de0e61e59e64d10/lib/host/wasi/component/http.cpp#L661-L674)
accepts all bytes above ASCII. [The accessor](https://github.com/WasmEdge/WasmEdge/blob/0ea572b7d750a3f554358d7c0de0e61e59e64d10/lib/host/wasi/p2/p2_http.cpp#L637-L642)
returns the target unchanged. The [component type check](https://github.com/WasmEdge/WasmEdge/blob/0ea572b7d750a3f554358d7c0de0e61e59e64d10/lib/executor/component/component_canon_liftlower.cpp#L580-L584)
then rejects the invalid UTF-8 in the [WIT string](https://github.com/WebAssembly/WASI/blob/v0.2.9/proposals/http/wit/types.wit#L280-L282).

Could the server reject this malformed target with 400 before invoking
the handler? [RFC 9112 §3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2)
recommends 400 or a 301 redirect to a properly encoded target.

## Reproduce

Copy [target.wat](target.wat) and [raw.py](raw.py) into an empty directory.
Build with `wasm-tools` 1.264.0 and the official WASI 0.2.9 interfaces.

```sh
curl -sSfL https://codeload.github.com/WebAssembly/WASI/tar.gz/refs/tags/v0.2.9 -o wasi.tgz
tar -xzf wasi.tgz
wit=WASI-0.2.9/proposals/http/wit
mkdir -p "$wit/deps"
for p in cli clocks filesystem io random sockets; do
  cp -R "WASI-0.2.9/proposals/$p/wit" "$wit/deps/$p"
done
sed '/(call \$path /d' target.wat > ignored.wat
for name in target ignored; do
  wasm-tools component embed "$wit" -w proxy "$name.wat" -o embedded.wasm
  wasm-tools component new embedded.wasm -o "$name.wasm"
  wasm-tools validate "$name.wasm"
done
wasmedge serve --enable-component --addr 127.0.0.1:8133 target.wasm
```

Run `python3 raw.py 8133` in another shell. Restart with `ignored.wasm` and
repeat. The control removes only the call that reads the target.

| Request | WasmEdge reads | WasmEdge ignores | Wasmtime 52.0.1 either way |
| --- | ---: | ---: | ---: |
| `/`, `/caf%C3%A9` or raw UTF-8 `/café` | 200 | 200 | 200 |
| `/caf` followed by `e9` | 500 | 200 | 400 |
| `/a"{}\|^` | 200 | 200 | 200 |
| Same punctuation plus a backtick, or just a backtick after `/a` | 400 | 400 | 400 |
| `/` with `Host: %78.example` | 400 | 400 | 400 |

The last three rows are parser controls. The backtick falls outside the
[path grammar](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.3).
Both servers also reject the escaped host, although [registered names](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.2.2)
allow percent encoding. Neither case triggers the string error.

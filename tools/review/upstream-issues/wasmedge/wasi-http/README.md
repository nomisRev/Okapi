# Isolating WasmEdge on Linux ARM64

The [runtime comparison](../../../../../wasi/examples/wasi-http/runtimes.md) uses the same three Kotlin
components for every host. The released CLI and the proposed HTTP server
have different capabilities. These probes are local experiments outside CI.

## What passed

We rebuilt [PR 5170 at 0ea572b](https://github.com/WasmEdge/WasmEdge/commit/0ea572b7d750a3f554358d7c0de0e61e59e64d10)
with Clang 19.1.7 on Debian trixie. The full `-O2` build passed all
37 shared contracts, including the ten attempts at `limit`. The separate
early refusal returned 413 while the upload was still open.

| Earlier failure | Control | Result |
| --- | --- | --- |
| `megabytes`, `multipart`, `upload`, `limit` | Optimize every translation unit | All passed within the original 30 s contract budget |
| SHA-256 and unknown response length | Same demo and client with full `-O2` | Correct digest, 64 KiB accepted, one more byte refused |
| 64 KiB relay returns 504 | Compare local echo with a trip through the WASI client | Full `-O2` returned 200 with every byte reversed in 0.47–0.68 s |
| `/stream` and `/duplex` | Keep a single socket through the response | Both returned three bytes before the client sent the remaining 128 KiB |
| `/empty` times out after `/stream` | Run it on a fresh instance | Passed. This serial server can queue requests behind an incomplete upload |

The original client passed 16 of 19 demo tests on the optimized host.
With the corrected response reader in [`round_trip`](../../../../../wasi/tests/hosts/test.py) all
19 passed. The components, assertions and timeouts stayed the same.

The [raw HTTP probe](../1-raw-target/ISSUE.md)
isolates the three differences in 29 requests. Wasmtime also rejects the
backtick and escaped host. The remaining difference occurs when reading
an invalid UTF-8 target as a WASI string. WasmEdge returns 500.

## Reproduce the client behavior with Python alone

Run `python3 tools/review/upstream-issues/wasmedge/wasi-http/reconnect.py`. The [seven-byte
exchange](reconnect.py) uses a loopback server and two response readers.

```text
getresponse(): second socket
HTTPResponse(sock): original socket
```

WasmEdge sends `Connection: close`, which applies after this response
([RFC 9112 §9.6](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.6)).
When [CPython reads that head](https://github.com/python/cpython/blob/v3.13.5/Lib/http/client.py#L1437-L1439)
it gives the socket to the response. The next
[`send`](https://github.com/python/cpython/blob/v3.13.5/Lib/http/client.py#L1035-L1037)
opens another connection. The server still expects the rest of the POST
on the first one. The demo now uses `http.client.HTTPResponse` directly
after sending the first three bytes. The [regression test](../../../../../wasi/tests/hosts/test_host.py)
checks that the whole POST uses one connection.

## Repeat the host measurements

Build [the components](../../../../../wasi/examples/wasi-http/README.md#run) and put the proposed server on
`PATH`. For the optimized build we used the following commands in the
WasmEdge checkout with Ninja, Clang, LLD, fmt and spdlog installed.

```sh
CC=clang CXX=clang++ cmake -S . -B out -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DWASMEDGE_FORCE_DISABLE_LTO=ON -DWASMEDGE_USE_LLVM=OFF \
  -DWASMEDGE_BUILD_PLUGINS=OFF -DWASMEDGE_BUILD_WAT=OFF \
  -DCMAKE_CXX_FLAGS_RELEASE="-O2 -DNDEBUG" \
  -DCMAKE_SHARED_LINKER_FLAGS=-fuse-ld=lld -DCMAKE_EXE_LINKER_FLAGS=-fuse-ld=lld
cmake --build out --target wasmedge
export PATH="$PWD/out/tools/wasmedge:$PATH"
```

From the typed-http root run the [existing suites on WasmEdge](suite.py).
The demo uses Node to sign its tokens and passes. The shared suite exits
nonzero on the three raw HTTP differences above. It uses the original
expectations throughout.

```sh
dir=tools/review/upstream-issues/wasmedge/wasi-http
python3 "$dir/suite.py" build/wasi-http/tests.wasm
python3 "$dir/suite.py" build/wasi-http/server.wasm
```

To isolate a case, append a unittest selector such as
`SharedContracts.test_contracts` or `HttpComponent.test_unframed_get_has_no_body`.
For the [timed probe](probe.py), start the upstream and component in
separate terminals, then run the third command. All three use loopback.

```sh
python3 tools/review/upstream-issues/wasmedge/wasi-http/probe.py --upstream 9837
wasmedge serve --enable-component --addr 127.0.0.1:8132 --env UPSTREAM_PORT=9837 -- build/wasi-http/server.wasm
python3 tools/review/upstream-issues/wasmedge/wasi-http/probe.py --port 8132
```

Append `--cases relay` to compare 1 and 64 KiB bodies. With `-O0` the
large local echo succeeded and the relay returned 504. Raising just the
demo handler deadline from 2 to 30 s in a scratch build gave a complete
relay in 15–17 s. End-to-end times include buffering and writing outside
that deadline. These measurements depend on machine load.

## Isolate the release limitation

[WasmEdge 0.19.0](https://github.com/WasmEdge/WasmEdge/releases/tag/0.19.0)
validated all three components, then failed to link WASI CLI imports.
[One environment import](cli.wat) reproduces the distinction without Kotlin.

```sh
wasm-tools parse tools/review/upstream-issues/wasmedge/wasi-http/cli.wat -o cli.wasm
wasmedge validate --enable-component cli.wasm
wasmedge instantiate --enable-component cli.wasm
```

The last command reports unknown import `wasi:cli/environment@0.2.12`
on 0.19.0. It succeeds on the proposed server revision.

## CI decision

Keep the [runtime matrix](../../../../../.github/workflows/wasi.yml) on released
hosts. WasmEdge 0.19.0 has no `serve` command and [PR 5170](https://github.com/WasmEdge/WasmEdge/pull/5170)
is still open. When a release includes the server, check its published
binary with `cli.wat` and both suites above. Compare the raw responses
before recording any host-specific expectations. The 500 on a malformed
target remains an [upstream finding](../1-raw-target/ISSUE.md).

# preview2-shim HTTPServer lowercases incoming QUERY and PROPFIND

Observed with `@bytecodealliance/preview2-shim` 0.32.4 on Node 22.22.2 and
24.20.0, macOS arm64. Nothing filed.

Copy [repro.mjs](repro.mjs) into an empty directory and run there.

```sh
npm install --prefix . --ignore-scripts --no-save --no-package-lock @bytecodealliance/preview2-shim@0.32.4
node repro.mjs
```

The script sends each method to a Node HTTP server and a shim `HTTPServer`
on separate loopback ports. Both handlers are JavaScript. All requests
return 200. The script prints Node's `req.method` alongside the shim's
`req.method()` and fails the final assertion.

```text
GET { tag: 'get' }
QUERY { tag: 'other', val: 'query' }
PROPFIND { tag: 'other', val: 'propfind' }
```

I expected `other("QUERY")` and `other("PROPFIND")`. A handler matching
the registered [QUERY method](https://www.rfc-editor.org/rfc/rfc10008.html)
misses the request. HTTP method tokens are case-sensitive
([RFC 9110 §9.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.1)).
[WASI HTTP](https://github.com/WebAssembly/WASI/blob/v0.2.12/proposals/http/wit/types.wit#L15-L28)
has a dedicated `get` variant and carries both remaining methods in
`other(string)`.

The [worker](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/io/worker-http.ts#L85)
passes through Node's method. [`parseMethod`](https://github.com/bytecodealliance/jco/blob/preview2-shim-v0.32.4/packages/preview2-shim/src/nodejs/http.ts#L743-L749)
returns the lowercase string as the payload of `other`, losing the original
spelling before the handler runs.

# Run the WASI HTTP example

Extract this archive into an empty directory. From that directory run the
commands below with Python 3.9+ and curl on PATH. The first build needs
network access for Toolchain, third-party libraries and the pinned Wasm tools.

[package.py](package.py) runs the project's Kotlin wrapper with
`do packageWasi`. It selects the bundled Maven repository and keeps
dependency caches under `.example-home` so another project cannot supply
a stale copy of `local.typedhttp:http-wasi:0.0.1`.

On macOS or Linux run

```sh
python3 package.py
build/wasi-http/wasmtime serve --addr 127.0.0.1:8080 -S cli -W gc,exceptions,function-references build/wasi-http/app.wasm
```

In PowerShell on Windows x64 run

```powershell
python package.py
.\build\wasi-http\wasmtime.exe serve --addr 127.0.0.1:8080 -S cli -W 'gc,exceptions,function-references' build/wasi-http/app.wasm
```

Open [the greeting](http://127.0.0.1:8080/hello?name=Ren%C3%A9).
Edit [the handler](app/src/Main.kt), stop the server and repeat the commands.
The plugin generates the WASI export for the top-level `impl.app` property.
To use another property, set its fully qualified name in
[module.yaml](app/module.yaml) and keep the property public or internal.

```yaml
plugins:
  wasi-component:
    enabled: true
    handler: example.shop.service
```

Keep each export in its own directory because the example reuses local
version numbers.

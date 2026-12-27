# Run the WASI HTTP example

Extract the archive into an empty directory. From that directory point the
Kotlin launcher at the bundled Maven repository for this command. Python 3.9+
and curl must be on PATH. The wrapper, external dependencies and pinned Wasm
tools need network access on first use.

On macOS or Linux run

```sh
chmod +x kotlin
printf '"-Dmaven.repo.local=%s/repository"\n' "$PWD" > repository.args
KOTLIN_CLI_JAVA_OPTIONS=@repository.args ./kotlin do packageWasi
build/wasi-http/wasmtime serve --addr 127.0.0.1:8080 -S cli -W gc,exceptions,function-references build/wasi-http/app.wasm
```

In PowerShell on Windows x64 run

```powershell
$option = '"-Dmaven.repo.local=' + (Resolve-Path repository).Path.Replace('\', '/') + '"'
[IO.File]::WriteAllText((Join-Path $PWD 'repository.args'), $option)
$previous = $env:KOTLIN_CLI_JAVA_OPTIONS
try {
    $env:KOTLIN_CLI_JAVA_OPTIONS = '@repository.args'
    .\kotlin.bat do packageWasi
    if ($LASTEXITCODE -ne 0) { throw 'Packaging failed' }
} finally {
    $env:KOTLIN_CLI_JAVA_OPTIONS = $previous
}
.\build\wasi-http\wasmtime.exe serve --addr 127.0.0.1:8080 -S cli -W 'gc,exceptions,function-references' build/wasi-http/app.wasm
```

Open [the greeting](http://127.0.0.1:8080/hello?name=Ren%C3%A9).
Edit [the handler](app/src/Main.kt), stop the server and repeat the commands.
The `local.typedhttp` coordinates belong to this example.

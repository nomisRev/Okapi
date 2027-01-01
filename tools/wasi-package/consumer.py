"""Compare two independent local publications and run a separate WASI application."""
from hashlib import sha256
from http.client import HTTPConnection
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from export import export, task_args
from local_maven import environment
from package import KOTLIN, ROOT
from publication import require_missing_bindings

sys.path.insert(0, str(ROOT / "experiments/wasi-http"))
from wasmtime_host import RUNTIME, serving_port


def exercise(component, runtime=RUNTIME, expected="Hello René"):
    command = [runtime, "serve", "--addr", "127.0.0.1:0", "-S", "cli",
               "-W", "gc,exceptions,function-references", component]
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding="utf-8") as host:
        try:
            client = HTTPConnection("127.0.0.1", serving_port(host), timeout=10)
            try:
                client.request("GET", "/hello?name=Ren%C3%A9")
                with client.getresponse() as response:
                    body = response.read().decode()
                    if response.status != 200 or body != expected:
                        raise AssertionError((response.status, body))
            finally:
                client.close()
        finally:
            host.kill()
            host.communicate(timeout=10)


def package_and_serve(project, check):
    app = project / "app"

    def sources():
        return {p.relative_to(app): p.read_bytes() for p in app.rglob("*") if p.is_file()}

    before = sources()
    subprocess.run([sys.executable, "-B", "package.py"], cwd=project, check=True)
    if sources() != before:
        raise AssertionError("Packaging changed the application module")
    component = project / "build/wasi-http/app.wasm"
    check(component, component.parent / RUNTIME.name)
    return component


def test_consumer(http, plugin, output, crypto=None, addon=None):
    # Keep the application and its repository outside the producer checkout.
    with TemporaryDirectory(dir=output.parent) as tmp, TemporaryDirectory() as external:
        example = Path(tmp) / ("wasi-example-crypto.zip" if crypto else "wasi-example.zip")
        export(http, plugin, example, crypto, addon)
        first = sha256(example.read_bytes()).hexdigest()
        # export() creates a new producer and an empty Maven repository each time.
        export(http, plugin, example, crypto, addon)
        second = sha256(example.read_bytes()).hexdigest()
        if first != second:
            raise AssertionError(f"Example ZIP differs between publications: {first} vs {second}")
        print(f"Identical example ZIPs: {first}")
        project = Path(external) / "example project"
        with ZipFile(example) as archive:
            archive.extractall(project)
        if (project / "wasi-crypto").exists() != bool(crypto):
            raise AssertionError("Only the authenticated example should include the crypto add-on")
        (project / "kotlin").chmod(0o755)
        repository = project / "repository"
        env = environment(repository, project, isolate=True)
        launcher = project / KOTLIN.name
        # Resolve the incomplete repository before any build can cache the full graph.
        leaf = "cryptography-provider-wasi" if crypto else "wasi-bindings"
        require_missing_bindings(repository, [launcher, "build", "-m", "app", "--build-dir", project / "negative"],
                                 "Unable to resolve dependencies", module=leaf, cwd=project, env=env)
        original = Path(tmp) / output.name
        if crypto:
            from bearer import exercise_bearer
            shutil.copyfile(package_and_serve(project, exercise_bearer), original)
        else:
            check_handler_setting(project, original)
        original.replace(output)
        # Hand off the exact archive only after both publications and the external
        # application pass. Never share the mutable repository with Gradle.
        verified = output.parent / "verified"
        verified.mkdir(exist_ok=True)
        example.replace(verified / example.name)
    print(f"Published libraries locally and exercised {output}")


def check_handler_setting(project, original):
    # Both values are available throughout. Only the plugin setting changes
    # between builds, so a stale generated entry would still serve the greeting.
    (project / "app/src/Other.kt").write_text(
        'package example.shop\n\nimport http.*\n\n'
        'internal val service: HttpHandler = { Response(Status.Ok, body = Content("Shop")) }\n',
        encoding="utf-8",
    )
    shutil.copyfile(package_and_serve(project, exercise), original)
    descriptor = project / "app/module.yaml"
    settings = descriptor.read_text(encoding="utf-8")
    custom = "wasi-component:\n    enabled: true\n    handler: example.shop.service"
    descriptor.write_text(settings.replace("wasi-component: enabled", custom), encoding="utf-8")
    package_and_serve(project, lambda component, runtime: exercise(component, runtime, "Shop"))


if __name__ == "__main__":
    output, http, plugin, *optional = task_args("consumer", "consumer.wasm", "consumer-crypto.wasm")
    test_consumer(http, plugin, output, *optional)

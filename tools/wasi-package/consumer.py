"""Compare two independent local publications and run a separate WASI application."""
from hashlib import sha256
from http.client import HTTPConnection
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from export import export
from local_maven import environment
from package import KOTLIN, ROOT
from publication import require_missing_bindings

sys.path.insert(0, str(ROOT / "experiments/wasi-http"))
from wasmtime_host import RUNTIME, serving_port


def exercise(component, runtime=RUNTIME):
    command = [runtime, "serve", "--addr", "127.0.0.1:0", "-S", "cli",
               "-W", "gc,exceptions,function-references", component]
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding="utf-8") as host:
        try:
            client = HTTPConnection("127.0.0.1", serving_port(host), timeout=10)
            try:
                client.request("GET", "/hello?name=Ren%C3%A9")
                with client.getresponse() as response:
                    body = response.read().decode()
                    if response.status != 200 or body != "Hello René":
                        raise AssertionError((response.status, body))
            finally:
                client.close()
        finally:
            host.kill()
            host.communicate(timeout=10)


def test_consumer(http, plugin, output):
    # Keep the application and its repository outside the producer checkout.
    with TemporaryDirectory(dir=output.parent) as tmp, TemporaryDirectory() as external:
        example = Path(tmp) / "wasi-example.zip"
        export(http, plugin, example)
        first = sha256(example.read_bytes()).hexdigest()
        # export() creates a new producer and an empty Maven repository each time.
        export(http, plugin, example)
        second = sha256(example.read_bytes()).hexdigest()
        if first != second:
            raise AssertionError(f"Example ZIP differs between publications: {first} vs {second}")
        print(f"Identical example ZIPs: {first}")
        project = Path(external) / "example project"
        with ZipFile(example) as archive:
            archive.extractall(project)
        (project / "kotlin").chmod(0o755)
        repository = project / "repository"
        env = environment(repository, project, isolate=True)
        launcher = project / KOTLIN.name
        # Resolve the incomplete repository before any build can cache the full graph.
        require_missing_bindings(repository, [launcher, "build", "-m", "app", "--build-dir", project / "negative"],
                                 "Unable to resolve dependencies", cwd=project, env=env)
        subprocess.run([sys.executable, "-B", "package.py"], cwd=project, check=True)
        component = project / "build/wasi-http/app.wasm"
        exercise(component, component.parent / RUNTIME.name)
        shutil.copyfile(component, Path(tmp) / output.name).replace(output)
    print(f"Published four libraries locally and exercised {output}")


if __name__ == "__main__":
    _, name, output, http, plugin = sys.argv
    if name != "consumer" or Path(output) != ROOT / "build/wasi-http/consumer.wasm":
        sys.exit("Expected the testWasiConsumer task output")
    test_consumer(Path(http), Path(plugin), Path(output))

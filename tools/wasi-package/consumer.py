"""Publish into an empty Maven repository and run a separate WASI application."""
from http.client import HTTPConnection
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

from package import HTTP_MODULES, KOTLIN, ROOT, compile_app, stage, wrap

sys.path.insert(0, str(ROOT / "experiments/wasi-http"))
from wasmtime_host import RUNTIME, serving_port


def exercise(component):
    command = [RUNTIME, "serve", "--addr", "127.0.0.1:0", "-S", "cli",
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


def test_consumer(http, output):
    with TemporaryDirectory(dir=output.parent) as tmp:
        base = Path(tmp)
        repository = base / "local repository"
        env = os.environ.copy()
        # The wrapper splits options at spaces. Quote the full path in a JDK argument file.
        options = base / "publish.args"
        options.write_text(json.dumps(f"-Dmaven.repo.local={repository.as_posix()}", ensure_ascii=False),
                           encoding="utf-8")
        env["KOTLIN_CLI_JAVA_OPTIONS"] = f"@{options.relative_to(ROOT).as_posix()}"
        # The producer and its link outputs are gone before the consumer starts.
        with TemporaryDirectory(dir=base) as producer:
            stage(Path(producer), HTTP_MODULES, {"http": http / "bindings"}, publish=True)
            subprocess.run([KOTLIN, "publish", "mavenLocal", "-m", "http-wasi", "--transitive",
                            "--project-dir", producer], cwd=ROOT, env=env, check=True)
        for module in HTTP_MODULES:
            name = f"{module}-wasm-wasi"
            artifact = repository / "local/typedhttp" / name / "0.0.1" / f"{name}-0.0.1.klib"
            if not artifact.is_file():
                raise FileNotFoundError(artifact)

        project = base / "consumer"
        shutil.copytree(ROOT / "experiments/wasi-http-consumer", project,
                        ignore=shutil.ignore_patterns("build", ".kotlin"))
        core = compile_app(project, "app", project / "build", env)
        component = wrap(core, http / "wit", project, output.parent)
        exercise(component)
        component.replace(output)
    print(f"Published four libraries locally and exercised {output}")


if __name__ == "__main__":
    _, name, output, http = sys.argv
    if name != "consumer" or Path(output) != ROOT / "build/wasi-http/consumer.wasm":
        sys.exit("Expected the testWasiConsumer task output")
    test_consumer(Path(http), Path(output))

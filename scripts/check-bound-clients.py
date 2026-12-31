#!/usr/bin/env python3
"""Run the bound-client fixtures through real KSP and downstream KMP consumers.

Toolchain emits KSP output in platform fragments. Keeping the API and consumer
in separate modules tests real generated output without copying it into common
sources or treating the same-module visibility limitation as solved.
"""
from pathlib import Path
import argparse
import shutil
import subprocess
import tempfile

REPO = Path(__file__).resolve().parent.parent
PLATFORMS = ["jvm", "wasmJs", "macosArm64"]
ERRORS = ["NotFound", "Conflict", "Gone", "PreconditionFailed", "TooManyRequests",
          "InternalServerError", "ServiceUnavailable", "GatewayTimeout", "NotImplemented"]


def write(root, path, text):
    target = root / path
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text)


def prepare(root):
    shutil.copy2(REPO / "kotlin", root / "kotlin")
    for module in ["http", "http-ksp"]:
        for source in (REPO / module).iterdir():
            if source.is_dir() and (source.name.startswith("src") or source.name == "resources"):
                shutil.copytree(source, root / module / source.name)
        text = (REPO / module / "module.yaml").read_text().split("\nplugins:")[0]
        write(root, f"{module}/module.yaml", text)
    write(root, "project.yaml", "modules: [http, http-ksp, api, consumer]\n")
    settings = """settings:
  kotlin:
    version: 2.5.0
    freeCompilerArgs: ["-XXLanguage:+CollectionLiterals", "-Xname-based-destructuring=complete", "-XXLanguage:+CompanionBlocks"]
"""
    product = "product:\n  type: kmp/lib\n  platforms: [jvm, wasmJs, macosArm64]\n"
    write(root, "api/module.yaml", product + "dependencies:\n  - ../http: exported\n" + settings +
          "    ksp:\n      processors:\n        - ../http-ksp\n")
    write(root, "consumer/module.yaml", product + "dependencies:\n  - ../api\n" +
          "test-dependencies:\n  - org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0\n" + settings)
    write(root, "api/src/BoundOffice.kt", (REPO / "example/src/BoundOffice.kt").read_text())
    write(root, "consumer/test/BoundClientTest.kt", (REPO / "example/test/BoundClientTest.kt").read_text())
    write(root, "api/src/Maximum.kt", f"""package example.bound
import http.*
object Maximum : Group() {{
    val read by Endpoint.secured(officeSecurity).errors(Status.Unauthorized)
        .get {{ "maximum" / int("id") }}
        .errors({', '.join('Status.' + error for error in ERRORS)}).returns(Status.NoContent)
}}
""")
    errors = ["Unauthorized"] + ERRORS
    contexts = ", ".join("_: Raise<Status." + error + ">" for error in errors)
    response = "ScopedResponse10<" + ", ".join("Status." + error for error in errors + ["NoContent"]) + ">"
    call = "read(client, scoped).code"
    for error in errors:
        call = f"recover({{ {call} }}) {{ error: Status.{error} -> error.code }}"
    write(root, "consumer/test/MaximumTest.kt", f"""package example.bound
import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
class MaximumTest {{
    context({contexts})
    private suspend fun read(client: MaximumClient, scoped: Boolean): Status.NoContent =
        if (scoped) client.read.exchange(1) {{ response: {response} -> response.decode() }} else client.read(1)

    @Test fun `the maximum retains all error contexts on this platform`() = runTest {{
        for (status in listOf<Status>({', '.join('Status.' + error for error in ['NoContent'] + errors)})) {{
            val client = Maximum.client(HttpClient {{ Response(status) }}).with("Ada")
            for (scoped in [false, true]) assertEquals(status.code, {call})
        }}
    }}
}}
""")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--platform", action="append", choices=PLATFORMS)
    parser.add_argument("--keep", action="store_true")
    args = parser.parse_args()
    root = Path(tempfile.mkdtemp(prefix="bound-client-platforms-"))
    print(root, flush=True)
    passed = False
    try:
        prepare(root)
        outputs = []
        for platform in args.platform or PLATFORMS:
            log = root / f"{platform}.log"
            with log.open("w") as output:
                result = subprocess.run(["./kotlin", "test", "-m", "consumer", "-p", platform],
                                        cwd=root, stdout=output, stderr=subprocess.STDOUT)
            if result.returncode:
                raise RuntimeError(f"{platform} failed; see {log}")
            generated = root / f"build/generated/api/{platform}/src/ksp/kotlin"
            files = {str(path.relative_to(generated)): path.read_bytes() for path in generated.rglob("*.kt")}
            assert files, f"No generated API for {platform}"
            outputs.append(files)
            print(f"{platform}: generated clients and all 10 consumer tests passed", flush=True)
        assert all(output == outputs[0] for output in outputs), "Generated API differs across platforms"
        passed = True
    finally:
        if passed and not args.keep:
            shutil.rmtree(root)
        else:
            print(f"Retained {root}", flush=True)


if __name__ == "__main__":
    main()

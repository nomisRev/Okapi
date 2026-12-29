"""Direct three-error interpreter beside the tagged control; only temporary sources change."""
from pathlib import Path
import argparse
import re
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
control = runpy.run_path(str(here.parent / "reusable/run.py"))
edit = control["domain"]["edit"]


def prepare(root):
    control["prepare"](root, True)
    for name in ["Direct.kt", "Dsl.kt"]:
        shutil.copy2(here / name, root / "http/src" / ("Direct" + name))
    edit(root / "http/src/Output.kt", ("    /** Whether the declared cases", """    internal open fun malformedResponse(problems: List<Problem>, accept: List<String>): Response? =
        unreadable?.let { encode(it(problems), accept) }

    /** Whether the declared cases"""), ("    val handlesMalformed:", "    open val handlesMalformed:"))
    edit(root / "http/src/Readings.kt", ("errors.unreadable?.let { errors.encode(it(e.problems), accept) }", "errors.malformedResponse(e.problems, accept)"))
    edit(root / "http/src/Examples.kt", ("private fun <A> Output<A>.sample", "internal fun <A> Output<A>.sample"))
    edit(root / "http/src/Security.kt",
         ("private fun <C, P, I, E, O> Secured<C, I, E, O>.route(", "internal fun <C, P, I, E, O> Secured<C, I, E, O>.route("),
         ("private suspend fun <C, I, A> Secured<C, I, *, *>.exchange(", "internal suspend fun <C, I, A> Secured<C, I, *, *>.exchange("))
    edit(root / "http-ksp/src/ClientProcessor.kt", ('"http.AuthenticatedEndpoint",', '"http.AuthenticatedEndpoint", "http.DirectEndpoint",'))
    edit(root / "http-json-schema/src/Api.kt",
         ("val http = socket?.handshake ?: operation", "val http = (socket?.handshake ?: operation).let { if (it is http.DirectEndpoint<*, *, *, *, *, *, *>) it.operation else it }"),
         ('is WebSocketOperation<*, *, *> -> error("A handshake cannot be a socket.")',
          'is WebSocketOperation<*, *, *> -> error("A handshake cannot be a socket.")\n        is http.DirectEndpoint<*, *, *, *, *, *, *> -> error("Already unwrapped")'))
    edit(root / "http/src/Outbound.kt", ('require(operation !is Secured<*, *, *, *> || operation.security === first)',
         'val wire = if (operation is DirectEndpoint<*, *, *, *, *, *, *>) operation.operation else operation\n        require(wire !is Secured<*, *, *, *> || wire.security === first)'))
    shutil.copy2(here / "Contracts.kt", root / "api/src/Interpreted.kt")
    shutil.copy2(here / "InterpreterTest.kt", root / "night/test")


def check_types(root):
    source = root / "festival/src/DirectChecks.kt"
    shutil.copy2(here / "Checks.kt", source)
    labels = {n: line.partition("// ")[2] for n, line in enumerate(source.read_text().splitlines(), 1) if "// " in line}
    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (root / "direct-checks.log").write_text(result.stdout)
    errors = {}
    for message in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"festival/src/DirectChecks.kt:(\d+):", message)
        if location:
            errors.setdefault(labels.get(int(location[1])), []).append(message.splitlines()[0])
        elif not message.startswith("Task "):
            raise RuntimeError(result.stdout)
    expected = {"error": "No context argument", "success": "Status.Accepted", "contexts": "No context argument",
                "credentials": "Unresolved reference", "reference": "No context argument"}
    assert result.returncode and errors.keys() == expected.keys(), result.stdout
    assert all(text in " ".join(errors[label]) for label, text in expected.items()), result.stdout
    source.unlink()
    print("Verified direct handler types, required client contexts, credential binding and the reference limitation.", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--keep", action="store_true")
    args = parser.parse_args()
    root = Path(tempfile.mkdtemp(prefix="night-tide-interpreter-"))
    print(root, flush=True)
    try:
        prepare(root)
        control["run"](root, "test", "-m", "night", "-p", "jvm")
        control["run"](root, "build", "-m", "festival", "-p", "wasmJs")
        check_types(root)
        control["check_types"](root)
        control["domain"]["check_types"](root, False)
        control["domain"]["check_types"](root, True)
    finally:
        if not args.keep:
            shutil.rmtree(root)

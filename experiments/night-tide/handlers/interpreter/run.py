"""Direct zero-through-nine-error interpreters beside the tagged control; only temporary sources change."""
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
generate = runpy.run_path(str(here / "generate.py"))


def prepare(root, max_errors=9):
    control["prepare"](root, True)
    for name in ["Direct.kt", "Dsl.kt"]:
        shutil.copy2(here / name, root / "http/src" / ("Direct" + name))
    (root / "http/src/DirectInterpreters.kt").write_text(generate["interpreters"](max_errors))
    (root / "http/src/DirectFinishers.kt").write_text(generate["finishers"](max_errors))
    edit(root / "http/src/Output.kt", ("    /** Whether the declared cases", """    internal open fun malformedResponse(problems: List<Problem>, accept: List<String>): Response? =
        unreadable?.let { encode(it(problems), accept) }

    /** Whether the declared cases"""), ("    val handlesMalformed:", "    open val handlesMalformed:"))
    edit(root / "http/src/Readings.kt", ("errors.unreadable?.let { errors.encode(it(e.problems), accept) }", "errors.malformedResponse(e.problems, accept)"))
    edit(root / "http/src/Examples.kt", ("private fun <A> Output<A>.sample", "internal fun <A> Output<A>.sample"))
    edit(root / "http/src/Security.kt",
         ("private fun <C, P, I, E, O> Secured<C, I, E, O>.route(", "internal fun <C, P, I, E, O> Secured<C, I, E, O>.route("),
         ("private suspend fun <C, I, A> Secured<C, I, *, *>.exchange(", "internal suspend fun <C, I, A> Secured<C, I, *, *>.exchange("))
    public = ", ".join(f'"http.DirectPublic{n}"' for n in range(max_errors + 1))
    secured = ", ".join(f'"http.DirectSecured{n}"' for n in range(max_errors + 1) if n != 3)
    edit(root / "http-ksp/src/ClientProcessor.kt",
         ('"http.Endpoint" ->', f'"http.Endpoint", {public} ->'),
         ('"http.AuthenticatedEndpoint",', f'"http.AuthenticatedEndpoint", "http.DirectEndpoint", {secured},'))
    edit(root / "http-json-schema/src/Api.kt",
         ("val http = socket?.handshake ?: operation", "val http = (socket?.handshake ?: operation).let { if (it is http.DirectOperation) it.operation else it }"),
         ('is WebSocketOperation<*, *, *> -> error("A handshake cannot be a socket.")',
          'is WebSocketOperation<*, *, *> -> error("A handshake cannot be a socket.")\n        is http.DirectOperation -> error("Already unwrapped")'))
    edit(root / "http/src/Outbound.kt", ('require(operation !is Secured<*, *, *, *> || operation.security === first)',
         'val wire = if (operation is DirectOperation) operation.operation else operation\n        require(wire !is Secured<*, *, *, *> || wire.security === first)'))
    shutil.copy2(here / "Contracts.kt", root / "api/src/Interpreted.kt")
    shutil.copy2(here / "Matrix.kt", root / "api/src")
    shutil.copy2(here / "MatrixSignatures.kt", root / "festival/src")
    shutil.copy2(here / "InterpreterTest.kt", root / "night/test")
    shutil.copy2(here / "MatrixTest.kt", root / "night/test")
    if max_errors == 9:
        shutil.copy2(here / "Nine.kt", root / "api/src")
        shutil.copy2(here / "NineTest.kt", root / "night/test")
        shutil.copy2(here / "NineSignatures.kt", root / "festival/src")
        shutil.copy2(here / "Intermediate.kt", root / "api/src")
        shutil.copy2(here / "IntermediateTest.kt", root / "night/test")
        shutil.copy2(here / "IntermediateSignatures.kt", root / "festival/src")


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
    expected.update({f"{kind}-{arity}-error": "No context argument"
                     for kind in ["public", "secured"] for arity in ["zero", "one", "two"]})
    expected.update({"public-zero-success": "Status.Accepted", "secured-zero-success": "Status.Accepted",
                     "no-input": "Too many arguments", "input-required": "No value passed",
                     "one-context": "No context argument", "second-context": "Raise<Declined>",
                     "auth-context": "Raise<Status.Unauthorized>", "mixed-credentials": "Unresolved reference"})
    assert result.returncode and errors.keys() == expected.keys(), result.stdout
    assert all(text in " ".join(errors[label]) for label, text in expected.items()), result.stdout
    source.unlink()
    print(f"Verified {len(expected)} direct negative expressions for handlers, inputs, contexts, credentials and references.", flush=True)


def check_capacity(root):
    source = root / "festival/src/CapacityCheck.kt"
    source.write_text('''package tickets
import http.*
import http.direct.Endpoint
import http.direct.returns
private val ten = Endpoint.get("ten").errors(nineErrors).errors(case(Status.BadGateway)).returns(Status.NoContent)
''')
    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (root / "direct-capacity.log").write_text(result.stdout)
    errors = [message for message in result.stdout.split("ERROR: ")[1:] if not message.startswith("Task ")]
    assert result.returncode and len(errors) == 1, result.stdout
    assert "festival/src/CapacityCheck.kt:5:" in errors[0] and "returns" in errors[0], result.stdout
    assert errors[0].startswith("None of the following candidates is applicable:"), result.stdout
    assert "receiver type mismatch" in errors[0] and "Status.BadGateway" in errors[0], result.stdout
    source.unlink()
    print("Verified tenth-error rejection without the plugin; checker.py verifies the custom diagnostic.", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--max-errors", type=int, choices=[3, 9], default=9)
    args = parser.parse_args()
    root = Path(tempfile.mkdtemp(prefix="night-tide-interpreter-"))
    print(root, flush=True)
    try:
        prepare(root, args.max_errors)
        control["run"](root, "test", "-m", "night", "-p", "jvm")
        test_log = (root / "test--m-night--p-jvm.log").read_text()
        assert "will not be executed" not in test_log, test_log
        control["run"](root, "build", "-m", "festival", "-p", "wasmJs")
        if args.max_errors == 9:
            check_capacity(root)
        check_types(root)
        control["check_types"](root)
        control["domain"]["check_types"](root, False)
        control["domain"]["check_types"](root, True)
    finally:
        if not args.keep:
            shutil.rmtree(root)

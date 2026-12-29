"""Run the success experiment in a disposable copy of Night Tide."""
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
composition = runpy.run_path(str(here.parent / "composition/run.py"))
plain = composition["plain"]
edit = plain["edit"]


def prepare(root):
    plain["prepare"](root)
    composition["extend"](root)
    src = root / "http/src"
    edit(src / "EndpointBuilder.kt",
         ("fun returns(status: Status): Endpoint<I, E, Unit> = returns(case(status))",
          "inline fun <reified S : Status> returns(status: S) = returns(exact(status))"))
    for name, count in [("SecuredDsl", 2), ("Choices", 2), ("Chain", 4)]:
        path = src / (name + ".kt")
        source, matches = re.subn(
            r"fun <([^>\n]+)> ([^\n]+\.returns)\(status: Status\)\s*=\s*returns\(case\(status\)\)",
            r"inline fun <\1, reified Success : Status> \2(status: Success) = returns(exact(status))",
            path.read_text())
        assert matches == count, name
        path.write_text(source)
    edit(src / "Output.kt", ("for a typed error", "for a typed response"))
    edit(root / "festival/src/BoxOffice.kt",
         ("{ subject, key -> inventory.release(subject, key) }", """{ subject, key ->
            inventory.release(subject, key)
            Status.NoContent
        }"""))
    tests = root / "night/test"
    tests.rename(root / "unit-tests")
    tests.mkdir()
    shutil.copy2(root / "unit-tests/FestivalTest.kt", tests)
    shutil.copy2(here / "SuccessTest.kt", tests)
    shutil.copy2(here / "Forward.kt", root / "api/src")


def typed_cases(root):
    # Keep one explicit Unit factory for low-level consumers of a fixed wire status.
    src = root / "http/src"
    edit(src / "Output.kt",
         ("fun case(status: Status): Case<Unit> = Case(status, constant(Unit))",
          """inline fun <reified S : Status> case(status: S): Case<S> = exact(status)

fun empty(status: Status): Case<Unit> = Case(status, constant(Unit))"""),
         ("fun noContent(): Case<Unit>", "fun noContent(): Case<Status.NoContent>"),
         ("return case(status).transform", "return empty(status).transform"),
         ("or case(status) for a numeric code", "or empty(status) for a numeric code"))
    for path, code in [
        (src / "Conditional.kt", "PreconditionFailed"),
        (src / "WebSocketEndpoint.kt", "Unauthorized"),
        (root / "http-oauth/src/TokenEndpoint.kt", "Ok"),
        (root / "http-oidc/src/OpenIdClient.kt", "Unauthorized"),
    ]:
        edit(path, (f"case(Status.{code})", f"empty(Status.{code})"))
        if path.parent != src:
            edit(path, ("import http.case\n", "import http.case\nimport http.empty\n"))
    for name in ["Api", "Mixed", "Stock"]:
        path = root / f"api/src/{name}.kt"
        path.write_text(re.sub(r"case\((Status\.\w+)\)\.transform", r"empty(\1).transform", path.read_text()))
    edit(root / "api/src/Forward.kt", ("= case(status)", "= empty(status)"))


def check_types(root, typed):
    source = root / "festival/src/Checks.kt"
    shutil.copy2(here / source.name, source)
    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    labels = {n: line.partition("// ")[2] for n, line in enumerate(source.read_text().splitlines(), 1)
              if "// " in line}
    wrong = "expected 'Status.NoContent', actual "
    missing = "No context argument"
    expected = {
        "Unit handler": wrong + "'Unit'", "wrong success": wrong + "'Status.Accepted'",
        "wrong upstream": wrong + "'Status.Accepted'", "wrong error": wrong + "'Status.Conflict'",
        "mixed": "expected 'Int', actual 'Any'", "direct": missing, "generated": missing,
        "helper": "receiver type mismatch", "domain": missing,
    }
    if typed:
        expected.update({"described": wrong + "'Status.Conflict'", "shortcut": wrong + "'Status.Accepted'",
                         "both cases": missing})
    errors = []
    for message in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"festival/src/Checks.kt:(\d+):", message)
        if location:
            errors.append((labels.get(int(location[1])), message.splitlines()[0]))
    if (not result.returncode or len(errors) != len(expected) or
            any(reason not in dict(errors).get(label, "") for label, reason in expected.items())):
        raise SystemExit(result.stdout + f"\nExpected {expected}, found {errors}")
    print(f"Verified {len(errors)} compiler errors with typed cases = {typed}.", flush=True)
    source.unlink()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="night-tide-success-") as work:
        root = Path(work)
        prepare(root)
        for typed in (False, True):
            if typed:
                typed_cases(root)
            subprocess.run(["./kotlin", "test", "-m", "night", "-p", "jvm"], cwd=root, check=True)
            check_types(root, typed)

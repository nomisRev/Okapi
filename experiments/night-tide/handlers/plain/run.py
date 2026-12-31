"""Isolated plain Raise comparison, based on the open variant."""
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
handlers = here.parent


def edit(path, *changes):
    source = path.read_text()
    for before, after in changes:
        assert before in source, (path, before)
        source = source.replace(before, after)
    path.write_text(source)


def prepare(root):
    project = runpy.run_path(str(handlers.parent / "run.py"))
    project["libraries"].extend(["http-json-schema", "http-openapi"])
    project["prepare"](root)
    runpy.run_path(str(handlers / "run.py"))["configure"](root, "open")
    src = root / "http/src"
    # Set aside role-specific declarations in this disposable copy.
    for name in ("Access.kt", "Attempt.kt", "Split.kt"):
        (src / name).rename(root / name)
    edit(src / "SecuredDsl.kt",
         ("context(Access<A>) Raise<E>.", "context(Raise<A>, Raise<E>) "),
         ("handler(Access(access),", "handler(access,"),
         ("access.failures", "access"), ("Access<A>", "Raise<A>"), ("Access<B>", "Raise<B>"))
    edit(src / "Choices.kt", ("Access<A>", "Raise<A>"))
    p = src / "Recoveries.kt"
    s = p.read_text()
    p.write_text(s[:s.index("inline fun <A, O> recoverAccess")] +
                 s[s.index("fun <C, I, A, X, Y>"):].replace(".peers(", ".errors("))
    edit(root / "api/src/Stock.kt", (".peers(", ".errors("))
    edit(src / "EndpointBuilder.kt", ("    /** Use this operation ID", """    @PublishedApi
    internal fun <Y> append(next: Output<Y>) =
        EndpointBuilder(method, path, input, combine(errors, next), id)

    /** Use this operation ID"""))
    edit(src / "Dsl.kt", ("    internal fun <O> finish", """    @PublishedApi
    internal fun <Y> append(next: Output<Y>) =
        ResponseStep(base, method, path, id, input, combine(errors, next))

    internal fun <O> finish"""))
    shutil.copy2(here / "Chain.kt", src)
    shutil.copy2(here / "Contracts.kt", root / "api/src")
    p = root / "festival/src/Storefront.kt"
    s = p.read_text().replace("import arrow.core.Either\n", "").replace("Access<Unauthorized>", "Raise<Unauthorized>")
    s = s.replace("context(Access(this)) { office.with(it.token).account().ticket }", "office.with(it.token).account().ticket")
    p.write_text(s[:s.index("    when (val result = holds.confirm")] + """    attempt(
        { Confirmation(holds.confirm(key), false) },
        { _: Expired -> Confirmation(account().ticket, true) },
    )

""" + s[s.index("class Assets"):])
    # This suite has its own expectations, including intentionally different diagnostics.
    tests = root / "night/test"
    tests.rename(root / "role-tests")
    tests.mkdir()
    shutil.copy2(root / "role-tests/FestivalTest.kt", tests)
    shutil.copy2(here / "PlainTest.kt", tests)
    edit(root / "night/module.yaml", ("test-dependencies:", "test-dependencies:\n  - ../http-openapi"))


def check_types(root):
    source = here / "Checks.kt"
    shutil.copy2(source, root / "festival/src")
    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    labels = {n: line.partition("// ")[2] for n, line in enumerate(source.read_text().splitlines(), 1)
              if "// " in line}
    auth = "Raise<Status.Unauthorized>"
    expected = {
        "mixed result": "actual 'Any'", "forced int": "actual 'Unit'",
        "missing auth": auth, "missing business": "Raise<Status.NotFound>",
        "overlap": "Multiple potential context arguments", "chained retains first": auth,
        "comma retains first": auth, "chain retains auth": auth,
        "undeclared": "No context argument", "numeric": "No context argument",
        "wrong chain": "No context argument", "wrong comma": "No context argument",
        "same types": "Multiple potential context arguments",
        "two before method": "None of the following candidates",
    }
    rejected = {}
    for message in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"festival/src/Checks.kt:(\d+):", message)
        if location:
            n = int(location[1])
            rejected[labels.get(n, str(n))] = message.splitlines()[0]
    if (not result.returncode or rejected.keys() != expected.keys()
            or any(reason not in rejected[label] for label, reason in expected.items())):
        raise SystemExit(result.stdout + f"\nExpected {expected}, found {rejected}")
    print(f"Verified {len(rejected)} expected diagnostics and {len(labels) - len(rejected)} accepted examples.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="night-tide-plain-") as work:
        root = Path(work)
        prepare(root)
        subprocess.run(["./kotlin", "test", "-m", "night", "-p", "jvm"], cwd=root, check=True)
        check_types(root)

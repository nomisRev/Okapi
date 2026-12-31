"""Build on the two-Raise prototype without touching the HTTP source tree."""
from pathlib import Path
import runpy
import shutil
import tempfile

here = Path(__file__).resolve().parent
values = here.parent
fluent = runpy.run_path(str(values / "fluent/run.py"))


def project(root, variant):
    fluent["project"](root, values / "raise")
    # The internal route authenticates and checks scopes before handing us the unread input.
    security = root / "http/src/Security.kt"
    before = "private fun <C, P, I, E, O> Secured<C, I, E, O>.route("
    source = security.read_text()
    assert source.count(before) == 1
    security.write_text(source.replace(before, before.replace("private", "internal")))
    # The checked binding reuses these two helpers within the scratch HTTP module.
    adapter = root / "http/src/SecuredDsl.kt"
    source = adapter.read_text()
    for name in ("class Combined<", "fun <C, P, A, B> Authentication<C, P, A>.mapFailure("):
        assert source.count("private " + name) == 1
        source = source.replace("private " + name, "internal " + name)
    adapter.write_text(source)
    shutil.copy2(variant / "Checks.kt", root / "http/src")
    for directory in ("api/src", "http/test"):
        shutil.copy2(here / "Sales.kt", root / directory)
    shutil.copy2(here / "CheckTest.kt", root / "consumer/test")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        fluent["check"](Path(directory), here, (
            "generated clients", "property names", "a reusable path", "a built path",
            "zero and nine", "duplicate names", "a missing capture", "access and operation",
            "OpenAPI inherits", "an ambiguous response", "a local malformed response", "a shared request",
            "one application", "a workflow", "separate contexts", "ordinary groups", "identical payload",
            "checks stop", "three contexts", "four independent", "only declared", "overlapping statuses",
            "quota alone", "cancellation escapes",
        ), prepare=project)

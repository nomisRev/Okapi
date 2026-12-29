"""Explore domain values on top of the typed status experiment in a disposable checkout."""
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
success = runpy.run_path(str(here.parent / "success/run.py"))
edit = success["edit"]


def prepare(root):
    success["prepare"](root)
    success["typed_cases"](root)
    src = root / "http/src"
    shutil.copy2(here / "Mapping.kt", src)
    edit(src / "Output.kt",
         ("class Case<A> internal constructor", "open class Case<A> internal constructor"),
         ("fun description(text: String): Case<A>", "open fun description(text: String): Case<A>"),
         ("case(status: S): Case<S> = exact(status)", "case(status: S): StatusCase<S> = exact(status)"),
         ("exact(status: S): Case<S>", "exact(status: S): StatusCase<S>"),
         ("""return empty(status).transform({ status }, { value ->
        require(value === status) { "Expected the declared status object for $status, received $value." }
    })""", "return StatusCase(status)"),
         ("fun noContent(): Case<Status.NoContent> = case(Status.NoContent)", ""),
         ("fun empty(status: Status)", "internal fun empty(status: Status)"),
         ("or empty(status) for a numeric code", "or case(status, fixed(value)) for a numeric code"),
         ("""/** The case of an object: the status alone stands for [value]. */
@GeneratedApi
fun <S> only(case: Case<Unit>, value: S): Case<S> = case.transform({ value }, { })""", ""))
    edit(src / "Conditional.kt",
         ("only(empty(Status.PreconditionFailed), Conditional.PreconditionFailed)",
          "case(Status.PreconditionFailed).asValue(Conditional.PreconditionFailed)"))
    edit(root / "http-ksp/src/PartsProcessor.kt",
         ('${parameters[index]}: http.Case<${if (isObject(index)) "kotlin.Unit" else names[index]}>',
          '${parameters[index]}: ${if (isObject(index)) "http.StatusCase<*>" else "http.Case<${names[index]}>"}'),
         ('"only(${parameters[index]}, Case$index)"', '"${parameters[index]}.asValue(Case$index)"'),
         ('["http.oneOf", "http.only"]', '["http.oneOf"]'))
    edit(root / "http-oauth/src/TokenEndpoint.kt", ("import http.empty\n", ""),
         ("OAuthError, Unit> =", "OAuthError, Status.Ok> ="), ("empty(Status.Ok)", "case(Status.Ok)"))
    edit(root / "http-oauth/src/OAuthClient.kt",
         ("val revoke: (suspend Raise<OAuthError>.(ClientForm) -> Unit)?",
          "val revoke: (suspend Raise<OAuthError>.(ClientForm) -> http.Status.Ok)?"))
    edit(root / "http-oidc/src/OpenIdClient.kt", ("import http.empty\n", ""),
         ("empty(Status.Unauthorized)", "case(Status.Unauthorized)"),
         ("Raise<Unit>.(String)", "Raise<Status.Unauthorized>.(String)"),
         ("recover<Unit, Pair<ByteString, Boolean>>", "recover<Status.Unauthorized, Pair<ByteString, Boolean>>"))
    for name in ["Api", "Mixed", "Stock"]:
        path = root / f"api/src/{name}.kt"
        source, n = re.subn(r"empty\((Status\.\w+)\)\.transform\(\{ (\w+) }, \{}\)", r"case(\1).asValue(\2)", path.read_text())
        assert n, path
        path.write_text(source)
    edit(root / "api/src/Forward.kt", ("= empty(status)", "= case(status, fixed(Unit))"))
    shutil.copy2(here / "Domain.kt", root / "api/src")
    shutil.copy2(here / "DomainTest.kt", root / "night/test")
    models(root)


def models(root):
    # KSP generates the sum constructor in platform sources. Use it from the next common module.
    (root / "model/src").mkdir(parents=True)
    shutil.copy2(here / "Model.kt", root / "model/src")
    shutil.copy2(root / "api/module.yaml", root / "model/module.yaml")
    edit(root / "api/module.yaml", ("../http: exported", "../model: exported"))
    edit(root / "project.yaml", ("  - api\n", "  - model\n  - api\n"))


def check_types(root, overload):
    source = root / "festival/src/Checks.kt"
    shutil.copy2(here / source.name, source)
    if overload:
        shutil.copy2(here / "Overload.kt", source.parent)
    labels = {n: line.partition("// ")[2] for n, line in enumerate(source.read_text().splitlines(), 1)
              if "// " in line}
    expected = {
        "query": "cannot carry a query", "shortcut": "Unresolved reference 'noContent'",
        "empty": "Cannot access", "header": "Unresolved reference 'asValue'",
        "body": "Unresolved reference 'asValue'", "twice": "Unresolved reference 'asValue'",
        "generated": "StatusCase<*>", "result": "expected 'Released', actual 'Missing'",
    }
    if not overload:
        expected.update({name: "None of the following" for name in ["object", "string", "nested"]})
        expected["named"] = "No parameter with name 'value'"
    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    errors = {}
    for message in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"festival/src/Checks.kt:(\d+):", message)
        if location:
            errors.setdefault(labels.get(int(location[1])), []).append(message.splitlines()[0])
        elif not message.startswith("Task "):
            raise SystemExit(result.stdout)
    if (not result.returncode or expected.keys() != errors.keys() or
            any(reason not in " ".join(errors[label]) for label, reason in expected.items())):
        raise SystemExit(result.stdout + f"\nExpected {expected}, found {errors}")
    print(f"Verified {len(errors)} rejected expressions with generic overload = {overload}.", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="night-tide-domain-") as work:
        root = Path(work)
        prepare(root)
        subprocess.run(["./kotlin", "test", "-m", "night", "-p", "jvm"], cwd=root, check=True)
        subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "wasmJs"], cwd=root, check=True)
        check_types(root, False)
        check_types(root, True)

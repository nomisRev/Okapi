"""Compare handlers in disposable Night Tide builds. No changes to the library or the baseline."""
import argparse
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
access_variants = {"wrapped": "setup.py", "callback": "named.py"}
open_variants = ("open", *access_variants)
variants = ("narrow", "unified", "named", "roles", *open_variants)
role_variants = ("roles", *open_variants)


def configure(root, variant):
    if variant in access_variants:
        configure(root, "open")
        runpy.run_path(str(here / "denied" / access_variants[variant]))["configure"](root)
        shutil.copy2(here / "denied/BookingTest.kt", root / "night/test")
        if variant == "wrapped":
            (root / "night/test/AccessVariant.kt").write_text("package tickets\ninternal const val wrappedDenials = true\n")
        return
    if variant != "narrow":
        subprocess.run(["patch", "-s", "-p1", "-i", str(here / "unified.patch")], cwd=root, check=True)
    if variant == "named":
        runpy.run_path(str(here / "named.py"))["named"](root)
    elif variant != "open":
        shutil.copy2(here / "HttpError.kt", root / "http/src")
    (root / "night/test/StatusTest.kt").write_text(fixture("StatusTest.kt", variant))
    shutil.copy2(here / "SuccessTest.kt", root / "night/test")
    if variant in role_variants:
        shutil.copy2(here / "Access.kt", root / "http/src")
        shutil.copy2(here / "RoleTest.kt", root / "night/test")
        subprocess.run(["patch", "-s", "-p1", "-i", str(here / "roles.patch")], cwd=root, check=True)
        if variant == "open":
            runpy.run_path(str(here / "open_status.py"))["configure_open"](root)
            runpy.run_path(str(here / "status/recovery.py"))["configure_recovery"](root)
            shutil.copy2(here / "denied/BoundaryTest.kt", root / "night/test")
            (root / "night/test/AccessVariant.kt").write_text("package tickets\ninternal const val wrappedDenials = false\n")
            shutil.copy2(here / "OpenStatusTest.kt", root / "night/test")
            shutil.copy2(here / "status/ReasonTest.kt", root / "night/test")
    else:
        shutil.copy2(here / "CollisionTest.kt", root / "night/test")


def fixture(name, variant):
    text = (here / name).read_text()
    if name == "Boundary.kt":
        return text  # Identical calls in all builds.
    if variant == "narrow":
        text = text.replace(".server(auth)", ".server(auth.propagateAccessErrors())")
        text = text.replace(".server(noBody)", ".server(noBody.propagateAccessErrors())")
    if variant == "named" or variant in open_variants:
        text = text.replace("import http.HttpError.", "import http.Status.")
        text = text.replace("HttpError<*>", "Status" if variant in open_variants else "Status.Named<*>")
    return text


def check(root, variant):
    expected = {"undeclared", "arbitrary", "string", "credential", "verifier", "principal",
                "input", "extra error", "Nothing", "unit", "conflict", "raw", "swapped",
                "reversed", "widened", "numeric", "wrong success"}
    if variant in role_variants:
        expected.update({"direct", "authorized", "collapsed"})
    else:
        expected.add("ambiguous")
        expected.update({"direct", "upstream"} if variant == "narrow" else {"reference"})
    labels = {}
    fixtures = ["Boundary.kt", "Errors.kt"]
    if variant in open_variants:
        fixtures.extend(["Custom.kt", "Alternatives.kt", "Recoveries.kt"])
        expected.update({"unmarked class", "unmarked object", "propagated", "extra status", "business access",
                         "numeric alias", "unhandled conflict", "wrong recovery", "no access"})
        expected.update({"omitted gone", "duplicate callback", "overlapping callback",
                         "broad cannot access", "omitted expired", "two identical peers"})
        expected.update({"other custom", "same code", "custom numeric"})
    if variant in access_variants:
        fixtures.append("denied/Wrapped.kt" if variant == "wrapped" else "denied/Named.kt")
        expected.update({"bare denial", "wrong denial"})
        if variant == "wrapped":
            expected.remove("broad cannot access")
            expected.add("fabricated")
        else:
            expected.add("lost missing")
    for name in fixtures:
        code = fixture(name, variant)
        name = Path(name).name
        (root / "festival/src" / name).write_text(code)
        for line, text in enumerate(code.splitlines(), 1):
            if "// " in text:
                labels[name, line] = text.split("// ")[1]

    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    rejected = {}
    for error in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"festival/src/(\w+\.kt):(\d+):", error)
        if location:
            label = labels.get((location[1], int(location[2])), location[0])
            rejected.setdefault(label, []).append(error.splitlines()[0])
    reasons = {"extra error": "Raise<Expired>", "ambiguous": "Multiple potential context arguments",
               "swapped": "NotFound", "reversed": "Unauthorized", "upstream": "Raise<Unauthorized>",
               "direct": "Missing", "reference": "local"}
    reasons["wrong success"] = "Released"
    if variant in role_variants:
        reasons.update({"extra error": "Local<Expired>", "collapsed": "Access<Unit>", "authorized": "NotFound"})
    if variant in open_variants:
        reasons.update({"omitted gone": "Raise<Status.Gone>", "omitted expired": "Raise<Expired>",
                        "duplicate callback": "Multiple potential context arguments",
                        "overlapping callback": "Multiple potential context arguments",
                        "broad cannot access": "Access<Status.Unauthorized>",
                        "two identical peers": "Multiple potential context arguments"})
        reasons.update({"unmarked class": "opt-in", "unmarked object": "opt-in",
                        "unhandled conflict": "Raise<Status.Conflict>", "wrong recovery": "Raise<Status.Conflict>",
                        "no access": "Access<Status.Unauthorized>"})
    if variant in access_variants:
        reasons.update({"bare denial": "Unauthorized", "wrong denial": "Unauthorized",
                        "fabricated": "internal", "lost missing": "Raise<Missing>"})
    if variant == "wrapped":
        reasons.update({"collapsed": "Raise<AccessDenied<Unit>>", "no access": "Raise<AccessDenied<Status.Unauthorized>>",
                        "direct": "No context argument", "authorized": "No context argument"})
    mismatched = {label: reason for label, reason in reasons.items()
                  if label in expected and not any(reason in msg for msg in rejected.get(label, []))}
    if not result.returncode or rejected.keys() != expected or mismatched:
        print(result.stdout)
        raise SystemExit(f"{variant}: missing {expected - rejected.keys()}, "
                         f"unexpected {rejected.keys() - expected}, wrong diagnostic {mismatched}")
    print(f"{variant}: rejected {len(rejected)} calls, accepted {len(labels) - len(rejected)}", flush=True)


def run(variant):
    with tempfile.TemporaryDirectory(prefix="night-tide-handlers-") as work:
        root = Path(work)
        project = runpy.run_path(str(here.parent / "run.py"))
        if variant in open_variants:
            project["libraries"].extend(["http-json-schema", "http-openapi"])
        project["prepare"](root)
        configure(root, variant)
        if variant in open_variants:
            shutil.copy2(here / "status/OpenApiTest.kt", root / "night/test")
            descriptor = root / "night/module.yaml"
            descriptor.write_text(descriptor.read_text().replace("test-dependencies:", "test-dependencies:\n  - ../http-openapi"))
        subprocess.run(["./kotlin", "test", "-m", "night", "-p", "jvm"], cwd=root, check=True)
        if variant in open_variants:
            checker = runpy.run_path(str(here / "status/checker.py"))
            checker["setup"](root)
            checker["verify"](root)
        check(root, variant)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variant", choices=(*variants, "all"), default="all", nargs="?")
    choice = parser.parse_args().variant
    for variant in variants if choice == "all" else (choice,):
        run(variant)

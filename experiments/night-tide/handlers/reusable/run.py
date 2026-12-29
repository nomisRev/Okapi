"""Compare generated finishers with reusable descriptions on the domain control."""
from pathlib import Path
import json
import re
import runpy
import shutil
import subprocess
import tempfile
import time

here = Path(__file__).resolve().parent
domain = runpy.run_path(str(here.parent / "domain/run.py"))
generate = runpy.run_path(str(here / "generate.py"))


def prepare(root, reusable):
    domain["prepare"](root)
    chain = root / "http/src/Chain.kt"
    header = chain.read_text().split("// Only the finishers", 1)[0]
    chain.write_text(header + generate["finishers"]())
    # Replace the earlier pair finisher with the composable comma overload below.
    domain["edit"](root / "http/src/Recoveries.kt", ("""fun <C, I, A, X, Y> RequestStep<*, I, Authenticated<C, A>>.errors(
    first: Output<X>, second: Output<Y>,
) = pair(errors(combine(first, second)))""", ""))
    (root / "http/src/ErrorCommas.kt").write_text(generate["commas"]())
    shutil.copy2(here / "CommaTest.kt", root / "night/test")
    if reusable:
        shutil.copy2(here / "Errors.kt", root / "http/src")
        shutil.copy2(here / "DescriptorTest.kt", root / "night/test")
        (root / "http/src/ErrorAttachments.kt").write_text(generate["attachments"]())
    declaration = "val commonErrors = errors(missingHold, declinedHold)" if reusable else ""
    use = ".errors(commonErrors)" if reusable else ".errors(missingHold).errors(declinedHold)"
    all_use = ".errors(commonErrors.errors(expiredBooking))" if reusable else ".errors(missingHold, declinedHold, expiredBooking)"
    for name, folder in [("Contracts.kt", "api/src/Reusable.kt"), ("CompositionTest.kt", "night/test/CompositionTest.kt")]:
        source = (here / name).read_text().replace("// PREFIX_DECLARATION", declaration)
        (root / folder).write_text(source.replace("// PREFIX_USE", use).replace("// ALL_USE", all_use))


def run(root, *args):
    start = time.monotonic()
    result = subprocess.run(["./kotlin", *args], cwd=root, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True)
    elapsed = time.monotonic() - start
    name = "-".join(args) + ".log"
    (root / name).write_text(result.stdout)
    if result.returncode:
        raise RuntimeError(result.stdout)
    print(f"{' '.join(args)} passed in {elapsed:.1f}s", flush=True)
    return round(elapsed, 1)


def check_types(root):
    source = root / "festival/src/CompositionChecks.kt"
    source.write_text('''package tickets
import http.*
import arrow.core.raise.context.raise
val wrongError = Reused.check.server { _: Int -> raise(Status.BadRequest) }
val wrongSuccess = Reused.check.server { _: Int -> Status.Accepted }
''')
    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (root / "composition-checks.log").write_text(result.stdout)
    errors = re.findall(r"ERROR: (.*)", result.stdout)
    assert result.returncode and len(errors) == 3, result.stdout
    assert "Status.NoContent" in errors[1] and "Status.Accepted" in errors[1], result.stdout
    assert "CompositionChecks.kt:4:" in result.stdout, result.stdout
    source.unlink()
    print("Verified undeclared error and wrong success diagnostics.", flush=True)


if __name__ == "__main__":
    results = {}
    for reusable in [False, True]:
        label = "reusable" if reusable else "flat"
        with tempfile.TemporaryDirectory(prefix=f"night-tide-{label}-") as work:
            root = Path(work)
            prepare(root, reusable)
            print(f"{label}: {root}", flush=True)
            results[label] = {
                "generated_comma_overloads": generate["commas"]().count("@JvmName"),
                "generated_finishers": generate["finishers"]().count("@JvmName"),
                "generated_attachments": generate["attachments"]().count("@JvmName") if reusable else 0,
                "jvm_test_seconds": run(root, "test", "-m", "night", "-p", "jvm"),
                "wasm_build_seconds": run(root, "build", "-m", "festival", "-p", "wasmJs"),
            }
            check_types(root)
            domain["check_types"](root, False)
            domain["check_types"](root, True)
    print(json.dumps(results, indent=2), flush=True)

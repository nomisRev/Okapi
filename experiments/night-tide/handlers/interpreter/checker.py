"""Compile the new FIR checker and test declarations, substitutions and bindings."""
from pathlib import Path
import argparse
import re
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
interpreter = runpy.run_path(str(here / "run.py"))


def setup(root, max_errors=9):
    runpy.run_path(str(here.parent / "status/checker.py"))["setup"](root)
    plugin = root / "http-checker/src/Plugin.kt"
    source = plugin.read_text().replace("+::StatusChecks", "+::StatusChecks\n        +::DirectOverlapChecks")
    plugin.write_text(source.replace("StreamErrors, StatusErrors)", "StreamErrors, StatusErrors, DirectAmbiguity)"))
    shutil.copy2(here / "Overlap.kt", root / "http-checker/src/DirectOverlap.kt")
    (root / "http-checker/src/DirectLayouts.kt").write_text(interpreter["generate"]["layouts"](max_errors))
    shutil.copy2(here / "OverlapProbe.kt", root / "probe/src/Probe.kt")
    if max_errors == 9:
        with (root / "probe/src/Probe.kt").open("a") as out:
            out.write("\n" + (here / "NineOverlap.kt").read_text())


def verify(root):
    fixture = root / "probe/src/Probe.kt"
    expected = {i: line.split("// overlap: ")[1].split("|")
                for i, line in enumerate(fixture.read_text().splitlines(), 1) if "// overlap: " in line}
    result = subprocess.run(["./kotlin", "build", "-m", "probe", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (root / "direct-overlap.log").write_text(result.stdout)
    found = {}
    for error in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"probe/src/Probe.kt:(\d+):", error)
        message = error.splitlines()[0]
        if location:
            found.setdefault(int(location[1]), []).append(message)
        elif not message.startswith("Task "):
            raise RuntimeError(result.stdout)
    assert result.returncode and found.keys() == expected.keys(), result.stdout
    for line, names in expected.items():
        assert len(found[line]) == 1 and "Overlapping error types:" in found[line][0], result.stdout
        assert all(name in found[line][0] for name in names), result.stdout
    print(f"Verified {len(expected)} named overlap diagnostics and all accepted expressions.", flush=True)
    # A separate successful build proves the unchanged valid expressions remain usable with the plugin.
    fixture.write_text("\n".join(line for line in fixture.read_text().splitlines() if "// overlap: " not in line) + "\n")
    interpreter["control"]["run"](root, "build", "-m", "probe", "-p", "jvm")


def verify_capacity(root):
    fixture = root / "probe/src/CapacityProbe.kt"
    shutil.copy2(here / fixture.name, fixture)
    expected = {i: int(line.split("// capacity: ")[1])
                for i, line in enumerate(fixture.read_text().splitlines(), 1) if "// capacity: " in line}
    result = subprocess.run(["./kotlin", "build", "-m", "probe", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (root / "capacity-diagnostic.log").write_text(result.stdout)
    found = {}
    builtin = set()
    for error in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"probe/src/CapacityProbe.kt:(\d+):", error)
        message = error.splitlines()[0]
        if location:
            line = int(location[1])
            if message.startswith("This endpoint declares "):
                found.setdefault(line, []).append(message)
            elif message.startswith("None of the following candidates is applicable:"):
                builtin.add(line)
            else:
                raise RuntimeError(result.stdout)
        elif not message.startswith("Task "):
            raise RuntimeError(result.stdout)
    assert result.returncode and found.keys() == expected.keys() and builtin <= expected.keys(), result.stdout
    for line, count in expected.items():
        assert found[line] == [f"This endpoint declares {count} independent business errors; the direct server/client adapters in this library support up to 9, plus authentication. Open an issue for higher arity support."], result.stdout
    print(f"Verified {len(expected)} capacity diagnostics with the issue invitation; {len(builtin)} calls also have Kotlin's overload diagnostic.", flush=True)
    fixture.write_text("\n".join(line for line in fixture.read_text().splitlines() if "// capacity: " not in line) + "\n")
    interpreter["control"]["run"](root, "build", "-m", "probe", "-p", "jvm")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--max-errors", type=int, choices=[3, 9], default=9)
    args = parser.parse_args()
    root = Path(tempfile.mkdtemp(prefix="night-tide-overlap-"))
    print(root, flush=True)
    try:
        interpreter["prepare"](root, args.max_errors)
        setup(root, args.max_errors)
        verify(root)
        if args.max_errors == 9:
            verify_capacity(root)
    finally:
        if not args.keep:
            shutil.rmtree(root)

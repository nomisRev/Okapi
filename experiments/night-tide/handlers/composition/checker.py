from pathlib import Path
import runpy
import shutil
import subprocess
import re

here = Path(__file__).resolve().parent


def setup(root):
    runpy.run_path(str(here.parent / "status/checker.py"))["setup"](root)
    src = root / "http-checker/src"
    p = src / "Plugin.kt"
    s = p.read_text().replace("+::StatusChecks", "+::StatusChecks\n        +::OverlapChecks")
    p.write_text(s.replace("StreamErrors, StatusErrors)", "StreamErrors, StatusErrors, Ambiguity)"))
    shutil.copy2(here / "Overlap.kt", src)
    shutil.copy2(here / "OverlapProbe.kt", root / "probe/src/Probe.kt")


def verify(root):
    result = subprocess.run(["./kotlin", "build", "-m", "probe", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    expected = {i for i, line in enumerate((here / "OverlapProbe.kt").read_text().splitlines(), 1)
                if "// overlap" in line}
    found = set()
    for message in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"probe/src/Probe.kt:(\d+):", message)
        if location and "Overlapping error types" in message.splitlines()[0]:
            found.add(int(location[1]))
        elif location:
            raise SystemExit(result.stdout)
    if not result.returncode or expected != found or not expected:
        raise SystemExit(result.stdout + f"Expected {expected}, found {found}")
    print(f"Verified {len(found)} overlap diagnostics in the plugin consumer.")

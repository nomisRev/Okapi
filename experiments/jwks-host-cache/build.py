"""Apply the experiment only to Toolchain's disposable component sources."""
from pathlib import Path
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
TOOLS = ROOT / "build/wasi-http"
OUT = ROOT / "build/phase412"
source = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else ROOT
sys.path.insert(0, str(source / "tools/wasi-package"))
import package

stage = package.stage


def experiment(project, modules, bindings):
    stage(project, modules, bindings)
    subprocess.run(["git", "apply", "--whitespace=nowarn", HERE / "guest.patch"], cwd=project, check=True)
    shutil.copyfile(HERE / "HostSlot.kt", project / "experiments/wasi-http/src/HostSlot.kt")


(OUT / "server").mkdir(parents=True, exist_ok=True)
if not (OUT / "cache").exists():
    (OUT / "cache").symlink_to(TOOLS / "cache", target_is_directory=True)
package.stage = experiment
package.package("server", {name: TOOLS / name / "bindings" for name in ("crypto", "http")},
                TOOLS / "server/wit", OUT / "server.wasm")

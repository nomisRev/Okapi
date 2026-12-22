"""Run the common configuration tests in a separate Kotlin Toolchain project."""
from pathlib import Path
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]

with tempfile.TemporaryDirectory(prefix="typed-http-config-") as directory:
    root = Path(directory)
    shutil.copy2(repo / "kotlin", root)
    shutil.copytree(repo / "http" / "src", root / "http" / "src")
    shutil.copy2(repo / "http" / "module.yaml", root / "http")
    (root / "project.yaml").write_text("modules: [config, http]\n")
    probe = root / "config"
    (probe / "src").mkdir(parents=True)
    (probe / "test").mkdir()
    shutil.copy2(here / "probe.yaml", probe / "module.yaml")
    shutil.copy2(here / "Config.kt", probe / "src")
    shutil.copy2(here / "ConfigTest.kt", probe / "test")
    subprocess.run(["./kotlin", "test", "-m", "config"], cwd=root, check=True)

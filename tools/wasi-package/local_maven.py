"""Run the example with its own local repository and dependency caches."""
import json
import os
from pathlib import Path
import subprocess


def environment(repository: Path, cwd: Path, *, isolate=False):
    # The wrapper splits options at spaces. Quote the full path in a JDK argument file.
    options = repository.parent / "publish.args"
    args = [f"-Dmaven.repo.local={repository.as_posix()}"]
    env = {**os.environ, "KOTLIN_CLI_JAVA_OPTIONS": f"@{os.path.relpath(options, cwd)}"}
    if isolate:
        # A fresh shared cache alone can still import the missing artifact from Gradle.
        home = cwd / ".example-home"
        home.mkdir(exist_ok=True)
        args.append(f"-Duser.home={home.as_posix()}")
        env["GRADLE_USER_HOME"] = str(home / "gradle")
        env["KOTLIN_SHARED_CACHE_DIR"] = str(home / "kotlin")
    options.write_text("\n".join(json.dumps(arg, ensure_ascii=False) for arg in args), encoding="utf-8")
    return env


if __name__ == "__main__":
    project = Path(__file__).resolve().parent
    launcher = project / ("kotlin.bat" if os.name == "nt" else "kotlin")
    if os.name != "nt":
        launcher.chmod(0o755)
    env = environment(project / "repository", project, isolate=True)
    subprocess.run([launcher, "do", "packageWasi"], cwd=project, env=env, check=True)

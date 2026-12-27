"""Link the HTTP consumer with Gradle against Kotlin Toolchain publications."""
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / "build/wasi-http"
sys.path.insert(0, str(ROOT / "tools/wasi-package"))

from component import wrap
from consumer import exercise
from download import download
from package import KOTLIN
from publication import publish, require_missing_bindings


def gradle(base):
    name = "gradle-9.8.1"
    archive = download(
        f"https://services.gradle.org/distributions/{name}-bin.zip",
        WORK / f"cache/{name}-bin.zip",
        "dce76f55f8e251a3a1f130eb120f30b3d271de2b76c9b0729d316b5a1b6dc01f",
    )
    with ZipFile(archive) as distribution:
        distribution.extractall(base)
    launcher = base / name / "bin/gradle"
    launcher.chmod(0o755)
    return launcher


def run():
    subprocess.run([KOTLIN, "do", "generateWitTests"], cwd=ROOT, check=True)
    http = WORK / "http"
    output = WORK / "gradle-consumer.wasm"
    with TemporaryDirectory(dir=WORK) as tmp, TemporaryDirectory() as external:
        base = Path(external)
        repository = publish(http, Path(tmp))
        project = base / "gradle-consumer"
        shutil.copytree(HERE.parent / "wasi-http-consumer/app/src", project / "src/wasmWasiMain/kotlin")
        for script in ("settings.gradle.kts", "build.gradle.kts"):
            shutil.copyfile(HERE / script, project / script)
        shutil.copyfile(ROOT / "tools/wasi-package/entrypoint.py", project / "entrypoint.py")
        command = [gradle(base), "--no-daemon", "--no-build-cache", "--gradle-user-home", base / "gradle",
                   f"-Prepository={repository}", f"-Ppython={sys.executable}"]
        tasks = ["checkWasiVariants", "compileDevelopmentExecutableKotlinWasmWasi"]
        subprocess.run(command + tasks, cwd=project, check=True)
        # A warm Gradle cache must not mask a missing KLIB from the exclusive file repository.
        require_missing_bindings(repository, command + ["--offline", "checkWasiVariants"],
                                 "Could not find", cwd=project)
        subprocess.run(command + ["--offline", "clean"] + tasks, cwd=project, check=True)
        core = project / "build/compileSync/wasmWasi/main/developmentExecutable/kotlin/wasi-gradle-consumer.wasm"
        component = wrap(core, http / "wit", Path(tmp), WORK)
        exercise(component)
        component.replace(output)
    print(f"Linked with Gradle and exercised {output}")


if __name__ == "__main__":
    run()

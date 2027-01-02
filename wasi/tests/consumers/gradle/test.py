"""Link the HTTP consumer with Gradle against Kotlin Toolchain publications."""
from argparse import ArgumentParser
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
WORK = ROOT / "build/wasi-http"
sys.path.insert(0, str(ROOT / "tools/wasi-package"))

from component import wrap
from consumer import exercise, package_and_serve
from download import download
from package import KOTLIN
from publication import require_missing_bindings


def gradle(base):
    name = "gradle-9.8.1"
    archive = download(
        f"https://services.gradle.org/distributions/{name}-bin.zip",
        WORK / f"cache/{name}-bin.zip",
        "dce76f55f8e251a3a1f130eb120f30b3d271de2b76c9b0729d316b5a1b6dc01f",
    )
    with ZipFile(archive) as distribution:
        distribution.extractall(base)
    launcher = base / name / "bin" / ("gradle.bat" if os.name == "nt" else "gradle")
    launcher.chmod(0o755)
    return launcher


def toolchain_consumer():
    from bearer import exercise_bearer
    with TemporaryDirectory() as external:
        project = Path(external) / "toolchain"
        with ZipFile(WORK / "wasi-example-crypto.zip") as archive:
            archive.extractall(project)
        package_and_serve(project, exercise_bearer)


def gradle_consumer(crypto, example):
    output = WORK / ("gradle-crypto-consumer.wasm" if crypto else "gradle-consumer.wasm")
    with TemporaryDirectory(dir=WORK) as tmp, TemporaryDirectory() as external:
        base = Path(external)
        project = base / "gradle-consumer"
        command = [gradle(base), "--no-daemon", "--no-build-cache", "--gradle-user-home", base / "gradle",
                   f"-Ppython={sys.executable}"]
        if os.name == "nt":
            # A separate Kotlin daemon can hold files open in the temporary Gradle home.
            command.append("-Pkotlin.compiler.execution.strategy=in-process")
        with ZipFile(example) as archive:
            archive.extractall(project)
        repository = project / "repository"
        if crypto:
            command.append("-Pcrypto=true")
        else:
            shutil.copytree(project / "app/src", project / "src/wasmWasiMain/kotlin")
            for script in ("settings.gradle.kts", "build.gradle.kts"):
                shutil.copyfile(HERE / script, project / script)
            shutil.copyfile(project / "wasi-component/entrypoint.py", project / "entrypoint.py")
        tasks = ["checkWasiVariants", "compileDevelopmentExecutableKotlinWasmWasi"]
        subprocess.run(command + tasks, cwd=project, check=True)
        # A warm Gradle cache must not mask a missing KLIB from the exclusive file repository.
        missing = ["wasi-bindings", "cryptography-provider-wasi"] if crypto else ["wasi-bindings"]
        for module in missing:
            require_missing_bindings(repository, command + ["--offline", "checkWasiVariants"],
                                     "Could not find", module=module, cwd=project)
        subprocess.run(command + ["--offline", "clean"] + tasks, cwd=project, check=True)
        if crypto:
            from bearer import exercise_bearer
            subprocess.run(command + ["packageWasiCrypto"], cwd=project, check=True)
            component = project / "build/wasi-http" / output.name
            previous = component.read_bytes()
            component.unlink()
            subprocess.run(command + ["--offline", "packageWasiCrypto"], cwd=project,
                           env=dict(os.environ, WASI_OFFLINE="1"), check=True)
            if component.read_bytes() != previous:
                raise AssertionError("Offline packaging changed the component")
            exercise_bearer(component)
            component = shutil.copyfile(component, Path(tmp) / output.name)
        else:
            core = project / "build/compileSync/wasmWasi/main/developmentExecutable/kotlin/wasi-gradle-consumer.wasm"
            component = wrap(core, project / "wasi-component/wit", Path(tmp), WORK)
            exercise(component)
        component.replace(output)
    print(f"Linked with Gradle and exercised {output}")


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--crypto", action="store_true", help="export the protected application and test it with Gradle")
    mode.add_argument("--prebuilt-crypto", action="store_true", help="test both builds from an existing protected ZIP")
    mode.add_argument("--verified", choices=("plain", "crypto"), help="reuse the archive tested by Toolchain")
    args = parser.parse_args()
    crypto = args.crypto or args.prebuilt_crypto or args.verified == "crypto"
    directory = WORK / "verified" if args.verified else WORK
    if args.prebuilt_crypto:
        toolchain_consumer()
    elif not args.verified:
        task = "exportWasiCrypto" if crypto else "exportWasi"
        subprocess.run([KOTLIN, "do", task], cwd=ROOT, check=True)
    gradle_consumer(crypto, directory / ("wasi-example-crypto.zip" if crypto else "wasi-example.zip"))

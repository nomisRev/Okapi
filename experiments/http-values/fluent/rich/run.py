"""Build the KMP contract on stable Kotlin and consume it from two JVM rich-error compilers."""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile

here = Path(__file__).resolve().parent
central = "https://repo.maven.apache.org/maven2"
dev = "https://packages.jetbrains.team/maven/p/kt/dev"


def fetch(root, group, artifact, version):
    name = f"{artifact}-{version}.jar"
    url = f"{dev if '-dev-' in version else central}/{group}/{artifact}/{version}/{name}"
    target = root / name
    if not target.exists():
        subprocess.run(["curl", "-fsSL", "--retry", "2", url, "-o", target], check=True)
    return target


def paths(items):
    return os.pathsep.join(map(str, items))


def probe(root, version, runtime):
    def kotlin(artifact, release=version):
        return fetch(root, "org/jetbrains/kotlin", artifact, release)

    stdlib = kotlin("kotlin-stdlib")
    compiler = [
        kotlin("kotlin-compiler"), stdlib, kotlin("kotlin-build-tools-api"), kotlin("kotlin-script-runtime"),
        kotlin("kotlin-reflect", "1.6.10"), fetch(root, "org/jetbrains", "annotations", "13.0"),
        fetch(root, "org/jetbrains/kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0"),
    ]
    out = root / version
    base = ["java", "--enable-native-access=ALL-UNNAMED", "-cp", paths(compiler),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-cp", paths([stdlib, *runtime]), "-d", out]
    source = here / "Booking.kt"

    def reject(flag, expected, *files):
        result = subprocess.run([*base, flag, *files], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if not result.returncode or not all(message in result.stdout for message in expected):
            raise SystemExit(result.stdout + f"\nUnexpected diagnostics on {version}")

    if version == "2.5.0":
        reject("-XXLanguage:+RichErrors", ["test-only"], source)
        print(f"{version} refuses its internal RichErrors switch", flush=True)
        return
    subprocess.run([*base, "-Xrich-errors", source], check=True)
    subprocess.run(["java", "-cp", paths([out, stdlib, *runtime]), "rich.BookingKt"], check=True)
    wrong = here / "Wrong.kt"
    diagnostics = [f"Wrong.kt:{n}:" for n, line in enumerate(wrong.read_text().splitlines(), 1) if "// reject" in line]
    reject("-Xrich-errors", diagnostics, source, wrong)
    print(f"{version} passed and rejected the invalid expressions", flush=True)


def check(root):
    host = root / "host"
    host.mkdir()
    runpy.run_path(str(here.parent / "run.py"))["project"](host)
    subprocess.run(["./kotlin", "build", "-m", "api", "-p", "jvm"], cwd=host, check=True)
    artifacts = host / "build/artifacts/CompiledJvmArtifact"
    runtime = [artifacts / name / "kotlin-output" for name in ("apijvm", "httpjvm")]
    for lib in ("core", "atomic", "annotations", "exception-utils"):
        runtime.append(fetch(root, "io/arrow-kt", f"arrow-{lib}-jvm", "2.3.0"))
    for lib, version in (("serialization-json", "1.13.0"), ("serialization-core", "1.13.0"),
                         ("coroutines-core", "1.11.0"), ("io-core", "0.9.3"), ("io-bytestring", "0.9.3")):
        runtime.append(fetch(root, "org/jetbrains/kotlinx", f"kotlinx-{lib}-jvm", version))
    for version in ("2.5.0", "2.5.20-Beta1", "2.5.20-dev-9361"):
        probe(root, version, runtime)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        check(Path(tmp))

"""Link one WASI app with its generated bindings and publish a validated component."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

from releases import install

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
KOTLIN = ROOT / ("kotlin.bat" if os.name == "nt" else "kotlin")
HTTP_MODULES = ["http", "http-wasi", "wasi-bindings", "wasi-dispatcher"]


def stage(project, modules, bindings, publish=False):
    # Private declarations in the Wasm binary can include the source file's
    # absolute name. Set the base when compiling each klib, before linking.
    flags = json.dumps([f"-Xklib-relative-path-base={project}"])
    settings = f"\nsettings@wasmWasi:\n  kotlin:\n    freeCompilerArgs: {flags}\n"
    if publish:
        shutil.copyfile(HERE / "local.module-template.yaml", project / "local.module-template.yaml")
        settings += "\napply:\n  - ../local.module-template.yaml\n"
    for name in modules:
        source = ROOT / name
        target = project / name
        target.mkdir(parents=True)
        descriptor = HERE / "jwt.yaml" if name == "kmp-jwt" else source / "module.yaml"
        (target / "module.yaml").write_text(descriptor.read_text(encoding="utf-8") + settings, encoding="utf-8")
        if name == "wasi-bindings":
            shutil.copytree(bindings["http"], target / "src")
        else:
            for directory in source.glob("src*"):
                shutil.copytree(directory, target / directory.name)
            if name == "experiments/wasi-crypto":
                shutil.copytree(bindings["crypto"], target / "src/generated")
    # Resolve documentation and non-WASI dependencies without requiring
    # directory symlinks or developer mode on Windows.
    extras = ["tools/dokka-analysis-patch", "tools/dokka-mkdocs"]
    if "http-engine-tests" in modules:
        extras.extend(["http-jwt", "http-oauth", "kmp-jwt"])
    for name in extras:
        shutil.copytree(ROOT / name, project / name)
    (project / "project.yaml").write_text(
        "modules:\n" + "".join(f"  - {path}\n" for path in sorted(modules + extras)) +
        "plugins:\n  - ./tools/dokka-mkdocs\n", encoding="utf-8"
    )


def compile_app(project, module, build, env=None):
    subprocess.run([KOTLIN, "build", "--project-dir", project,
                    "--build-dir", build, "-m", module], cwd=ROOT, check=True, env=env)
    artifact = build / "artifacts/CompiledWebArtifact" / f"{module}wasmWasidebug"
    return artifact / "kotlin-output" / f"{module}.wasm"


def wrap(core, wit, project, work, demo=False):
    wasm = work / ("wasm-tools.exe" if os.name == "nt" else "wasm-tools")
    reactor = install(work, demo)
    embedded = project / "embedded.wasm"
    http = project / "http.wasm"
    subprocess.run([wasm, "component", "embed", wit, core, "-o", embedded], check=True)
    subprocess.run([wasm, "component", "new", embedded, "--adapt",
                    f"wasi_snapshot_preview1={reactor}", "-o", http], check=True)
    result = http
    if demo:
        cargo = ROOT / "experiments/wasi-crypto/backend/Cargo.toml"
        rust = work / "rust"
        home = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo"))
        flags = [f"--remap-path-prefix={home}=/cargo", f"--remap-path-prefix={ROOT}=/typed-http"]
        subprocess.run(["cargo", "build", "--locked", "--release", "--target", "wasm32-wasip2",
                        "--target-dir", rust, "--manifest-path", cargo], check=True,
                       env={**os.environ, "CARGO_ENCODED_RUSTFLAGS": "\x1f".join(flags)})
        result = project / "server.wasm"
        wac = work / ("wac.exe" if os.name == "nt" else "wac")
        subprocess.run([wac, "plug", http, "--plug", rust / "wasm32-wasip2/release/crypto.wasm",
                        "-o", result], check=True)
    subprocess.run([wasm, "validate", result], check=True)
    world = subprocess.check_output([wasm, "component", "wit", result], encoding="utf-8")
    if "export wasi:http/incoming-handler@0.2.9;" not in world or "import typed-http:crypto/" in world:
        sys.exit(f"Unexpected component interface for {core}")
    return result


def package(component, bindings, wit, output):
    demo = component == "server"
    work = output.parent
    # Keep compiler paths stable and let Toolchain track changes. Recreate
    # the source tree so deleted files cannot survive the previous build.
    project = work / component / "link"
    if project.exists():
        shutil.rmtree(project)
    project.mkdir()
    try:
        module = "wasi-http" if demo else "wasi-http-tests"
        modules = [f"experiments/{module}", *HTTP_MODULES]
        modules.extend(["experiments/wasi-crypto", "kmp-jwt"] if demo else ["http-engine-tests"])
        stage(project, modules, bindings)
        core = compile_app(project, module, project.parent / "toolchain")
        wrap(core, wit, project, work, demo).replace(output)
    finally:
        shutil.rmtree(project)
    print(output)


if __name__ == "__main__":
    _, component, output, wit, *libraries = sys.argv
    if component not in ("server", "tests") or Path(output) != ROOT / "build/wasi-http" / f"{component}.wasm":
        sys.exit("Expected a Toolchain component output under build/wasi-http")
    bindings = {path.name: path / "bindings" for path in map(Path, libraries)}
    package(component, bindings, Path(wit), Path(output))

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


def link(project, bindings, demo):
    module = "wasi-http" if demo else "wasi-http-tests"
    app = f"experiments/{module}"
    # Private declarations in the Wasm binary can include the source file's
    # absolute name. Set the base when compiling each klib, before linking.
    flags = json.dumps([f"-Xklib-relative-path-base={project}"])
    settings = f"\nsettings@wasmWasi:\n  kotlin:\n    freeCompilerArgs: {flags}\n"
    modules = [app, "http", "http-wasi", "wasi-bindings", "wasi-dispatcher"]
    modules.extend(["experiments/wasi-crypto", "kmp-jwt"] if demo else ["http-engine-tests"])
    for name in modules:
        source = ROOT / name
        target = project / name
        target.mkdir(parents=True)
        descriptor = HERE / "jwt.yaml" if name == "kmp-jwt" else source / "module.yaml"
        (target / "module.yaml").write_text(descriptor.read_text() + settings)
        if name == "wasi-bindings":
            shutil.copytree(bindings["http"], target / "src")
        else:
            for directory in source.glob("src*"):
                shutil.copytree(directory, target / directory.name)
            if name == "experiments/wasi-crypto":
                shutil.copytree(bindings["crypto"], target / "src/generated")
    if not demo:
        # Toolchain resolves the engine suite's dependencies for all platforms.
        for dependency in ["http-jwt", "http-oauth", "kmp-jwt"]:
            (project / dependency).symlink_to(ROOT / dependency)
            modules.append(dependency)
    (project / "tools").symlink_to(ROOT / "tools")
    modules.extend(["tools/dokka-analysis-patch", "tools/dokka-mkdocs"])
    (project / "project.yaml").write_text(
        "modules:\n" + "".join(f"  - {path}\n" for path in sorted(modules)) +
        "plugins:\n  - ./tools/dokka-mkdocs\n"
    )
    build = project.parent / "toolchain"
    subprocess.run([ROOT / "kotlin", "build", "--project-dir", project,
                    "--build-dir", build, "-m", module], check=True)
    artifact = build / "artifacts/CompiledWebArtifact" / f"{module}wasmWasidebug"
    return artifact / "kotlin-output" / f"{module}.wasm"


def package(component, bindings, wit, output):
    demo = component == "server"
    work = output.parent
    wasm = work / "wasm-tools"
    reactor = install(work, demo)
    # Keep compiler paths stable and let Toolchain track changes. Recreate
    # the source tree so deleted files cannot survive the previous build.
    project = work / component / "link"
    if project.exists():
        shutil.rmtree(project)
    project.mkdir()
    try:
        core = link(project, bindings, demo)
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
            subprocess.run([work / "wac", "plug", http, "--plug", rust / "wasm32-wasip2/release/crypto.wasm",
                            "-o", result], check=True)
        subprocess.run([wasm, "validate", result], check=True)
        world = subprocess.check_output([wasm, "component", "wit", result], text=True)
        if "export wasi:http/incoming-handler@0.2.9;" not in world or "import typed-http:crypto/" in world:
            sys.exit(f"Unexpected component interface for {component}")
        result.replace(output)
    finally:
        shutil.rmtree(project)
    print(output)


if __name__ == "__main__":
    _, component, output, wit, *libraries = sys.argv
    if component not in ("server", "tests") or Path(output) != ROOT / "build/wasi-http" / f"{component}.wasm":
        sys.exit("Expected a Toolchain component output under build/wasi-http")
    bindings = {path.name: path / "bindings" for path in map(Path, libraries)}
    package(component, bindings, Path(wit), Path(output))

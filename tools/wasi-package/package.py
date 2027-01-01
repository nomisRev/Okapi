"""Link one WASI app with its generated bindings and publish a validated component."""
import json
import os
import os
from pathlib import Path
import shutil
import subprocess
import sys

from component import compile_app, wrap
from entrypoint import generate

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
KOTLIN = ROOT / ("kotlin.bat" if os.name == "nt" else "kotlin")
HTTP_MODULES = ["http", "engines/http-wasi", "wasi/wasi-bindings", "wasi/wasi-dispatcher"]


def stage(project, modules, bindings, publish=False):
    # Private declarations in the Wasm binary can include the source file's
    # absolute name. Set the base when compiling each klib, before linking.
    flags = json.dumps([f"-Xklib-relative-path-base={project}"])
    klib = "\nsettings@{}:\n  kotlin:\n    freeCompilerArgs: {}\n"
    settings = klib.format("wasmWasi", flags)
    if publish:
        shutil.copyfile(HERE / "local.module-template.yaml", project / "local.module-template.yaml")
    for name in modules:
        source = ROOT / name
        target = project / name
        target.mkdir(parents=True)
        descriptor = source / "module.yaml"
        # The example repository contains every published variant. The JVM
        # compiler doesn't accept the KLIB source path option.
        extra = ""
        if publish and name == "http":
            extra = "".join(klib.format(platform, flags) for platform in ("js", "wasmJs", "macosArm64"))
        if publish and name == "kmp-jwt":
            extra = "".join(klib.format(platform, flags) for platform in ("js", "wasmJs", "native"))
        if publish:
            template = Path(os.path.relpath(project / "local.module-template.yaml", target)).as_posix()
            extra += f"\napply:\n  - {template}\n"
        (target / "module.yaml").write_text(descriptor.read_text(encoding="utf-8") + settings + extra, encoding="utf-8")
        if target.name == "wasi-bindings":
            shutil.copytree(bindings["http"], target / "src")
        else:
            for directory in source.glob("src*"):
                shutil.copytree(directory, target / directory.name)
            if target.name == "wasi-crypto":
                shutil.copytree(bindings["crypto"], target / "src/generated")
    # Resolve documentation and non-WASI dependencies without requiring
    # directory symlinks or developer mode on Windows.
    extras = ["tools/dokka-analysis-patch", "tools/dokka-mkdocs"]
    if "engines/http-engine-tests" in modules:
        extras.extend(["auth/http-jwt", "auth/http-oauth", "kmp-jwt"])
    for name in extras:
        shutil.copytree(ROOT / name, project / name)
    (project / "project.yaml").write_text(
        "modules:\n" + "".join(f"  - {path}\n" for path in sorted(modules + extras)) +
        "plugins:\n  - ./tools/dokka-mkdocs\n", encoding="utf-8"
    )


def build_backend(work):
    cargo = ROOT / "wasi/cryptography-provider-wasi/backend/Cargo.toml"
    rust = work / "rust"
    home = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo"))
    flags = [f"--remap-path-prefix={home}=/cargo", f"--remap-path-prefix={ROOT}=/typed-http"]
    subprocess.run(["cargo", "build", "--locked", "--release", "--target", "wasm32-wasip2",
                    "--target-dir", rust, "--manifest-path", cargo], check=True,
                   env={**os.environ, "CARGO_ENCODED_RUSTFLAGS": "\x1f".join(flags)})
    return rust / "wasm32-wasip2/release/crypto.wasm"


def plug_crypto(http, project, work):
    from crypto_backend import plug
    return plug(build_backend(work), http, project, work)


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
        app = f"wasi/examples/{module}" if demo else f"wasi/tests/{module}"
        modules = [app, *HTTP_MODULES]
        modules.extend(["wasi/cryptography-provider-wasi", "kmp-jwt", "auth/http-jwt"] if demo else ["engines/http-engine-tests"])
        stage(project, modules, bindings)
        sources = project / app / "src"
        if demo:
            # Only the demo depends on the crypto ABI and the shared public test vectors.
            shutil.copytree(bindings["crypto"], sources / "generated-crypto")
            for fixture in ("Es256.kt", "Rs256.kt"):
                shutil.copyfile(ROOT / "kmp-jwt/test" / fixture, sources / "generated-crypto" / fixture)
        # Reserve a fresh directory so a staged source can never be overwritten.
        generated = sources / "generated-wasi-entry"
        generated.mkdir()
        generate(generated, "impl.handler" if demo else "impl.suite")
        core = compile_app(project, module, project.parent / "toolchain", KOTLIN)
        wrap(core, wit, project, work, plug_crypto if demo else None).replace(output)
    finally:
        shutil.rmtree(project)
    print(output)


if __name__ == "__main__":
    _, component, output, wit, *libraries = sys.argv
    if component not in ("server", "tests") or Path(output) != ROOT / "build/wasi-http" / f"{component}.wasm":
        sys.exit("Expected a Toolchain component output under build/wasi-http")
    bindings = {path.name: path / "bindings" for path in map(Path, libraries)}
    package(component, bindings, Path(wit), Path(output))

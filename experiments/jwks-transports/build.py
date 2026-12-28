"""Compile three variants of the staged 4.14 verifier with the repository WASI toolchain."""
from pathlib import Path
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
TOOLS = ROOT / "build/wasi-http"
OUT = ROOT / "build/phase415"
GENERATOR = TOOLS / "cache/target-2a4877c7a2c486700501b79b76fde0ad75aee4e2/debug/wit-bindgen"
SOURCE = Path(subprocess.check_output(["sh", HERE.parent / "jwks-sharing/run.sh", "stage"], text=True).strip())
sys.path.insert(0, str(SOURCE / "tools/wasi-package"))
import package

stage = package.stage
package.build_backend = lambda work: TOOLS / "rust/wasm32-wasip2/release/crypto.wasm"


def build(variant):
    wit = OUT / "wit"
    client = OUT / "client"
    for folder in (wit, client):
        if folder.exists():
            shutil.rmtree(folder)
    shutil.copytree(TOOLS / "server/wit", wit)
    imports = extra = ""
    if variant == "wit":
        client.mkdir()
        shutil.copyfile(HERE / "cache.wit", client / "world.wit")
        shutil.copytree(client, wit / "deps/cache")
        imports = "include typed-http:cache/client@0.1.0;"
        extra = '"wit" -> coordinated { Json.decodeFromString(bindings.slot.Coordinator.exchange(Json.encodeToString(it))) }'
    elif variant == "native":
        (client / "deps").mkdir(parents=True)
        for directory in (client, wit):
            shutil.copyfile(HERE.parent / "jwks-host-cache/spin/keyvalue.wit", directory / "deps/keyvalue.wit")
        imports = "import wasi:keyvalue/store@0.2.0-draft2; import wasi:keyvalue/atomics@0.2.0-draft2;"
        (client / "world.wit").write_text("package typed-http:slot; world client { " + imports + " }")
        extra = '"native" -> coordinated(::exchange)'
    else:
        assert variant == "http"
    world = wit / "world.wit"
    world.write_text(world.read_text().replace("world server {", "world server { export probe: func() -> s32; " + imports))

    def experiment(project, modules, bindings):
        stage(project, modules, bindings)
        shutil.copyfile(HERE / "Bridge.kt", project / "kmp-jwt/src/Bridge.kt")
        demo = project / "experiments/wasi-http/src"
        if extra:
            subprocess.run([GENERATOR, "kotlin", "--kotlin-package-name", "bindings.slot",
                            "--out-dir", demo / "generated-slot", client], check=True)
        if variant == "native":
            shutil.copyfile(HERE / "Native.kt", demo / "Native.kt")
        (demo / "Experiment.kt").write_text((HERE / "Experiment.kt").read_text().replace("// EXTRA_TRANSPORT", extra))
        crypto = demo / "Crypto.kt"
        crypto.write_text(crypto.read_text().replace(
            "internal val jwksRoute =", "internal fun makeRoute(shared: io.github.nomisrev.jwt.JwksCache.Binding?) ="
        ).replace("timeout = 1.seconds)", "timeout = 1.seconds, shared = shared)"))

    package.stage = experiment
    package.package("server", {name: TOOLS / name / "bindings" for name in ("crypto", "http")},
                    wit, OUT / f"{variant}.wasm")


try:
    (OUT / "server").mkdir(parents=True, exist_ok=True)
    if not (OUT / "cache").exists():
        (OUT / "cache").symlink_to(TOOLS / "cache", target_is_directory=True)
    for variant in sys.argv[1:] or ["wit", "http", "native"]:
        build(variant)
finally:
    shutil.rmtree(SOURCE)

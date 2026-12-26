"""Generate Kotlin and the corresponding WIT tree consumed by wasm-tools."""
from argparse import ArgumentParser
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/wasi-package"))
from download import download

BINDGEN = "2a4877c7a2c486700501b79b76fde0ad75aee4e2"
SAMPLE = "9fa5b53c74046a27f3f3e15e743832d2ba57dfb3"


def resolve_world(component: str, wit: Path, cache: Path):
    # Keep the sample's complete, mutually compatible set of WASI 0.2.9 packages.
    sample = download(
        f"https://codeload.github.com/Kotlin/sample-wasi-http-kotlin/tar.gz/{SAMPLE}",
        cache / f"sample-{SAMPLE}.tar.gz",
        "349358837367d85ebfd600c1556202ef57168ce7929de6970789f6a32fa50191",
    )
    wit.mkdir()
    subprocess.run(["tar", "-xf", sample, "--strip-components=2", "-C", wit,
                    f"sample-wasi-http-kotlin-{SAMPLE}/wit/deps"], check=True)
    shared = wit / "deps/typed-http-bindings"
    shared.mkdir()
    shutil.copyfile(ROOT / "wasi-bindings/world.wit", shared / "world.wit")
    app = "wasi-http" if component == "server" else "wasi-http-tests"
    shutil.copyfile(ROOT / "experiments" / app / "world.wit", wit / "world.wit")
    if component == "server":
        crypto = wit / "deps/crypto"
        crypto.mkdir()
        shutil.copyfile(ROOT / "experiments/wasi-crypto/backend/wit/crypto.wit", crypto / "crypto.wit")


# wit-bindgen assumes the app and bindings are one module. Match the complete
# export so changes to the ABI, including resource order, need explicit review.
EXPORT = '''@kotlin.wasm.WasmExport("wasi:http/incoming-handler@0.2.9#handle")
fun __wasm_export_handle(p0: kotlin.Int, p1: kotlin.Int): kotlin.Unit {
  kotlin.wasm.unsafe.withScopedMemoryAllocator { allocator ->
  val resource = bindings.Types.IncomingRequest(bindings.runtime.ResourceHandle(p0))
  val resource0 = bindings.Types.ResponseOutparam(bindings.runtime.ResourceHandle(p1))
  IncomingHandlerImpl.handle(resource, resource0)

}
}'''


def adapt_handler(path: Path):
    text = path.read_text(encoding="utf-8")
    if not text.rstrip().endswith(EXPORT) or text.count("@kotlin.wasm.WasmExport(") != 1:
        raise ValueError(f"{path}: unexpected wit-bindgen export, review the HTTP handler adapter")
    # Keep resource construction inside bindings. The app supplies the receiver.
    body = EXPORT.split("fun __wasm_export_handle", 1)[1]
    extension = "fun IncomingHandler.invokeHandle" + body.replace("IncomingHandlerImpl.handle(", "handle(")
    path.write_text(text.replace(EXPORT, extension), encoding="utf-8")


def generate(stage: Path, cache: Path):
    archive = download(
        f"https://codeload.github.com/Kotlin/wit-bindgen/tar.gz/{BINDGEN}",
        cache / f"bindgen-{BINDGEN}.tar.gz",
        "08629243e2d696c2ca3d5157ae3b49310daefe86c807ed07c5abe62268a0012c",
    )
    # Extract clean sources each time. Cargo locks the shared target directory
    # when the two worlds build concurrently.
    source = stage / "bindgen"
    source.mkdir()
    subprocess.run(["tar", "-xf", archive, "--strip-components=1", "-C", source], check=True)
    subprocess.run([
        "cargo", "run", "--locked", "--quiet", "--message-format=short",
        "--target-dir", cache / f"target-{BINDGEN}", "--no-default-features",
        "--features", "kotlin", "--bin", "wit-bindgen", "--",
        "kotlin", "--generate-cabi-realloc-export=false", stage / "wit", "--out-dir", stage / "bindings",
    ], cwd=source, check=True)
    adapt_handler(stage / "bindings/InternalServer.kt")


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("component", choices=["server", "tests"])
    parser.add_argument("bindings", type=Path)
    parser.add_argument("wit", type=Path)
    parser.add_argument("cache", type=Path)
    args = parser.parse_args()
    output = args.bindings.parent.resolve()
    if args.bindings.name != "bindings" or args.wit.name != "wit" or args.wit.parent.resolve() != output:
        parser.error("expected sibling task output directories named bindings and wit")

    output.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=output) as temp:
        stage = Path(temp)
        cache = args.cache.resolve()
        resolve_world(args.component, stage / "wit", cache)
        generate(stage, cache)
        # Publish only after both steps succeed. Replacing entire task outputs
        # discards obsolete Kotlin files and dependencies removed from a world.
        for name in ("bindings", "wit"):
            target = output / name
            if target.exists():
                shutil.rmtree(target)
            (stage / name).rename(target)


if __name__ == "__main__":
    main()

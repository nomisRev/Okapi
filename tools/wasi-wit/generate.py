"""Generate Kotlin per library and resolve the complete WIT world per app."""
from argparse import ArgumentParser
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/wasi-package"))
from download import download

BINDGEN = "2a4877c7a2c486700501b79b76fde0ad75aee4e2"
SAMPLE = "9fa5b53c74046a27f3f3e15e743832d2ba57dfb3"


def unpack(archive: Path, prefix: str, target: Path):
    # The pinned generator includes symlinks. Read their contents inside
    # the archive so Windows builds need no symlink privileges.
    with tarfile.open(archive) as source:
        for member in source:
            if member.isdir() or not member.name.startswith(prefix):
                continue
            path = target / member.name[len(prefix):]
            if not path.resolve().is_relative_to(target.resolve()):
                raise ValueError(f"Invalid source archive path: {member.name}")
            path.parent.mkdir(parents=True, exist_ok=True)
            with source.extractfile(member) as data, path.open("wb") as file:
                shutil.copyfileobj(data, file)


def http_world(wit: Path, cache: Path):
    # Keep the sample's complete, mutually compatible set of WASI 0.2.9 packages.
    sample = download(
        f"https://codeload.github.com/Kotlin/sample-wasi-http-kotlin/tar.gz/{SAMPLE}",
        cache / f"sample-{SAMPLE}.tar.gz",
        "349358837367d85ebfd600c1556202ef57168ce7929de6970789f6a32fa50191",
    )
    unpack(sample, f"sample-wasi-http-kotlin-{SAMPLE}/wit/deps/", wit / "deps")
    with tarfile.open(sample) as archive:
        with archive.extractfile(f"sample-wasi-http-kotlin-{SAMPLE}/LICENSE") as license:
            (wit.parent / "sample-LICENSE").write_bytes(license.read())
    shutil.copyfile(ROOT / "wasi/wasi-bindings/world.wit", wit / "world.wit")


def crypto_world(wit: Path):
    crypto = ROOT / "wasi/cryptography-provider-wasi"
    (wit / "deps/crypto").mkdir(parents=True)
    shutil.copyfile(crypto / "world.wit", wit / "world.wit")
    shutil.copyfile(crypto / "backend/wit/crypto.wit", wit / "deps/crypto/crypto.wit")


def resolve_world(wit: Path, world: Path, libraries: list[Path]):
    deps = wit / "deps"
    deps.mkdir()
    shutil.copyfile(world, wit / "world.wit")
    for library in libraries:
        source = library / "wit"
        package = deps / f"{library.name}-bindings"
        package.mkdir()
        shutil.copyfile(source / "world.wit", package / "world.wit")
        for dependency in (source / "deps").iterdir():
            shutil.copytree(dependency, deps / dependency.name)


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


def generate(library: str, stage: Path, cache: Path):
    if library == "http":
        http_world(stage / "wit", cache)
    else:
        crypto_world(stage / "wit")
    archive = download(
        f"https://codeload.github.com/Kotlin/wit-bindgen/tar.gz/{BINDGEN}",
        cache / f"bindgen-{BINDGEN}.tar.gz",
        "08629243e2d696c2ca3d5157ae3b49310daefe86c807ed07c5abe62268a0012c",
    )
    # Extract clean sources each time. Cargo locks the shared target directory
    # when the two worlds build concurrently.
    source = stage.parent / "bindgen"
    unpack(archive, f"wit-bindgen-{BINDGEN}/", source)
    subprocess.run([
        "cargo", "run", "--locked", "--quiet", "--message-format=short",
        "--target-dir", cache / f"target-{BINDGEN}", "--no-default-features",
        "--features", "kotlin", "--bin", "wit-bindgen", "--",
        "kotlin", "--generate-cabi-realloc-export=false", "--kotlin-package-name",
        "bindings" if library == "http" else "bindings.crypto",
        stage / "wit", "--out-dir", stage / "bindings",
    ], cwd=source, check=True)
    if library == "http":
        adapt_handler(stage / "bindings/InternalHttp.kt")


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("component", choices=["http", "crypto", "server", "tests"])
    parser.add_argument("output", type=Path)
    parser.add_argument("input", type=Path, help="generator cache for a library or world.wit for an app")
    parser.add_argument("libraries", type=Path, nargs="*")
    args = parser.parse_args()
    output = args.output.absolute()
    app = args.component in ("server", "tests")
    # A library task named http must never replace the repository's http module.
    if output.name != ("wit" if app else args.component) or output.is_symlink() or \
            not output.resolve().is_relative_to(ROOT / "build/wasi-http"):
        parser.error("expected a task output under build/wasi-http")
    expected = {"server": ["http", "crypto"], "tests": ["http"]}.get(args.component, [])
    if [library.name for library in args.libraries] != expected:
        parser.error(f"expected library inputs {expected}")

    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=output.parent) as temp:
        stage = Path(temp) / "result"
        stage.mkdir()
        if app:
            resolve_world(stage, args.input, args.libraries)
        else:
            generate(args.component, stage, args.input.resolve())
        # Publish only after success, discarding any obsolete files.
        if output.exists():
            shutil.rmtree(output)
        stage.rename(output)


if __name__ == "__main__":
    main()

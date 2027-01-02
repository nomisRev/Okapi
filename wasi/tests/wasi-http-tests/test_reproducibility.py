"""Rebuild both WASI components and their HTTP and crypto libraries in different directories."""
from argparse import ArgumentParser
from hashlib import sha256
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[3]
WORK = Path("build/wasi-http")
COMMANDS = ("packageWasi", "packageWasiTests", "packageWasiPlugin", "packageWasiCrypto")


def artifacts():
    yield Path("wasi-component.zip")
    yield Path("wasi-crypto-0.0.1.zip")
    for app in ("server", "tests"):
        yield Path(f"{app}.wasm")
        modules = ["http", "wasi-bindings", "wasi-dispatcher", "http-wasi"]
        if app == "server":
            modules.extend(["cryptography-provider-wasi", "kmp-jwt", "http-jwt"])
        for module in modules:
            yield Path(app, "toolchain/tasks", f"_{module}_compileWasmWasi", f"{module}.klib")


def stage(source, checkout):
    # Also support a source archive in a container without a .git directory.
    # Give copied files fresh mtimes, as in an independent checkout.
    shutil.copytree(source, checkout, copy_function=shutil.copy, ignore=shutil.ignore_patterns(
        ".*", "build", "target", "node_modules", "__pycache__", "research-frameworks", "CLAUDE.md",
    ))


def seed_cache(source, checkout):
    # Seed only downloads. Each build verifies their checksums and recompiles
    # the generator. Cargo's cache/target-<commit> must stay behind.
    cache = source / WORK / "cache"
    for pattern in ("bindgen-*.tar.gz", "sample-*.tar.gz", "wac/*/*", "wasm-tools/*/*", "wasmtime/*/*"):
        for path in cache.glob(pattern):
            if path.is_file():
                target = checkout / path.relative_to(source)
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(path, target)


def build(checkout, offline):
    env = os.environ.copy()
    if offline:
        env.update(WASI_OFFLINE="1", CARGO_NET_OFFLINE="true")
    wrapper = checkout / ("kotlin.bat" if os.name == "nt" else "kotlin")
    for command in COMMANDS:
        print(f"{checkout}: {wrapper.name} do {command}", flush=True)
        subprocess.run([wrapper, "do", command], cwd=checkout, env=env, check=True)


def read(checkout, artifact):
    path = checkout / WORK / artifact
    if not path.is_file() or not path.stat().st_size:
        raise SystemExit(f"Missing or empty {path}. Build {', '.join(COMMANDS)} before using --existing.")
    return path.read_bytes()


def compare(first, second, verbose):
    differences = []
    for artifact in artifacts():
        left = read(first, artifact)
        right = read(second, artifact)
        digest = sha256(left).hexdigest()
        if left != right:
            offset = next((i for i, (a, b) in enumerate(zip(left, right)) if a != b),
                          min(len(left), len(right)))
            differences.append(f"{artifact} differs at byte {offset}\n"
                               f"  first:  {digest} ({len(left)} bytes)\n"
                               f"  second: {sha256(right).hexdigest()} ({len(right)} bytes)")
        elif verbose:
            print(f"{digest}  {artifact}")
    if differences:
        raise SystemExit("\n".join(differences))
    print("Both components, plugin, crypto add-on and libraries are byte-identical.")


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--existing", action="store_true",
                        help="compare this checkout's existing outputs with one clean rebuild")
    parser.add_argument("--offline", action="store_true",
                        help="require cached WASI downloads and Cargo dependencies (isolate Kotlin externally)")
    parser.add_argument("-v", "--verbose", action="store_true", help="print artifact SHA-256 digests")
    args = parser.parse_args()
    # A hidden workspace is excluded by stage even if TMPDIR is inside ROOT.
    with TemporaryDirectory(prefix=".wasi-repro-") as temp:
        first = ROOT
        if args.existing:
            for artifact in artifacts():
                read(first, artifact)
        else:
            first = Path(temp).resolve() / "first"
            stage(ROOT, first)
        second = Path(temp).resolve() / "second checkout"
        stage(first, second)
        if not args.existing:
            seed_cache(ROOT, first)
            build(first, args.offline)
        seed_cache(first, second)
        build(second, args.offline)
        compare(first, second, args.verbose)


if __name__ == "__main__":
    main()

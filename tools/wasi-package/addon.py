"""Package a locked Rust backend with the HTTP and cryptography worlds it implements."""
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from bundle import add_file
from crypto_backend import ABI, VERSION
from metadata import VERSION as PUBLICATION_VERSION
from notices import add_notices
from package import build_backend, HERE, ROOT
from releases import install_wasm_tools


def bundle_crypto(output, wit, http):
    work = output.parent
    backend = build_backend(work)
    install_wasm_tools(work)
    wasm = work / ("wasm-tools.exe" if sys.platform == "win32" else "wasm-tools")
    subprocess.run([wasm, "validate", backend], check=True)
    world = subprocess.check_output([wasm, "component", "wit", backend], encoding="utf-8")
    if f"export {ABI};" not in world:
        raise ValueError(f"Missing {ABI} in {backend}")
    files = {"crypto.wasm": backend}
    for path in sorted(wit.rglob("*.wit")):
        files["wit/" + path.relative_to(wit).as_posix()] = path
    manifest = {"version": VERSION, "interface": ABI,
                "sha256": {name: sha256(path.read_bytes()).hexdigest() for name, path in files.items()}}
    with TemporaryDirectory(dir=work) as temp:
        descriptor = Path(temp) / "manifest.json"
        descriptor.write_bytes((json.dumps(manifest, sort_keys=True, indent=2) + "\n").encode())
        archive = Path(temp) / output.name
        with ZipFile(archive, "w") as addon:
            add_file(addon, descriptor, "wasi-crypto/manifest.json")
            for name, path in files.items():
                add_file(addon, path, f"wasi-crypto/{name}")
            for name in ("crypto_backend.py", "component.py", "entrypoint.py", "download.py", "releases.py", "releases.sha256"):
                add_file(addon, HERE / name, f"wasi-crypto/tools/{name}")
            add_file(addon, http / "sample-LICENSE", "wasi-crypto/sample-LICENSE")
            add_notices(addon, ROOT / "wasi/cryptography-provider-wasi/backend/Cargo.toml")
        archive.replace(output)
    print(output)


if __name__ == "__main__":
    _, command, output, wit, http, crypto = sys.argv
    if command != "crypto" or VERSION != PUBLICATION_VERSION or Path(output) != ROOT / f"build/wasi-http/wasi-crypto-{VERSION}.zip":
        sys.exit("Expected the packageWasiCrypto task output matching the published provider version")
    bundle_crypto(Path(output), Path(wit), Path(http))

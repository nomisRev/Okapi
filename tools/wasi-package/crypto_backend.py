"""Verify and compose the prebuilt WASI crypto backend. Runs in the consumer."""
from functools import partial
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

from component import wrap

ABI = "typed-http:crypto/operations@0.1.0"
VERSION = "0.0.1"


def plug(backend, http, project, work):
    wac = work / ("wac.exe" if os.name == "nt" else "wac")
    result = project / "server.wasm"
    subprocess.run([wac, "plug", http, "--plug", backend, "-o", result], check=True)
    return result


def verify(addon):
    manifest = json.loads((addon / "manifest.json").read_bytes())
    if manifest["version"] != VERSION or manifest["interface"] != ABI:
        raise ValueError(f"Expected WASI crypto {VERSION} providing {ABI}")
    files = {"crypto.wasm", "wit/world.wit"}
    files.update(p.relative_to(addon).as_posix() for p in (addon / "wit").rglob("*.wit"))
    for name in sorted(files):
        if sha256((addon / name).read_bytes()).hexdigest() != manifest["sha256"].get(name):
            raise ValueError(f"SHA-256 mismatch for {name} in {addon}")
    if files != set(manifest["sha256"]):
        raise ValueError(f"Missing files in {addon}: {sorted(set(manifest['sha256']) - files)}")
    return addon / "crypto.wasm"


def assemble(core, addon, output):
    backend = verify(addon)
    work = output.parent
    work.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=work) as temp:
        wrap(core, addon / "wit", Path(temp), work, partial(plug, backend)).replace(output)


if __name__ == "__main__":
    _, core, output = sys.argv
    assemble(Path(core), Path(__file__).resolve().parents[1], Path(output))

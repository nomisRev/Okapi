"""Include the original notices for the Rust code shipped in crypto.wasm."""
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from bundle import add_file

PREFIX = "wasi-crypto/notices"


def target_crates(manifest: Path):
    # The locked build has already fetched the sources. Cargo.lock also lists
    # other targets and host tools, so follow the resolved target graph instead.
    model = json.loads(subprocess.check_output([
        "cargo", "metadata", "--offline", "--locked", "--format-version", "1",
        "--filter-platform", "wasm32-wasip2", "--manifest-path", manifest,
    ]))
    packages = {p["id"]: p for p in model["packages"]}
    graph = model["resolve"]
    nodes = {n["id"]: n for n in graph["nodes"]}
    pending = [graph["root"]]
    crates = {}
    while pending:
        for edge in nodes[pending.pop()]["deps"]:
            key = edge["pkg"]
            if key in crates or not any(k["kind"] is None for k in edge["dep_kinds"]):
                continue
            package = packages[key]
            if any("proc-macro" in t["kind"] for t in package["targets"]):
                continue
            crates[key] = package
            pending.append(key)
    return sorted(crates.values(), key=lambda p: (p["name"], p["version"]))


def add_notices(archive: ZipFile, manifest: Path):
    index = []
    for package in target_crates(manifest):
        crate = f"{package['name']}-{package['version']}"
        root = Path(package["manifest_path"]).parent
        files = sorted(p for p in root.iterdir() if p.is_file() and
                       p.name.upper().startswith(("LICENSE", "COPYING", "NOTICE", "COPYRIGHT")))
        if not any(p.name.upper().startswith(("LICENSE", "COPYING")) for p in files):
            raise ValueError(f"No license text for {crate} in {root}")
        index.append(f"{crate}: {package['license'] or package['license_file']}")
        for path in files:
            add_file(archive, path, f"{PREFIX}/{crate}/{path.name}")

    # The rustc component ships the standard library's notices even in a
    # minimal rustup installation. Include the in-tree licenses it references.
    sysroot = subprocess.check_output(["rustc", "--print", "sysroot"], text=True).strip()
    docs = Path(sysroot) / "share/doc/rust"
    add_file(archive, docs / "COPYRIGHT-library.html", f"{PREFIX}/rust/COPYRIGHT-library.html")
    for name in ("Apache-2.0", "BSD-2-Clause", "MIT", "Unicode-3.0"):
        add_file(archive, docs / "licenses" / f"{name}.txt", f"{PREFIX}/rust/licenses/{name}.txt")
    with TemporaryDirectory() as tmp:
        path = Path(tmp) / "crates.txt"
        path.write_bytes(("\n".join(index) + "\n").encode())
        add_file(archive, path, f"{PREFIX}/crates.txt")

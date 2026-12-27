"""Install the verified WASI runtime independently of the component build tools."""
from pathlib import Path
import platform
import shutil
import sys
import tarfile
import tempfile
import zipfile

from download import download

WASMTIME = "52.0.1"
DIGESTS = {name: digest for digest, name in
           (line.split() for line in Path(__file__).with_name("releases.sha256").read_text().splitlines())}


def release(work, repo, version, name):
    url = f"https://github.com/bytecodealliance/{repo}/releases/download/v{version}/{name}"
    return download(url, work / "cache" / repo / version / name, DIGESTS[name])


def host():
    system = {"Darwin": "macos", "Linux": "linux", "Windows": "windows"}.get(platform.system())
    arch = {"arm64": "aarch64", "aarch64": "aarch64", "x86_64": "x86_64", "AMD64": "x86_64"}.get(platform.machine())
    if not arch or not system or (system == "windows" and arch != "x86_64"):
        sys.exit(f"Unsupported WASI host: {platform.system()} {platform.machine()}")
    return arch, system


def unpack(work, archive, directory, executable):
    # Extract only the expected binary. Never overwrite a running host in place.
    with tempfile.TemporaryDirectory(dir=work) as tmp:
        binary = Path(tmp) / executable
        member = f"{directory}/{executable}"
        with binary.open("wb") as dst:
            if archive.suffix == ".zip":
                with zipfile.ZipFile(archive) as source, source.open(member) as src:
                    shutil.copyfileobj(src, dst)
            else:
                with tarfile.open(archive) as source, source.extractfile(member) as src:
                    shutil.copyfileobj(src, dst)
        binary.chmod(0o755)
        target = work / executable
        # Windows locks the executable while another suite is using it.
        if archive.suffix == ".zip" and target.is_file() and target.read_bytes() == binary.read_bytes():
            return
        binary.replace(target)


def install_wasmtime(work):
    arch, system = host()
    name = f"wasmtime-v{WASMTIME}-{arch}-{system}"
    suffix, executable = (".zip", "wasmtime.exe") if system == "windows" else (".tar.xz", "wasmtime")
    archive = release(work, "wasmtime", WASMTIME, name + suffix)
    unpack(work, archive, name, executable)


def install(work, demo):
    arch, system = host()
    if system == "windows":
        sys.exit("Windows supports prebuilt WASI components only")
    install_wasmtime(work)
    version = "1.264.0"
    name = f"wasm-tools-{version}-{arch}-{system}"
    archive = release(work, "wasm-tools", version, name + ".tar.gz")
    unpack(work, archive, name, "wasm-tools")
    if demo:
        target = "apple-darwin" if system == "macos" else "unknown-linux-musl"
        wac = release(work, "wac", "0.12.1", f"wac-cli-{arch}-{target}")
        with tempfile.TemporaryDirectory(dir=work) as tmp:
            binary = Path(tmp) / "wac"
            shutil.copyfile(wac, binary)
            binary.chmod(0o755)
            binary.replace(work / "wac")
    return release(work, "wasmtime", WASMTIME, "wasi_snapshot_preview1.reactor.wasm")

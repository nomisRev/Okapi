"""Install checksum-pinned WASI tools for the current host."""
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
        member = f"{directory}/{executable}" if directory else executable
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


def install_archive(work, tool, version, prefix):
    arch, system = host()
    name = f"{tool}-{prefix}{version}-{arch}-{system}"
    suffix = ".tar.xz" if tool == "wasmtime" else ".tar.gz"
    executable = tool
    if system == "windows":
        suffix, executable = ".zip", tool + ".exe"
    archive = release(work, tool, version, name + suffix)
    unpack(work, archive, name, executable)


def install_wasmtime(work):
    install_archive(work, "wasmtime", WASMTIME, "v")


def install_wasm_tools(work):
    install_archive(work, "wasm-tools", "1.264.0", "")


def install(work, crypto):
    arch, system = host()
    install_wasmtime(work)
    install_wasm_tools(work)
    if crypto:
        target = {"macos": "apple-darwin", "linux": "unknown-linux-musl", "windows": "pc-windows-gnu"}[system]
        wac = release(work, "wac", "0.12.1", f"wac-cli-{arch}-{target}")
        with tempfile.TemporaryDirectory(dir=work) as tmp:
            binary = Path(tmp) / ("wac.exe" if system == "windows" else "wac")
            shutil.copyfile(wac, binary)
            binary.chmod(0o755)
            binary.replace(work / binary.name)
    return release(work, "wasmtime", WASMTIME, "wasi_snapshot_preview1.reactor.wasm")

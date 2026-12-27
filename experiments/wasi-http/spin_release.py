"""Install the pinned Spin CLI only for the Spin live tests."""
from pathlib import Path

from runtime_host import WORK
from download import download
from releases import host, unpack

VERSION = "4.4.0"
# https://github.com/spinframework/spin/releases/download/v4.4.0/checksums-v4.4.0.txt
SHA256 = {
    "macos-aarch64": "7685d59bbc7adc327ba120e038b8d6e5d3d68a45d1fec8304c74ff4169f53a55",
    "macos-amd64": "52ed0b8cc720981a43c9e7c56cf272c47d3772f827781f36f4437a9cd701c302",
    "static-linux-aarch64": "ef89682a8c86cc009d5b1b2afae26129c0d32fdc341ddf0dade0f2d0489c30a1",
    "static-linux-amd64": "36a4b0906d97df7beea6a8d16d245bd0879e66b6e7678989d27ace8c59715e72",
}


def ensure_spin() -> Path:
    arch, system = host()
    if system == "windows":
        raise SystemExit("The Spin test harness requires Linux or macOS. Use --runtime wasmtime on Windows.")
    platform = "static-linux" if system == "linux" else system
    target = f"{platform}-{'amd64' if arch == 'x86_64' else arch}"
    name = f"spin-v{VERSION}-{target}.tar.gz"
    url = f"https://github.com/spinframework/spin/releases/download/v{VERSION}/{name}"
    archive = download(url, WORK / "cache" / "spin" / VERSION / name, SHA256[target])
    unpack(WORK, archive, "", "spin")
    return WORK / "spin"

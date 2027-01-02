"""Install the pinned wasmCloud CLI for local development hosts."""
from pathlib import Path

from runtime_host import WORK
from download import download
from releases import host

VERSION = "2.14.0"
# https://api.github.com/repos/wasmCloud/wasmCloud/releases/tags/v2.14.0
SHA256 = {
    "aarch64-apple-darwin": "39550f85b24093a1d921e9acd2a636211be63804589b8ce8211ec6fcd443971d",
    "x86_64-apple-darwin": "ee49760b6891cab90aa03b55a2f1be99722f2b42ff6b06c4d93ade6cf9babd82",
    "aarch64-unknown-linux-gnu": "f3cf52e575e1d66d52467a02935a1ed22d8c6d0a83d0ddad8e940bbf0fa98d15",
    "x86_64-unknown-linux-gnu": "6b59bc85f92ad82a81390323042b20b6a3c09f8d8ded50c13da1c535d76f12b9",
}


def ensure_wash() -> Path:
    arch, system = host()
    if system == "windows":
        raise SystemExit("The wash test harness requires Linux or macOS. Use --runtime wasmtime on Windows.")
    target = f"{arch}-{'apple-darwin' if system == 'macos' else 'unknown-linux-gnu'}"
    name = f"wash-{target}"
    url = f"https://github.com/wasmCloud/wasmCloud/releases/download/v{VERSION}/{name}"
    binary = download(url, WORK / "cache" / "wash" / VERSION / name, SHA256[target])
    binary.chmod(0o755)
    return binary

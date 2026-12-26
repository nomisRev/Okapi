"""Verify release archives on every use, including cache hits."""
import hashlib
from pathlib import Path
import subprocess
import tempfile


def verify(path: Path, expected: str):
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if digest != expected:
        raise ValueError(f"{path} has SHA-256 {digest}, expected {expected}")


def download(url: str, dest: Path, sha256: str) -> Path:
    if dest.exists():
        verify(dest, sha256)
    else:
        dest.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
            part = Path(tmp) / dest.name
            subprocess.run(["curl", "-fsSL", "--retry", "2", url, "-o", part], check=True)
            verify(part, sha256)
            part.replace(dest)
    return dest

"""Check the two distributable ZIPs without a compiler or network access."""
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
WORK = ROOT / "build/wasi-http"
sys.path.insert(0, str(ROOT / "tools/wasi-package"))

from crypto_backend import verify
from metadata import VERSION


class CryptoPackage(unittest.TestCase):
    def setUp(self):
        project = TemporaryDirectory()
        self.addCleanup(project.cleanup)
        with ZipFile(WORK / f"wasi-crypto-{VERSION}.zip") as archive:
            archive.extractall(project.name)
        self.addon = Path(project.name) / "wasi-crypto"

    def test_prebuilt_backend_and_notices(self):
        self.assertEqual(verify(self.addon), self.addon / "crypto.wasm")
        notices = self.addon / "notices"
        self.assertTrue((notices / "rust/COPYRIGHT-library.html").stat().st_size)
        crates = (notices / "crates.txt").read_text().splitlines()
        for name in ("generic-array", "subtle", "p256", "rsa", "sha2", "wit-bindgen"):
            self.assertTrue(any(crate.startswith(name + "-") for crate in crates), name)
        for crate in crates:
            directory = notices / crate.split(":")[0]
            self.assertTrue(any(path.name.upper().startswith(("LICENSE", "COPYING")) and
                                path.is_file() and path.read_bytes().strip() for path in directory.iterdir()), crate)
        for file in self.addon.rglob("*"):
            self.assertNotIn(file.name, ("Cargo.toml", "Cargo.lock"))
            self.assertNotIn(file.suffix, (".rs", ".key", ".pem"))

    def test_http_plugin_stays_independent(self):
        with ZipFile(WORK / "wasi-component.zip") as plugin:
            for name in plugin.namelist():
                self.assertNotIn("crypto", name)
                if name.endswith(".wit"):
                    self.assertNotIn(b"typed-http:crypto", plugin.read(name))

    def test_opt_in_without_addon_reports_missing_package(self):
        with TemporaryDirectory() as tmp, ZipFile(WORK / "wasi-component.zip") as plugin:
            plugin.extractall(tmp)
            result = subprocess.run(
                [sys.executable, "-B", "wasi-component/component.py", "app", "build/wasi-http/app.wasm", "true"],
                cwd=tmp, capture_output=True, text=True,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Extract the matching WASI crypto add-on", result.stderr)

    def rejected(self, reason):
        # A bad add-on must fail before reading the application or installing tools.
        result = subprocess.run(
            [sys.executable, "-B", self.addon / "tools/crypto_backend.py", "unused.wasm", "server.wasm"],
            cwd=self.addon.parent, env=dict(os.environ, WASI_OFFLINE="1"),
            capture_output=True, text=True,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(reason, result.stderr)
        self.assertFalse((self.addon.parent / "server.wasm").exists())

    def test_version_and_interface_must_match(self):
        path = self.addon / "manifest.json"
        original = json.loads(path.read_bytes())
        for field in ("version", "interface"):
            with self.subTest(field=field):
                path.write_text(json.dumps({**original, field: "unknown"}))
                self.rejected("Expected WASI crypto")

    def test_changed_or_missing_content(self):
        for name in ("crypto.wasm", "wit/world.wit", "wit/deps/crypto/crypto.wit"):
            with self.subTest(name=name):
                path = self.addon / name
                original = path.read_bytes()
                path.write_bytes(original + b" ")
                self.rejected("SHA-256 mismatch for " + name)
                path.unlink()
                self.rejected(path.name)
                path.write_bytes(original)
        (self.addon / "wit/extra.wit").touch()
        self.rejected("SHA-256 mismatch for wit/extra.wit")


if __name__ == "__main__":
    unittest.main()

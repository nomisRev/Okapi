"""Verify Spin selection and installation without a download."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import tarfile
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import spin_release as spin


class SpinReleaseTest(unittest.TestCase):
    @patch.dict("os.environ", WASI_OFFLINE="1")
    def test_installs_only_spin_from_the_verified_archive_for_each_host(self):
        for system, machine, target in [
            ("Darwin", "arm64", "macos-aarch64"),
            ("Darwin", "x86_64", "macos-amd64"),
            ("Linux", "aarch64", "static-linux-aarch64"),
            ("Linux", "x86_64", "static-linux-amd64"),
        ]:
            with self.subTest(target=target), TemporaryDirectory() as tmp, \
                    patch.object(spin, "WORK", Path(tmp)), patch("platform.system", return_value=system), \
                    patch("platform.machine", return_value=machine), patch("subprocess.run") as fetch:
                self.assertIn(target, spin.SHA256)
                cache = spin.WORK / "cache" / "spin" / spin.VERSION
                cache.mkdir(parents=True)
                archive = cache / f"spin-v{spin.VERSION}-{target}.tar.gz"
                with tarfile.open(archive, "w:gz") as tar:
                    member = tarfile.TarInfo("spin")
                    member.size = 3
                    tar.addfile(member, BytesIO(b"cli"))
                    tar.addfile(tarfile.TarInfo("unrelated"))
                with patch.dict(spin.SHA256, {target: sha256(archive.read_bytes()).hexdigest()}):
                    binary = spin.ensure_spin()
                    self.assertEqual(binary.read_bytes(), b"cli")
                    self.assertFalse((spin.WORK / "unrelated").exists())
                    archive.write_bytes(b"corrupt")
                    with self.assertRaisesRegex(ValueError, "SHA-256"):
                        spin.ensure_spin()
                    self.assertEqual(binary.read_bytes(), b"cli")
                fetch.assert_not_called()

    def test_unsupported_host_fails_before_download(self):
        with patch.object(spin, "host", return_value=("x86_64", "windows")), patch.object(spin, "download") as fetch:
            with self.assertRaisesRegex(SystemExit, "wasmtime"):
                spin.ensure_spin()
            fetch.assert_not_called()


if __name__ == "__main__":
    unittest.main()

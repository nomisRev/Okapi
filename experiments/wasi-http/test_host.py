"""Exercise the live drivers without a component build or network access."""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Event
import unittest
from unittest.mock import Mock, patch
from zipfile import ZipFile

import wasmtime_host as host
import releases
from download import download


class HostTest(unittest.TestCase):
    @patch.dict("os.environ", WASI_OFFLINE="1")
    def test_offline_downloads_require_a_verified_cache_hit(self):
        digest = sha256(b"pinned").hexdigest()
        with TemporaryDirectory() as temp, patch("subprocess.run") as fetch:
            path = Path(temp) / "tool"
            with self.assertRaisesRegex(FileNotFoundError, "WASI_OFFLINE"):
                download("https://example.invalid/tool", path, digest)
            path.write_bytes(b"corrupt")
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                download("https://example.invalid/tool", path, digest)
            path.write_bytes(b"pinned")
            self.assertEqual(download("https://example.invalid/tool", path, digest), path)
            fetch.assert_not_called()

    def test_windows_drivers_build_both_apps_with_the_batch_wrapper(self):
        root = Path(__file__).resolve().parents[2]
        for component, task in (("server", "packageWasi"), ("tests", "packageWasiTests")):
            with self.subTest(component=component), patch("sys.platform", "win32"), \
                    patch("sys.argv", ["test.py"]), patch("subprocess.run") as build:
                host.prepare(component)
                build.assert_called_once_with([root / "kotlin.bat", "do", task], cwd=root, check=True)

    @patch("platform.system", return_value="Windows")
    @patch("platform.machine", return_value="AMD64")
    def test_windows_packaging_installs_only_the_pinned_executables(self, machine, system):
        def fixture(work, repo, version, name):
            self.assertIn(name, releases.DIGESTS)
            path = work / name
            if name.endswith(".zip"):
                with ZipFile(path, "w") as archive:
                    archive.writestr(f"{path.stem}/{repo}.exe", repo.encode())
                    archive.writestr("unrelated", b"")
            else:
                path.write_bytes(repo.encode())
            return path

        with TemporaryDirectory() as temp, patch.object(releases, "release", fixture):
            work = Path(temp)
            adapter = releases.install(work, demo=True)
            self.assertEqual(adapter.name, "wasi_snapshot_preview1.reactor.wasm")
            for name in ("wasmtime", "wasm-tools", "wac"):
                self.assertEqual((work / f"{name}.exe").read_bytes(), name.encode())
            self.assertFalse((work / "unrelated").exists())
            # Windows locks a running executable. A second driver can reuse
            # the same verified Wasmtime binary while the first is serving.
            with patch.object(Path, "replace", side_effect=PermissionError("in use")):
                releases.install_wasmtime(work)

    def test_prebuilt_requires_a_nonempty_artifact_before_downloading_or_building(self):
        with TemporaryDirectory() as work, patch.object(host, "WORK", Path(work)), \
                patch("sys.argv", ["test.py", "--prebuilt"]), \
                patch.object(host, "install_wasmtime") as install, patch("subprocess.run") as build:
            (host.WORK / "tests.wasm").touch()
            for name in ("server", "tests"):
                with self.subTest(component=name), self.assertRaisesRegex(FileNotFoundError, name):
                    host.prepare(name)
            install.assert_not_called()
            build.assert_not_called()

    def test_timeout_rejects_a_partial_line_released_by_killing_the_host(self):
        killed = Event()
        server = Mock()
        server.kill.side_effect = killed.set

        def partial_line():
            self.assertTrue(killed.wait(5))
            return "Serving HTTP on http://127.0.0.1:8123"

        server.stdout.readline.side_effect = partial_line
        with self.assertRaises(TimeoutError):
            host.serving_port(server, timeout=0.01)
        server.kill.assert_called_once_with()


if __name__ == "__main__":
    unittest.main()

"""Exercise the live drivers without a component build or network access."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from threading import Event
import unittest
from unittest.mock import Mock, patch
from zipfile import ZipFile

import runtime_host as host
import test as demo
import wasmtime_host
import releases
from download import download


class HostTest(unittest.TestCase):
    def test_duplex_post_finishes_on_the_original_socket_when_the_response_says_close(self):
        body = b"AbC" + bytes(range(256)) * 512
        head = f"HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: {len(body)}\r\n\r\n"
        with patch("socket.create_connection") as connect:
            peer = connect.return_value
            peer.makefile.return_value = BytesIO(head.encode() + body)
            case = demo.HttpComponent()
            case.port = 8080
            case.round_trip("/stream", lambda data: data)
            connect.assert_called_once()
            peer.sendall.assert_called_with(body[3:])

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
                    patch("subprocess.run") as build:
                host.Host(component).prepare()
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
            adapter = releases.install(work, crypto=True)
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
                patch.object(wasmtime_host, "install_wasmtime") as install, patch("subprocess.run") as build:
            (host.WORK / "tests.wasm").touch()
            for name in ("server", "tests"):
                with self.subTest(component=name), self.assertRaisesRegex(FileNotFoundError, name):
                    host.Host(name, prebuilt=True).prepare()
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
            wasmtime_host.serving_port(server, timeout=0.01)
        server.kill.assert_called_once_with()

    def test_spin_prebuilt_routes_only_test_selection_to_unittest(self):
        argv = ["test.py", "--runtime", "spin", "--prebuilt", "-v", "--strict-raw", "SharedContracts.test_raw_http"]
        spin = Mock()
        with patch("sys.argv", argv), patch("unittest.main") as main, patch.dict(sys.modules, spin_host=spin), \
                TemporaryDirectory() as work, patch.object(host, "WORK", Path(work)), \
                patch.object(wasmtime_host, "prepare") as wasmtime, patch("subprocess.run") as build:
            artifact = host.WORK / "tests.wasm"
            artifact.write_bytes(b"tests")
            runner = host.Host("tests")
            runner.run_tests()
            main.assert_called_once_with(argv=["test.py", "-v", "SharedContracts.test_raw_http"])
            self.assertTrue(runner.strict_raw)
            runner.prepare()
            self.assertEqual(runner.raw_differences, {})
            runner.strict_raw = False
            self.assertIs(runner.raw_differences, spin.RAW_DIFFERENCES)
            runner.serve("shared", CONTRACT="limit")
            spin.prepare.assert_called_once_with()
            spin.serve.assert_called_once_with(artifact, "shared", CONTRACT="limit")
            wasmtime.assert_not_called()
            build.assert_not_called()

    def test_closed_connection_rejection_and_successful_body_are_distinct(self):
        for wire, expected in [(b"", host.raw_expectation("disconnected")),
                               (b"HTTP/1.1 400 Bad Request\r\n\r\n", host.raw_expectation("refused 400")),
                               (b"HTTP/1.1 200 OK\r\n\r\nrefused 400", (200, "refused 400"))]:
            with self.subTest(wire=wire):
                sock = Mock()
                sock.makefile.return_value = BytesIO(wire)
                self.assertEqual(host.raw_response(sock), expected)

    def test_worker_failure_is_reported_after_startup_messages(self):
        command = [sys.executable, "-u", "-c",
                   "import time\nprint('setup\\nready 1234\\nworker failed\\nCaused by: wasm trap: test failure')\ntime.sleep(10)"]
        with self.assertRaisesRegex(AssertionError, "Caused by: wasm trap: test failure"):
            with host.run_host(command, r"ready (\d+)") as port:
                self.assertEqual(port, 1234)

    def test_startup_error_is_included_in_the_failure(self):
        command = [sys.executable, "-c", "print('missing component')"]
        for group in ([False] if sys.platform == "win32" else [False, True]):
            with self.subTest(process_group=group), self.assertRaisesRegex(RuntimeError, "missing component"):
                with host.run_host(command, r"ready (\d+)", process_group=group):
                    self.fail("An exited host never becomes ready")

    @unittest.skipIf(sys.platform == "win32", "Spin uses POSIX process groups")
    def test_timeout_preserves_the_failure_after_stopping_a_process_group(self):
        command = [sys.executable, "-u", "-c", "import time\nprint('ready 1234', end='')\ntime.sleep(10)"]
        with self.assertRaises(TimeoutError):
            with host.run_host(command, r"ready (\d+)", timeout=0.1, process_group=True):
                self.fail("A partial line cannot signal readiness")


if __name__ == "__main__":
    unittest.main()

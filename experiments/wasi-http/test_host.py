"""Exercise the live drivers without a component build or network access."""
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Event
import unittest
from unittest.mock import Mock, patch

import wasmtime_host as host


class HostTest(unittest.TestCase):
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

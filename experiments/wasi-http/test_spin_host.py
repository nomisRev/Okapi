"""Check Spin's per-host permissions and staging without running Spin."""
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import spin_host as spin


@unittest.skipUnless(os.name == "posix", "Spin tests require POSIX process groups and symlinks")
class SpinHostTest(unittest.TestCase):
    def setUp(self):
        project = TemporaryDirectory(prefix="spin fixtures ")
        self.addCleanup(project.cleanup)
        self.component = Path(project.name) / "tests.wasm"
        self.component.write_bytes(b"fixture")
        spin.prepare.cache_clear()
        self.addCleanup(spin.prepare.cache_clear)

    @patch.object(spin, "ensure_spin", return_value=Path("/spin"))
    @patch.object(spin, "run_host")
    def test_isolated_application_per_start_and_one_install(self, launch, install):
        launch.return_value.__enter__.return_value = 8123
        with spin.serve(self.component) as port:
            self.assertEqual(port, 8123)
            args, options = launch.call_args
            self.assertEqual(args[0], [Path("/spin"), "up", "--listen", "127.0.0.1:0"])
            self.assertTrue(options["process_group"])
            app = options["cwd"]
            self.assertTrue((app / "component.wasm").samefile(self.component))
            manifest = (app / "spin.toml").read_text()
            self.assertIn("allowed_outbound_hosts = []", manifest)
            self.assertNotIn("files =", manifest)
        self.assertFalse(app.exists())
        launch.side_effect = TimeoutError
        with self.assertRaises(TimeoutError), spin.serve(self.component):
            self.fail("A failed startup must not yield a port")
        self.assertFalse(launch.call_args.kwargs["cwd"].exists())
        install.assert_called_once_with()

    @patch.object(spin, "ensure_spin", return_value=Path("/spin"))
    @patch.object(spin, "run_host")
    def test_shared_contract_directory_and_only_the_required_loopback_ports(self, launch, install):
        with TemporaryDirectory() as shared:
            with spin.serve(self.component, shared, SERVER_PORT=1111, CLOSED_PORT=2222, JWKS_PORT=3333, CONTRACT="duplex"):
                args, options = launch.call_args
                app = options["cwd"]
                self.assertTrue((app / "shared").samefile(shared))
                self.assertIn("--direct-mounts", args[0])
                self.assertIn("--allow-transient-write", args[0])
                self.assertIn("CONTRACT=duplex", args[0])
                self.assertIn("JWKS_PORT=3333", args[0])
                manifest = (app / "spin.toml").read_text()
                self.assertIn('destination = "/contract"', manifest)
                self.assertIn('allowed_outbound_hosts = ["http://127.0.0.1:1111", "http://127.0.0.1:2222", '
                              '"http://127.0.0.1:3333"]', manifest)
            self.assertTrue(Path(shared).is_dir())
            self.assertFalse(app.exists())


if __name__ == "__main__":
    unittest.main()

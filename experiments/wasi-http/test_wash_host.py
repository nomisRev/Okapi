"""Exercise wash selection, deployment and provisioning without a CLI or network."""
from hashlib import sha256
from io import StringIO
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

import runtime_host as host
import wash_host as wash
import wash_release as release


class WashHostTest(unittest.TestCase):
    def setUp(self):
        wash.prepare.cache_clear()
        self.addCleanup(wash.prepare.cache_clear)

    def test_waits_for_deployment_and_returns_the_bound_port(self):
        bound = 'INFO HTTP server listening addr=127.0.0.1:49123 protocol="HTTP"\n'
        ready = "INFO listening for HTTP requests address=http://127.0.0.1:0\n"
        server = Mock()
        server.stdout = StringIO(bound + "building\n" + ready + "serving\n")
        self.assertEqual(host.wait_for_port(server, wash.READY, 5, server.kill, listening=wash.LISTENING), 49123)
        self.assertEqual(server.stdout.read(), "serving\n")
        for log in (bound, ready, ready + bound, bound.replace("49123", "0") + ready):
            with self.subTest(log=log), self.assertRaises(RuntimeError):
                server.stdout = StringIO(log)
                host.wait_for_port(server, wash.READY, 5, server.kill, listening=wash.LISTENING)
        server.kill.assert_not_called()

    @patch.object(wash, "ensure_wash", return_value=Path("/wash"))
    def test_prebuilt_wash_selects_the_local_host_and_its_wire_expectations(self, install):
        with TemporaryDirectory(prefix="wash fixtures ") as tmp, patch.object(host, "WORK", Path(tmp)), \
                patch("subprocess.run") as build, patch("sys.argv", ["test.py", "--prebuilt", "--runtime", "wash"]), \
                patch("unittest.main"):
            artifact = Path(tmp) / "tests.wasm"
            artifact.write_bytes(b"fixture")
            runner = host.Host("tests")
            runner.run_tests()
            runner.prepare()
            self.assertIs(runner.driver, wash)
            self.assertEqual(runner.raw_differences["no host"], "refused 500")
            self.assertEqual(runner.raw_differences["two hosts"], "[] ? http://a.example")
            runner.strict_raw = True
            self.assertEqual(runner.raw_differences, {})
            install.assert_called_once_with()
            build.assert_not_called()

    @unittest.skipUnless(os.name == "posix", "wash uses POSIX process groups and symlinks")
    @patch.object(wash, "ensure_wash", return_value=Path("/wash"))
    @patch.object(wash, "run_host")
    def test_projects_are_isolated_and_removed_even_if_deployment_fails(self, launch, install):
        launch.return_value.__enter__.return_value = 49123
        with TemporaryDirectory(prefix="wash fixtures ") as tmp:
            artifact = Path(tmp) / "tests.wasm"
            artifact.write_bytes(b"fixture")
            with wash.serve(artifact) as port:
                self.assertEqual(port, 49123)
                args, options = launch.call_args
                self.assertEqual(args, ([Path("/wash"), "dev"], wash.READY))
                self.assertEqual(options["listening"], wash.LISTENING)
                self.assertTrue(options["process_group"])
                project = options["cwd"]
                self.assertEqual(options["env"]["HOME"], str(project))
                self.assertTrue((project / "input.wasm").samefile(artifact))
                config = json.loads((project / ".wash/config.yaml").read_text())
                self.assertEqual(config["dev"]["address"], "127.0.0.1:0")
                self.assertEqual(config["dev"]["wasm_proposals"], ["gc", "exception-handling"])
                self.assertNotIn("volumes", config["dev"])
                self.assertEqual(config["workload"]["allowedHosts"], [])
            self.assertFalse(project.exists())
            launch.side_effect = TimeoutError
            with self.assertRaises(TimeoutError), wash.serve(artifact):
                self.fail("A failed deployment must not yield a port")
            self.assertFalse(launch.call_args.kwargs["cwd"].exists())
            self.assertEqual(artifact.read_bytes(), b"fixture")
            install.assert_called_once_with()

    @unittest.skipUnless(os.name == "posix", "wash uses POSIX process groups and symlinks")
    @patch.object(wash, "ensure_wash", return_value=Path("/wash"))
    @patch.object(wash, "run_host")
    def test_guest_receives_only_the_case_directory_ports_and_variables(self, launch, install):
        variables = dict(CONTRACT="duplex", SERVER_PORT=1111, CLOSED_PORT=2222, JWKS_PORT=3333, VERIFY_JWK='{"kty":"EC"}')
        with TemporaryDirectory() as shared, wash.serve(Path(__file__).resolve(), shared, **variables):
            project = launch.call_args.kwargs["cwd"]
            config = json.loads((project / ".wash/config.yaml").read_text())
            self.assertEqual(config["dev"]["volumes"],
                             [{"host_path": str(Path(shared).resolve()), "guest_path": "/contract"}])
            self.assertEqual(config["workload"]["allowedHosts"],
                             ["http://127.0.0.1:1111", "http://127.0.0.1:2222", "http://127.0.0.1:3333"])
            self.assertEqual(config["workload"]["environment"]["config"],
                             {key: str(value) for key, value in variables.items()})

    @patch.dict("os.environ", WASI_OFFLINE="1")
    def test_pinned_executable_is_verified_even_on_a_cache_hit(self):
        for arch in ("aarch64", "x86_64"):
            for system, suffix in (("macos", "apple-darwin"), ("linux", "unknown-linux-gnu")):
                target = f"{arch}-{suffix}"
                with self.subTest(target=target), TemporaryDirectory() as tmp, \
                        patch.object(release, "WORK", Path(tmp)), patch.object(release, "host", return_value=(arch, system)):
                    self.assertIn(target, release.SHA256)
                    binary = Path(tmp) / "cache" / "wash" / release.VERSION / f"wash-{target}"
                    binary.parent.mkdir(parents=True)
                    binary.write_bytes(b"cli")
                    with patch.dict(release.SHA256, {target: sha256(b"cli").hexdigest()}):
                        self.assertEqual(release.ensure_wash(), binary)
                        self.assertTrue(os.access(binary, os.X_OK))
                        binary.write_bytes(b"changed")
                        with self.assertRaisesRegex(ValueError, "SHA-256"):
                            release.ensure_wash()

    def test_unsupported_host_fails_before_download(self):
        with patch.object(release, "host", return_value=("x86_64", "windows")), patch.object(release, "download") as fetch:
            with self.assertRaisesRegex(SystemExit, "wasmtime"):
                release.ensure_wash()
            fetch.assert_not_called()


if __name__ == "__main__":
    unittest.main()

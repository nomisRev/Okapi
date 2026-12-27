"""Exercise the Toolchain generation tasks without building either app."""
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "build/wasi-http"
GENERATOR = ROOT / "tools/wasi-wit/generate.py"
sys.path.insert(0, str(GENERATOR.parent))
from generate import EXPORT, adapt_handler


class WitTest(unittest.TestCase):
    def generate(self, component: str, output: Path, source: Path, *libraries: Path):
        run = subprocess.run([
            sys.executable, "-B", GENERATOR, component, output, source, *libraries,
        ], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        self.assertEqual(run.returncode, 0, run.stdout)
        return {p.relative_to(output).as_posix(): p.read_bytes() for p in output.rglob("*") if p.is_file()}

    def test_shared_http_and_independent_crypto_bindings_reproduce(self):
        WORK.mkdir(parents=True, exist_ok=True)
        with TemporaryDirectory(dir=WORK) as temp:
            root = Path(temp)
            http, crypto, wit = root / "http", root / "crypto", root / "wit"
            tests = ROOT / "experiments/wasi-http-tests/world.wit"
            demo = ROOT / "experiments/wasi-http/world.wit"
            shared = self.generate("http", http, WORK / "cache")
            self.assertNotIn(b"typed-http:crypto/", b"".join(shared.values()))
            self.assertIn(b"IncomingHandler.invokeHandle", shared["bindings/InternalHttp.kt"])
            contracts = self.generate("tests", wit, tests, http)
            self.assertNotIn("deps/crypto/crypto.wit", contracts)
            self.assertFalse(crypto.exists())

            operations = self.generate("crypto", crypto, WORK / "cache")
            self.assertIn(b"package bindings.crypto", operations["bindings/Client.kt"])
            self.assertIn(b"typed-http:crypto/", operations["bindings/InternalClient.kt"])
            self.assertNotIn(b"wasi:http/", b"".join(operations.values()))
            server = self.generate("server", wit, demo, http, crypto)
            self.assertIn("deps/crypto/crypto.wit", server)
            self.assertEqual(operations["wit/world.wit"], server["deps/crypto-bindings/world.wit"])
            for world in [contracts, server]:
                self.assertEqual(shared["wit/world.wit"], world["deps/http-bindings/world.wit"])

            (http / "bindings/Stale.kt").touch()
            (wit / "deps/stale.wit").touch()
            self.assertEqual(shared, self.generate("http", http, WORK / "cache"))
            self.assertEqual(operations, self.generate("crypto", crypto, WORK / "cache"))
            self.assertEqual(contracts, self.generate("tests", wit, tests, http))
            self.assertEqual(server, self.generate("server", wit, demo, http, crypto))

    def test_generator_refuses_to_replace_a_source_directory(self):
        with TemporaryDirectory() as temp:
            source = Path(temp) / "http"
            source.mkdir()
            marker = source / "module.yaml"
            marker.touch()
            run = subprocess.run([sys.executable, "-B", GENERATOR, "http", source, WORK / "cache"],
                                 capture_output=True, text=True)
            self.assertNotEqual(run.returncode, 0)
            self.assertIn("expected a task output", run.stderr)
            self.assertTrue(marker.exists())

    def test_unexpected_export_is_rejected_without_rewriting(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "InternalHttp.kt"
            for changed in ("", EXPORT + EXPORT, EXPORT.replace("ResourceHandle(p0)", "ResourceHandle(p1)")):
                path.write_text(changed, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "unexpected wit-bindgen export"):
                    adapt_handler(path)
                self.assertEqual(changed, path.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()

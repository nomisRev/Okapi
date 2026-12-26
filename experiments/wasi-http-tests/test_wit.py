"""Reproduce the two Toolchain generator invocations without building an app."""
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

ROOT = Path(__file__).resolve().parents[2]
GENERATOR = ROOT / "tools/wasi-wit/generate.py"
sys.path.insert(0, str(GENERATOR.parent))
from generate import EXPORT, adapt_handler


class WitTest(unittest.TestCase):
    def generate(self, component: str, output: Path):
        run = subprocess.run([
            sys.executable, "-B", GENERATOR, component, output / "bindings", output / "wit",
            ROOT / "build/wasi-http/cache",
        ], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        self.assertEqual(run.returncode, 0, run.stdout)
        return {p.relative_to(output).as_posix(): p.read_bytes() for p in output.rglob("*") if p.is_file()}

    def test_worlds_reproduce_after_switching_components(self):
        with TemporaryDirectory() as temp:
            output = Path(temp)
            server = self.generate("server", output)
            (output / "bindings/Stale.kt").touch()
            (output / "wit/deps/stale.wit").touch()
            tests = self.generate("tests", output)
            for name in ("bindings/Stale.kt", "wit/deps/stale.wit"):
                self.assertNotIn(name, tests)
            self.assertIn("wit/deps/crypto/crypto.wit", server)
            self.assertNotIn("wit/deps/crypto/crypto.wit", tests)
            self.assertIn(b"typed-http:crypto/", server["bindings/InternalServer.kt"])
            self.assertNotIn(b"typed-http:crypto/", tests["bindings/InternalServer.kt"])
            self.assertEqual(server, self.generate("server", output))
            self.assertEqual(tests, self.generate("tests", output))

    def test_unexpected_export_is_rejected_without_rewriting(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "InternalServer.kt"
            for changed in ("", EXPORT + EXPORT, EXPORT.replace("ResourceHandle(p0)", "ResourceHandle(p1)")):
                path.write_text(changed, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "unexpected wit-bindgen export"):
                    adapt_handler(path)
                self.assertEqual(changed, path.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()

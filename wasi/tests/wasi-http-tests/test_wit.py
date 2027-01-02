"""Exercise the Toolchain generation tasks without building either app."""
from io import BytesIO
from pathlib import Path
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
import unittest

ROOT = Path(__file__).resolve().parents[3]
WORK = ROOT / "build/wasi-http"
GENERATOR = ROOT / "tools/wasi-wit/generate.py"
sys.path.insert(0, str(GENERATOR.parent))
sys.path.insert(0, str(ROOT / "tools/wasi-package"))
from entrypoint import generate as generate_entry
from generate import EXPORT, adapt_handler, unpack


class WitTest(unittest.TestCase):
    def test_application_exports_exactly_the_handler_removed_from_the_bindings(self):
        with TemporaryDirectory() as temp:
            target = Path(temp)
            path = generate_entry(target)
            first = path.read_bytes()
            self.assertEqual(first, generate_entry(target).read_bytes())
            self.assertEqual(first.count(b"@kotlin.wasm.WasmExport("), 1)
            self.assertIn(EXPORT.splitlines()[0].encode(), first)
            self.assertIn(b"invokeHandle(request, response)", first)
            self.assertEqual(generate_entry(target, "example.shop.service"), path)
            self.assertNotEqual(path.read_bytes(), first)
            self.assertEqual(list(target.iterdir()), [path])

    def test_invalid_handler_names_cannot_inject_kotlin_or_replace_the_entry(self):
        with TemporaryDirectory() as temp:
            target = Path(temp)
            path = generate_entry(target)
            initial = path.read_bytes()
            for name in ("", "impl.", ".app", "a..b", "impl._", "impl.1", "f()", "a`b", "a\nimport b"):
                with self.subTest(name=name), self.assertRaises(ValueError):
                    generate_entry(target, name)
                self.assertEqual(initial, path.read_bytes())
            command = [sys.executable, "-B", ROOT / "tools/wasi-package/entrypoint.py", "--", target, "--help"]
            result = subprocess.run(command, capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("handler property", result.stderr)
            self.assertEqual(initial, path.read_bytes())

    def test_archive_links_become_regular_files(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            archive = root / "source.tar.gz"
            with tarfile.open(archive, "w:gz") as source:
                data = tarfile.TarInfo("generator/LICENSE")
                data.size = 4
                source.addfile(data, BytesIO(b"text"))
                link = tarfile.TarInfo("generator/crate/LICENSE")
                link.type = tarfile.SYMTYPE
                link.linkname = "../LICENSE"
                source.addfile(link)
            unpack(archive, "generator/", root / "source")
            copy = root / "source/crate/LICENSE"
            self.assertFalse(copy.is_symlink())
            self.assertEqual(copy.read_bytes(), b"text")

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
            tests = ROOT / "wasi/tests/wasi-http-tests/world.wit"
            demo = ROOT / "wasi/examples/wasi-http/world.wit"
            shared = self.generate("http", http, WORK / "cache")
            self.assertNotIn(b"typed-http:crypto/", b"".join(shared.values()))
            self.assertIn(b"IncomingHandler.invokeHandle", shared["bindings/InternalHttp.kt"])
            contracts = self.generate("tests", wit, tests, http)
            self.assertNotIn("deps/crypto/crypto.wit", contracts)
            self.assertFalse(crypto.exists())

            operations = self.generate("crypto", crypto, WORK / "cache")
            self.assertIn(b"package bindings.crypto", operations["bindings/Client.kt"])
            self.assertIn(b"typed-http:crypto/operations@0.2.0", operations["bindings/InternalClient.kt"])
            self.assertIn(b"verifyRs256", operations["bindings/Client.kt"])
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

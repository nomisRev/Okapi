"""Compare the Kotlin libraries after packageWasi and packageWasiTests."""
from pathlib import Path
import unittest

WORK = Path(__file__).resolve().parents[2] / "build/wasi-http"


class SharedLibrariesTest(unittest.TestCase):
    def test_both_apps_compile_identical_http_libraries(self):
        for module in ("wasi-bindings", "wasi-dispatcher", "http-wasi"):
            with self.subTest(module=module):
                artifact = f"toolchain/tasks/_{module}_compileWasmWasi/{module}.klib"
                server = (WORK / "server" / artifact).read_bytes()
                tests = (WORK / "tests" / artifact).read_bytes()
                self.assertTrue(server)
                self.assertTrue(server == tests, f"{module}.klib differs between the two apps")


if __name__ == "__main__":
    unittest.main()

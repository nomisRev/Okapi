"""Exercise the API candidates against a pinned disposable copy of typed-http."""
import argparse
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
BASE = "177f35552ac7e4bc98ee125ed5449337a256488d"


def stage(root):
    with tempfile.TemporaryFile() as archive:
        subprocess.run(["git", "archive", BASE], cwd=REPO, stdout=archive, check=True)
        archive.seek(0)
        subprocess.run(["tar", "-xf", "-"], cwd=root, stdin=archive, check=True)

    def replace(name, old, new):
        path = root / name
        text = path.read_text()
        assert text.count(old) == 1, name
        path.write_text(text.replace(old, new))

    replace("project.yaml", "modules:\n  - arena", "modules:\n  - arena\n  - comparison\n  - comparison-inputs")
    # A transformed endpoint needs its original path and the composed input.
    replace("http/src/Endpoint.kt", "private class Described<", "internal class Described<")
    for path in (HERE / "overlay").glob("*.kt"):
        shutil.copy2(path, root / "http/src")
    shutil.copytree(HERE / "inputs", root / "comparison-inputs")
    for folder in ("src", "test", "test@jvm"):
        shutil.copytree(HERE / folder, root / "comparison" / folder)
    shutil.copy2(HERE / "module.yaml", root / "comparison")

    # Keep the native authentication path. The scoped handler needs the incoming headers.
    route = "fun <C, P, I, E, O> Secured<C, I, E, O>.route("
    replace("http/src/Security.kt", "private " + route, "internal " + route)
    # Reuse the compressor's existing header cleanup and encoder after selection.
    replace("http/src/Compression.kt", "    val best = offered.first { it.name == coding }",
            """    return copy(headers = varied).compressed(offered.first { it.name == coding })
}

internal fun Response.compressed(best: ContentCoding): Response {
    val varied = headers""")
    # Extract the metadata part used by conditional(body) for application-defined cases.
    path = root / "http/src/Conditional.kt"
    source = path.read_text()
    start = source.index("    val metadata = PartOf<CacheMetadata, Anywhere>")
    end = source.index("    val found = ok(", start)
    part = source[start:end].replace("    val metadata = ", "    return ")
    path.write_text(source[:start] + "    val metadata = cacheMetadata(clock)\n" + source[end:] +
                    "\nfun cacheMetadata(clock: Clock = Clock.System): Part<CacheMetadata, Anywhere> {\n" +
                    part + "}\n")

    for target, files in {
        "http/src": ["direct/overlay/Direct.kt", "secured/SecuredRead.kt",
                     "composition/Composition.kt", "streaming/Streaming.kt"],
        "comparison-inputs/src": ["composition/Responses.kt", "products/Models.kt"],
        "comparison/src": ["direct/src/DirectCatalogue.kt", "secured/Offers.kt", "composition/Custom.kt",
                           "products/ProductRoutes.kt"],
        "comparison/test@jvm": ["products/ProductTest.kt", "products/Database.kt"],
        "comparison/test": ["direct/test/DirectTest.kt", "secured/SecuredReadTest.kt",
                            "composition/CompositionTest.kt", "streaming/StreamTest.kt"],
    }.items():
        for file in files:
            shutil.copy2(HERE / file, root / target)
    for file in (HERE / "walkthrough").glob("*.kt"):
        shutil.copy2(file, root / "comparison/test@jvm")
    for probe in ("versioned", "ifmatch"):
        runpy.run_path(str(HERE / probe / "stage.py"))["install"](root)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--wasm", action="store_true", help="also run browser tests")
    mode.add_argument("--walkthrough", action="store_true", help="only run the live JVM catalogue example")
    mode.add_argument("--products", action="store_true", help="run the product GET and conditional PUT from slides 102–107")
    parser.add_argument("--check-overload", action="store_true", help="also reproduce the competing server overload errors")
    parser.add_argument("--conditions", action="store_true", help="compare individual and aggregate write conditions")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="conditional-") as directory:
        root = Path(directory)
        stage(root)
        if args.conditions:
            conditions = runpy.run_path(str(HERE / "conditions/stage.py"))
            conditions["install"](root)
        for target in (["jvm", "wasmJs"] if args.wasm else ["jvm"]):
            tests = []
            if args.walkthrough:
                tests.append("--include-classes=flowers.FlowerShopTest")
            if args.products:
                tests.append("--include-classes=products.ProductTest")
            subprocess.run(["./kotlin", "test", "-m", "comparison", "-p", target, *tests], cwd=root, check=True)
        if args.conditions:
            conditions["check_required"](root)
        if args.check_overload:
            runpy.run_path(str(HERE / "versioned/stage.py"))["check_overload"](root)


if __name__ == "__main__":
    main()

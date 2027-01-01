"""Compare three ways to contribute request errors in a disposable copy."""
import argparse
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
BASE = "26a04b365263ddb511390134e846ccb29115ad62"


def stage(root, grouped_only=False):
    runpy.run_path(str(HERE.parent / "current/run.py"))["stage"](root, BASE)

    def replace(name, old, new):
        path = root / name
        source = path.read_text()
        assert source.count(old) == 1, name
        path.write_text(source.replace(old, new))

    # C2. Preserve a required field's missing status across ordinary record composition.
    anchor = '    val mediaConstraints: Map<MediaType, List<Constraint>> = emptyMap(),'
    replace("http/src/Part.kt", anchor, anchor + '\n    val missingStatus: Status? = null,')
    anchor = 'override val docs = Header.string(name).docs'
    replace("http/src/TagPart.kt", anchor, anchor + '.map { it.copy(missingStatus = Status.PreconditionRequired) }')

    for source, target in [("http", "http/src"), ("inputs", "comparison-inputs/src"),
                           ("src", "comparison/src"), ("test", "comparison/test")]:
        for path in (HERE / source).glob("*.kt"):
            if not grouped_only or path.name in {"Reports.kt", "Batch.kt", "Grouped.kt", "GroupedTest.kt"}:
                shutil.copy2(path, root / target)
    if grouped_only:
        return

    # C1. Generate a second constructor for each nonempty record in the disposable module.
    start = '        write(type, "PartsOf",'
    replace("http-ksp/src/PartsProcessor.kt", start, (HERE / "generator.kt.txt").read_text() + start)

    # C3. A status-specific codec may own its automatic representation. Preserve the existing
    # single .malformed callback's precedence. A business output alone never opts into this.
    anchor = 'errors.firstNotNullOfOrNull { it.malformedResponse(problems, accept) }'
    replace("http/src/EndpointValue.kt", anchor, anchor + '\n            ?: errors.answerRejection(problems, accept)')
    anchor = '    val declared = cases.associateBy { it.status }'
    replace("http-openapi/src/Content.kt", anchor,
            '    val specific = endpoint.errorOutputs.filterIsInstance<http.RejectionCase<*>>().map { it.status }\n'
            + anchor)
    replace("http-openapi/src/Content.kt", 'automaticText = status in automatic,',
            'automaticText = status in automatic && status !in specific,')
    replace("http-openapi/src/Content.kt", '(status in automatic || scopeFailure)',
            '((status in automatic && status !in specific) || scopeFailure)')


def check_rejections(root):
    shutil.copy2(HERE / "Rejected.kt.txt", root / "comparison/src/Rejected.kt")
    result = subprocess.run(["./kotlin", "build", "-m", "comparison", "-p", "jvm"], cwd=root,
                            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    expected = [(10, "InputField<EntityTags"), (13, "Raise<MatchRequired>"), (20, "returns(status: Int)")]
    for line, detail in expected:
        location = f"comparison/src/Rejected.kt:{line}:"
        pattern = rf"ERROR: .*{re.escape(detail)}.*\n.*{re.escape(location)}"
        if not result.returncode or not re.search(pattern, result.stdout):
            raise RuntimeError(f"Expected {detail} at {location}\n{result.stdout[-3000:]}")
    print("Verified rejected field erasure, missing 428 context and tenth independent error.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wasm", action="store_true")
    parser.add_argument("--grouped-only", action="store_true", help="keep KSP, router and OpenAPI unchanged")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="contributions-") as directory:
        root = Path(directory)
        stage(root, args.grouped_only)
        for target in (["jvm", "wasmJs"] if args.wasm else ["jvm"]):
            subprocess.run(["./kotlin", "test", "-m", "comparison", "-p", target], cwd=root, check=True)
        if not args.grouped_only:
            check_rejections(root)


if __name__ == "__main__":
    main()

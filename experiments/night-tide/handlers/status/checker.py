"""Install the experiment's FIR diagnostics into the disposable checker project."""
from pathlib import Path
import re
import shutil
import subprocess

here = Path(__file__).resolve().parent
repo = here.parents[3]


def setup(root):
    checker = root / "http-checker"
    for folder in ("src", "resources"):
        shutil.copytree(repo / "http-checker" / folder, checker / folder, dirs_exist_ok=True)
    shutil.copy2(repo / "http-checker/module.yaml", checker)
    modules = root / "project.yaml"
    if "  - probe\n" not in modules.read_text():
        with modules.open("a") as out:
            out.write("  - http-checker\n  - probe\n")
    entry = checker / "src/Plugin.kt"
    entry.write_text(entry.read_text().replace("+::StreamChecks", "+::StreamChecks\n        +::StatusChecks")
                     .replace("ResponseErrors, StreamErrors)", "ResponseErrors, StreamErrors, StatusErrors)"))
    shutil.copy2(here / "StatusChecks.kt", checker / "src")
    file = checker / "src/BodilessChecks.kt"
    s = file.read_text().replace('"EarlyHints" to 103,', '"EarlyHints" to 103, "UploadResumptionSupported" to 104,')
    s = s.replace('bodiless(argument("status") ?: return)', 'bodiless(argument("status") ?: return, context.session)')
    s = s.replace("fun bodiless(status: FirExpression)", "fun bodiless(status: FirExpression, session: FirSession)")
    s = s.replace("    if (expression.resolvedType.classId != STATUS) return null", '''    val id = expression.resolvedType.classId
    if (id?.outerClassId == STATUS && id.shortClassName.asString() in BODILESS) return "Status.${id.shortClassName}"
    if (id != STATUS) {
        val n = literalStatus(expression, session) ?: return null
        return if (n in 100..199 || n in BODILESS.values) "Status($n)" else null
    }''')
    s = s.replace("val code = (expression.arguments.singleOrNull()?.unwrapArgument() as? FirLiteralExpression)",
                  '''val args = expression.resolvedArgumentMapping ?: return null
            val code = (args.entries.firstOrNull { it.value.name.asString() == "code" }?.key?.unwrapArgument() as? FirLiteralExpression)''')
    s = s.replace("if (code.toInt() in BODILESS.values)", "if (code.toInt() in 100..199 || code.toInt() in BODILESS.values)")
    file.write_text(s)
    (root / "probe/src").mkdir(parents=True, exist_ok=True)
    shutil.copy2(here / "Probe.kt", root / "probe/src")
    (root / "probe/module.yaml").write_text("""product: jvm/lib
dependencies:
  - ../http
  - ../http-checker: compile-only
settings:
  kotlin:
    version: 2.5.0
    freeCompilerArgs:
      - "-Xplugin=build/artifacts/CompiledJvmArtifact/http-checkerjvm/kotlin-output,build/artifacts/CompiledJvmArtifact/http-checkerjvm/resources-output"
""")


def verify(root):
    result = subprocess.run(["./kotlin", "build", "-m", "probe", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    expected = {i: line.split("// ")[1] for i, line in enumerate((here / "Probe.kt").read_text().splitlines(), 1)
                if "// " in line}
    found = {}
    for error in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"probe/src/Probe.kt:(\d+):", error)
        if location:
            message = error.splitlines()[0]
            key = "exact" if "A typed status error" in message else "body" if "has no body" in message else message
            found[int(location[1])] = key
    if not result.returncode or expected != found or not expected:
        raise SystemExit(result.stdout + f"\nExpected {expected}, found {found}")
    print(f"Verified {len(expected)} checker diagnostics and no errors on the valid cases", flush=True)

"""Replace only the access channel in a disposable copy of the open experiment."""
from pathlib import Path
import shutil

here = Path(__file__).resolve().parent


def configure(root):
    src = root / "http/src"
    p = src / "Access.kt"
    s = p.read_text()
    s = s.replace("with(handler) { run(", "with(handler) { contextOf<Raise<E>>().run(")
    p.write_text(s[:s.index("// Only")] + s[s.index("inline fun"):])
    shutil.copy2(here / "AccessDenied.kt", src)
    p = src / "SecuredDsl.kt"
    s = p.read_text().replace("access: Raise<B>", "access: Access<B>")
    s = s.replace("access.raise(mapAccess(failure.value))", "access.raise(AccessDenied(mapAccess(failure.value)))")
    s = s.replace("context(Access<A>) Raise<E>.", "context(Access<A>, Raise<E>) ")
    p.write_text(s.replace("access.failures", "access"))
    for name in ("OpenStatusTest", "ForwardTest", "OfficeTest"):
        p = root / f"night/test/{name}.kt"
        p.write_text(p.read_text().replace("package tickets", "package tickets\nimport arrow.core.raise.context.raise"))
    shutil.copy2(here / "DeniedTest.kt", root / "night/test")

"""A named, suspending SAM callback leaves positional attempt overloads alone."""
from pathlib import Path
import shutil

here = Path(__file__).resolve().parent


def overloads():
    yield """package http

import arrow.core.raise.Raise

fun interface OnDenied<in A, out O> {
    suspend fun handle(error: A): O
}
"""
    for n in range(9):
        errors = [f"E{i}" for i in range(1, n + 1)]
        contexts = ", ".join(["Access<A>"] + [f"Raise<{e}>" for e in errors])
        yield f'suspend inline fun <{", ".join(["A"] + errors + ["O"])}> attempt('
        yield f"    block: context({contexts}) () -> O,"
        for i in range(1, n + 1):
            yield f"    error{i}: (E{i}) -> O,"
        yield "    denied: OnDenied<A, O>,"
        if n == 0:
            yield "): O = recoverAccess(block) { denied.handle(it) }"
        else:
            args = ", ".join(f"error{i}" for i in range(1, n + 1))
            yield "): O = recoverAccess<A, O>({"
            yield f'    attempt<{", ".join(errors + ["O"])}>({{ block() }}, {args})'
            yield "}, { denied.handle(it) })"
        yield ""


def configure(root):
    (root / "http/src/NamedRecovery.kt").write_text("\n".join(overloads()))
    shutil.copy2(here / "NamedTest.kt", root / "night/test")

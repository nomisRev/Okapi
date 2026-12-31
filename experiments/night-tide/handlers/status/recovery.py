"""Generate the Kotlin overloads in the disposable experiment only."""
from pathlib import Path
import shutil


def attempts():
    yield """package http

import arrow.core.raise.Raise
import arrow.core.raise.recover
"""
    for n in range(1, 10):
        es = [f"E{i}" for i in range(1, n + 1)]
        contexts = ", ".join(f"Raise<{e}>" for e in es)
        yield f'inline fun <{", ".join(es)}, O> attempt('
        yield f"    block: context({contexts}) () -> O,"
        for i in range(1, n + 1):
            yield f"    error{i}: (E{i}) -> O,"
        yield "): O ="
        for i in range(1, n + 1):
            yield '    ' * i + f'recover<E{i}, O>({{'
            yield '    ' * (i + 1) + f'val r{i} = this'
        yield '    ' * (n + 1) + "block(" + ", ".join(f"r{i}" for i in range(1, n + 1)) + ")"
        for i in reversed(range(1, n + 1)):
            yield '    ' * i + f'}}, error{i})'
        yield ""

    yield """
inline fun <A, O> recoverAccess(
    block: context(Access<A>) () -> O,
    denied: (A) -> O,
): O = recover<A, O>({ block(Access(this)) }, denied)

// Compare unlabelled domain failures to the existing role-based split.
fun <C, I, A, X, Y> RequestStep<*, I, Authenticated<C, A>>.peers(
    first: Output<X>, second: Output<Y>,
) = pair(errors(combine(first, second)))
"""


def configure_recovery(root):
    here = Path(__file__).resolve().parent
    mod = root / "http"
    (mod / "src/Recoveries.kt").write_text("\n".join(attempts()))
    shutil.copy2(here / "RecoveryTest.kt", root / "night/test")

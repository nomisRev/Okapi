"""Stage the aggregate probe alongside the individual header parts."""
from pathlib import Path
import shutil

HERE = Path(__file__).resolve().parent


def install(root):
    root = Path(root)
    for folder, name in [
        ("http/src", "WriteConditions.kt"),
        ("comparison-inputs/src", "AggregateInputs.kt"),
        ("comparison/src", "AggregateRoutes.kt"),
        ("comparison/test", "AggregateTest.kt"),
    ]:
        shutil.copy2(HERE / name, root / folder)

"""Install the individual write parts alongside the shared-tag prototype."""
from pathlib import Path
import shutil

HERE = Path(__file__).resolve().parent


def install(root):
    for folder, file in [
        ("http/src", "UnmodifiedSince.kt"),
        ("comparison-inputs/src", "Edit.kt"),
        ("comparison/src", "EditRoute.kt"),
        ("comparison/test", "IndividualTest.kt"),
    ]:
        shutil.copy2(HERE / file, Path(root) / folder)

"""Install the If-Match probe into the comparison's staged checkout."""
from pathlib import Path
import shutil

HERE = Path(__file__).resolve().parent


def install(root):
    root = Path(root)
    # Keep one parser. Only the staged module needs access to its parsed candidates.
    source = root / "http/src/Conditional.kt"
    text = source.read_text()
    before = "class EntityTags private constructor(private val tags:"
    after = before.replace("private val", "internal val")
    assert before in text or after in text
    source.write_text(text.replace(before, after))
    for folder, name in [
        ("http/src", "IfMatch.kt"),
        ("comparison-inputs/src", "Change.kt"),
        ("comparison/src", "ChangeRoute.kt"),
        ("comparison/test", "IfMatchTest.kt"),
        ("comparison/test@jvm", "LockedChangeTest.kt"),
    ]:
        shutil.copy2(HERE / name, root / folder)

"""Validate the original research fixtures with the same checks as production."""
from pathlib import Path
import runpy
import sys

check_examples = runpy.run_path("scripts/check-openapi.py")["check_examples"]
for name, count in {"created": 5, "save": 9, "fields": 6, "pay": 2, "echo": 2}.items():
    check_examples(Path(sys.argv[1]) / (name + ".json"), count)

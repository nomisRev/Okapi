"""Use the project's official document schema, then check every embedded example separately."""
import json
from pathlib import Path
import runpy
import sys

from jsonschema import Draft202012Validator

check_document = runpy.run_path("scripts/check-openapi.py")["check_document"]


def slots(operation):
    yield from operation.get("parameters", [])
    yield from operation.get("requestBody", {}).get("content", {}).values()
    for response in operation["responses"].values():
        yield from response.get("headers", {}).values()
        yield from response.get("content", {}).values()


for name in ["created", "save", "fields", "pay", "echo"]:
    doc = json.loads((Path(sys.argv[1]) / (name + ".json")).read_text())
    check_document(doc)
    count = 0
    for item in doc["paths"].values():
        for op in item.values():
            for slot in slots(op):
                for example in slot.get("examples", {}).values():
                    schema = dict(slot["schema"], components=doc.get("components", {}))
                    Draft202012Validator(schema).validate(example["dataValue"])
                    count += 1
    print(name, count, "values checked")
    assert count == {"created": 5, "save": 9, "fields": 6, "pay": 2, "echo": 2}[name]

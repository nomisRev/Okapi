"""Check both the document and examples. Content inside a string needs its own validator."""
import json
from pathlib import Path
import runpy
import sys
from urllib.parse import parse_qs

from jsonschema import Draft202012Validator

check_document = runpy.run_path("scripts/check-openapi.py")["check_document"]
for name in ["order", "both", "multi", "upload", "events", "feed", "lines", "import", "download"]:
    doc = json.loads((Path(sys.argv[1]) / (name + ".json")).read_text())
    check_document(doc)
    op = next(iter(doc["paths"]["/" + name].values()))
    message = op.get("requestBody") or op["responses"]["200"]
    media = next(iter(message["content"].values()))
    sample = media["examples"]["default"]
    if name == "download":
        assert sample == {"externalValue": "./cover.bin"}
        print(name, "reference only")
        continue
    data = sample["dataValue"]

    def validate(schema, value):
        Draft202012Validator(dict(schema, components=doc.get("components", {}))).validate(value)

    validate(media.get("schema", {}), data)
    if "itemSchema" in media:
        item = media["itemSchema"]
        for value in data:
            validate(item, value)
            if name in {"feed", "events"}:
                validate(item["properties"]["data"]["contentSchema"], json.loads(value["data"]))
        if name in {"lines", "import"}:
            assert data == list(map(json.loads, sample["serializedValue"].splitlines()))
    if name in {"order", "both"}:
        form = parse_qs(sample["serializedValue"])
        assert data == {"title": form["title"][0], "copies": list(map(int, form["copies"]))}
    print(name, "validated")

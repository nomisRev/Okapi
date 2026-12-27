"""Check the generated examples against both schema dialects."""
import json
from pathlib import Path
import runpy
import sys

from jsonschema import Draft7Validator, Draft202012Validator

work = Path(sys.argv[1])
doc = json.loads((work / "openapi.json").read_text())
api = json.loads((work / "asyncapi.json").read_text())
Draft7Validator(json.loads(Path(sys.argv[2]).read_text())).validate(api)
print("Validated the AsyncAPI 3.0 document structure")
message = api["channels"]["books"]["messages"]["book"]
if all(Path(f"build/openapi-{name}.json").exists() for name in ("3.2-schema", "base", "dialect", "meta")):
    runpy.run_path("scripts/check-openapi.py")["check_document"](doc)
    print("Validated the OpenAPI 3.2 document")
else:
    print("Run scripts/test-openapi.sh once for the additional OpenAPI document check")

Draft7Validator.check_schema(message["payload"])
payload = Draft7Validator(dict(message["payload"], components=api["components"]))
assert not payload.is_valid({"title": "wrong serial name"})
expected = []
for example in message["examples"]:
    assert set(example) == {"name", "payload"}
    payload.validate(example["payload"])
    expected.append(example["payload"])

def validate(schema, instance):
    Draft202012Validator(dict(schema, components=doc["components"])).validate(instance)

for path in ("/import", "/watch", "/feed"):
    item = doc["paths"][path]
    body = item["post"]["requestBody"] if "post" in item else item["get"]["responses"]["200"]
    media = next(iter(body["content"].values()))
    values = media["examples"]["books"]["dataValue"]
    if "schema" in media:
        validate(media["schema"], values)
    actual = []
    for value in values:
        validate(media["itemSchema"], value)
        if path != "/import":
            value = json.loads(value["data"])
            validate(media["itemSchema"]["properties"]["data"]["contentSchema"], value)
        actual.append(value)
    assert actual == expected
print("Validated three sequences and their two shared message payloads")

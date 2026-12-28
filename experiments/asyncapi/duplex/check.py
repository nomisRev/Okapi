"""Compare four descriptions against the same application-level contract."""
import json
from pathlib import Path
import subprocess
from jsonschema import Draft7Validator

root = Path(__file__).resolve().parents[3]
tools = root / "build/asyncapi-probe"
work = root / "build/duplex"
work.mkdir(exist_ok=True)
validate = Draft7Validator(json.loads((tools / "schema.json").read_text())).validate


def document(groups):
    channels, operations = {}, {}
    for key, messages, directions in groups:
        channels[key] = {"address": "/updates", "bindings": {"ws": {"method": "GET", "bindingVersion": "0.1.0"}},
                         "messages": {k: {"contentType": "application/json", "payload": v}
                                      for k, v in messages.items()}}
        for action, names in directions.items():
            channel = f"#/channels/{key}"
            operations[action] = {"action": action, "channel": {"$ref": channel},
                                  "messages": [{"$ref": f"{channel}/messages/{m}"} for m in names]}
    return {"asyncapi": "3.1.0", "info": {"title": "Duplex", "version": "1"},
            "channels": channels, "operations": operations}


def options(a, b):
    yield "plain", [("updates", {"input": a, "output": b}, {"receive": ["input"], "send": ["output"]})]
    yield "split", [("in", {"input": a}, {"receive": ["input"]}),
                    ("out", {"output": b}, {"send": ["output"]})]
    yield "union", [("updates", {"both": {"anyOf": [a, b]}}, {"receive": ["both"], "send": ["both"]})]
    yield "partition", [("updates", {
        "input": {"allOf": [a, {"not": b}]}, "both": {"allOf": [a, b]}, "output": {"allOf": [b, {"not": a}]}
    }, {"receive": ["input", "both"], "send": ["output", "both"]})]


def measure(label, a, b, values):
    for name, groups in options(a, b):
        doc = document(groups)
        validate(doc)
        (work / f"{label}-{name}.json").write_text(json.dumps(doc, indent=2))
        ambiguous = wrong = 0
        for key, messages, directions in groups:
            for value in values:
                matches = {k for k, schema in messages.items() if Draft7Validator(schema).is_valid(value)}
                ambiguous += len(matches) > 1
                for action, names in directions.items():
                    expected = Draft7Validator(a if action == "receive" else b).is_valid(value)
                    actual = len(matches.intersection(names)) == 1
                    wrong += actual != expected
        print(label, name, "channels", len(groups), "ambiguous", ambiguous, "wrong directions", wrong)
        if name in ("partition", "split"):
            assert ambiguous == wrong == 0
        if name == "plain":
            assert ambiguous > 0
        if name == "union":
            assert wrong > 0


measure("number", {"type": "integer"}, {"type": "number"}, [1, 1.5, None, "1"])
measure("object", {"type": "object", "required": ["name"]}, {"type": "object", "required": ["id"]},
        [{"name": "Ada"}, {"id": 1}, {"name": "Ada", "id": 1}, {}, 1])
subprocess.run(["node", str(Path(__file__).with_name("parse.cjs"))], check=True)

"""Validate the document, then test actual messages against channel alternatives."""
from pathlib import Path
import json
import sys

from jsonschema import Draft7Validator

work = Path(sys.argv[1])
doc = json.loads((work / "asyncapi.json").read_text())
schema = json.loads(Path(sys.argv[2]).read_text())
Draft7Validator(schema).validate(doc)
channels, operations = doc["channels"], doc["operations"]
assert set(channels) == {"updates", "postImport", "postSync", "getChatRoom", "getEcho"}
assert channels["updates"]["parameters"] == {"shelf": {"examples": ["12"]}}
assert operations["updates_send"]["security"] == [{"$ref": "#/components/securitySchemes/bearer"}]
assert operations["postImport_receive"]["bindings"]["http"]["query"]["properties"]["dryRun"]["default"] is False
query = Draft7Validator(operations["updates_send"]["bindings"]["http"]["query"])
assert query.is_valid({"after": 0}) and not query.is_valid({"after": -1})
assert doc["servers"]["socket"]["protocol"] == "wss"
assert doc["servers"]["http"]["host"] == "library.example:8443"
assert len(channels["postSync"]["messages"]) == len(channels["getEcho"]["messages"]) == 1


def matches(messages, value):
    return [key for key, message in messages.items()
            if Draft7Validator(dict(message["payload"], components=doc["components"])).is_valid(value)]


def check(key, action, value):
    op = operations[f"{key}_{action}"]
    assert op["action"] == action and op["channel"] == {"$ref": f"#/channels/{key}"}
    valid = matches(channels[key]["messages"], value)
    assert len(valid) == 1, (key, valid, value)
    assert op["messages"] == [{"$ref": f"#/channels/{key}/messages/{valid[0]}"}]


expected = [{"kind": "added", "title": "Café"}, {"kind": "removed", "id": 17}]
for key, action in [("updates", "send"), ("postImport", "receive"), ("postSync", "receive"), ("postSync", "send")]:
    message = channels[key]["messages"]["Update"]
    assert message["payload"] == {"$ref": "#/components/schemas/Update"}
    assert [example["payload"] for example in message["examples"]] == expected
    for value in expected:
        check(key, action, value)
    assert not matches(channels[key]["messages"], {"kind": "added", "id": 17})

check("getChatRoom", "receive", {"book_id": 17})
check("getChatRoom", "send", json.loads((work / "socket.json").read_text()))
assert not matches(channels["getChatRoom"]["messages"], {"id": 17})
for action in ("send", "receive"):
    check("getEcho", action, "hello")
echo = channels["getEcho"]["messages"]
duplicate = dict(echo, copy=next(iter(echo.values())))
assert len(matches(duplicate, "hello")) == 2
print("Validated AsyncAPI 3.1 structure, examples and both socket directions. Duplicate echo is ambiguous.")

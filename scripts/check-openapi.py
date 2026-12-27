"""Check the generated document and both sides of in-memory HTTP calls."""
import json
from pathlib import Path
import sys

from jsonschema import Draft7Validator, Draft202012Validator
from referencing import Registry, Resource


def read(path):
    return json.loads(path.read_text())


def check_document(document):
    registry = Registry()
    for name in ("3.2-schema", "dialect", "meta"):
        schema = read(Path("build") / f"openapi-{name}.json")
        registry = registry.with_resource(schema["$id"], Resource.from_contents(schema))
    Draft202012Validator(read(Path("build/openapi-base.json")), registry=registry).validate(document)


def check_events(directory):
    doc = read(directory / "events.json")
    check_document(doc)
    content = doc["paths"]["/feed"]["get"]["responses"]["200"]["content"]
    item = content["text/event-stream"]["itemSchema"]
    envelope = Draft202012Validator(dict(item, components=doc["components"]))
    data = item["properties"]["data"]
    assert data["contentMediaType"] == "application/json"
    # OpenAPI 3.2, 4.14.4. contentSchema does not automatically validate the encoded JSON.
    payload = Draft202012Validator(dict(data["contentSchema"], components=doc["components"]))
    wire = (directory / "feed.sse").read_text(encoding="utf-8")
    blocks = wire.split("\n\n")
    expected = [("card", {"event": "updated", "id": "α", "retry": 0}),
                ("bank", {}), ("bank", {"event": "updated", "id": ""})]
    assert len(blocks) == len(expected) + 1 and blocks[-1] == ""
    for block, (tag, metadata) in zip(blocks[:-1], expected):
        # Parse the fields emitted by our writer, preserving the indentation on each data line.
        event, lines = {}, []
        for line in block.split("\n"):
            field, value = line.split(": ", 1)
            if field == "data":
                lines.append(value)
            else:
                event[field] = int(value) if field == "retry" else value
        assert event == metadata
        event["data"] = "\n".join(lines)
        envelope.validate(event)
        value = json.loads(event["data"])
        assert value["via"] == tag
        payload.validate(value)
    for bad in [{}, {"data": {}}, {"data": "{}", "event": 1}, {"data": "{}", "id": 7},
                {"data": "{}", "retry": -1}, {"data": "{}", "retry": "0"}]:
        assert not envelope.is_valid(bad), bad
    assert not payload.is_valid({"via": "card", "iban": "BE"})
    print("OpenAPI validated 3 parsed events and their JSON payloads and rejected 7 invalid examples")


def check(directory):
    doc, wire = read(directory / "openapi.json"), read(directory / "wire.json")
    requests = read(directory / "requests.json")
    rejected = read(directory / "rejected.json")
    check_document(doc)
    assert set(requests) == set(wire) and rejected.keys() <= wire.keys()
    assert set(doc["paths"]) == {"/" + name for name in wire}
    asymmetric = {"untagged", "untaggedBank", "allDirect"}
    schemas = {}
    embedded = {}
    for key in wire:
        operation = doc["paths"]["/" + key]["post"]
        request = operation["requestBody"]["content"]["application/json"]["schema"]
        content = operation["responses"]["200"]["content"]
        schemas[key] = content["application/json"]["schema"]
        embedded[key] = {"request": dict(request, components=doc["components"]),
                         "response": dict(schemas[key], components=doc["components"])}

    def component(key):
        return doc["components"]["schemas"][schemas[key]["$ref"].split("/")[-1]]

    assert component("flat") == component("mixins") == component("hierarchy")
    assert component("default")["discriminator"]["propertyName"] == "via"
    assert component("custom")["discriminator"]["propertyName"] == "via"
    assert "anyOf" in component("untagged")
    assert "oneOf" in component("array")
    assert set(schemas["opaque"]) == {"x-schema-warning"}
    assert schemas["element"] == {}
    message = component("context")["properties"]["message"]["$ref"].split("/")[-1]
    assert set(doc["components"]["schemas"][message]["discriminator"]["mapping"]) == {"sms"}
    assert "$ref" in component("context")["properties"]["sender"]
    assert wire["alias"] == {"fullName": "Sam", "state": "Active"}
    assert wire["coerce"] == wire["implicit"] == {}
    assert wire["defaults"] == {"state": "Active", "priority": 0}
    assert schemas["structured"]["type"] == "array" and "x-schema-warning" in schemas["structured"]
    negative = {
        "default": [{"number": "x"}, {"via": "bank", "number": "x"}, {"via": "other", "iban": "x"},
                    {"via": "card", "number": "x", "iban": "y"}],
        "defaultDirect": [{"via": "card", "number": "x"}],
        "untagged": [{}, {"via": "card", "number": "x"}],
        "array": [["card"], ["bank", {"number": "x"}], ["card", {"number": "x"}, 1]],
        "snake": [{"firstName": "x"}, {"first_name": "x", "second": None}],
        "plain": [{"firstName": "x"}],
        "context": [{"message": {}, "sender": {"id": 1, "name": "Sam"}},
                    {"message": {"type": "sms", "text": "Hi"}, "sender": {}}],
        "null": [0],
        "primitive": [{}],
        "flat": [{"id": 1}],
        "alias": [{"name": "Sam", "state": "Active"}, {"fullName": "Sam", "state": "live"}],
        "case": ["LiVe", "active"],
        "coerce": [{"state": "Unknown"}, {"priority": None}],
        "implicit": [{"state": None}, {"state": "Unknown"}],
        "structured": [{}, [{"id": 1}, "Sam", False, "Lee"]],
        "enumKeys": [{"live": "Sam"}],
    }
    assert asymmetric | negative.keys() <= wire.keys()
    for name, validator, examples in [
        ("OpenAPI", Draft202012Validator, embedded),
        ("Draft 2020-12", Draft202012Validator, read(directory / "Draft202012.json")),
        ("Draft 7", Draft7Validator, read(directory / "Draft07.json")),
    ]:
        assert examples.keys() == wire.keys()
        for key, pair in examples.items():
            if name != "OpenAPI":
                for schema in pair.values():
                    assert schema["$schema"].rstrip("#") == validator.META_SCHEMA["$id"].rstrip("#")
                    validator.check_schema(schema)
            decoder, encoder = validator(pair["request"]), validator(pair["response"])
            decoder.validate(requests[key])
            encoder.validate(wire[key])
            for bad in rejected.get(key, []):
                assert not decoder.is_valid(bad), (name, key, "accepted invalid request", bad)
            for bad in negative.get(key, []):
                assert not encoder.is_valid(bad), (name, key, "accepted invalid response", bad)
            if key in asymmetric:
                assert not decoder.is_valid(wire[key]), (name, key, "request accepted response")
                assert not encoder.is_valid(requests[key]), (name, key, "response accepted request")
        print(f"{name} validated {len(wire)} pairs and rejected {sum(map(len, rejected.values()))} invalid requests, "
              f"{sum(map(len, negative.values()))} invalid responses and {2 * len(asymmetric)} swapped payloads")


if __name__ == "__main__":
    check_document(read(Path("example/testResources/openapi.json")))
    check(Path(sys.argv[1]))
    check_events(Path(sys.argv[1]))

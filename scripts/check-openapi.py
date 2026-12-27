"""Check the generated document and both sides of in-memory HTTP calls."""
import json
from pathlib import Path
import sys

from jsonschema import Draft202012Validator
from referencing import Registry, Resource


def read(path):
    return json.loads(path.read_text())


def check_document(document):
    registry = Registry()
    for name in ("3.2-schema", "dialect", "meta"):
        schema = read(Path("build") / f"openapi-{name}.json")
        registry = registry.with_resource(schema["$id"], Resource.from_contents(schema))
    Draft202012Validator(read(Path("build/openapi-base.json")), registry=registry).validate(document)


def check(directory):
    doc, wire = read(directory / "openapi.json"), read(directory / "wire.json")
    requests = read(directory / "requests.json")
    rejected = read(directory / "rejected.json")
    check_document(doc)
    assert set(requests) == set(wire) and rejected.keys() <= wire.keys()
    assert set(doc["paths"]) == {"/" + name for name in wire}
    asymmetric = {"untagged", "untaggedBank", "allDirect"}
    schemas = {}
    for key, value in wire.items():
        operation = doc["paths"]["/" + key]["post"]
        request = operation["requestBody"]["content"]["application/json"]["schema"]
        decoder = Draft202012Validator(dict(request, components=doc["components"]))
        decoder.validate(requests[key])
        for bad in rejected.get(key, []):
            assert not decoder.is_valid(bad), (key, "request schema accepted rejected input", bad)
        content = operation["responses"]["200"]["content"]
        schemas[key] = content["application/json"]["schema"]
        validator = Draft202012Validator(dict(schemas[key], components=doc["components"]))
        validator.validate(value)
        if key in asymmetric:
            assert not decoder.is_valid(value), (key, "request accepted response")
            assert not validator.is_valid(requests[key]), (key, "response accepted request")
    assert asymmetric <= wire.keys()
    print(f"Both OpenAPI documents and {len(wire)} request and response pairs passed")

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
    for key, values in negative.items():
        validator = Draft202012Validator(dict(schemas[key], components=doc["components"]))
        for value in values:
            assert not validator.is_valid(value), (key, value)
    print(f"Rejected {sum(map(len, rejected.values()))} invalid requests, "
          f"{sum(map(len, negative.values()))} invalid responses and {2 * len(asymmetric)} swapped payloads")


if __name__ == "__main__":
    check_document(read(Path("example/testResources/openapi.json")))
    check(Path(sys.argv[1]))

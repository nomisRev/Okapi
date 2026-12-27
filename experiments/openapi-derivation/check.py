"""Check the generated document and the bytes returned by the in-memory server."""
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
    check_document(doc)
    assert set(doc["paths"]) == {"/" + name for name in wire}
    schemas = {}
    for key, value in wire.items():
        content = doc["paths"]["/" + key]["get"]["responses"]["200"]["content"]
        schemas[key] = content["application/json"]["schema"]
        validator = Draft202012Validator(dict(schemas[key], components=doc["components"]))
        validator.validate(value)
    print(f"OpenAPI base schema and {len(wire)} response examples passed")

    def component(key):
        return doc["components"]["schemas"][schemas[key]["$ref"].split("/")[-1]]

    assert component("flat") == component("mixins") == component("hierarchy")
    assert component("default")["discriminator"]["propertyName"] == "via"
    assert component("custom")["discriminator"]["propertyName"] == "via"
    assert "anyOf" in component("untagged")
    assert "oneOf" in component("array")
    assert schemas["opaque"] == schemas["element"] == {}
    assert component("context")["properties"]["message"] == {}
    assert "$ref" in component("context")["properties"]["sender"]
    negative = {
        "default": [{"number": "x"}, {"via": "bank", "number": "x"}, {"via": "other", "iban": "x"}],
        "array": [["card"], ["bank", {"number": "x"}], ["card", {"number": "x"}, 1]],
        "snake": [{"firstName": "x"}],
        "plain": [{"firstName": "x"}],
        "context": [{"message": {}, "sender": {}}],
        "null": [0],
        "primitive": [{}],
        "flat": [{"id": 1}],
    }
    for key, values in negative.items():
        validator = Draft202012Validator(dict(schemas[key], components=doc["components"]))
        for value in values:
            assert not validator.is_valid(value), (key, value)
    print(f"{sum(map(len, negative.values()))} negative examples rejected")


if __name__ == "__main__":
    check(Path(sys.argv[1]))

"""Count explicit media examples and their shapes. Follow local object references only."""
from collections import Counter, defaultdict
import json
from pathlib import Path
import sys

counts = defaultdict(Counter)
sources = defaultdict(Counter)


def resolve(obj):
    seen = set()
    while isinstance(obj, dict) and "$ref" in obj:
        ref = obj["$ref"]
        if not ref.startswith("#/") or ref in seen:
            return {}
        seen.add(ref)
        obj = spec
        for key in ref[2:].split("/"):
            obj = obj.get(key.replace("~1", "/").replace("~0", "~"), {}) if isinstance(obj, dict) else {}
    return obj if isinstance(obj, dict) else {}


def visit(body, side):
    for typ, media in resolve(body).get("content", {}).items():
        media = resolve(media)
        key = typ.lower().split(";")[0].strip()
        if key in {"application/x-ndjson", "application/jsonl", "application/json-seq", "application/ndjson"}:
            key = "line or sequence"
        elif key.startswith(("image/", "audio/", "video/")) or key in {
            "application/octet-stream", "application/pdf", "application/zip"
        }:
            key = "binary media"
        elif key not in {"application/x-www-form-urlencoded", "multipart/form-data", "text/event-stream"}:
            continue
        row = counts[(key, side)]
        row["slots"] += 1
        schema = resolve(media.get("schema"))
        properties = [resolve(field) for field in schema.get("properties", {}).values()]
        row["property examples"] += any("example" in p or p.get("examples") for p in properties)
        row["file"] += any(p.get("format") == "binary" or resolve(p.get("items")).get("format") == "binary" for p in properties)
        examples = [resolve(e) for e in media.get("examples", {}).values()]
        if "example" in media:
            examples.append({"value": media["example"]})
        if not examples:
            continue
        row["with examples"] += 1
        sources[(key, side)][path.name] += 1
        for e in examples:
            if "externalValue" in e:
                row["external"] += 1
            elif "serializedValue" in e:
                row["serialized"] += 1
            elif "value" in e or "dataValue" in e:
                row[type(e.get("value", e.get("dataValue"))).__name__] += 1
            else:
                row["unresolved or empty"] += 1


for path in Path(sys.argv[1]).glob("*.json"):
    spec = json.loads(path.read_text())
    if not spec.get("openapi", "").startswith("3."):
        continue
    for item in spec.get("paths", {}).values():
        for method, operation in resolve(item).items():
            if method not in {"get", "put", "post", "delete", "options", "head", "patch", "trace", "query"}:
                continue
            visit(operation.get("requestBody"), "request")
            for response in operation.get("responses", {}).values():
                visit(response, "response")
for key, row in sorted(counts.items()):
    print(*key, dict(row), "files", len(sources[key]), "largest", max(sources[key].values(), default=0))

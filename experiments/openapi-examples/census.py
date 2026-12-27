"""Count explicit operation examples in the local OpenAPI 3 corpus. No network."""
from collections import Counter
import json
from pathlib import Path
import sys

counts = Counter()
methods = {"get", "put", "post", "delete", "options", "head", "patch", "trace", "query"}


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


def examples(obj):
    obj = resolve(obj)
    names = obj.get("examples")
    if isinstance(names, dict) and names:
        return set(names)
    return {None} if "example" in obj else set()


def content(obj):
    return [examples(media) for media in resolve(obj).get("content", {}).values()]


for path in sorted(Path(sys.argv[1]).glob("*.json")):
    spec = json.loads(path.read_text())
    counts["files"] += 1
    if not spec.get("openapi", "").startswith("3."):
        continue
    counts["OAS 3 files"] += 1
    has_examples = False
    for item in spec.get("paths", {}).values():
        item = resolve(item)
        for method, operation in item.items():
            if method not in methods:
                continue
            counts["operations"] += 1
            params = [examples(p) for p in item.get("parameters", []) + operation.get("parameters", [])]
            inputs = content(operation.get("requestBody", {}))
            outputs = []
            error = False
            for status, response in operation.get("responses", {}).items():
                media = content(response)
                outputs.extend(media)
                if status.startswith(("4", "5")) and any(media):
                    error = True
            all_slots = params + inputs + outputs
            if not any(all_slots):
                continue
            has_examples = True
            counts["operations with examples"] += 1
            counts["parameter"] += any(params)
            counts["request body"] += any(inputs)
            counts["response body"] += any(outputs)
            counts["4xx or 5xx body"] += error
            counts["both bodies"] += any(inputs) and any(outputs)
            counts["both bodies sharing a name"] += bool((set().union(*inputs) & set().union(*outputs)) - {None})
            counts["multiple names in one slot"] += any(len(names) > 1 for names in all_slots)
            counts["request side only"] += any(inputs + params) and not any(outputs)
            counts["response side only"] += any(outputs) and not any(inputs + params)
    counts["OAS 3 files with examples"] += has_examples
for name, n in counts.items():
    print(name, n)

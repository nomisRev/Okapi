"""Count declared failure response entries in a local OpenAPI/Swagger corpus; no network."""
from collections import Counter
from pathlib import Path
import argparse
import hashlib
import json
import re

METHODS = {"get", "put", "post", "delete", "options", "head", "patch", "trace"}


def resolve(value, document):
    seen = set()
    while isinstance(value, dict) and "$ref" in value:
        ref = value["$ref"]
        if not isinstance(ref, str) or not ref.startswith("#/") or ref in seen:
            return None
        seen.add(ref)
        target = document
        try:
            for part in ref[2:].split("/"):
                target = target[part.replace("~1", "/").replace("~0", "~")]
        except (KeyError, TypeError):
            return None
        if not isinstance(target, dict):
            return None
        value = target | {k: v for k, v in value.items() if k != "$ref"}
    return value


def census(folder):
    histogram = Counter()
    without_auth = Counter()
    with_default = Counter()
    totals = Counter()
    largest = []
    fingerprint = hashlib.sha256()
    for path in sorted(folder.glob("*.json")):
        raw = path.read_bytes()
        fingerprint.update(path.name.encode() + b"\0" + hashlib.sha256(raw).digest())
        try:
            document = json.loads(raw)
        except (ValueError, UnicodeDecodeError):
            totals["unreadable_documents"] += 1
            continue
        totals["documents"] += 1
        paths = document.get("paths", {})
        if not isinstance(paths, dict):
            totals["invalid_paths"] += 1
            continue
        for route, raw_item in paths.items():
            if not route.startswith("/"):
                continue
            item = resolve(raw_item, document)
            if not isinstance(item, dict):
                totals["unresolved_path_items"] += 1
                continue
            for method, raw_operation in item.items():
                if method.lower() not in METHODS:
                    continue
                operation = resolve(raw_operation, document)
                if not isinstance(operation, dict):
                    totals["unresolved_operations"] += 1
                    continue
                responses = operation.get("responses")
                if not isinstance(responses, dict):
                    totals["operations_without_response_map"] += 1
                    continue
                totals["operations"] += 1
                codes = {str(code).upper() for code in responses if re.fullmatch(r"[45](?:\d\d|XX)", str(code).upper())}
                count = len(codes)
                local = len(codes - {"401", "403"})
                default = any(str(code).lower() == "default" for code in responses)
                histogram[count] += 1
                without_auth[local] += 1
                with_default[count + int(default)] += 1
                totals["operations_with_default"] += int(default)
                totals["operations_with_error_range"] += int(any(code.endswith("XX") for code in codes))
                if count >= 7:
                    largest.append({"document": path.name, "title": document.get("info", {}).get("title"),
                                    "method": method.upper(), "path": route, "failure_entries": count,
                                    "excluding_401_403": local, "codes": sorted(codes)})
    operations = totals["operations"]
    assert operations, "No operations found"
    assert sum(histogram.values()) == sum(without_auth.values()) == sum(with_default.values()) == operations
    examples = []
    documents = set()
    for item in sorted(largest, key=lambda x: (-x["failure_entries"], x["document"], x["path"])):
        if item["document"] not in documents:
            documents.add(item["document"])
            examples.append(item)
        if len(examples) == 5:
            break
    return {
        "corpus": str(folder), "inventory_sha256": fingerprint.hexdigest(), "totals": dict(totals),
        "failure_entries": dict(sorted(histogram.items())),
        "excluding_401_403": dict(sorted(without_auth.items())),
        "failure_entries_plus_default": dict(sorted(with_default.items())),
        "coverage": {str(limit): {
            "all_failure_entries": sum(n for k, n in histogram.items() if k <= limit),
            "excluding_401_403": sum(n for k, n in without_auth.items() if k <= limit),
            "including_default": sum(n for k, n in with_default.items() if k <= limit),
        } for limit in [3, 6, 9, 12]},
        "largest_examples_one_per_document": examples,
        "limits": [
            "Counts response entries, not distinct Kotlin error types; one domain type can cover several statuses.",
            "401 and 403 are removed only in a separate proxy; they are not always authentication errors.",
            "default and 4XX/5XX can represent many failures; default is reported separately.",
            "Counts cached documents as present, including versions; the most recent manifest may describe only a rerun subset.",
            "Local path-item references are resolved; unresolved/external path-item references are reported and skipped.",
            "Only paths operations are counted; callbacks, webhooks and external sources are excluded.",
        ],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("specs", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = census(args.specs)
    args.output.write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps({key: value for key, value in result.items() if key not in ["largest_examples_one_per_document", "limits"]}, indent=2))

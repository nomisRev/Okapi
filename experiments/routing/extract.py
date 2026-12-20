"""Writes the route table of one OpenAPI document, one operation per line: `GET repos/{owner:string}/{issue_number:int}`.

python3 -I extract.py <spec.json> <name> > src/tables/<name>.kt

The table is Kotlin, a string, so that every platform reads it: Wasm and native have no resources.

A capture is `int` when its schema says integer, and `string` otherwise. A segment that is only partly a template,
`{name}.json`, is a `string` capture. An operation of the same method and shape as an earlier one is left out,
since `routes(…)` refuses it; how many were left out is written to stderr.
"""
import json, re, sys

METHODS = ('get', 'put', 'post', 'delete', 'patch', 'head', 'options')
spec = json.load(open(sys.argv[1]))


def resolve(node):
    while isinstance(node, dict) and '$ref' in node:
        target = spec
        for key in node['$ref'].lstrip('#/').split('/'):
            target = target[key]
        node = target
    return node


def kind(parameter):
    schema = resolve(parameter.get('schema') or parameter)
    return 'int' if schema.get('type') == 'integer' else 'string'


seen, left_out = set(), 0
print('package experiment\n\n// Written by extract.py: one operation per line.\ninternal val %s: String = """' % sys.argv[2])
for path, item in (spec.get('paths') or {}).items():
    shared = [resolve(p) for p in item.get('parameters', [])]
    for method, operation in item.items():
        if method not in METHODS:
            continue
        kinds = {p['name']: kind(p) for p in shared + [resolve(p) for p in operation.get('parameters', [])] if p.get('in') == 'path'}
        segments, shape = [], []
        for segment in (s for s in path.split('/') if s):
            names = re.findall(r'\{([^}]+)\}', segment)
            if not names:
                segments.append(segment); shape.append(segment)
                continue
            whole = re.fullmatch(r'\{([^}]+)\}', segment)
            name = re.sub(r'[^A-Za-z0-9_]', '_', names[0])
            k = kinds.get(names[0], 'string') if whole else 'string'
            segments.append('{%s:%s}' % (name, k)); shape.append('{%s}' % k)
        key = (method, tuple(shape))
        names = [s for s in segments if s.startswith('{')]
        if key in seen or len(names) > 9 or len({n.split(':')[0] for n in names}) != len(names):
            left_out += 1
            continue
        seen.add(key)
        print(method.upper(), '/'.join(segments))
print('"""')
print('left out:', left_out, file=sys.stderr)

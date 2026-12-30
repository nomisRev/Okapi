"""Append-only prototype: reuse the library's private decoders in their own file."""


def adapters():
    out = ["\n// Scoped-response experiment. Appended only in a disposable checkout.\n"]
    for n in range(11):
        ts = [f"E{i}" for i in range(1, n + 1)]
        names = [t.lower() for t in ts]
        params = ", ".join(f"Raise<{t}>" for t in ts)
        contexts = "context(" + ", ".join(f"{v}: Raise<{t}>" for t, v in zip(ts, names)) + ")\n    " if ts else ""
        out.append(f'''class ScopedResponse{n}<{", ".join(ts + ["O"])}> internal constructor(
    private val read: suspend ({params}) -> O,
) {{
    {contexts}suspend fun decode(): O = read({", ".join(names)})
}}
''')
    for secured in [False, True]:
        for n in range(10):
            ts = [f"E{i}" for i in range(1, n + 1)]
            errors = (["A"] if secured else []) + ts
            names = [t.lower() for t in errors]
            decoded = f'ScopedResponse{len(errors)}<{", ".join(errors + ["O"])}>'
            for absent in [False, True]:
                shape = "InputAbsent" if absent else "InputPresent"
                inp = "Unit" if absent else "I"
                params = (["C"] if secured else []) + ([] if absent else ["I"]) + errors + ["O", "R"]
                slots = (["C"] if secured else []) + [shape, inp] + errors + ["O"]
                endpoint = ("SecuredEndpoint" if secured else "Endpoint") + str(n)
                receiver = f'{endpoint}<{", ".join(slots)}>'
                argument = "Unit" if absent else "input"
                send = f'securedExchange(this, http, {{ encode({argument}, it) }})' if secured else f'http.exchange(encode({argument}))'
                out.append(f'''@JvmName("scoped{endpoint}{'Absent' if absent else 'Present'}")
suspend fun <{", ".join(params)}> {receiver}.exchange(
    http: HttpClient, {'' if absent else 'input: I, '}block: suspend ({decoded}) -> R,
): R = {send} {{ response ->
    block({decoded} {{ {', '.join(names) + ' -> ' if names else ''}decodeValue({', '.join(names + ['response'])}) }})
}}
''')
    return "\n".join(out)


def matrix(source):
    """Use the already-tested arity cases, adding scoped decoding beside each direct call."""
    source = source.replace("Matrix", "ScopedMatrix").replace("matrix", "scopedMatrix")
    lines = []
    for line in source.splitlines():
        if "@Test fun" in line:
            absent = "without input" in line
            secured = "secured arity" in line
        lines.append(line)
        stripped = line.strip()
        if stripped.startswith("assertEquals(code, ") or stripped.startswith("assertEquals(401, "):
            expected, body = stripped[len("assertEquals("):-1].split(", ", 1)
            body = body.replace("call(selected)", "response.decode()").replace("call()", "response.decode()")
            http = 'app.with(scopedMatrixSecurity) { credential }' if secured else 'app'
            args = http + ('' if absent else ', selected')
            lines.append(f'        assertEquals({expected}, endpoint.exchange({args}) {{ response -> {body} }})')
    return "\n".join(lines) + "\n"

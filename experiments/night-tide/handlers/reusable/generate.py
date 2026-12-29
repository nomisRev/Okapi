"""Generate only the two and three error shapes supported by the control interpreter."""


def finishers():
    result = []
    for size, name, wrap in [(2, "Two", "pair"), (3, "Three", "triple")]:
        types = ["X", "Y", "Z"][:size]
        for secured in [False, True]:
            base = "ResponseStep<I, Authenticated<C, A>, X>" if secured else "EndpointBuilder<I, X>"
            receiver = base
            for t in types[1:]:
                receiver = f"More<{receiver}, {t}>"
            params = ["I"] + (["C", "A"] if secured else []) + types
            suffix = name + ("Secured" if secured else "")
            first = "previous." * (size - 1)
            appended = "last" if size == 2 else "combine(previous.last, last)"
            result.append(f'''@JvmName("finish{suffix}")
fun <{", ".join(params)}, O> {receiver}.returns(output: Output<O>) =
    {wrap}({first}append({appended}).returns(output))

@JvmName("finish{suffix}Status")
inline fun <{", ".join(params)}, reified Success : Status> {receiver}.returns(status: Success) =
    returns(exact(status))
''')
    return "\n".join(result)


def attachments():
    result = ["package http\n\nimport kotlin.jvm.JvmName\n"]
    for size in range(1, 4):
        types = ["X", "Y", "Z"][:size]
        descriptor = "ErrorOne<X>"
        for t in types[1:]:
            descriptor = f"ErrorMore<{descriptor}, {t}>"
        calls = ".".join(f"errors(set.{('previous.' * (size - i - 1))}output)" for i in range(size))
        for secured in [False, True]:
            receiver = "RequestStep<*, I, Authenticated<C, A>>" if secured else "EndpointInput<I>"
            params = ["I"] + (["C", "A"] if secured else []) + types
            suffix = "Secured" if secured else "Public"
            result.append(f'''@JvmName("attach{size}{suffix}")
fun <{", ".join(params)}> {receiver}.errors(set: {descriptor}) =
    {calls}
''')
    return "\n".join(result)


def commas():
    result = ["package http\n\nimport kotlin.jvm.JvmName\n"]
    receivers = [
        ("Start", "I", "EndpointInput<I>"),
        ("Public", "I, E", "EndpointBuilder<I, E>"),
        ("SecuredStart", "I, C, A", "RequestStep<*, I, Authenticated<C, A>>"),
        ("Secured", "I, S, E", "ResponseStep<I, S, E>"),
        ("More", "B, E", "More<B, E>"),
    ]
    for size in [2, 3]:
        types = ["X", "Y", "Z"][:size]
        names = ["first", "second", "third"][:size]
        arguments = ", ".join(f"{name}: Output<{t}>" for name, t in zip(names, types))
        calls = ".".join(f"errors({name})" for name in names)
        for label, params, receiver in receivers:
            result.append(f'''@JvmName("comma{size}{label}")
fun <{params}, {", ".join(types)}> {receiver}.errors({arguments}) =
    {calls}
''')
    return "\n".join(result)

"""Generate bounded, fully typed interpreter families only in the disposable project."""


def shape(size, secured):
    types = (["X", "Y", "Z"] + [f"E{n}" for n in range(4, size + 1)])[:size]
    names = (["first", "second", "third"] + [f"error{n}" for n in range(4, size + 1)])[:size]
    params = (["C", "S", "I", "A"] if secured else ["S", "I"]) + types + ["O"]
    name = "DirectEndpoint" if secured and size == 3 else f"Direct{'Secured' if secured else 'Public'}{size}"
    return types, names, params, name


def interpreters(max_errors=9):
    result = ["package http\n\nimport arrow.core.raise.Raise\nimport arrow.core.raise.recover\nimport kotlin.jvm.JvmName\nimport kotlin.reflect.KProperty\n"]
    for secured in [False, True]:
        for size in range(max_errors + 1):
            types, names, params, name = shape(size, secured)
            generic = ", ".join(params)
            receiver = f"{name}<{generic}>"
            wire = "Secured<C, I, A, Response>" if secured else "Endpoint<I, Nothing, Response>"
            codecs = ([('A', 'access')] if secured else []) + list(zip(types, names))
            fields = ", ".join(f"val {n}: Output<{t}>" for t, n in codecs + [('O', 'output')])
            arguments = ", ".join(n for _, n in codecs + [('O', 'output')])
            encode = "fun encode(input: I, credential: C) = wire.encode(input, credential)" if secured else "fun encode(input: I) = wire.encode(input)"
            secured_methods = "val security get() = wire.security\n    fun stepUp(required: StepUp) = copy(wire.stepUp(required))" if secured else ""
            copy_wire = "Secured(wire.security, wire.scopes, endpoint, wire.stepUp)" if secured else "endpoint"
            doc_target = "wire.endpoint" if secured else "wire"
            examples = f'''
    /** Experimental selector: identity is checked at run time. */
    fun <E> errorExample(using: Output<E>, value: E, name: String = "default", accept: List<String> = []): {receiver} {{
        require({" || ".join(f"using === {n}" for _, n in codecs)})
        val sample = using.sample(value, name, accept)
        check(documentation.examples.none {{ it.overlaps(sample) }}) {{ "Duplicate example" }}
        val endpoint = {doc_target}.documented(documentation.copy(examples = documentation.examples + sample))
        return copy({copy_wire})
    }}
''' if codecs else ""
            result.append(f'''class {receiver} internal constructor(
    internal val wire: {wire},
    {fields},
) : Operation by wire, DirectOperation {{
    override val operation: Operation get() = wire
    {secured_methods}
    {encode}
    {examples}
    private fun copy(wire: {wire}): {receiver} = {name}(wire, {arguments})
    operator fun provideDelegate(owner: Any?, property: KProperty<*>): {receiver} {{
        val named = if (documentation.id == null) copy(wire.documented(id = property.name)) else this
        if (owner is Group) owner.add(named)
        return named
    }}
    operator fun getValue(owner: Any?, property: KProperty<*>) = this
}}
''')
            contexts = (["A"] if secured else []) + types
            context_type = f'context({", ".join(f"Raise<{t}>" for t in contexts)}) ' if contexts else ""
            handler_args = "P, I" if secured else "I"
            server_params = params[:1] + ["P"] + params[1:] if secured else params
            input_receiver = f'{name}<{", ".join("InputPresent" if p == "S" else p for p in params)}>'
            input_params = [p for p in params if p != "S"]
            input_server_params = [p for p in server_params if p != "S"]
            auth_arg = "authentication: Authentication<C, P, A>,\n    " if secured else ""
            route_call = "wire.route(authentication) { principal, message ->\n        val auth = this" if secured else "Route(this) { request ->\n        wire.match(request)?.let { message -> wire.answer(request.accept) {"
            route_end = "" if secured else "        } }\n"
            invoke_args = (["auth"] if secured else []) + [t.lower() for t in types] + (["principal"] if secured else []) + ["receive(message)"]
            body = f'''val value = handler({", ".join(invoke_args)})
message.finishMultipart?.invoke()
output.encode(value, accept)'''
            for t, n in reversed(list(zip(types, names))):
                body = f'''recover({{
    val {t.lower()} = this
{indent(body, 4)}
}}) {{ error: {t} -> {n}.encode(error, accept) }}'''
            result.append(f'''private fun <{", ".join(server_params)}> {receiver}.directServer(
    {auth_arg}handler: suspend {context_type}({handler_args}) -> O,
): Route {{
    val receive = {doc_target}.input.receiver()
    val route = {route_call}
        val accept = message.headers.all("Accept")
{indent(body, 8)}
{route_end}\
    }}
    return Route(this, handle = route.handle)
}}

fun <{", ".join(input_server_params)}> {input_receiver}.server(
    {auth_arg}handler: suspend {context_type}({handler_args}) -> O,
): Route = directServer({"authentication, " if secured else ""}handler)
''')
            call_types = [f"Raise<{t}>" for t in contexts] + ["I"]
            call_names = [t.lower() for t in contexts] + ["input"]
            exchange = "wire.exchange(http, input)" if secured else "http.exchange(wire.encode(input))"
            stepup = '''if (response.status == Status.Unauthorized) StepUp.asked(response.headers)?.let {
    response.body.discard()
    throw StepUpRequired(it)
}
''' if secured else ""
            decode = stepup + "\n".join(f"{n}.decoder(response.status)?.let {{ {t.lower()}.raise(it(response)) }}" for t, n in codecs)
            result.append(f'''private fun <{generic}> {receiver}.directCall(http: HttpClient): suspend {context_type}(I) -> O {{
    {doc_target}.requireWhole()
    val call: suspend ({", ".join(call_types)}) -> O = {{ {", ".join(call_names)} ->
        {exchange} {{ response ->
{indent(decode, 12)}
            output.decode(response)
        }}
    }}
    return call
}}

fun <{", ".join(input_params)}> {input_receiver}.client(http: HttpClient): suspend {context_type}(I) -> O = directCall(http)
''')
            unit_receiver = f'{name}<{", ".join("Unit" if p == "I" else "InputAbsent" if p == "S" else p for p in params)}>'
            unit_params = [p for p in params if p not in ["S", "I"]]
            unit_server_params = [p for p in server_params if p not in ["S", "I"]]
            passed = "authentication, " if secured else ""
            unit_handler_args = "P" if secured else ""
            lambda_args = "principal, _: Unit" if secured else "_: Unit"
            invocation = "handler(principal)" if secured else "handler()"
            result.append(f'''@JvmName("server{name}WithoutInput")
fun <{", ".join(unit_server_params)}> {unit_receiver}.server(
    {auth_arg}handler: suspend {context_type}({unit_handler_args}) -> O,
): Route = directServer({passed}handler = {{ {lambda_args} -> {invocation} }})

@JvmName("client{name}WithoutInput")
fun <{", ".join(unit_params)}> {unit_receiver}.client(http: HttpClient): suspend {context_type}() -> O {{
    val call = directCall(http)
    return {{ call(Unit) }}
}}
''')
    return "\n".join(result)


def indent(text, spaces):
    return "\n".join(" " * spaces + line for line in text.splitlines())


def finishers(max_errors=9):
    result = ["package http.direct\n\nimport http.*\nimport kotlin.jvm.JvmName\n"]
    for secured in [False, True]:
        for size in range(max_errors + 1):
            types, names, params, name = shape(size, secured)
            start = "Request<C, S, I, A>" if secured else "PublicRequest<S, I>"
            descriptor = "ErrorOne<X>"
            for t in types[1:]:
                descriptor = f"ErrorMore<{descriptor}, {t}>"
            receiver = start if size == 0 else (f"Builder<C, S, I, A, {descriptor}>" if secured else f"PublicBuilder<S, I, {descriptor}>")
            request = "this" if size == 0 else "request"
            access = "val a = r.access\n    " if secured else ""
            access_output = "a.errors" if secured else "Never"
            codecs = (["a.errors"] if secured else []) + names
            values = "\n    ".join(f"val {n} = description.{('previous.' * (size - i - 1))}output" for i, n in enumerate(names))
            wire = "Secured(a.security, a.scopes, endpoint)" if secured else "endpoint"
            args = ", ".join([wire] + codecs + ["output"])
            suffix = name + "Finish"
            result.append(f'''@JvmName("{suffix}")
fun <{", ".join(params)}> {receiver}.returns(output: Output<O>): {name}<{", ".join(params)}> {{
    val r = {request}
    {access}{values}
    val failures = DirectFailures({access_output}, [{", ".join(codecs)}])
    val endpoint = endpoint(r.method, r.path, r.input, Encoded(output), failures, r.id)
    return {name}({args})
}}

@JvmName("{suffix}Status")
inline fun <{", ".join(params[:-1])}, reified O : Status> {receiver}.returns(status: O) = returns(case(status))
''')
    return "\n".join(result)


def layouts(max_errors=9):
    result = ["package http.checker\n", f"internal const val directErrorCapacity = {max_errors}\n",
              "internal data class DirectLayout(val secured: Boolean, val errors: List<Int>)\n",
              "internal val directLayouts = mapOf("]
    for secured in [False, True]:
        for size in range(max_errors + 1):
            types, _, params, name = shape(size, secured)
            errors = (["A"] if secured else []) + types
            indexes = ", ".join(str(params.index(t)) for t in errors)
            result.append(f'    "http.{name}" to DirectLayout({str(secured).lower()}, [{indexes}]),')
    return "\n".join(result + [")\n"])

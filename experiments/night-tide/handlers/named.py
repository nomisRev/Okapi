"""Alternative representation for the exact Status.NotFound spelling. Disposable sources only."""
import re


def catalogue(root):
    src = root / "http/src"
    file = src / "Status.kt"
    source = file.read_text()
    start = source.index("        // 1xx")
    end = source.index("\n    }\n}", start)
    names = re.findall(r"val (\w+): Status = Status\((\d+)\)", source[start:end])
    assert len(names) == source[start:end].count("val ") and ("NotFound", "404") in names
    body = """        operator fun invoke(code: Int): Status = when (code) {
""" + "".join(f"            {code} -> {name}\n" for name, code in names) + """            else -> Other(code)
        }
    }

    private class Other(code: Int) : Status(code)
"""
    body += "    sealed class Named<S : Named<S>> protected constructor(code: Int) : Status(code)\n"
    body += "".join(f"    object {name} : Named<{name}>({code})\n" for name, code in names)
    source = source[:start] + body.rstrip() + source[end + len("\n    }"):]
    source = source.replace("@JvmInline\nvalue class Status(val code: Int) {", """sealed class Status private constructor(val code: Int) {
    final override fun equals(other: Any?) = other is Status && code == other.code
    final override fun hashCode() = code
""")
    source = re.sub(r" \* It is an .+?at run time:.*", " * Status equality uses the numeric code.", source)
    file.write_text(source)
    # Keep the existing Unit-specific checks explicit. A mutable local otherwise infers the
    # singleton Unauthorized and can no longer be assigned NotFound or Conflict.
    for name in ("ForwardTest", "HandlerTest"):
        file = root / "night/test" / (name + ".kt")
        source = file.read_text().replace("var status = Status.Unauthorized", "var status: Status = Status.Unauthorized")
        file.write_text(re.sub(r"\.errors\((Status\.\w+)\)", r".errors(case(\1))", source))


def named(root):
    catalogue(root)
    src = root / "http/src"
    for name in ("SecuredDsl", "Dsl", "EndpointBuilder"):
        file = src / (name + ".kt")
        source = file.read_text()
        # The generic overload retains the singleton type. Widened Status still uses case(status).
        pos = source.index("    fun errors(status: Status)")
        file.write_text(source[:pos] + """    fun <S : Status.Named<S>> errors(status: S) = errors(case(status, constant(status)))
""" + source[pos:])

    # The split builder accepts two Outputs. Named statuses need their own overload.
    with (src / "Split.kt").open("a") as out:
        out.write("""
fun <C, I, A, S : Status.Named<S>, E : Status.Named<E>>
    RequestStep<*, I, Authenticated<C, A>>.errors(shared: S, local: E) =
        errors(case(shared, constant(shared)), case(local, constant(local)))
""")

"""Open Status, exact errors and role-aware handlers in a disposable build."""
from pathlib import Path
import re
import shutil


def configure_open(root):
    here = Path(__file__).resolve().parent / "status"
    file = root / "http/src/Status.kt"
    original = file.read_text()
    rest = original[original.index("\n}\n", original.index("value class Status(")) + 3:]
    file.write_text("package http\n\nimport kotlin.jvm.JvmInline\n" + rest)
    shutil.copy2(here / "Status.kt", root / "http/src/OpenStatus.kt")
    for name in ("ForwardTest", "HandlerTest"):
        file = root / "night/test" / (name + ".kt")
        source = file.read_text().replace("var status = Status.Unauthorized", "var status: Status = Status.Unauthorized")
        file.write_text(re.sub(r"\.errors\((Status\.\w+)\)", r".errors(case(\1))", source))
    server = root / "http-netty/src/Server.kt"
    original = "val status = HttpResponseStatus.valueOf(response.status.code)"
    assert original in server.read_text()
    server.write_text(server.read_text().replace(original, "val status = response.status.nettyStatus()"))
    shutil.copy2(here / "NettyStatus.kt", server.parent)
    src = root / "http/src"
    for name in ("SecuredDsl", "Dsl", "EndpointBuilder"):
        file = src / (name + ".kt")
        source, count = re.subn(r"    fun errors\(status: Status\).*",
                                "    inline fun <reified S : Status> errors(status: S) = errors(exact(status))",
                                file.read_text())
        assert count == 1
        file.write_text(source)
    with (src / "Output.kt").open("a") as out:
        out.write("""
// The compiler cannot constrain S to object declarations. Refuse widening at
// endpoint construction, and reject other instances of a custom class on write.
@PublishedApi
internal inline fun <reified S : Status> exact(status: S): Case<S> {
    require(S::class != Status::class && S::class == status::class) {
        "Use a status object for a typed error or case(status) for a numeric code."
    }
    return case(status).transform({ status }, { value ->
        require(value === status) { "Expected the declared status object for $status, received $value." }
    })
}
""")
    shutil.copy2(here / "Choices.kt", src)
    test = root / "night/test/StatusTest.kt"
    test.write_text(test.read_text().replace("call.attempt(key)", "attempt(Conflict) { call(key) }"))
    setup_choices(root)


def setup_choices(root):
    here = Path(__file__).resolve().parent / "status"
    shutil.copy2(here / "Stock.kt", root / "api/src")
    shutil.copy2(here / "ChoicesTest.kt", root / "night/test")
    processor = root / "http-ksp/src/ClientProcessor.kt"
    source = processor.read_text()
    old = '                "http.Endpoint" -> Member(name)'
    assert old in source
    processor.write_text(source.replace(old, old + """
                "http.Choices" -> {
                    val underlying = type.arguments.first().type!!.resolve()
                    when (underlying.declaration.qualifiedName?.asString()) {
                        "http.Endpoint" -> Member(name)
                        "http.AuthenticatedEndpoint" -> {
                            val key = underlying.arguments.first().type!!.resolve().render()
                            Member(name, Credential(key, "$name.base.security"))
                        }
                        else -> null
                    }
                }"""))

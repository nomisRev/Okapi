package http.ksp

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*
import com.google.devtools.ksp.validate

/** Bound clients are derived from Group values; no annotation describes an endpoint. */
class ClientProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        ClientProcessor(environment.codeGenerator, environment.logger)
}

private class ClientProcessor(private val generator: CodeGenerator, private val logger: KSPLogger) : SymbolProcessor {
    private val written = HashSet<String>()
    private var waiting: List<KSClassDeclaration> = []
    private class UnresolvedMember : RuntimeException()
    private lateinit var resolver: Resolver

    private data class Call(
        val type: String, val input: String?, val output: String, val errors: List<String>,
        val credential: String?, val given: String?, val streamed: Boolean,
    )
    private data class Member(val name: String, val call: Call? = null, val child: Model? = null)
    private data class Key(val type: String, val path: String)
    private data class Model(val declaration: KSClassDeclaration, val members: List<Member>, val keys: List<Key>) {
        val name = declaration.qualifiedName!!.asString().removePrefix(declaration.packageName.asString() + ".").replace('.', '_')
        val qualified get() = declaration.packageName.asString().let { if (it.isEmpty()) "" else "$it." } + name
        val secured get() = keys.isNotEmpty()
        val public: Boolean get() = members.any { it.call?.credential == null && it.call != null || it.child?.public == true }
        val visibility get() = if (generateSequence<KSDeclaration>(declaration) { it.parentDeclaration }.any { it.getVisibility() == Visibility.INTERNAL }) "internal " else ""
    }

    override fun process(resolver: Resolver): List<KSAnnotated> {
        this.resolver = resolver
        fun declarations(parent: KSDeclarationContainer): Sequence<KSClassDeclaration> = parent.declarations
            .filterIsInstance<KSClassDeclaration>().flatMap { sequenceOf(it) + declarations(it) }
        val pending = ArrayList<KSClassDeclaration>()
        val models = ArrayList<Model>()
        for (api in resolver.getAllFiles().flatMap { declarations(it) }) {
            if (!api.group() || !visible(api) || Modifier.ABSTRACT in api.modifiers && api.typeParameters.isNotEmpty()) continue
            if (api.qualifiedName!!.asString() in written) continue
            if (properties(api).any { it.isDelegated() && visible(it) && !it.validate() }) { pending += api; continue }
            val model = try { inspect(api, []) } catch (_: UnresolvedMember) { pending += api; null } ?: continue
            models += model
        }
        val collisions = models.groupBy { it.qualified }.filterValues { it.size > 1 }.keys
        for (model in models) {
            val api = model.declaration
            val names = buildList {
                add(model.qualified + "Client")
                add(model.qualified + "Calls")
                if (model.secured) add(model.qualified + "PublicClient")
            }
            if (model.qualified in collisions || names.any { resolver.getClassDeclarationByName(resolver.getKSNameFromString(it)) != null }) {
                logger.error("A generated client name for ${api.qualifiedName!!.asString()} is already declared. Rename the conflicting declaration.", api)
                continue
            }
            val sources: Set<KSFile> = buildSet {
                fun collect(m: Model) {
                    m.declaration.containingFile?.let(::add)
                    m.declaration.getAllSuperTypes().mapNotNullTo(this) { it.declaration.containingFile }
                    m.members.mapNotNull { it.child }.forEach(::collect)
                }
                collect(model)
            }
            generator.createNewFile(Dependencies(false, *sources.toTypedArray()), api.packageName.asString(), model.name + "Client")
                .bufferedWriter().use { it.write(generate(model)) }
            written += api.qualifiedName!!.asString()
        }
        waiting = pending
        return pending
    }

    override fun finish() {
        for (api in waiting) logger.warn("Client generation deferred: a type in ${api.qualifiedName!!.asString()} did not resolve.", api)
    }

    private fun KSClassDeclaration.group(): Boolean = getAllSuperTypes().any { it.declaration.qualifiedName?.asString() == "http.Group" }
    private fun visible(declaration: KSDeclaration): Boolean = generateSequence(declaration) { it.parentDeclaration }.all {
        it.getVisibility() in [Visibility.PUBLIC, Visibility.INTERNAL]
    }
    private fun quoted(name: String) = "`$name`"
    private fun qualified(name: String) = name.split('.').joinToString(".", transform = ::quoted)

    private fun expand(type: KSType): KSType {
        val alias = type.declaration as? KSTypeAlias ?: return type
        val substitutions = alias.typeParameters.zip(type.arguments).toMap()
        fun replace(t: KSType): KSType {
            substitutions[t.declaration]?.type?.resolve()?.let { return if (t.isMarkedNullable) it.makeNullable() else it }
            return t.replace(t.arguments.map { arg ->
                if (arg.variance == Variance.STAR) arg else resolver.getTypeArgument(
                    resolver.createKSTypeReferenceFromKSType(replace(arg.type!!.resolve())), arg.variance,
                )
            })
        }
        val expanded = expand(replace(alias.type.resolve()))
        return if (type.isMarkedNullable) expanded.makeNullable() else expanded
    }

    private fun KSType.render(): String {
        val type = expand(this)
        val args = if (type.arguments.isEmpty()) "" else type.arguments.joinToString(", ", "<", ">") { arg ->
            if (arg.variance == Variance.STAR) "*"
            else [arg.variance.label, arg.type!!.resolve().render()].filter { it.isNotEmpty() }.joinToString(" ")
        }
        if (type.isError) throw UnresolvedMember()
        val name = type.declaration.qualifiedName?.asString() ?: throw UnresolvedMember()
        return qualified(name) + args + if (type.isMarkedNullable) "?" else ""
    }

    // KSP's substituted fake overrides can lose the delegated flag. Read it from
    // the source declaration, then substitute that declaration with asMemberOf.
    private fun properties(api: KSClassDeclaration): List<KSPropertyDeclaration> {
        val declarations = (sequenceOf(api) + api.getAllSuperTypes().mapNotNull { it.declaration as? KSClassDeclaration })
            .flatMap { it.getDeclaredProperties() }.toList()
        return api.getAllProperties().map { property ->
            declarations.firstOrNull { it.simpleName == property.simpleName } ?: property
        }.toList()
    }

    private fun inspect(api: KSClassDeclaration, ancestors: Set<String>): Model? {
        val id = api.qualifiedName!!.asString()
        if (id in ancestors) { logger.error("Recursive client group $id", api); return null }
        if (api.typeParameters.isNotEmpty()) { logger.error("A bound client needs a concrete group without type parameters.", api); return null }
        val members = ArrayList<Member>()
        val keys = ArrayList<Key>()
        for (property in properties(api)) {
            if (!visible(property) || property.getVisibility() == Visibility.INTERNAL && api.getVisibility() == Visibility.PUBLIC) continue
            // Group inventories consist of delegated values. Helpers and ordinary properties are not operations.
            if (!property.isDelegated()) continue
            val type = expand(if (property.parentDeclaration == api) property.type.resolve() else property.asMemberOf(api.asStarProjectedType()))
            if (type.isError) { logger.error("Client member ${property.simpleName.asString()} has an unresolved type.", property); return null }
            val name = property.simpleName.asString()
            val declaration = type.declaration as? KSClassDeclaration ?: continue
            if (declaration.group()) {
                if (!visible(declaration)) { logger.error("A client cannot expose an inaccessible group.", property); return null }
                val child = inspect(declaration, ancestors + id) ?: return null
                members += Member(name, child = child)
                keys += child.keys.map { it.copy(path = "${quoted(name)}.${it.path}") }
            } else {
                val kind = declaration.qualifiedName?.asString().orEmpty()
                if (!Regex("http\\.(Secured)?Endpoint[0-9]+").matches(kind) && kind != "http.GivenValue" &&
                    declaration.getAllSuperTypes().none { it.declaration.qualifiedName?.asString() == "http.Operation" }) continue
                val call = call(type, property) ?: return null
                members += Member(name, call)
                call.credential?.let { keys += Key(it, "${quoted(name)}.security") }
            }
        }
        if (keys.map { it.type }.distinct().size > 1) {
            logger.error("This group needs several credential types. Split it into separately bound groups.", api)
            return null
        }
        return Model(api, members, keys)
    }

    private fun call(type: KSType, property: KSPropertyDeclaration): Call? {
        val given = type.declaration.qualifiedName?.asString() == "http.GivenValue"
        if (type.isMarkedNullable || type.arguments.any { it.type == null }) {
            logger.error("A bound client needs concrete endpoint arguments without star projections.", property)
            return null
        }
        val endpoint = if (given) expand(type.arguments[4].type!!.resolve()) else type
        val name = endpoint.declaration.qualifiedName?.asString().orEmpty()
        val family = Regex("http\\.(Secured)?Endpoint([0-9]+)").matchEntire(name)
        if (family == null) {
            logger.error("Client member ${property.simpleName.asString()} needs a finished Endpoint builder value or a nested Group.", property)
            return null
        }
        val secured = family.groupValues[1].isNotEmpty()
        // The core family supplies the arity. KSP imposes no separate maximum.
        val count = family.groupValues[2].toInt()
        val args = endpoint.arguments.map { it.type?.resolve()?.let(::expand) }
        if (endpoint.isMarkedNullable || args.any { it == null } || args.size != count + if (secured) 5 else 3) {
            logger.error("A bound client needs concrete endpoint arguments without star projections.", property)
            return null
        }
        val concrete = args.filterNotNull()
        val marker = concrete[if (secured) 1 else 0].declaration.qualifiedName?.asString()
        if (marker !in ["http.InputAbsent", "http.InputPresent"]) {
            logger.error("A bound client needs InputAbsent or InputPresent to determine its call signature.", property)
            return null
        }
        val input = if (marker == "http.InputAbsent") null else concrete[if (secured) 2 else 1].render()
        val errors = concrete.subList(if (secured) 3 else 2, concrete.lastIndex).map { it.render() }
        return Call(type.render(), input, concrete.last().render(), errors,
            if (secured) concrete.first().render() else null,
            if (given) type.arguments[0].type!!.resolve().render() else null, concrete.last().hasStream())
    }

    private fun KSType.hasStream(depth: Int = 0): Boolean =
        declaration.qualifiedName?.asString() == "kotlinx.coroutines.flow.Flow" ||
            (depth < 16 && arguments.any { it.type?.resolve()?.let(::expand)?.hasStream(depth + 1) == true })

    private fun generate(model: Model): String = buildString {
        val api = qualified(model.declaration.qualifiedName!!.asString())
        val name = model.name
        val visibility = model.visibility
        val key = model.keys.firstOrNull()
        fun privateName(base: String): String = generateSequence(base) { "_$it" }.first { candidate -> model.members.none { it.name == candidate } }
        val securityField = privateName("_clientSecurity")
        val transportField = privateName("_clientTransport")
        val apiField = privateName("_clientApi")
        val originalField = privateName("_clientOriginal")
        if (model.declaration.packageName.asString().isNotEmpty()) appendLine("package ${qualified(model.declaration.packageName.asString())}")
        appendLine("import http.client")
        appendLine("import http.exchange")
        appendLine("import http.invoke")
        appendLine("import http.streaming")
        appendLine("import http.call")
        appendLine()
        appendLine("// Generated from Group values. Response ownership stays with the library exchange.")
        // A separate holder lets both client views use the same operation types. Exact property spelling avoids case-folding collisions.
        appendLine("${visibility}class ${name}Calls private constructor() {")
        for (member in model.members) member.call?.let { call ->
            appendLine("    class ${quoted(member.name + "Call")} internal constructor(private val endpoint: ${call.type}, private val transport: http.HttpClient) {")
            val parameters = buildList {
                call.input?.let { add("input: $it") }
                call.given?.let { add("given: suspend () -> $it") }
            }
            val context = call.errors
            fun contexts() {
                if (context.isNotEmpty()) appendLine("        context(${context.mapIndexed { i, t -> "error$i: arrow.core.raise.Raise<$t>" }.joinToString(", ")})")
            }
            val invocation = if (call.given == null) "context(transport) { endpoint(${if (call.input == null) "" else "input"}) }"
                else "endpoint.client(transport, given)(${if (call.input == null) "" else "input"})"
            if (!call.streamed) {
                contexts()
                appendLine("        suspend operator fun invoke(${parameters.joinToString(", ")}): ${call.output} = $invocation")
            }
            contexts()
            appendLine("        suspend operator fun <R> invoke(${(parameters + "block: suspend (${call.output}) -> R").joinToString(", ")}): R =")
            appendLine("            endpoint.streaming(transport${if (call.given == null) "" else ", given"}).call(${if (call.input == null) "" else "input, "}block)")
            val response = "http.ScopedResponse${call.errors.size}<${(call.errors + call.output).joinToString(", ")}>"
            appendLine("        suspend fun <R> exchange(${(parameters + "block: suspend ($response) -> R").joinToString(", ")}): R =")
            appendLine("            endpoint.exchange(${(["transport"] + listOfNotNull(if (call.input == null) null else "input", if (call.given == null) null else "given") + "block").joinToString(", ")})")
            appendLine("    }")
        }
        appendLine("}")
        fun security() {
            if (key == null) return
            appendLine("    private val $securityField = api.${key.path}.also { first ->")
            for (other in model.keys.drop(1)) appendLine("        require(api.${other.path} === first) { \"A generated client needs one shared security declaration. Bind separate groups for different schemes.\" }")
            appendLine("    }")
        }
        fun fields(public: Boolean) {
            for (member in model.members) {
                val call = member.call
                val child = member.child
                if (public && (call?.credential != null || child?.public == false)) continue
                val field = quoted(member.name)
                val value = when {
                    call != null -> "${name}Calls.${quoted(member.name + "Call")}(api.$field, ${if (call.credential == null) "transport" else transportField})"
                    child != null -> "${qualified(child.qualified + if (public && child.secured) "PublicClient" else "Client")}(api.$field, transport${if (!public && child.secured) ", credential" else ""})"
                    else -> error("Missing member")
                }
                appendLine("    val $field = $value")
            }
        }
        if (key != null) {
            appendLine("${visibility}class ${name}PublicClient internal constructor(api: $api, transport: http.HttpClient) {")
            appendLine("    private val $apiField = api")
            appendLine("    private val $originalField = transport")
            security()
            fields(true)
            appendLine("    fun with(credential: ${key.type}): ${name}Client = with { credential }")
            appendLine("    fun with(credential: suspend () -> ${key.type}): ${name}Client = ${name}Client($apiField, $originalField, credential)")
            appendLine("}")
        }
        appendLine("${visibility}class ${name}Client internal constructor(api: $api, transport: http.HttpClient${if (key == null) "" else ", credential: suspend () -> ${key.type}"}) {")
        security()
        if (key != null) appendLine("    private val $transportField = transport.with($securityField, credential)")
        fields(false)
        appendLine("}")
        val entry = name + if (key == null) "Client" else "PublicClient"
        appendLine("${visibility}fun $api.client(http: http.HttpClient): $entry = $entry(this, http)")
    }
}

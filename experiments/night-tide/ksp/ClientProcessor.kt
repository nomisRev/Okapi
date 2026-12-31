package http.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*

class ClientProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        ClientProcessor(environment.codeGenerator, environment.logger)
}

private data class Credential(val type: String, val path: String)
private data class Member(
    val name: String,
    val credential: Credential? = null,
    val nested: String? = null,
    val raw: Boolean = false,
    val public: Boolean = credential == null,
)

private fun KSType.render(): String {
    val args = if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { arg ->
        if (arg.variance == Variance.STAR) "*"
        else listOf(arg.variance.label, arg.type!!.resolve().render()).filter { it.isNotEmpty() }.joinToString(" ")
    }
    return declaration.qualifiedName!!.asString() + args + if (isMarkedNullable) "?" else ""
}

private fun KSClassDeclaration.group() =
    getAllSuperTypes().any { it.declaration.qualifiedName?.asString() == "http.Group" }

private class ClientProcessor(
    private val generator: CodeGenerator,
    private val logger: KSPLogger,
) : SymbolProcessor {
    private val written = mutableSetOf<String>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val declarations = resolver.getAllFiles().flatMap { it.declarations }.filterIsInstance<KSClassDeclaration>()
        for (api in declarations) {
            if (api.getVisibility() != Visibility.PUBLIC || Modifier.ABSTRACT in api.modifiers || !api.group()) continue
            if (!written.add(api.qualifiedName!!.asString())) continue
            val sources = mutableSetOf<KSFile>()
            val members = inspect(api, sources, emptySet())
            val credentials = members.mapNotNull { it.credential }
            if (credentials.map { it.type }.distinct().size > 1) {
                logger.error("This group needs several credential types. Split it into separately bound groups.", api)
                continue
            }
            val access = api.getAllSuperTypes().firstOrNull {
                it.declaration.qualifiedName?.asString() == "http.AuthenticatedGroup"
            }?.arguments?.singleOrNull()?.type?.resolve()?.render()
            val pkg = api.packageName.asString()
            val name = api.simpleName.asString()
            val source = generate(pkg, name, members, credentials.firstOrNull(), access)
            generator.createNewFile(Dependencies(false, *sources.toTypedArray()), pkg, name + "Client")
                .bufferedWriter().use { it.write(source) }
        }
        return []
    }

    private fun inspect(api: KSClassDeclaration, sources: MutableSet<KSFile>, ancestors: Set<String>): List<Member> {
        val id = api.qualifiedName!!.asString()
        if (id in ancestors) {
            logger.error("Recursive client group $id", api)
            return emptyList()
        }
        api.containingFile?.let(sources::add)
        api.getAllSuperTypes().mapNotNullTo(sources) { it.declaration.containingFile }
        return api.getAllProperties().filter { it.getVisibility() == Visibility.PUBLIC && it.isDelegated() }.mapNotNull { property ->
            val name = "`" + property.simpleName.asString() + "`"
            val type = property.type.resolve()
            val declaration = type.declaration as? KSClassDeclaration ?: return@mapNotNull null
            val kind = declaration.qualifiedName?.asString()
            when (kind) {
                "http.Endpoint" -> Member(name)
                "http.Secured", "http.AuthenticatedEndpoint", "http.SplitEndpoint" -> {
                    val credential = type.arguments.first().type!!.resolve().render()
                    Member(name, Credential(credential, "$name.security"), raw = kind == "http.Secured")
                }
                else -> if (declaration.group()) {
                    val children = inspect(declaration, sources, ancestors + id)
                    val key = children.firstNotNullOfOrNull { it.credential }
                    Member(name, key?.copy(path = "$name.${key.path}"), kind + "Client", public = children.any { it.public })
                } else null
            }
        }.toList()
    }

    private fun generate(
        pkg: String, name: String, members: List<Member>, key: Credential?, access: String?,
    ): String = buildString {
        if (pkg.isNotEmpty()) appendLine("package $pkg")
        appendLine("import http.client")
        appendLine("import http.at")
        appendLine("import http.clientSecurity")
        val client = name + "Client"
        val entry = if (key == null) client else name + "PublicClient"
        val exposed = members.filter { it.public }
        val parameter = if (access == null) "" else "<out A>"
        val mapper = if (access == null) "" else ", mapAccess: ($access) -> A"
        val identity = if (access == null) "" else ", { it }"
        if (key != null) {
            val type = key.type
            appendLine("@OptIn(http.GeneratedApi::class)")
            appendLine("class $entry internal constructor(private val api: `$name`, private val http: http.HttpClient) {")
            appendLine("    private val security = api.clientSecurity(api.${key.path})")
            for (field in exposed) appendLine("    val ${field.name} = api.${field.name}.client(http)")
            appendLine("    fun with(credential: $type) = with { credential }")
            appendLine("    fun with(credential: suspend () -> $type) =")
            appendLine("        $client(api, http.with(security, credential), credential$identity)")
            if (access != null) {
                appendLine("    fun <A> with(credential: suspend () -> $type$mapper) =")
                appendLine("        $client(api, http.with(security, credential), credential, mapAccess)")
            }
            appendLine("}")
        }
        val provider = if (key == null) "" else ", credential: suspend () -> ${key.type}"
        appendLine("@OptIn(http.GeneratedApi::class)")
        val constructor = if (key == null) "internal constructor" else "@http.GeneratedApi constructor"
        appendLine("class $client$parameter $constructor(api: `$name`, http: http.HttpClient$provider$mapper) {")
        for (field in members) {
            val path = "api.${field.name}"
            val value = when {
                field.credential == null -> "$path.client(http)"
                field.nested != null -> "${field.nested}($path, http, credential)"
                field.raw -> "$path.client(http, credential)"
                access != null -> "$path.client(http, mapAccess)"
                else -> "$path.client(http)"
            }
            appendLine("    val ${field.name} = $value")
        }
        appendLine("}")
        appendLine("fun `$name`.client(http: http.HttpClient) = $entry(this, http${if (key == null) identity else ""})")
        appendLine("context(transport: http.HttpClient)")
        appendLine("fun `$name`.client(origin: http.Origin) = client(transport.at(origin))")
    }
}

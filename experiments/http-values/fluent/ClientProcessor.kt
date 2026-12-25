package http.ksp

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*

class ClientProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        ClientProcessor(environment.codeGenerator)
}

private class ClientProcessor(private val generator: CodeGenerator) : SymbolProcessor {
    private val written = mutableSetOf<String>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val declarations = resolver.getAllFiles().flatMap { it.declarations }.filterIsInstance<KSClassDeclaration>()
        for (api in declarations) {
            if (api.getVisibility() != Visibility.PUBLIC) continue
            val base = api.superTypes.map { it.resolve() }.firstOrNull {
                val type = it.declaration.qualifiedName?.asString()
                type == "http.Group" || type == "http.AuthenticatedGroup"
            } ?: continue
            val access = base.arguments.singleOrNull()?.type?.resolve()?.declaration?.qualifiedName?.asString()
            if (!written.add(api.qualifiedName!!.asString())) continue
            val pkg = api.packageName.asString()
            val name = api.simpleName.asString()
            val client = name + "Client"
            val operations = api.getDeclaredProperties().filter { it.getVisibility() == Visibility.PUBLIC && it.isDelegated() }
                .map { it.simpleName.asString() }.toList()
            generator.createNewFile(Dependencies(false, api.containingFile!!), pkg, client).bufferedWriter().use { out ->
                if (pkg.isNotEmpty()) out.appendLine("package $pkg")
                out.appendLine("import http.client")
                out.appendLine("import http.bindSecured as client")
                if (access != null) out.appendLine("import http.bindSession")
                out.appendLine("@OptIn(http.GeneratedApi::class)")
                out.appendLine("class $client internal constructor(api: `$name`, http: http.HttpClient) {")
                for (op in operations) {
                    out.appendLine("    val `$op` = api.`$op`.client(http)")
                }
                out.appendLine("}")
                out.appendLine("fun `$name`.client(http: http.HttpClient) = $client(this, http)")
                if (access != null) {
                    val session = name + "Session"
                    out.appendLine("@OptIn(http.GeneratedApi::class)")
                    out.appendLine("class $session internal constructor(client: $client, denied: ($access) -> Nothing) {")
                    for (op in operations) out.appendLine("    val `$op` = client.`$op`.bindSession(denied)")
                    out.appendLine("}")
                    out.appendLine("suspend fun <R> $client.session(onAccess: suspend ($access) -> R, use: suspend ($session) -> R): R =")
                    out.appendLine("    arrow.core.raise.recover({ use($session(this@session) { raise(it) }) }) { e: $access -> onAccess(e) }")
                }
            }
        }
        return []
    }
}

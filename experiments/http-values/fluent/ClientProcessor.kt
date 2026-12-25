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
            if (api.superTypes.none { it.resolve().declaration.qualifiedName?.asString() == "http.Group" }) continue
            if (!written.add(api.qualifiedName!!.asString())) continue
            val pkg = api.packageName.asString()
            val name = api.simpleName.asString()
            val client = name + "Client"
            generator.createNewFile(Dependencies(false, api.containingFile!!), pkg, client).bufferedWriter().use { out ->
                if (pkg.isNotEmpty()) out.appendLine("package $pkg")
                out.appendLine("import http.client")
                out.appendLine("import http.bindSecured as client")
                out.appendLine("@OptIn(http.GeneratedApi::class)")
                out.appendLine("class $client internal constructor(api: `$name`, http: http.HttpClient) {")
                for (property in api.getDeclaredProperties()) {
                    if (property.getVisibility() != Visibility.PUBLIC || !property.isDelegated()) continue
                    val op = property.simpleName.asString()
                    out.appendLine("    val `$op` = api.`$op`.client(http)")
                }
                out.appendLine("}")
                out.appendLine("fun `$name`.client(http: http.HttpClient) = $client(this, http)")
            }
        }
        return []
    }
}

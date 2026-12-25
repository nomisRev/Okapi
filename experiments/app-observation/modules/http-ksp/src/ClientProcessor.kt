package http.ksp

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*

class ClientProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        ClientProcessor(environment.codeGenerator, environment.logger)
}

private class ClientProcessor(private val generator: CodeGenerator, private val logger: KSPLogger) : SymbolProcessor {
    private val written = mutableSetOf<String>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val objects = resolver.getAllFiles().flatMap { it.declarations }.filterIsInstance<KSClassDeclaration>()
        for (api in objects) {
            if (api.classKind != ClassKind.OBJECT || api.getVisibility() == Visibility.PRIVATE) continue
            if (api.superTypes.none { it.resolve().declaration.qualifiedName?.asString() == "http.HttpApi" }) continue
            if (!written.add(api.qualifiedName!!.asString())) continue
            // Kotlin resolves the overload. KSP can report an error type for a perfectly valid GET(...).
            val operations = api.getDeclaredProperties().filter { it.getVisibility() == Visibility.PUBLIC }.toList()
            if (operations.isEmpty() || operations.any { it.isMutable }) {
                logger.error("An HttpApi needs public val endpoints. Keep helpers private.", api)
                continue
            }
            val pkg = api.packageName.asString()
            val name = api.simpleName.asString()
            val client = name + "Client"
            val visibility = if (api.getVisibility() == Visibility.INTERNAL) "internal " else ""
            generator.createNewFile(Dependencies(false, api.containingFile!!), pkg, client).bufferedWriter().use { out ->
                if (pkg.isNotEmpty()) out.appendLine("package $pkg")
                out.appendLine("import http.client as bind")
                out.appendLine("import http.at")
                out.appendLine("import http.bindSecured as bind")
                out.appendLine("@OptIn(http.GeneratedApi::class)")
                out.appendLine("${visibility}class $client internal constructor(transport: http.HttpClient) {")
                for (property in operations) {
                    val op = property.simpleName.asString()
                    out.appendLine("    val `$op` = `$name`.`$op`.bind(transport)")
                }
                out.appendLine("}")
                out.appendLine("${visibility}fun `$name`.client(http: http.HttpClient) = $client(http)")
                out.appendLine("context(transport: http.HttpClient)")
                out.appendLine("${visibility}fun `$name`.at(origin: http.Origin) = $client(transport.at(origin))")
            }
        }
        return []
    }
}

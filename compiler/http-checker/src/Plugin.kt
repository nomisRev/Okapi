package http.checker

import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactory1
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactory2
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.SourceElementPositioningStrategies
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.rendering.CommonRenderers
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrarAdapter
import org.jetbrains.kotlin.psi.KtElement

// A compiler plugin that only checks: it adds errors, and changes nothing in what is compiled.

private const val PLUGIN_ID = "typed-http"

class HttpCompilerPlugin : CompilerPluginRegistrar() {
    override val pluginId: String get() = PLUGIN_ID
    override val supportsK2: Boolean get() = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        FirExtensionRegistrarAdapter.registerExtension(Checkers())
    }
}

/** The plugin has no options. This gives it the id that a build tool names it by. */
class HttpCommandLine : CommandLineProcessor {
    override val pluginId: String get() = PLUGIN_ID
    override val pluginOptions: Collection<AbstractCliOption> get() = []
}

private class Checkers : FirExtensionRegistrar() {
    override fun ExtensionRegistrarContext.configurePlugin() {
        +::CaptureChecks
        +::BodilessChecks
        +::StreamChecks
        +::DirectOverlapChecks
        registerDiagnosticContainers(CaptureErrors, ResponseErrors, StreamErrors, DirectAmbiguity)
    }
}

/**
 * The element type is Kotlin's own `KtElement`: the compiler that build tools run has IntelliJ's `PsiElement`
 * in a relocated package, and a direct reference to it fails to load.
 */
internal object CaptureErrors : KtDiagnosticsContainer() {
    val CAPTURE_NOT_USED = error1("CAPTURE_NOT_USED")
    val CAPTURE_USED_TWICE = error1("CAPTURE_USED_TWICE")
    val CAPTURE_UNDER_ANOTHER_NAME = error2("CAPTURE_UNDER_ANOTHER_NAME")
    val PROPERTY_FROM_ANOTHER_CAPTURE = error2("PROPERTY_FROM_ANOTHER_CAPTURE")

    private fun error1(name: String) = KtDiagnosticFactory1<String>(
        name, Severity.ERROR, SourceElementPositioningStrategies.DEFAULT, KtElement::class, getRendererFactory(),
    )

    private fun error2(name: String) = KtDiagnosticFactory2<String, String>(
        name, Severity.ERROR, SourceElementPositioningStrategies.DEFAULT, KtElement::class, getRendererFactory(),
    )

    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Messages
}

private object Messages : BaseDiagnosticRendererFactory() {
    override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("Typed HTTP") {
        it.put(
            CaptureErrors.CAPTURE_NOT_USED,
            "The capture ''{0}'' is not used. The input of an endpoint has every capture of its path.",
            CommonRenderers.STRING,
        )
        it.put(
            CaptureErrors.CAPTURE_USED_TWICE,
            "The capture ''{0}'' is used more than once. A capture fills one place of the input.",
            CommonRenderers.STRING,
        )
        it.put(
            CaptureErrors.CAPTURE_UNDER_ANOTHER_NAME,
            "This parameter is named ''{0}'', but it takes the capture ''{1}''. A block takes the captures in the order of the path.",
            CommonRenderers.STRING,
            CommonRenderers.STRING,
        )
        it.put(
            CaptureErrors.PROPERTY_FROM_ANOTHER_CAPTURE,
            "The property ''{0}'' is filled from the capture ''{1}''. In a record, a capture has the name of its property.",
            CommonRenderers.STRING,
            CommonRenderers.STRING,
        )
    }
}

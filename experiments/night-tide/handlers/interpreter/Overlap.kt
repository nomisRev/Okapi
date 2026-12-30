package http.checker

import org.jetbrains.kotlin.diagnostics.*
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.rendering.CommonRenderers
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.expression.ExpressionCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirFunctionCallChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.references.toResolvedCallableSymbol
import org.jetbrains.kotlin.fir.resolve.fullyExpandedType
import org.jetbrains.kotlin.fir.symbols.impl.FirFunctionSymbol
import org.jetbrains.kotlin.fir.types.*
import org.jetbrains.kotlin.psi.KtElement

internal class DirectOverlapChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = [DirectOverlap]
    }
}

private data class Alternative(val position: String, val type: ConeKotlinType) {
    fun describe() = "$position (${type.renderReadable()})"
}

private object DirectOverlap : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        // Inspect substituted results, including user factories, not just DSL finishers.
        var errors = alternatives(expression.resolvedType, context.session)
        if (errors.isEmpty()) {
            val id = (expression.calleeReference.toResolvedCallableSymbol() as? FirFunctionSymbol<*>)?.callableId ?: return
            if (id.packageName.asString() != "http" || id.callableName.asString() !in ["server", "client"]) return
            errors = alternatives(expression.extensionReceiver?.resolvedType ?: return, context.session)
        }
        for ([i, first] in errors.withIndex()) {
            for (second in errors.drop(i + 1)) {
                val a = first.type
                val b = second.type
                if (a.isSubtypeOf(b, context.session) || b.isSubtypeOf(a, context.session) ||
                    (a.isMarkedNullable && b.isMarkedNullable)) {
                    reporter.reportOn(expression.source, DirectAmbiguity.ERRORS_OVERLAP, first.describe(), second.describe())
                    return
                }
            }
        }
    }

    private fun alternatives(result: ConeKotlinType, session: FirSession): List<Alternative> = buildList {
        val root = result.fullyExpandedType(session)
        // Only these owned layouts have independent error slots. Never peel a payload's generics.
        val layout = directLayouts[root.classId?.asSingleFqName()?.asString()] ?: return@buildList
        for ([i, index] in layout.errors.withIndex()) {
            val type = root.typeArguments.getOrNull(index)?.type?.fullyExpandedType(session) ?: continue
            if (type.isNothing) continue
            val position = if (layout.secured && i == 0) "authentication error" else "business error #${if (layout.secured) i else i + 1}"
            add(Alternative(position, type))
        }
    }
}

internal object DirectAmbiguity : KtDiagnosticsContainer() {
    val ERRORS_OVERLAP = KtDiagnosticFactory2<String, String>(
        "DIRECT_ERRORS_OVERLAP", Severity.ERROR, SourceElementPositioningStrategies.DEFAULT,
        KtElement::class, getRendererFactory(),
    )
    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Messages

    private object Messages : BaseDiagnosticRendererFactory() {
        override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("Direct HTTP alternatives") {
            it.put(DirectAmbiguity.ERRORS_OVERLAP,
                "Overlapping error types: {0} and {1} can share a Raise. Use distinct status objects or distinct domain error types.",
                CommonRenderers.STRING, CommonRenderers.STRING)
        }
    }
}

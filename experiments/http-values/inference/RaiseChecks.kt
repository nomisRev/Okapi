package http.checker

import org.jetbrains.kotlin.KtRealSourceElementKind
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactory0
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.SourceElementPositioningStrategies
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.expression.ExpressionCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirFunctionCallChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.references.toResolvedCallableSymbol
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.fir.types.resolvedType
import org.jetbrains.kotlin.fir.types.type
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtElement

internal class RaiseChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = [BroadEither]
    }
}

// Deliberately only a warning. A resolved type does not establish intent.
private object BroadEither : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        val callee = expression.calleeReference.toResolvedCallableSymbol()?.callableId ?: return
        if (callee.callableName.asString() != "either") return
        if (callee.packageName.asString() !in setOf("arrow.core.raise", "arrow.core.raise.context")) return
        if (expression.typeArguments.firstOrNull()?.source?.kind == KtRealSourceElementKind) return
        val error = expression.resolvedType.typeArguments.firstOrNull()?.type ?: return
        if (error.classId == StandardClassIds.Any) reporter.reportOn(expression.source, RaiseWarnings.BROAD_EITHER)
    }
}

internal object RaiseWarnings : KtDiagnosticsContainer() {
    val BROAD_EITHER = KtDiagnosticFactory0(
        "BROAD_EITHER", Severity.WARNING, SourceElementPositioningStrategies.DEFAULT,
        KtElement::class, getRendererFactory(),
    )

    override fun getRendererFactory(): BaseDiagnosticRendererFactory = RaiseMessages
}

private object RaiseMessages : BaseDiagnosticRendererFactory() {
    override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("Typed HTTP") {
        it.put(RaiseWarnings.BROAD_EITHER,
            "This either block handles Any and can intercept failures from outer Raise contexts. " +
                "Use a specific Either error type to handle one failure.")
    }
}

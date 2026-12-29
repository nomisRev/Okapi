package http.checker

import org.jetbrains.kotlin.diagnostics.*
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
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

internal class OverlapChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = [Overlap]
    }
}

// Inspect completed values. Peel only the alternatives owned by the experiment,
// never arbitrary type arguments of an application's output.
private object Overlap : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        val id = (expression.calleeReference.toResolvedCallableSymbol() as? FirFunctionSymbol<*>)?.callableId ?: return
        if (id.packageName.asString() != "http" || id.callableName.asString() != "returns") return
        val errors = alternatives(expression.resolvedType, context.session)
        for ([i, first] in errors.withIndex()) {
            for (second in errors.drop(i + 1)) {
                if (first.isSubtypeOf(second, context.session) || second.isSubtypeOf(first, context.session)) {
                    reporter.reportOn(expression.source, Ambiguity.ERRORS_OVERLAP)
                    return
                }
            }
        }
    }

    private fun alternatives(result: ConeKotlinType, session: FirSession): List<ConeKotlinType> = buildList {
        fun ConeKotlinType.name() = classId?.asSingleFqName()?.asString()
        fun ConeKotlinType.arg(i: Int) = typeArguments.getOrNull(i)?.type?.fullyExpandedType(session)
        val root = result.fullyExpandedType(session)
        val grouped = root.name() == "http.Choices"
        val endpoint = if (grouped) root.arg(0) ?: return@buildList else root
        val secured = endpoint.name() == "http.AuthenticatedEndpoint"
        if (!secured && endpoint.name() != "http.Endpoint") return@buildList
        if (secured) add(endpoint.arg(2) ?: return@buildList)
        var business = endpoint.arg(if (secured) 3 else 1) ?: return@buildList
        if (grouped) {
            val n = when (root.arg(1)?.name()) {
                "http.Two" -> 2
                "http.Three" -> 3
                else -> return@buildList
            }
            repeat(n - 1) {
                add(business.arg(0) ?: return@buildList)
                business = business.arg(1) ?: return@buildList
            }
        }
        if (!business.isNothing) add(business)
    }
}

internal object Ambiguity : KtDiagnosticsContainer() {
    val ERRORS_OVERLAP = KtDiagnosticFactory0(
        "ERRORS_OVERLAP", Severity.ERROR, SourceElementPositioningStrategies.DEFAULT,
        KtElement::class, getRendererFactory(),
    )
    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Messages

    private object Messages : BaseDiagnosticRendererFactory() {
        override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("HTTP alternatives") {
            it.put(Ambiguity.ERRORS_OVERLAP,
                "Overlapping error types can share a Raise. Use distinct status objects or map each payload to a distinct domain type.")
        }
    }
}

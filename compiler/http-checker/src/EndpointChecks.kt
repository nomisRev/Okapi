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
        if (capacity(expression)) return
        // Inspect substituted results, including user factories, not just DSL finishers.
        var errors = alternatives(expression.resolvedType, context.session)
        if (errors.isEmpty()) {
            val id = (expression.calleeReference.toResolvedCallableSymbol() as? FirFunctionSymbol<*>)?.callableId ?: return
            if (id.packageName.asString() != "http") return
            val decode = id.callableName.asString() == "decode" &&
                directLayouts[id.classId?.asSingleFqName()?.asString()]?.response == true
            if (!decode && id.callableName.asString() !in ["server", "client", "streaming", "invoke", "call", "exchange"]) return
            val receiver = if (decode) expression.dispatchReceiver else expression.extensionReceiver
            errors = alternatives(receiver?.resolvedType ?: return, context.session)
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

    context(context: CheckerContext, reporter: DiagnosticReporter)
    private fun capacity(expression: FirFunctionCall): Boolean {
        if (expression.calleeReference.name.asString() != "returns") return false
        val id = (expression.calleeReference.toResolvedCallableSymbol() as? FirFunctionSymbol<*>)?.callableId
        if (id != null && id.packageName.asString() != "http") return false
        val receiver = (expression.extensionReceiver ?: expression.explicitReceiver)?.resolvedType
            ?.fullyExpandedType() ?: return false
        val index = when (receiver.classId?.asSingleFqName()?.asString()) {
            "http.EndpointBuilder" -> 3
            else -> return false
        }
        var description = receiver.typeArguments.getOrNull(index)?.type ?: return false
        var count = 0
        while (true) {
            description = description.fullyExpandedType()
            when (description.classId?.asSingleFqName()?.asString()) {
                "http.NoErrors" -> break
                "http.ErrorMore" -> {
                    count++
                    description = description.typeArguments.getOrNull(0)?.type ?: return false
                }
                else -> return false // A generic or erased description does not establish a capacity violation.
            }
        }
        if (count <= directErrorCapacity) return false
        reporter.reportOn(expression.source, DirectAmbiguity.TOO_MANY_ERRORS, count.toString(), directErrorCapacity.toString())
        return true
    }

    private fun alternatives(result: ConeKotlinType, session: FirSession): List<Alternative> = buildList {
        var root = result.fullyExpandedType(session)
        // GivenValue owns exactly one endpoint slot; its shared field is not an error alternative.
        if (root.classId?.asSingleFqName()?.asString() == "http.GivenValue") {
            root = root.typeArguments.getOrNull(4)?.type?.fullyExpandedType(session) ?: return@buildList
        }
        // Only these owned layouts have independent error slots. Never peel a payload's generics.
        val layout = directLayouts[root.classId?.asSingleFqName()?.asString()] ?: return@buildList
        for ([i, index] in layout.errors.withIndex()) {
            val type = root.typeArguments.getOrNull(index)?.type?.fullyExpandedType(session) ?: continue
            if (type.isNothing) continue
            val position = when {
                layout.response -> "response error #${i + 1}"
                layout.secured && i == 0 -> "authentication error"
                else -> "business error #${if (layout.secured) i else i + 1}"
            }
            add(Alternative(position, type))
        }
    }
}

internal object DirectAmbiguity : KtDiagnosticsContainer() {
    val TOO_MANY_ERRORS = KtDiagnosticFactory2<String, String>(
        "DIRECT_TOO_MANY_ERRORS", Severity.ERROR, SourceElementPositioningStrategies.DEFAULT,
        KtElement::class, getRendererFactory(),
    )
    val ERRORS_OVERLAP = KtDiagnosticFactory2<String, String>(
        "DIRECT_ERRORS_OVERLAP", Severity.ERROR, SourceElementPositioningStrategies.DEFAULT,
        KtElement::class, getRendererFactory(),
    )
    override fun getRendererFactory(): BaseDiagnosticRendererFactory = Messages

    private object Messages : BaseDiagnosticRendererFactory() {
        override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("Direct HTTP alternatives") {
            it.put(DirectAmbiguity.TOO_MANY_ERRORS,
                "This endpoint declares {0} independent business errors; the direct server/client adapters in this library support up to {1}, plus authentication. Open an issue for higher arity support.",
                CommonRenderers.STRING, CommonRenderers.STRING)
            it.put(DirectAmbiguity.ERRORS_OVERLAP,
                "Overlapping error types: {0} and {1} can share a Raise. Use distinct status objects or distinct domain error types.",
                CommonRenderers.STRING, CommonRenderers.STRING)
        }
    }
}

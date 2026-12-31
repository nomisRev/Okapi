package http.checker

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.diagnostics.*
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.processAllDeclarations
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.expression.ExpressionCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirFunctionCallChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.expressions.*
import org.jetbrains.kotlin.fir.references.toResolvedCallableSymbol
import org.jetbrains.kotlin.fir.resolve.fullyExpandedType
import org.jetbrains.kotlin.fir.resolve.providers.getRegularClassSymbolByClassId
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirFunctionSymbol
import org.jetbrains.kotlin.fir.types.*
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtElement

private val statusClass = ClassId.topLevel(FqName("http.Status"))

internal class StatusChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = [ExactStatus]
    }
}

// Use the resolved contract. Checking only the argument misses errors<Status>(Status.NotFound).
private object ExactStatus : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        val fn = expression.calleeReference.toResolvedCallableSymbol() as? FirFunctionSymbol<*> ?: return
        val id = fn.callableId
        if (id.packageName.asString() != "http") return
        val name = id.callableName.asString()
        if (name != "errors" && name != "attempt") return
        // The result may nest several errors. Match each argument's declared type
        // parameter with its inferred substitution, even if named arguments are reordered.
        for ([argument, param] in expression.resolvedArgumentMapping.orEmpty()) {
            val typeParam = param.returnTypeRef.coneType as? ConeTypeParameterType ?: continue
            val index = fn.typeParameterSymbols.indexOfFirst { it.toLookupTag() == typeParam.lookupTag }
            val parameter = fn.typeParameterSymbols.getOrNull(index) ?: continue
            if (!parameter.isReified || parameter.resolvedBounds.none { it.coneType.classId == statusClass }) continue
            val projection = expression.typeArguments.getOrNull(index) as? FirTypeProjectionWithVariance ?: continue
            val type = projection.typeRef.coneType.fullyExpandedType()
            val classId = type.classId ?: continue // A generic helper may forward a reified parameter.
            val symbol = context.session.getRegularClassSymbolByClassId(classId) ?: continue
            if (symbol.classKind != ClassKind.OBJECT || classId.isLocal) {
                reporter.reportOn(argument.source, StatusErrors.EXACT_STATUS_REQUIRED)
            }
        }
    }
}

// For objects declared here, also recognise a literal passed to Status's constructor.
// A binary dependency doesn't expose its constructor body. The runtime case guard remains authoritative.
internal fun literalStatus(expression: FirExpression, session: FirSession): Int? {
    val type = expression.resolvedType.fullyExpandedType(session).classId ?: return null
    val symbol = session.getRegularClassSymbolByClassId(type) ?: return null
    if (symbol.classKind != ClassKind.OBJECT) return null
    var primary: FirConstructorSymbol? = null
    symbol.processAllDeclarations(session) { if (it is FirConstructorSymbol && it.isPrimary) primary = it }
    val ctor = primary ?: return null
    if (ctor.resolvedDelegatedConstructor?.callableId?.classId != statusClass) return null
    val args = ctor.resolvedDelegatedConstructorCall?.resolvedArgumentMapping ?: return null
    val code = args.entries.firstOrNull { it.value.name.asString() == "code" }?.key?.unwrapArgument()
    return (code as? FirLiteralExpression)?.value?.let { (it as? Number)?.toInt() }
}

internal object StatusErrors : KtDiagnosticsContainer() {
    val EXACT_STATUS_REQUIRED = KtDiagnosticFactory0(
        "EXACT_STATUS_REQUIRED", Severity.ERROR, SourceElementPositioningStrategies.DEFAULT,
        KtElement::class, getRendererFactory(),
    )
    override fun getRendererFactory(): BaseDiagnosticRendererFactory = StatusMessages
}

private object StatusMessages : BaseDiagnosticRendererFactory() {
    override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("Typed HTTP") {
        it.put(StatusErrors.EXACT_STATUS_REQUIRED,
            "A typed status error needs a singleton such as Status.NotFound. Use errors(case(status)) to declare a dynamic code.")
    }
}

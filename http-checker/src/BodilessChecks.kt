package http.checker

import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactory1
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.SourceElementPositioningStrategies
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.rendering.CommonRenderers
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.expression.ExpressionCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirFunctionCallChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.hasAnnotation
import org.jetbrains.kotlin.fir.expressions.FirExpression
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.expressions.FirLiteralExpression
import org.jetbrains.kotlin.fir.expressions.FirPropertyAccessExpression
import org.jetbrains.kotlin.fir.expressions.arguments
import org.jetbrains.kotlin.fir.expressions.resolvedArgumentMapping
import org.jetbrains.kotlin.fir.expressions.unwrapArgument
import org.jetbrains.kotlin.fir.references.toResolvedCallableSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.fir.types.resolvedType
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.types.ConstantValueKind

// A response of 1xx, 204, 205 or 304 has no body (RFC 9110, 6.4.1 and 15.3.6). `case(Status.NoContent, json<User>())`
// is refused by the library when the value is made. Here it is refused when it is written: the status is a constant of
// `Status` or `Status(204)`, and the part is a body, a stream, or a record or a pair with one of them, written in the call
// or in a `val` of this module. A body that this cannot see is left to the library.

private val HTTP = FqName("http")
private val CASE = CallableId(HTTP, Name.identifier("case"))
private val STATUS = ClassId(HTTP, Name.identifier("Status"))
private val BODY = ClassId(HTTP, Name.identifier("Body"))
private val PARTS_CONSTRUCTOR = ClassId(HTTP, Name.identifier("PartsConstructor"))

/** The constants of `Status` whose response has no body, and their codes. */
private val BODILESS = mapOf(
    "Continue" to 100, "SwitchingProtocols" to 101, "Processing" to 102, "EarlyHints" to 103,
    "NoContent" to 204, "ResetContent" to 205, "NotModified" to 304,
)

/** The functions of `http` that make a body that is not a `Body`: a stream of bytes, of lines or of events. */
private val STREAMS: Set<String> = ["stream", "lines", "events"]

internal class BodilessChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers: ExpressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = [BodilessCase]
    }
}

private object BodilessCase : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        if (expression.calleeReference.toResolvedCallableSymbol()?.callableId != CASE) return
        val arguments = expression.resolvedArgumentMapping ?: return
        fun argument(name: String): FirExpression? = arguments.entries.firstOrNull { it.value.name.asString() == name }?.key?.unwrapArgument()
        val status = bodiless(argument("status") ?: return) ?: return
        val part = argument("part") ?: return
        if (hasBody(part, 0, context.session)) reporter.reportOn(part.source, ResponseErrors.BODY_IN_BODILESS_RESPONSE, status)
    }
}

/** `Status.NoContent` or `Status(204)` as it is written, or `null` when the status may have a body or is not known here. */
private fun bodiless(status: FirExpression): String? {
    val expression = status.unwrapArgument()
    val type = expression.resolvedType.classId
    // Named statuses are singleton classes, including when a value has been given a local name.
    if (type?.outerClassId == STATUS) {
        val name = type.shortClassName.asString()
        return if (name in BODILESS) "Status.$name" else null
    }
    if (type != STATUS) return null
    return when (expression) {
        is FirFunctionCall -> {
            val id = expression.calleeReference.toResolvedCallableSymbol()?.callableId ?: return null
            if (id.callableName.asString() != "invoke" || id.classId?.outerClassId != STATUS) return null
            val code = (expression.arguments.singleOrNull()?.unwrapArgument() as? FirLiteralExpression)
                ?.takeIf { it.kind == ConstantValueKind.Int }?.value as? Number ?: return null
            if (code.toInt() in BODILESS.values) "Status(${code.toInt()})" else null
        }
        else -> null
    }
}

/**
 * Whether [part] is or holds a body: a `Body`, a stream, a pair or a record with one of them, or one of these after
 * `optional()` or `transform(…)`. A `val` of this module is followed to what it is made of.
 */
private fun hasBody(part: FirExpression, depth: Int, session: FirSession): Boolean {
    if (depth > 16) return false
    val expression = part.unwrapArgument()
    if (expression.resolvedType.classId == BODY) return true
    return when (expression) {
        is FirFunctionCall -> {
            val callee = expression.calleeReference.toResolvedCallableSymbol() ?: return false
            val ofHttp = callee.callableId?.packageName == HTTP
            if (ofHttp && callee.name.asString() in STREAMS) return true
            // `Parts.Pair(…)`, `Parts.SaveUser(…)`, `optional()`, `transform(…)`: what they are made of.
            val made = ofHttp || callee.hasAnnotation(PARTS_CONSTRUCTOR, session)
            made && (expression.explicitReceiver?.let { hasBody(it, depth + 1, session) } == true || expression.arguments.any { hasBody(it, depth + 1, session) })
        }
        is FirPropertyAccessExpression -> {
            val property = expression.calleeReference.toResolvedCallableSymbol() as? FirPropertySymbol ?: return false
            !property.isVar && property.resolvedInitializer?.let { hasBody(it, depth + 1, session) } == true
        }
        else -> false
    }
}

internal object ResponseErrors : KtDiagnosticsContainer() {
    val BODY_IN_BODILESS_RESPONSE = KtDiagnosticFactory1<String>(
        "BODY_IN_BODILESS_RESPONSE", Severity.ERROR, SourceElementPositioningStrategies.DEFAULT, KtElement::class, getRendererFactory(),
    )

    override fun getRendererFactory(): BaseDiagnosticRendererFactory = ResponseMessages
}

private object ResponseMessages : BaseDiagnosticRendererFactory() {
    override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("Typed HTTP") {
        it.put(
            ResponseErrors.BODY_IN_BODILESS_RESPONSE,
            "A response of {0} has no body (RFC 9110, 6.4.1), so it cannot carry one: headers alone, or another status.",
            CommonRenderers.STRING,
        )
    }
}

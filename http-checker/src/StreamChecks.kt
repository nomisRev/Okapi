package http.checker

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
import org.jetbrains.kotlin.fir.symbols.impl.FirFunctionSymbol
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.fir.types.resolvedType
import org.jetbrains.kotlin.fir.types.type
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtElement

// A stream is read in a block: the call is over when its block is, and the stream with it. With the client in the context an
// endpoint is called as it is, `UserApi.get(7)`, and `UserApi.export()` would return a stream that is over already. The library
// refuses that call when it is made. Here it is refused when it is written: a call of an endpoint without a block that returns
// a `Flow`, or a type with one among its arguments, as a pair of a header and a stream.
//
// `client(http)` is refused in the same way where it makes a function that returns such a pair: for a `Flow` alone the compiler
// takes the client with a block by itself, and for a stream inside another type that client is `streaming(http)`.
//
// A stream in a property of a class of your own is not seen in the type, and is left to the library.

private val HTTP = FqName("http")
private val INVOKE = CallableId(HTTP, Name.identifier("invoke"))
private val CLIENT = CallableId(HTTP, Name.identifier("client"))
private val ENDPOINTS = ["Endpoint", "Secured", "Given", "GivenValue"].map { ClassId(HTTP, Name.identifier(it)) }
private val STREAMING = ClassId(HTTP, Name.identifier("Streaming"))
private val FLOW = ClassId(FqName("kotlinx.coroutines.flow"), Name.identifier("Flow"))

internal class StreamChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers: ExpressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = [StreamWithoutBlock]
    }
}

private object StreamWithoutBlock : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        val callee = expression.calleeReference.toResolvedCallableSymbol() as? FirFunctionSymbol<*> ?: return
        val receiver = callee.resolvedReceiverType?.classId
        if (receiver !in ENDPOINTS && receiver?.asSingleFqName()?.asString() !in directLayouts) return
        val made = expression.resolvedType
        when (callee.callableId) {
            // The call that takes a block gives the stream to it, and returns what the block made of it.
            INVOKE -> if (callee.valueParameterSymbols.none { it.name.asString() == "block" } && made.hasStream(0)) {
                reporter.reportOn(expression.source, StreamErrors.STREAM_WITHOUT_BLOCK)
            }
            // `Streaming` takes a block. Else it is a function, and what that returns is the last argument of its type:
            // a stream in the ones before it is in the input, which the caller sends.
            CLIENT -> if (made.classId != STREAMING && made.typeArguments.lastOrNull()?.type?.hasStream(0) == true) {
                reporter.reportOn(expression.source, StreamErrors.STREAM_IN_FUNCTION)
            }
        }
    }
}

/** Whether this type is a `Flow`, or has one among its arguments: what a call returns is what its endpoint reads of a response. */
private fun ConeKotlinType.hasStream(depth: Int): Boolean =
    classId == FLOW || (depth < 16 && typeArguments.any { it.type?.hasStream(depth + 1) == true })

internal object StreamErrors : KtDiagnosticsContainer() {
    val STREAM_WITHOUT_BLOCK = error("STREAM_WITHOUT_BLOCK")
    val STREAM_IN_FUNCTION = error("STREAM_IN_FUNCTION")

    private fun error(name: String) = KtDiagnosticFactory0(name, Severity.ERROR, SourceElementPositioningStrategies.DEFAULT, KtElement::class, getRendererFactory())

    override fun getRendererFactory(): BaseDiagnosticRendererFactory = StreamMessages
}

private object StreamMessages : BaseDiagnosticRendererFactory() {
    override val MAP: KtDiagnosticFactoryToRendererMap by KtDiagnosticFactoryToRendererMap("Typed HTTP") {
        it.put(
            StreamErrors.STREAM_WITHOUT_BLOCK,
            // A message without arguments is printed as it is: its braces are not quoted.
            "This response has a stream, and a stream is read in a block, before the call is over: `endpoint(input) { response -> … }`.",
        )
        it.put(
            StreamErrors.STREAM_IN_FUNCTION,
            "A part of this response is a stream, and a stream is read in a block. Its client is `streaming(http)`, and not `client(http)`.",
        )
    }
}

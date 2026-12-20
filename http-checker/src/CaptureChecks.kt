package http.checker

import org.jetbrains.kotlin.KtFakeSourceElementKind
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirElement
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.expression.ExpressionCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirFunctionCallChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.hasAnnotation
import org.jetbrains.kotlin.fir.expressions.FirAnonymousFunctionExpression
import org.jetbrains.kotlin.fir.expressions.FirExpression
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.expressions.FirLiteralExpression
import org.jetbrains.kotlin.fir.expressions.FirPropertyAccessExpression
import org.jetbrains.kotlin.fir.expressions.FirQualifiedAccessExpression
import org.jetbrains.kotlin.fir.expressions.arguments
import org.jetbrains.kotlin.fir.expressions.resolvedArgumentMapping
import org.jetbrains.kotlin.fir.expressions.unwrapArgument
import org.jetbrains.kotlin.fir.references.toResolvedCallableSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirCallableSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.fir.types.resolvedType
import org.jetbrains.kotlin.fir.visitors.FirVisitorVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.types.ConstantValueKind

// The path hands its captures to the block of the endpoint by position: `{ owner, name -> Parts.Branches(…) }`.
// The types say how many there are and of which type. They do not say that each is used, used once,
// and given to the property it is named after. That is read here, from the block as it is written.
// The library checks the same when the endpoint is created, for a block that this checker cannot read.

private val HTTP = FqName("http")
private val ENDPOINT = CallableId(HTTP, Name.identifier("Endpoint"))
private val CAPTURE = ClassId(HTTP, Name.identifier("Capture"))
private val PARTS_CONSTRUCTOR = ClassId(HTTP, Name.identifier("PartsConstructor"))
private val DIV = Name.identifier("div")
private val TRANSFORM = Name.identifier("transform")

internal class CaptureChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers: ExpressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = setOf(EndpointBlock)
    }
}

private object EndpointBlock : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        if (expression.calleeReference.toResolvedCallableSymbol()?.callableId != ENDPOINT) return
        val arguments = expression.resolvedArgumentMapping ?: return
        fun argument(name: String): FirExpression? =
            arguments.entries.firstOrNull { it.value.name.asString() == name }?.key?.unwrapArgument()

        val lambda = argument("input") as? FirAnonymousFunctionExpression ?: return
        val parameters = lambda.anonymousFunction.valueParameters
        if (parameters.isEmpty()) return
        // Known when the path is written in the call, or is a `val` of this module. Otherwise only the uses are counted.
        val captures = argument("path")?.let { captureNames(it, 0) }?.takeIf { it.size == parameters.size }

        val block = Block(parameters.map { it.symbol })
        lambda.anonymousFunction.body?.accept(block)

        // A parameter that has the name of another capture: the block takes them in the order of the path.
        val misnamed = HashSet<Int>()
        if (captures != null) {
            for ((index, parameter) in parameters.withIndex()) {
                val name = parameter.name.asString()
                if (name == captures[index] || name !in captures) continue
                misnamed += index
                reporter.reportOn(parameter.source, CaptureErrors.CAPTURE_UNDER_ANOTHER_NAME, name, captures[index])
            }
        }

        for ((index, parameter) in parameters.withIndex()) {
            val capture = captures?.get(index) ?: if (parameter.name.isSpecial) "_" else parameter.name.asString()
            val uses = block.uses.getValue(parameter.symbol)
            if (uses.isEmpty()) {
                val implicit = parameter.source?.kind is KtFakeSourceElementKind.ItLambdaParameter
                reporter.reportOn(if (implicit) lambda.source else parameter.source, CaptureErrors.CAPTURE_NOT_USED, capture)
            }
            for (again in uses.drop(1)) reporter.reportOn(again.source, CaptureErrors.CAPTURE_USED_TWICE, capture)
        }

        // A capture given to the property of another name: `Parts.Branches(owner = name, …)`.
        if (captures == null) return
        for (call in block.calls) {
            val constructor = call.calleeReference.toResolvedCallableSymbol() ?: continue
            if (!constructor.hasAnnotation(PARTS_CONSTRUCTOR, context.session)) continue
            for ((given, property) in call.resolvedArgumentMapping.orEmpty()) {
                val index = parameters.indexOfFirst { it.symbol == given.capture() }
                if (index < 0 || index in misnamed) continue
                val name = property.name.asString()
                if (name != captures[index]) {
                    reporter.reportOn(given.source, CaptureErrors.PROPERTY_FROM_ANOTHER_CAPTURE, name, captures[index])
                }
            }
        }
    }
}

/** Every use of a parameter of the block, and every call in it. */
private class Block(parameters: List<FirCallableSymbol<*>>) : FirVisitorVoid() {
    val uses: Map<FirCallableSymbol<*>, MutableList<FirQualifiedAccessExpression>> = parameters.associateWith { ArrayList() }
    val calls = ArrayList<FirFunctionCall>()

    override fun visitElement(element: FirElement) {
        if (element is FirQualifiedAccessExpression) {
            element.calleeReference.toResolvedCallableSymbol()?.let { uses[it]?.add(element) }
            if (element is FirFunctionCall) calls += element
        }
        element.acceptChildren(this)
    }
}

/** The parameter that an argument is: `owner`, or `owner.transform(::Owner, Owner::value)`. */
private fun FirExpression.capture(): FirCallableSymbol<*>? {
    var expression = unwrapArgument()
    while (expression is FirFunctionCall) {
        if (expression.calleeReference.toResolvedCallableSymbol()?.name != TRANSFORM) return null
        expression = expression.explicitReceiver?.unwrapArgument() ?: return null
    }
    return (expression as? FirPropertyAccessExpression)?.calleeReference?.toResolvedCallableSymbol()
}

/**
 * The names of the captures of a path, in its order: `"repos" / Path.string("owner") / Path.string("name")` has
 * `[owner, name]`. `null` when a part of the path is not written where it can be read, as for a path of another module.
 */
private fun captureNames(path: FirExpression, depth: Int): List<String>? {
    if (depth > 16) return null
    val expression = path.unwrapArgument()
    if (expression.resolvedType.classId == StandardClassIds.String) return emptyList()
    return when (expression) {
        is FirFunctionCall -> {
            val callee = expression.calleeReference.toResolvedCallableSymbol() ?: return null
            val receiver = expression.explicitReceiver
            when {
                callee.name == DIV && callee.callableId?.packageName == HTTP -> {
                    val before = captureNames(receiver ?: return null, depth + 1) ?: return null
                    val after = captureNames(expression.arguments.singleOrNull() ?: return null, depth + 1) ?: return null
                    before + after
                }
                expression.resolvedType.classId != CAPTURE -> null
                callee.name == TRANSFORM -> captureNames(receiver ?: return null, depth + 1)
                // `Path.string("owner")`, `Capture("owner", scalar)`: the name is the argument called `name`.
                else -> {
                    val name = expression.resolvedArgumentMapping?.entries?.firstOrNull { it.value.name.asString() == "name" }?.key
                    (name?.unwrapArgument() as? FirLiteralExpression)
                        ?.takeIf { it.kind == ConstantValueKind.String }
                        ?.let { listOf(it.value as String) }
                }
            }
        }
        is FirPropertyAccessExpression -> {
            val property = expression.calleeReference.toResolvedCallableSymbol() as? FirPropertySymbol ?: return null
            if (property.isVar) return null
            property.resolvedInitializer?.let { captureNames(it, depth + 1) }
        }
        else -> null
    }
}

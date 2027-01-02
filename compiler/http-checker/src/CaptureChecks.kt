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
import org.jetbrains.kotlin.fir.declarations.utils.isConst
import org.jetbrains.kotlin.fir.expressions.FirAnonymousFunctionExpression
import org.jetbrains.kotlin.fir.expressions.FirExpression
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.expressions.FirLiteralExpression
import org.jetbrains.kotlin.fir.expressions.FirPropertyAccessExpression
import org.jetbrains.kotlin.fir.expressions.FirQualifiedAccessExpression
import org.jetbrains.kotlin.fir.expressions.FirReturnExpression
import org.jetbrains.kotlin.fir.expressions.FirWhenExpression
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
private val ENDPOINT_PATH = ClassId(HTTP, Name.identifier("EndpointPath"))
private val PATH_COMPANION = ClassId(HTTP, Name.identifier("Path")).createNestedClassId(Name.identifier("Companion"))
private val PARAMETERS = CallableId(HTTP, Name.identifier("parameters"))
private val CAPTURE = ClassId(HTTP, Name.identifier("Capture"))
private val PARTS_CONSTRUCTOR = ClassId(HTTP, Name.identifier("PartsConstructor"))
private val DIV = Name.identifier("div")
private val TRANSFORM = Name.identifier("transform")
private val CAPTURE_RULES: Set<String> = ["min", "max", "range", "length", "pattern", "size", "validate"]

internal class CaptureChecks(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers: ExpressionCheckers = object : ExpressionCheckers() {
        override val functionCallCheckers: Set<FirFunctionCallChecker> = [EndpointBlock]
    }
}

private object EndpointBlock : FirFunctionCallChecker(MppCheckerKind.Common) {
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(expression: FirFunctionCall) {
        val call = expression.calleeReference.toResolvedCallableSymbol()?.callableId
        if (call != ENDPOINT && call != PARAMETERS) return
        val arguments = expression.resolvedArgumentMapping ?: return
        fun argument(name: String): FirExpression? =
            arguments.entries.firstOrNull { it.value.name.asString() == name }?.key?.unwrapArgument()

        val lambda = argument("input") as? FirAnonymousFunctionExpression ?: return
        val parameters = lambda.anonymousFunction.valueParameters
        if (parameters.isEmpty()) return
        // Known when the path is written in the call, or is a `val` of this module. Otherwise only the uses are counted.
        val path = if (call == ENDPOINT) argument("path") else expression.explicitReceiver
        val captures = path?.let { captureNames(it, []) }?.takeIf { it.size == parameters.size }

        val block = Block(parameters.map { it.symbol })
        lambda.anonymousFunction.body?.accept(block)

        // A parameter that has the name of another capture: the block takes them in the order of the path.
        val misnamed = HashSet<Int>()
        if (captures != null) {
            for ([index, parameter] in parameters.withIndex()) {
                val name = parameter.name.asString()
                if (name == captures[index] || name !in captures) continue
                misnamed += index
                reporter.reportOn(parameter.source, CaptureErrors.CAPTURE_UNDER_ANOTHER_NAME, name, captures[index])
            }
        }

        for ([index, parameter] in parameters.withIndex()) {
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
            for ([given, property] in call.resolvedArgumentMapping.orEmpty()) {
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

/**
 * The uses of each parameter of the block on the path through it that uses it most, and every call in it.
 * Only one branch of an `if` or a `when` runs, so a capture used once in each branch is used once:
 * the path through a branch is its subject, the conditions up to its own, and its result.
 */
private class Block(parameters: List<FirCallableSymbol<*>>) : FirVisitorVoid() {
    var uses: Map<FirCallableSymbol<*>, List<FirQualifiedAccessExpression>> = parameters.associateWith { [] }
        private set
    val calls = LinkedHashSet<FirFunctionCall>()

    override fun visitElement(element: FirElement) {
        if (element is FirWhenExpression) return branches(element)
        if (element is FirQualifiedAccessExpression) {
            element.calleeReference.toResolvedCallableSymbol()?.let { symbol -> uses[symbol]?.let { uses += symbol to it + element } }
            if (element is FirFunctionCall) calls += element
        }
        element.acceptChildren(this)
    }

    private fun branches(expression: FirWhenExpression) {
        expression.subjectVariable?.accept(this)
        val before = uses
        val paths = expression.branches.indices.map { index ->
            uses = before
            for (branch in expression.branches.subList(0, index + 1)) branch.condition.accept(this)
            expression.branches[index].result.accept(this)
            uses
        }
        uses = before.mapValues { [symbol, used] -> paths.maxByOrNull { it.getValue(symbol).size }?.getValue(symbol) ?: used }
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
 * A path is read to its end, however long; [seen] are the properties it was read through, so that a cycle of them ends.
 */
private fun captureNames(path: FirExpression, seen: Set<FirPropertySymbol>): List<String>? {
    val expression = path.unwrapArgument()
    if (expression.resolvedType.classId == StandardClassIds.String) return []
    return when (expression) {
        is FirAnonymousFunctionExpression -> {
            val result = expression.anonymousFunction.body?.statements?.singleOrNull() as? FirReturnExpression
            result?.result?.let { captureNames(it, seen) }
        }
        is FirFunctionCall -> {
            val callee = expression.calleeReference.toResolvedCallableSymbol() ?: return null
            val receiver = expression.explicitReceiver
            when {
                // Follow a fluent declaration through .id(), get/post and a reusable Path { ... }.
                callee.callableId?.packageName == HTTP && expression.resolvedType.classId == ENDPOINT_PATH ->
                    if (callee.name.asString() == "id") receiver?.let { captureNames(it, seen) }
                    else expression.arguments.singleOrNull()?.let { captureNames(it, seen) }
                callee.callableId?.classId == PATH_COMPANION && callee.name.asString() == "invoke" && expression.arguments.size == 1 ->
                    captureNames(expression.arguments.single(), seen)
                callee.name == DIV && callee.callableId?.packageName == HTTP -> {
                    val before = captureNames(receiver ?: return null, seen) ?: return null
                    val after = captureNames(expression.arguments.singleOrNull() ?: return null, seen) ?: return null
                    before + after
                }
                expression.resolvedType.classId != CAPTURE -> null
                // Rules keep the name of their capture, including when several are chained on a local val.
                callee.callableId?.packageName == HTTP && (callee.name == TRANSFORM || callee.name.asString() in CAPTURE_RULES) ->
                    captureNames(receiver ?: return null, seen)
                // `Path.string("owner")`, `Capture("owner", scalar)`, `Path.string(OWNER)`: the name is the argument called `name`.
                else -> {
                    val name = expression.resolvedArgumentMapping?.entries?.firstOrNull { it.value.name.asString() == "name" }?.key
                    name?.let(::text)?.let(::listOf)
                }
            }
        }
        is FirPropertyAccessExpression -> {
            val property = expression.calleeReference.toResolvedCallableSymbol() as? FirPropertySymbol ?: return null
            if (property.isVar || property in seen) return null
            property.resolvedInitializer?.let { captureNames(it, seen + property) }
        }
        else -> null
    }
}

/** A string written in place, or the one of a `const val`: `"owner"`, `OWNER`. */
private fun text(expression: FirExpression): String? = when (val written = expression.unwrapArgument()) {
    is FirLiteralExpression -> (written.value as? String)?.takeIf { written.kind == ConstantValueKind.String }
    is FirPropertyAccessExpression -> (written.calleeReference.toResolvedCallableSymbol() as? FirPropertySymbol)
        ?.takeIf { it.isConst }?.resolvedInitializer?.let(::text)
    else -> null
}

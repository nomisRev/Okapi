package http.ksp

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Variance
import com.google.devtools.ksp.symbol.Visibility
import com.google.devtools.ksp.validate

/**
 * For a `@Parts` class: `Parts.TheClass(…)`, its constructor, taking a part where the class takes a value.
 * For a `@Cases` sealed type: `Cases.TheType(…)`, one named case for each subclass, with the `when` inside,
 * and the `Parts` function of each subclass that can have one.
 */
class PartsProcessor(private val generator: CodeGenerator, private val logger: KSPLogger) : SymbolProcessor {
    private val written = HashSet<String>()
    private lateinit var resolver: Resolver

    /** What was deferred in the last round, with the warning for it if it is still deferred when KSP finishes. */
    private var waiting: List<Pair<KSClassDeclaration, String>> = emptyList()

    /**
     * A class whose types do not resolve yet, as one that another processor makes, waits for the next round.
     * If they never resolve, nothing is written for it, and [finish] says so at the class.
     */
    override fun process(resolver: Resolver): List<KSAnnotated> {
        this.resolver = resolver
        val deferred = ArrayList<Pair<KSClassDeclaration, String>>()
        for (type in resolver.getSymbolsWithAnnotation("http.Parts").filterIsInstance<KSClassDeclaration>()) {
            if (!type.validate()) deferred += type to "@Parts wrote nothing for ${type.qualifiedName?.asString()}: ${unresolved(type)} does not resolve."
            else if (Modifier.SEALED in type.modifiers) logger.error("@Parts is for a class. A sealed type takes @Cases.", type)
            else record(type, asked = true)
        }
        for (type in resolver.getSymbolsWithAnnotation("http.Cases").filterIsInstance<KSClassDeclaration>()) {
            val subclass = type.getSealedSubclasses().firstOrNull { !it.validate() }
            if (subclass != null) deferred += type to "@Cases wrote nothing for ${type.qualifiedName?.asString()}: ${unresolved(subclass, "${subclass.simpleName.asString()}.")} does not resolve."
            else if (!type.validate()) deferred += type to "@Cases wrote nothing for ${type.qualifiedName?.asString()}: ${unresolved(type)} does not resolve."
            else if (Modifier.SEALED !in type.modifiers) logger.error("@Cases is for a sealed type. A class takes @Parts.", type)
            else sum(type)
        }
        waiting = deferred
        return deferred.map { it.first }
    }

    /**
     * A class still deferred after the last round has a type that never resolved. The compiler reports that type at the
     * user's code and fails, so this is a warning: it only says why the generated function is missing. An error would
     * stop the build before the compiler runs, and hide its message, which names the type and its line.
     */
    override fun finish() {
        for ([type, message] in waiting) logger.warn(message, type)
    }

    /** `the type of 'a'` for the first property of [type] whose type does not resolve, with [prefix] before its name. */
    private fun unresolved(type: KSClassDeclaration, prefix: String = ""): String {
        val name = type.primaryConstructor?.parameters?.firstOrNull { !it.validate() }?.name?.asString()
            ?: type.getDeclaredProperties().firstOrNull { !it.validate() }?.simpleName?.asString()
        return if (name != null) "the type of '$prefix$name'" else "a type that '${type.simpleName.asString()}' names"
    }

    /**
     * The record can travel where all of its parts can: that is the type parameter W.
     * With [asked], a class that cannot have the function is an error. A subclass of a `@Cases` type is skipped instead.
     */
    private fun record(type: KSClassDeclaration, asked: Boolean) {
        fun refuse(message: String, at: KSAnnotated = type) {
            if (asked) logger.error(message, at)
        }
        if (type.classKind != ClassKind.CLASS) return refuse("@Parts is for a class with a primary constructor.")
        if (type.typeParameters.isNotEmpty()) return refuse("@Parts does not support a generic class.")
        if (Modifier.ABSTRACT in type.modifiers) return refuse("@Parts does not support an abstract class: it has no instance to make.")
        if (Modifier.INNER in type.modifiers) return refuse("@Parts does not support an inner class: it needs an instance of the class around it. Leave out 'inner'.")
        val visibility = visibility(type) ?: return refuse("@Parts needs a class that generated code can see: public or internal.")
        val constructor = type.primaryConstructor ?: return refuse("@Parts needs a primary constructor.")
        if (!visible(constructor)) return refuse("@Parts needs a constructor that generated code can call: public or internal.")
        val parameters = constructor.parameters
        parameters.firstOrNull { !it.isVal && !it.isVar }?.let {
            return refuse("@Parts needs every constructor parameter to be a property, to take a value apart again.", it)
        }
        val hidden = type.getAllProperties().filterNot(::visible).map { it.simpleName.asString() }.toSet()
        parameters.firstOrNull { it.name!!.asString() in hidden }?.let {
            return refuse("@Parts needs every constructor property to be readable by generated code.", it)
        }
        val name = type.qualifiedName!!.asString()
        if (!written.add(name)) return
        val receiver = receiver(type, at = type) ?: return
        val names = parameters.map { quoted(it.name!!.asString()) }
        val types = parameters.map { it.type.resolve().render() }
        val signature = names.zip(types).joinToString { [name, type] -> "$name: http.Part<$type, W>" }
        val build = types.withIndex().joinToString { [index, type] -> "it[$index] as $type" }
        write(type, "PartsOf", listOf("http.record", "$name as Record"), "UNCHECKED_CAST") {
            "@http.PartsConstructor\n" +
                "${visibility}fun <W : http.Place> ${receiver}.${type.simpleName.asString()}($signature): http.Part<$name, W> =\n" +
                "    record(\"${nested(type)}\", listOf(${parameters.joinToString { "\"${it.name!!.asString()}\"" }}), " +
                "listOf(${names.joinToString()}), { arrayOf(${names.joinToString { "it.$it" }}) }) { Record($build) }\n"
        }
    }

    /** An object has nothing on the wire, so its case is only a status: `Case<Unit>`. */
    private fun sum(type: KSClassDeclaration) {
        val visibility = visibility(type) ?: return logger.error("@Cases needs a type that generated code can see: public or internal.", type)
        if (type.typeParameters.isNotEmpty()) return logger.error("@Cases does not support a generic sealed type.", type)
        val subclasses = type.getSealedSubclasses().sortedBy { (it.location as? FileLocation)?.lineNumber ?: 0 }.toList() // as written
        if (subclasses.isEmpty()) return logger.error("@Cases needs a sealed type with subclasses.", type)
        for (subclass in subclasses) {
            if (Modifier.SEALED in subclass.modifiers) return logger.error("@Cases does not support a sealed subclass. Give ${type.simpleName.asString()} its cases directly.", subclass)
            if (subclass.typeParameters.isNotEmpty()) return logger.error("@Cases does not support a generic subclass.", subclass)
            if (visibility(subclass) == null) return logger.error("@Cases needs every subclass to be one that generated code can see: public or internal.", subclass)
        }
        val parameters = subclasses.map { quoted(it.simpleName.asString().replaceFirstChar(Char::lowercase)) }
        parameters.groupBy { it }.filterValues { it.size > 1 }.keys.firstOrNull()?.let {
            return logger.error("@Cases needs subclasses with different names: two would be the case '$it'.", type)
        }
        val name = type.qualifiedName!!.asString()
        val names = subclasses.map { it.qualifiedName!!.asString() }
        fun isObject(index: Int) = subclasses[index].classKind == ClassKind.OBJECT
        val signature = subclasses.indices.joinToString { index ->
            "${parameters[index]}: http.Case<${if (isObject(index)) "kotlin.Unit" else names[index]}>"
        }
        val cases = subclasses.indices.joinToString { index ->
            if (isObject(index)) "only(${parameters[index]}, Case$index)" else parameters[index]
        }
        val branches = names.withIndex().joinToString("\n") { [index, subclass] -> "            is $subclass -> $index" }
        val objects = subclasses.indices.filter(::isObject).map { index -> "${names[index]} as Case$index" }
        write(type, "CasesOf", listOf("http.oneOf", "http.only") + objects) {
            "${visibility}fun http.Cases.Companion.${type.simpleName.asString()}($signature): http.Output<$name> =\n" +
                "    oneOf(listOf($cases)) {\n        when (it) {\n$branches\n        }\n    }\n"
        }
        subclasses.forEach { record(it, asked = false) }
        // A single property supplies both the section payload type and its getter.
        val properties = subclasses.map { subclass ->
            if (Modifier.DATA !in subclass.modifiers) return
            val constructor = subclass.primaryConstructor?.takeIf(::visible) ?: return
            val property = constructor.parameters.singleOrNull() ?: return
            if (subclass.getAllProperties().none { it.simpleName == property.name && visible(it) }) return
            property
        }
        val codecs = parameters.indices.joinToString { i ->
            "${parameters[i]}: http.SectionCodec<${properties[i].type.resolve().render()}>"
        }
        val readers = parameters.indices.joinToString { i -> "${parameters[i]}.readAs(::Variant$i)" }
        val subject = generateSequence("subject") { it + "_" }.first { it !in parameters }
        val writers = parameters.indices.joinToString("\n") { i ->
            val property = quoted(properties[i].name!!.asString())
            "            is Variant$i -> ${parameters[i]}.write($subject.$property)"
        }
        val variants = names.mapIndexed { i, case -> "$case as Variant$i" }
        write(type, "SectionsOf", listOf("http.SectionCases") + variants) {
            "${visibility}fun http.Cases.Companion.${type.simpleName.asString()}($codecs): http.SectionCases<$name> =\n" +
                "    SectionCases<$name>(listOf($readers)) { $subject ->\n        when ($subject) {\n$writers\n        }\n    }\n"
        }
    }

    /**
     * The generated function has a parameter for each property or case, and a parameter hides a package or a value of
     * the same name: a property `http` hides `http.record`. So what the body calls or names is imported, under a name
     * that a parameter cannot hide: a call is resolved past a parameter that cannot be called, and the alias of an
     * object starts with a capital letter, where a case does not. Types stay qualified: a parameter hides no type.
     */
    private fun write(type: KSClassDeclaration, prefix: String, imports: List<String>, vararg suppress: String, function: () -> String) {
        val packageName = type.packageName.asString()
        generator.createNewFile(Dependencies(false, type.containingFile!!), packageName, prefix + flat(type)).bufferedWriter().use {
            val suppressed = (suppress.toList() + listOf("FunctionName", "UnusedReceiverParameter", "RedundantVisibilityModifier", "RemoveRedundantQualifierName"))
            it.write("// Generated from ${type.qualifiedName!!.asString()}. Do not edit.\n")
            it.write("@file:OptIn(http.GeneratedApi::class)\n@file:Suppress(${suppressed.joinToString { name -> "\"$name\"" }})\n\n")
            if (packageName.isNotEmpty()) it.write("package $packageName\n\n")
            it.write(imports.joinToString("") { name -> "import $name\n" } + "\n")
            it.write(function())
        }
    }

    /** `Saved.Created` for the class `Created` nested in `Saved`: its name without the package. */
    private fun nested(type: KSClassDeclaration): String =
        type.qualifiedName!!.asString().removePrefix(type.packageName.asString() + ".")

    /**
     * `Saved_Created` for the class `Created` nested in `Saved`, a name for a file. A `_` of the name is doubled,
     * so that the top-level class `Saved_Created` is `Saved__Created` and the two do not collide.
     */
    private fun flat(type: KSClassDeclaration): String = nested(type).replace("_", "__").replace('.', '_')

    /** `Parts` for a top-level class, and what is behind `Parts.Saved` for a class nested in `Saved`: the class is named as you would write it. */
    private fun receiver(type: KSClassDeclaration, at: KSClassDeclaration): String? {
        val outer = type.parentDeclaration as? KSClassDeclaration ?: return "http.Parts.Companion"
        return holder(outer, at)
    }

    /**
     * Makes `Parts.Saved` once, and gives the object behind it, or `null` after an error at [at] when the package
     * already has a class of the object's name: the two would be a redeclaration in generated code.
     */
    private fun holder(outer: KSClassDeclaration, at: KSClassDeclaration): String? {
        val packageName = outer.packageName.asString()
        val name = flat(outer) + "Parts"
        val qualified = if (packageName.isEmpty()) name else "$packageName.$name"
        if (qualified !in written) {
            if (resolver.getClassDeclarationByName(resolver.getKSNameFromString(qualified)) != null) {
                logger.error("@Parts names the classes nested in ${nested(outer)} with a generated object '$name', and the package has a class of that name. Rename that class.", at)
                return null
            }
            val parent = receiver(outer, at) ?: return null
            written += qualified
            val visibility = visibility(outer).orEmpty()
            generator.createNewFile(Dependencies(false, outer.containingFile!!), packageName, name).bufferedWriter().use {
                it.write("// Generated from ${outer.qualifiedName!!.asString()}. Do not edit.\n")
                it.write("@file:Suppress(\"ClassName\", \"UnusedReceiverParameter\", \"RedundantVisibilityModifier\", \"RemoveRedundantQualifierName\")\n\n")
                if (packageName.isNotEmpty()) it.write("package $packageName\n\n")
                it.write("/** The classes nested in [${outer.qualifiedName!!.asString()}], as `Parts` names them. */\n")
                it.write("${visibility}object $name\n\n${visibility}val $parent.${outer.simpleName.asString()}: $qualified get() = $qualified\n")
            }
        }
        return qualified
    }

    /** `""` for public, `"internal "` when the type or a class around it is internal, `null` when generated code cannot see it. */
    private fun visibility(type: KSDeclaration): String? {
        var internal = false
        var current: KSDeclaration? = type
        while (current != null) {
            when (current.getVisibility()) {
                Visibility.PUBLIC -> {}
                Visibility.INTERNAL -> internal = true
                else -> return null
            }
            current = current.parentDeclaration
        }
        return if (internal) "internal " else ""
    }

    private fun visible(declaration: KSDeclaration): Boolean =
        declaration.getVisibility().let { it == Visibility.PUBLIC || it == Visibility.INTERNAL }

    private fun quoted(name: String): String = if (name in keywords) "`$name`" else name

    private fun KSType.render(): String {
        val arguments = if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { argument ->
            if (argument.variance == Variance.STAR) "*"
            else listOf(argument.variance.label, argument.type!!.resolve().render()).filter { it.isNotEmpty() }.joinToString(" ")
        }
        return declaration.qualifiedName!!.asString() + arguments + if (isMarkedNullable) "?" else ""
    }

    private companion object {
        val keywords = setOf(
            "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null",
            "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
        )
    }
}

class PartsProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        PartsProcessor(environment.codeGenerator, environment.logger)
}

package net.msrandom.minecraftcodev.accesswidener

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Serializes the compile-time interface injections using NeoForge/JST's JSON shape. */
internal fun AccessModifiers.toNeoForgeInterfaceInjectionData(): String {
    require(classes.values.flatMap { it.injectedInterfaces }.none { it.transitive }) {
        "NeoForge/JST interface-injection data cannot preserve transitive ClassTweaker declarations"
    }

    val injections = classes.toSortedMap().mapNotNull { (target, model) ->
        val interfaces = model.injectedInterfaces
            .sortedBy { it.interfaceName }
            .map { it.interfaceName.toNeoForgeInterfaceName() }

        target.takeIf { interfaces.isNotEmpty() }?.let { it to interfaces }
    }.toMap()

    return Json.encodeToString(injections)
}

private fun String.toNeoForgeInterfaceName(): String {
    val genericStart = indexOf('<')
    if (genericStart == -1) return this

    val rawName = substring(0, genericStart)
    val genericSignature = substring(genericStart)
    return rawName + JvmGenericTypeParser(genericSignature).parseArguments()
}

private class JvmGenericTypeParser(private val input: String) {
    private var offset = 0

    fun parseArguments(): String {
        expect('<')
        val arguments = mutableListOf<String>()
        while (peek() != '>') {
            require(offset < input.length) { "Unclosed generic argument list: $input" }
            arguments += when (peek()) {
                '*' -> {
                    offset++
                    "?"
                }
                '+' -> {
                    offset++
                    "? extends ${parseType()}"
                }
                '-' -> {
                    offset++
                    "? super ${parseType()}"
                }
                else -> parseType()
            }
        }
        expect('>')
        require(offset == input.length) { "Unexpected generic type signature suffix: ${input.substring(offset)}" }
        return arguments.joinToString(", ", "<", ">")
    }

    private fun parseType(): String = when (val kind = input[offset++]) {
        '[' -> "${parseType()}[]"
        'T' -> readUntil(';')
        'L' -> parseClassType()
        'B' -> "byte"
        'C' -> "char"
        'D' -> "double"
        'F' -> "float"
        'I' -> "int"
        'J' -> "long"
        'S' -> "short"
        'Z' -> "boolean"
        else -> error("Unsupported JVM type signature kind $kind in $input")
    }

    private fun parseClassType(): String {
        val result = StringBuilder()
        appendClassSegment(result, first = true)

        while (peek() == '.') {
            offset++
            result.append('$')
            appendClassSegment(result, first = false)
        }

        expect(';')
        return result.toString()
    }

    private fun appendClassSegment(result: StringBuilder, first: Boolean) {
        val start = offset
        while (offset < input.length && peek() !in "<;.") offset++
        require(offset > start) { "Missing class name in JVM type signature: $input" }

        val name = input.substring(start, offset)
        result.append(if (first) name.replace('/', '.') else name)

        if (peek() == '<') {
            val argumentsStart = offset
            var depth = 0
            do {
                when (input[offset++]) {
                    '<' -> depth++
                    '>' -> depth--
                }
            } while (depth > 0 && offset < input.length)
            require(depth == 0) { "Unclosed generic type signature: $input" }
            result.append(JvmGenericTypeParser(input.substring(argumentsStart, offset)).parseArguments())
        }
    }

    private fun readUntil(delimiter: Char): String {
        val start = offset
        while (offset < input.length && input[offset] != delimiter) offset++
        require(offset < input.length) { "Unterminated type variable in JVM signature: $input" }
        val name = input.substring(start, offset)
        offset++
        require(name.isNotEmpty()) { "Empty type variable in JVM signature: $input" }
        return name
    }

    private fun expect(char: Char) {
        require(peek() == char) { "Expected '$char' at offset $offset in $input" }
        offset++
    }

    private fun peek(): Char = input.getOrNull(offset) ?: error("Unexpected end of JVM type signature: $input")
}
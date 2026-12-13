package net.msrandom.minecraftcodev.accesswidener

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.lang.model.SourceVersion

/** JST has no transitivity flag. Consume these declarations only in the receiving compilation. */
internal fun AccessModifiers.readNeoForgeInterfaceInjectionData(json: String) {
    val data = Json.parseToJsonElement(json)
    require(data is JsonObject) { "Expected a JST interface injection object" }
    for ((owner, value) in data) {
        requireBinaryName(owner)
        val interfaces = if (value is JsonArray) value else listOf(value)
        for (entry in interfaces) {
            require(entry is JsonPrimitive && entry.isString) { "Expected an interface string for $owner" }
            val signature = JstInterfaceParser(entry.content).parse()
            visitInjectedInterface(owner, signature, false)
        }
    }
}

private fun requireBinaryName(name: String) {
    require('.' !in name && SourceVersion.isName(name.replace('/', '.')) && name.none { it.isISOControl() }) {
        "Invalid JST binary name: $name"
    }
}

/** Only the outer name is slash-separated. JST uses fully qualified Java names inside '<...>'. */
private class JstInterfaceParser(private val input: String) {
    private var offset = 0

    fun parse(): String {
        val name = input.substringBefore('<')
        requireBinaryName(name)
        offset = name.length
        val signature = if (offset == input.length) name else name + arguments(1)
        skipWhitespace()
        require(offset == input.length) { invalid() }
        return signature
    }

    private fun arguments(depth: Int): String = buildString {
        require(depth <= 64 && take('<')) { invalid() }
        append('<')
        do {
            if (take('?')) {
                when {
                    keyword("extends") -> append('+')
                    keyword("super") -> append('-')
                    else -> {
                        append('*')
                        continue
                    }
                }
            }
            append(referenceType(depth))
        } while (take(','))
        require(take('>')) { invalid() }
        append('>')
    }

    private fun referenceType(depth: Int): String {
        skipWhitespace()
        val start = offset
        while (offset < input.length && (input[offset].isJavaIdentifierPart() || input[offset] == '.')) offset++
        val name = input.substring(start, offset)
        val primitive = primitives[name]
        val type = when {
            primitive != null -> primitive
            !SourceVersion.isName(name) || name.any { it.isISOControl() } -> throw IllegalArgumentException(invalid())
            // Unqualified arguments denote target type variables, e.g. Supplier<T>.
            '.' !in name -> "T$name;"
            else -> buildString {
                append('L').append(name.replace('.', '/'))
                skipWhitespace()
                if (input.getOrNull(offset) == '<') append(arguments(depth + 1))
                append(';')
            }
        }
        var dimensions = 0
        while (take('[')) {
            require(take(']') && ++dimensions <= 255) { invalid() }
        }
        require(primitive == null || dimensions > 0) { invalid() }
        return "[".repeat(dimensions) + type
    }

    private fun keyword(word: String): Boolean {
        skipWhitespace()
        if (!input.startsWith(word, offset) || input.getOrNull(offset + word.length)?.isWhitespace() != true) return false
        offset += word.length
        return true
    }

    private fun take(char: Char): Boolean {
        skipWhitespace()
        if (input.getOrNull(offset) != char) return false
        offset++
        return true
    }

    private fun skipWhitespace() {
        while (input.getOrNull(offset)?.isWhitespace() == true) offset++
    }

    private fun invalid() = "Invalid JST interface at offset $offset: $input"

    private companion object {
        val primitives = mapOf(
            "boolean" to "Z", "byte" to "B", "char" to "C", "short" to "S",
            "int" to "I", "long" to "J", "float" to "F", "double" to "D",
        )
    }
}

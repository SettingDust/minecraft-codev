package net.msrandom.minecraftcodev.accesswidener

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NeoForgeInterfaceInjectionDataTests {
    @Test
    fun `converts JVM generic signatures to JST generic names`() {
        val modifiers = AccessModifiers(namedSource = true).apply {
            visitInjectedInterface(
                "net/minecraft/Owner",
                "example/Generic<+Ljava/lang/CharSequence;[Ljava/util/Map<Ljava/lang/String;Ljava/lang/Integer;>;*>",
                false,
            )
        }

        assertEquals(
            """{"net/minecraft/Owner":["example/Generic<? extends java.lang.CharSequence, java.util.Map<java.lang.String, java.lang.Integer>[], ?>"]}""",
            modifiers.toNeoForgeInterfaceInjectionData(),
        )
    }

    @Test
    fun `preserves raw and nested binary names`() {
        val modifiers = AccessModifiers(namedSource = true).apply {
            visitInjectedInterface("net/minecraft/Owner", "example/Outer\$Inner", false)
            visitInjectedInterface("net/minecraft/Owner", "example/Generic<Ljava/util/Map\$Entry;>", false)
        }

        assertEquals(
            """{"net/minecraft/Owner":["example/Generic<java.util.Map${'$'}Entry>","example/Outer${'$'}Inner"]}""",
            modifiers.toNeoForgeInterfaceInjectionData(),
        )
    }

    @Test
    fun `rejects transitive declarations that JST JSON cannot represent`() {
        val modifiers = AccessModifiers(namedSource = true).apply {
            visitInjectedInterface("net/minecraft/Owner", "example/Api", true)
        }

        val error = assertThrows(IllegalArgumentException::class.java) {
            modifiers.toNeoForgeInterfaceInjectionData()
        }

        assertEquals(
            "NeoForge/JST interface-injection data cannot preserve transitive ClassTweaker declarations",
            error.message,
        )
    }
}
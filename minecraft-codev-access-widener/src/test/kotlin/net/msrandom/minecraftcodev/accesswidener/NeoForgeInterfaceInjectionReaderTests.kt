package net.msrandom.minecraftcodev.accesswidener

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NeoForgeInterfaceInjectionReaderTests {
    @Test
    fun acceptsBothShapesAndDeduplicatesNonTransitiveInterfaces() {
        val modifiers = AccessModifiers(namedSource = true)
        modifiers.readNeoForgeInterfaceInjectionData(
            """{"game/A":"api/I<T>","game/B":["api/J","api/J","api/K"]}""",
        )
        val injected = modifiers.classes.getValue("game/A").injectedInterfaces.single()
        assertEquals("api/I<TT;>", injected.interfaceName)
        assertFalse(injected.transitive)
        assertEquals(
            setOf("api/J", "api/K"),
            modifiers.classes.getValue("game/B").injectedInterfaces.map { it.interfaceName }.toSet(),
        )
    }

    @Test
    fun roundTripsNestedBoundsInnerClassesAndArrays() {
        val signature = "api/I<Ljava/util/Map\$Entry<Ljava/lang/String;Ljava/util/List<+[TT;>;>;-[[I*>"
        val original = AccessModifiers(namedSource = true)
        original.visitInjectedInterface("game/A", signature, false)
        val json = original.toNeoForgeInterfaceInjectionData()
        assertEquals(
            """{"game/A":["api/I<java.util.Map${'$'}Entry<java.lang.String, java.util.List<? extends T[]>>, ? super int[][], ?>"]}""",
            json,
        )
        val restored = AccessModifiers(namedSource = true)
        restored.readNeoForgeInterfaceInjectionData(json)
        assertEquals(signature, restored.classes.getValue("game/A").injectedInterfaces.single().interfaceName)
    }

    @Test
    fun rejectsInvalidShapesAndNames() {
        for (json in listOf(
            "[]", "{", """{"game/A":null}""", """{"game/A":[false]}""", """{"game/A":42}""",
            """{"game/A":{}}""", """{"game.A":"api/I"}""", """{"game//A":[]}""",
        )) {
            assertThrows(IllegalArgumentException::class.java, {
                AccessModifiers(namedSource = true).readNeoForgeInterfaceInjectionData(json)
            }, json)
        }
    }

    @Test
    fun rejectsMalformedAndExcessivelyNestedSignatures() {
        for (name in listOf(
            "", "api.I", "api/I;", "api/I<>", "api/I<T,>", "api/I<T>extra", "api/I<void>", "api/I<int>",
            "api/I<java/lang/String>", "api/I<java.util.List<T>", "api/I<? extends>", "api/I<? superX>",
            "api/I<T[>", "api/I<T${"[]".repeat(256)}>", "api/I<${"java.util.List<".repeat(1000)}T${">".repeat(1000)}>",
        )) {
            assertThrows(IllegalArgumentException::class.java, {
                AccessModifiers(namedSource = true).readNeoForgeInterfaceInjectionData("""{"game/A":"$name"}""")
            }, name)
        }
    }

    @Test
    fun rejectsConflictsWithExistingDeclarations() {
        val modifiers = AccessModifiers(namedSource = true)
        modifiers.visitInjectedInterface("game/A", "api/I<TT;>", false)
        assertThrows(UnsupportedOperationException::class.java) {
            modifiers.readNeoForgeInterfaceInjectionData("""{"game/A":"api/I<java.lang.String>"}""")
        }
    }
}

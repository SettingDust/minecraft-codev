package net.msrandom.minecraftcodev.fabric.accesswidener

import net.msrandom.minecraftcodev.accesswidener.AccessModifierResolutionData
import net.msrandom.minecraftcodev.accesswidener.AccessModifiers
import net.msrandom.minecraftcodev.core.utils.zipFileSystem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class TransitiveInterfaceInjectionTest {
    @Test
    fun dependencyOnlyContributesTransitiveInterfaces(@TempDir directory: Path) {
        val jar = directory.resolve("dependency.jar")
        val modifiers = AccessModifiers(namedSource = false, namespace = "named")
        zipFileSystem(jar, true).use { zip ->
            zip.getPath("/fabric.mod.json").writeText("""{"accessWidener":"api.ct"}""")
            zip.getPath("/api.ct").writeText(
                "classTweaker v1 named\n" +
                    "inject-interface example/Game example/Private\n" +
                    "transitive-inject-interface example/Game example/Public\n",
            )
            val data = AccessModifierResolutionData(modifiers, "named")
            assertTrue(TransitiveAccessWidenerResolutionRule().load(jar, zip, true, data))
        }
        val injected = modifiers.classes.getValue("example/Game").injectedInterfaces.single()
        assertEquals("example/Public", injected.interfaceName)
        assertTrue(injected.transitive)
    }
}

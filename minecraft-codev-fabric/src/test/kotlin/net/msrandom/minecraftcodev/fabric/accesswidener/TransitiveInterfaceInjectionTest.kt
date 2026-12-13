package net.msrandom.minecraftcodev.fabric.accesswidener

import net.fabricmc.classtweaker.api.ClassTweakerReader
import net.fabricmc.mappingio.tree.MemoryMappingTree
import net.fabricmc.tinyremapper.TinyRemapper
import net.msrandom.minecraftcodev.accesswidener.AccessModifierResolutionData
import net.msrandom.minecraftcodev.accesswidener.AccessModifiers
import net.msrandom.minecraftcodev.core.utils.zipFileSystem
import net.msrandom.minecraftcodev.fabric.mappings.AccessWidenerRemapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.bufferedReader
import kotlin.io.path.writeText

class TransitiveInterfaceInjectionTest {
    @Test
    fun remapsTransitiveOwnerInterfaceAndNestedTypeArguments(@TempDir directory: Path) {
        val jar = directory.resolve("dependency.jar")
        val remapper = TinyRemapper.newRemapper().withMappings { mappings ->
            mappings.acceptClass("i/Owner", "named/Game")
            mappings.acceptClass("i/Api", "named/Api")
            mappings.acceptClass("i/Box", "named/Box")
            mappings.acceptClass("i/Value", "named/Value")
        }.build()
        try {
            zipFileSystem(jar, true).use { zip ->
                zip.getPath("/fabric.mod.json").writeText("""{"accessWidener":"api.ct"}""")
                val ct = zip.getPath("/api.ct")
                ct.writeText(
                    "classTweaker v1 intermediary\n" +
                        "transitive-inject-interface i/Owner i/Api<Li/Box<+Li/Value;>;>\n",
                )
                AccessWidenerRemapper()(remapper, MemoryMappingTree(), zip, "intermediary", "named")
                val modifiers = AccessModifiers(namedSource = false, namespace = "named")
                ct.bufferedReader().use { ClassTweakerReader.create(modifiers).read(it, "named") }
                val injected = modifiers.classes.getValue("named/Game").injectedInterfaces.single()
                assertEquals("named/Api<Lnamed/Box<+Lnamed/Value;>;>", injected.interfaceName)
                assertTrue(injected.transitive)
            }
        } finally {
            remapper.finish()
        }
    }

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

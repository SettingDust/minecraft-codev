package net.msrandom.minecraftcodev.fabric.accesswidener

import net.msrandom.minecraftcodev.core.utils.zipFileSystem
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class FabricInterfaceInjectionCacheTest {
    @Test
    fun replacingOnlyEmbeddedClassTweakerInvalidatesCacheWithoutReExporting(@TempDir project: Path) {
        project.resolve("settings.gradle").writeText("rootProject.name = 'fabric-ct-cache'")
        project.resolve("build.gradle").writeText("""
            plugins { id "minecraft-codev-fabric" apply false }
            tasks.register("widen", net.msrandom.minecraftcodev.accesswidener.AccessWiden) {
                inputFile.set(layout.projectDirectory.file("input.jar"))
                accessWideners.from("local.ct", "dependency.jar")
                neoForgeInterfaceInjectionData.set(layout.projectDirectory.file("local.json"))
                outputFile.set(layout.projectDirectory.file("output.jar"))
                cacheDirectory.set(layout.projectDirectory.dir("cache"))
            }
        """.trimIndent())
        project.resolve("local.ct").writeText("classTweaker v1 named\ninject-interface example/Game example/Local\n")
        zipFileSystem(project.resolve("input.jar"), true).use { zip ->
            val owner = ClassWriter(0).apply {
                visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Game", null, "java/lang/Object", null)
                visitEnd()
            }
            zip.getPath("/example").createDirectories().resolve("Game.class").writeBytes(owner.toByteArray())
        }

        fun dependency(argument: String?) {
            JarOutputStream(project.resolve("dependency.jar").outputStream()).use { jar ->
                fun entry(name: String, text: String) {
                    jar.putNextEntry(JarEntry(name).apply { time = 0 })
                    jar.write(text.toByteArray())
                    jar.closeEntry()
                }
                entry("fabric.mod.json", """{"accessWidener":"api.ct"}""")
                val rule = argument?.let { "transitive-inject-interface example/Game example/Api<Lexample/$it;>\n" }
                entry("api.ct", "classTweaker v1 named\n" + rule.orEmpty())
            }
        }

        val runner = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
        fun checkOutput(argument: String?, hit: Boolean = false) {
            val args = listOf("widen", "--offline", "--no-build-cache")
            val result = runner.withArguments(if (hit) args + "--rerun-tasks" else args).build()
            assertEquals(TaskOutcome.SUCCESS, result.task(":widen")?.outcome)
            assertEquals(hit, result.output.contains("Cache hit for access-widen-"), result.output)
            assertEquals("""{"example/Game":["example/Local"]}""", project.resolve("local.json").readText())
            zipFileSystem(project.resolve("output.jar")).use { zip ->
                val node = ClassNode()
                ClassReader(zip.getPath("/example/Game.class").readBytes()).accept(node, ClassReader.SKIP_CODE)
                val expected = listOfNotNull("example/Local", argument?.let { "example/Api" })
                assertEquals(expected.sorted(), node.interfaces.sorted())
                val signature = node.interfaces.joinToString("", prefix = "Ljava/lang/Object;") {
                    if (it == "example/Api") "Lexample/Api<Lexample/$argument;>;" else "Lexample/Local;"
                }
                assertEquals(signature, node.signature)
            }
        }

        dependency("First")
        checkOutput("First")
        checkOutput("First", hit = true)
        dependency("Other")
        checkOutput("Other")
        dependency(null)
        checkOutput(null)
        checkOutput(null, hit = true)
    }
}

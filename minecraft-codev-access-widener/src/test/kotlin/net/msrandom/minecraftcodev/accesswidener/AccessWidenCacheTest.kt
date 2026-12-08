package net.msrandom.minecraftcodev.accesswidener

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

class AccessWidenCacheTest {
    @Test
    fun reportsWholeJarAndClassHits(@TempDir project: Path) {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'aw-cache'")
        Files.writeString(project.resolve("build.gradle"), """
            plugins { id "minecraft-codev-access-widener" apply false }
            tasks.register("widen", net.msrandom.minecraftcodev.accesswidener.AccessWiden) {
                inputFile.set(layout.projectDirectory.file("input.jar"))
                accessWideners.from(layout.projectDirectory.file("test.accesswidener"))
                outputFile.set(layout.projectDirectory.file("output.jar"))
            }
        """.trimIndent())
        Files.writeString(project.resolve("test.accesswidener"), "accessWidener v2 named\naccessible class example/Owner\n")
        val owner = ClassWriter(0).apply {
            visit(Opcodes.V1_8, Opcodes.ACC_FINAL, "example/Owner", null, "java/lang/Object", null)
            visitEnd()
        }.toByteArray()
        fun writeInput(resource: String) {
            JarOutputStream(Files.newOutputStream(project.resolve("input.jar"))).use { jar ->
                jar.putNextEntry(JarEntry("example/Owner.class"))
                jar.write(owner)
                jar.closeEntry()
                jar.putNextEntry(JarEntry("marker.txt"))
                jar.write(resource.toByteArray())
            }
        }
        val runner = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
            .withArguments("widen", "--offline", "--no-build-cache", "--rerun-tasks")
        writeInput("first")
        val cold = runner.build().output
        assertTrue(cold.contains("Access widener class cache hits 0/1 (0.0%)"), cold)
        val warm = runner.build().output
        assertTrue(warm.contains("Cache hit for access-widen-") && warm.contains("cache hits 1/1 (100.0%)"), warm)
        writeInput("second")
        val partial = runner.build().output
        assertTrue(partial.contains("Access widener class cache hits 1/1 (100.0%)"), partial)
        Files.writeString(project.resolve("test.accesswidener"), "accessWidener v2 named\naccessible class example/Owner\naccessible class example/Unrelated\n")
        val changedRules = runner.build().output
        assertTrue(changedRules.contains("Access widener class cache hits 1/1 (100.0%)"), changedRules)
        JarFile(project.resolve("output.jar").toFile()).use { jar ->
            val access = jar.getInputStream(jar.getJarEntry("example/Owner.class")).use { ClassReader(it).access }
            assertTrue(access and Opcodes.ACC_PUBLIC != 0)
        }
    }
}

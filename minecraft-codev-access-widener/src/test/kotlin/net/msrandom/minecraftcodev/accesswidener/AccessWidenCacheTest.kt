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
import javax.tools.ToolProvider

class AccessWidenCacheTest {
    @Test
    fun cachesOnlyWholeJarsAndRebuildsForChangedInputs(@TempDir project: Path) {
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'aw-cache'")
        Files.writeString(project.resolve("build.gradle"), """
            plugins { id "minecraft-codev-access-widener" apply false }
            tasks.register("widen", net.msrandom.minecraftcodev.accesswidener.AccessWiden) {
                inputFile.set(layout.projectDirectory.file("input.jar"))
                accessWideners.from(layout.projectDirectory.file("test.accesswidener"))
                dependencyInterfaceInjections.from(layout.projectDirectory.file("api.json"))
                neoForgeInterfaceInjectionData.set(layout.projectDirectory.file("local.json"))
                outputFile.set(layout.projectDirectory.file("output.jar"))
                cacheDirectory.set(layout.projectDirectory.dir("cache"))
            }
        """.trimIndent())
        Files.writeString(project.resolve("test.accesswidener"), "accessWidener v2 named\naccessible class example/Owner\n")
        val api = project.resolve("api.json")
        Files.writeString(api, "{}")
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
        assertTrue(!cold.contains("Cache hit for access-widen-"), cold)
        val warm = runner.build().output
        assertTrue(warm.contains("Cache hit for access-widen-"), warm)
        writeInput("second")
        val partial = runner.build().output
        assertTrue(!partial.contains("Cache hit for access-widen-"), partial)
        Files.writeString(project.resolve("test.accesswidener"), "accessWidener v2 named\nextendable class example/Owner\n")
        val changedRules = runner.build().output
        assertTrue(!changedRules.contains("Cache hit for access-widen-"), changedRules)
        JarFile(project.resolve("output.jar").toFile()).use { jar ->
            val access = jar.getInputStream(jar.getJarEntry("example/Owner.class")).use { ClassReader(it).access }
            assertTrue(access and Opcodes.ACC_PUBLIC != 0)
            assertTrue(access and Opcodes.ACC_FINAL == 0)
            assertTrue(jar.getInputStream(jar.getJarEntry("marker.txt")).use { it.readBytes().decodeToString() } == "second")
        }
        assertTrue(Files.notExists(project.resolve("cache/access-classes-v5")))
        assertTrue(Files.notExists(project.resolve("cache/access-inner-classes-v1")))
        Files.writeString(api, """{"example/Owner":"example/DependencyApi"}""")
        val changedData = runner.build().output
        assertTrue(!changedData.contains("Cache hit for access-widen-"), changedData)
        JarFile(project.resolve("output.jar").toFile()).use { jar ->
            val interfaces = jar.getInputStream(jar.getJarEntry("example/Owner.class")).use { ClassReader(it).interfaces }
            assertTrue(interfaces.contentEquals(arrayOf("example/DependencyApi")))
        }
        assertTrue(Files.readString(project.resolve("local.json")) == "{}")
        assertTrue(runner.build().output.contains("Cache hit for access-widen-"))
    }

    @Test
    fun `nested accessibility survives injection and fallback changes`(@TempDir project: Path) {
        val compiler = ToolProvider.getSystemJavaCompiler()
        val source = project.resolve("Outer.java")
        Files.writeString(source, """
            package example;
            public class Outer {
                private static class Inner { private static class Deep {} }
            }
        """.trimIndent())
        val classes = Files.createDirectory(project.resolve("classes"))
        check(compiler.run(null, null, null, "-d", classes.toString(), source.toString()) == 0)
        val deep = "example/Outer\$Inner\$Deep"
        JarOutputStream(Files.newOutputStream(project.resolve("input.jar"))).use { jar ->
            for (name in listOf("example/Outer", "example/Outer\$Inner", deep)) {
                jar.putNextEntry(JarEntry("$name.class"))
                Files.copy(classes.resolve("$name.class"), jar)
            }
        }
        Files.writeString(project.resolve("rules.accesswidener"),
            "accessWidener v2 named\naccessible class example/Outer\$Inner\naccessible class $deep\n")
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'nested-aw'")
        Files.writeString(project.resolve("build.gradle"), """
            plugins { id "minecraft-codev-access-widener" apply false }
            tasks.register("widen", net.msrandom.minecraftcodev.accesswidener.AccessWiden) {
                inputFile.set(file("input.jar"))
                accessWideners.from("rules.accesswidener", "dep.jar")
                if (!providers.gradleProperty("skipEmbedded").isPresent()) dependencyInterfaceInjections.from("dep.jar")
                neoForgeInterfaceInjectionData.set(file("local.json"))
                outputFile.set(file("output.jar"))
                cacheDirectory.set(file("cache"))
            }
        """.trimIndent())
        val output = project.resolve("output.jar")
        val runner = GradleRunner.create().withProjectDir(project.toFile()).withPluginClasspath()
        fun verify(api: String, selected: Boolean = true) {
            JarOutputStream(Files.newOutputStream(project.resolve("dep.jar"))).use { jar ->
                jar.putNextEntry(JarEntry("META-INF/interfaceinjection.json"))
                jar.write("""{"$deep":"$api"}""".toByteArray())
            }
            val args = listOf("widen", "--offline", "--no-build-cache", "--rerun-tasks")
            runner.withArguments(if (selected) args else args + "-PskipEmbedded").build()
            JarFile(output.toFile()).use { jar ->
                val actual = jar.getInputStream(jar.getJarEntry("$deep.class")).use { ClassReader(it).interfaces.toList() }
                org.junit.jupiter.api.Assertions.assertEquals(if (selected) listOf(api) else emptyList(), actual)
            }
            assertTrue(Files.readString(project.resolve("local.json")) == "{}")
        }
        verify("java/lang/Runnable")
        val use = project.resolve("Use.java")
        Files.writeString(use, "package client; class Use { Runnable test(example.Outer.Inner.Deep value) { return value; } }")
        assertTrue(compiler.run(null, null, null, "-classpath", output.toString(), use.toString()) == 0)
        verify("java/io/Serializable")
        verify("java/io/Serializable", selected = false)
    }
}

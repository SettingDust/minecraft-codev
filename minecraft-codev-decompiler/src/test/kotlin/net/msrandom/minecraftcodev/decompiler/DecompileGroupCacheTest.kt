package net.msrandom.minecraftcodev.decompiler

import net.msrandom.minecraftcodev.core.utils.ClassResultCache
import net.msrandom.minecraftcodev.decompiler.task.DECOMPILE_OPERATION_VERSION
import net.msrandom.minecraftcodev.decompiler.task.Decompile
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.java.decompiler.main.decompiler.BaseDecompiler
import org.jetbrains.java.decompiler.main.decompiler.SingleFileSaver
import org.jetbrains.java.decompiler.main.decompiler.PrintStreamLogger
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipFile
import javax.tools.ToolProvider

class DecompileGroupCacheTest {
    @Test
    fun fingerprintsLibraryDirectoriesWhenTheyAppear(@TempDir directory: Path) {
        val project = ProjectBuilder.builder().withProjectDir(directory.toFile()).build()
        val task = project.tasks.create("decompileFixture", Decompile::class.java)
        val input = directory.resolve("input.jar")
        JarOutputStream(Files.newOutputStream(input)).use { jar ->
            jar.putNextEntry(JarEntry("fixture.txt"))
            jar.write(1)
            jar.closeEntry()
        }
        val library = directory.resolve("classes")
        val cache = directory.resolve("cache")
        task.inputFile.set(input.toFile())
        task.outputFile.set(directory.resolve("sources.jar").toFile())
        task.cacheDirectory.set(cache.toFile())
        task.classpath.from(library.toFile())

        fun cacheEntries() = Files.list(cache.resolve("cached-operations/decompile-$DECOMPILE_OPERATION_VERSION")).use { it.count() }
        assertEquals(setOf(library.toFile()), task.classpath.files)
        task.decompile()
        assertEquals(1L, cacheEntries())
        Files.createDirectory(library)
        task.decompile()
        assertEquals(2L, cacheEntries())
        task.decompile()
        assertEquals(2L, cacheEntries())
    }

    @Test
    fun comparesColdWarmAndPartialVineflowerOutput(@TempDir directory: Path) {
        val input = directory.resolve("input.jar")
        val source = directory.resolve("A.java")
        val classes = Files.createDirectory(directory.resolve("classes"))
        val independent = "B\$Independent"
        fun compile(value: Int, resource: String) {
            Files.writeString(source, """
                class A { static class Inner { int value() { return $value; } } }
                class $independent { int value() { return 23; } }
                class Dep { int value(A.Inner nested) { return nested.value(); } }
            """.trimIndent())
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-g", "--release", "8", "-d", classes.toString(), source.toString()))
            JarOutputStream(Files.newOutputStream(input)).use { jar ->
                Files.list(classes).use { entries ->
                    entries.sorted().forEach {
                        jar.putNextEntry(JarEntry(it.fileName.toString()))
                        Files.copy(it, jar)
                        jar.closeEntry()
                    }
                }
                for ((name, text) in mapOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\n\r\n", "assets/data.txt" to resource)) {
                    jar.putNextEntry(JarEntry(name))
                    jar.write(text.toByteArray())
                    jar.closeEntry()
                }
            }
        }

        fun entries(output: Path) = ZipFile(output.toFile()).use { zip ->
            zip.entries().asSequence().associate { entry ->
                entry.name to (zip.getInputStream(entry).use { it.readBytes().toList() } to entry.extra?.toList())
            }
        }
        val firstLibrary = Files.createDirectory(directory.resolve("first"))
        val secondLibrary = Files.createDirectory(directory.resolve("second"))
        fun verify(hits: String, libraries: List<Path> = listOf(firstLibrary, secondLibrary)) {
            val cached = directory.resolve("cached.jar")
            val reference = directory.resolve("reference.jar")
            val cache = ClassResultCache(directory.resolve("cache"))
            SourcesGenerator.decompile(input, cached, libraries, cache)
            SingleFileSaver(reference.toFile()).use { saver ->
                val baseline = BaseDecompiler(saver, mapOf(IFernflowerPreferences.BYTECODE_SOURCE_MAPPING to "1"),
                    PrintStreamLogger(System.err))
                libraries.forEach { baseline.addLibrary(it.toFile()) }
                baseline.addSource(input.toFile())
                baseline.decompileContext()
            }
            assertEquals(hits, cache.summary())
            val result = entries(cached)
            assertEquals(entries(reference), result)
            assertTrue(result.getValue("A.java").first.toByteArray().decodeToString().contains("class Inner"))
            assertTrue("assets/data.txt" in result && "META-INF/MANIFEST.MF" in result)
        }

        compile(1, "one")
        verify("0/3 (0.0%)")
        verify("3/3 (100.0%)")
        compile(1, "two")
        verify("3/3 (100.0%)")
        compile(2, "two")
        verify("1/3 (33.3%)")
        verify("0/3 (0.0%)", listOf(secondLibrary, firstLibrary))
        Files.writeString(firstLibrary.resolve("marker"), "changed")
        verify("0/3 (0.0%)")
    }
}

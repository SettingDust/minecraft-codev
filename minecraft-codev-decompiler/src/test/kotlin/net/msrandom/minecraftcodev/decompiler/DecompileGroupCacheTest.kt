package net.msrandom.minecraftcodev.decompiler

import net.msrandom.minecraftcodev.core.utils.ClassResultCache
import net.msrandom.minecraftcodev.decompiler.task.DECOMPILE_OPERATION_VERSION
import net.msrandom.minecraftcodev.decompiler.task.Decompile
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.java.decompiler.main.decompiler.BaseDecompiler
import org.jetbrains.java.decompiler.main.decompiler.PrintStreamLogger
import org.jetbrains.java.decompiler.main.decompiler.SingleFileSaver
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
    private fun entries(output: Path) = ZipFile(output.toFile()).use { zip ->
        zip.entries().asSequence().associate { entry ->
            entry.name to (zip.getInputStream(entry).use { it.readBytes().toList() } to entry.extra?.toList())
        }
    }

    @Test
    fun sharesCacheAcrossProjectsAndInvalidatesOnlyAffectedGroups(@TempDir directory: Path) {
        val home = Files.createDirectory(directory.resolve("gradle-home"))
        fun project(name: String): Decompile {
            val dir = Files.createDirectory(directory.resolve(name))
            val project = ProjectBuilder.builder().withProjectDir(dir.toFile()).withGradleUserHomeDir(home.toFile()).build()
            return project.tasks.register("decompileFixture", Decompile::class.java).get().apply {
                inputFile.set(dir.resolve("input.jar").toFile())
                outputFile.set(dir.resolve("sources.jar").toFile())
            }
        }
        val first = project("first")
        val second = project("second")
        val cache = first.cacheDirectory.get().asFile.toPath()
        assertEquals(cache, second.cacheDirectory.get().asFile.toPath())
        val groupCache = cache.resolve("vineflower-groups-$DECOMPILE_OPERATION_VERSION")
        fun count() = Files.walk(groupCache).use { files -> files.filter { Files.isRegularFile(it) }.count() }
        fun compile(output: Path, text: String, libraries: List<Path> = emptyList()) {
            val source = directory.resolve("Child.java")
            Files.writeString(source, text)
            val cp = libraries.joinToString(java.io.File.pathSeparator)
            assertEquals(
                0,
                ToolProvider.getSystemJavaCompiler().run(
                    null, null, null,
                    "-g", "--release", "8", "-classpath", cp, "-d", output.toString(), source.toString(),
                ),
            )
        }
        val lib = Files.createDirectory(directory.resolve("lib"))
        val other = Files.createDirectory(directory.resolve("other"))
        compile(lib, "class Base { public int value() { return 1; } } class Middle extends Base {}")
        compile(other, "class Base { public int value() { return 2; } }")
        val classes = Files.createDirectory(directory.resolve("classes"))
        fun pack(task: Decompile, declaration: String, interfaces: String = "") {
            compile(
                classes,
                """
                $declaration extends Middle$interfaces { public int test() { return value(); } }
                class Unrelated { String text() { return "unchanged"; } }
                """.trimIndent(),
                listOf(lib),
            )
            JarOutputStream(Files.newOutputStream(task.inputFile.get().asFile.toPath())).use { jar ->
                for (name in listOf("Child", "Unrelated")) {
                    jar.putNextEntry(JarEntry("$name.class"))
                    Files.copy(classes.resolve("$name.class"), jar)
                    jar.closeEntry()
                }
            }
        }
        fun check(task: Decompile, expected: Long, libraries: List<Path>) {
            task.classpath.setFrom(libraries.map { it.toFile() })
            task.decompile()
            assertEquals(expected, count())
            val reference = directory.resolve("cold.jar")
            SourcesGenerator.decompile(task.inputFile.get().asFile.toPath(), reference, libraries)
            assertEquals(entries(reference), entries(task.outputFile.get().asFile.toPath()))
        }
        val original = listOf(lib, other)
        pack(first, "class Child")
        check(first, 2, original)
        // A second root project should share both the whole-jar and per-group stores.
        Files.copy(first.inputFile.get().asFile.toPath(), second.inputFile.get().asFile.toPath())
        check(second, 2, original)
        val operations = cache.resolve("cached-operations/decompile-$DECOMPILE_OPERATION_VERSION")
        assertEquals(1L, Files.list(operations).use { it.count() })
        compile(lib, "class Extra {}")
        // The whole-jar key changed, but both source groups from the first project still match.
        val replay = ClassResultCache(groupCache)
        val replayJar = directory.resolve("replay.jar")
        SourcesGenerator.decompile(second.inputFile.get().asFile.toPath(), replayJar, original, replay)
        assertEquals("2/2 (100.0%)", replay.summary())
        assertEquals(entries(first.outputFile.get().asFile.toPath()), entries(replayJar))
        check(second, 2, original)
        check(second, 3, original.reversed())
        compile(other, "class Base { public int value() { return 3; } }")
        check(second, 4, original.reversed())
        check(second, 4, original)
        pack(second, "public class Child")
        check(second, 5, original)
        pack(second, "public class Child", " implements java.io.Serializable")
        check(second, 6, original)

        val archive = directory.resolve("library.jar")
        JarOutputStream(Files.newOutputStream(archive)).use { jar ->
            for (name in listOf("Base.class", "Middle.class")) {
                jar.putNextEntry(JarEntry(name))
                Files.copy(lib.resolve(name), jar)
                jar.closeEntry()
            }
        }
        check(second, 6, listOf(archive))
        val newer = Files.readAllBytes(lib.resolve("Base.class"))
        newer[7] = 127 // unknown class file major version
        Files.write(lib.resolve("Base.class"), newer)
        assertTrue(decompileGroups(second.inputFile.get().asFile.toPath(), original).isEmpty())
    }

    @Test
    fun fingerprintsLibraryDirectoriesWhenTheyAppear(@TempDir directory: Path) {
        val project = ProjectBuilder.builder().withProjectDir(directory.toFile()).build()
        val task = project.tasks.register("decompileFixture", Decompile::class.java).get()
        assertEquals(project.gradle.gradleUserHomeDir.resolve("caches/minecraft-codev"), task.cacheDirectory.get().asFile)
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
            Files.writeString(
                source,
                """
                class A { static class Inner { int value() { return $value; } } }
                class $independent { String name; int value() { return 23; } }
                class Dep { int value(A.Inner nested) { return nested.value(); } }
                """.trimIndent(),
            )
            assertEquals(
                0,
                ToolProvider.getSystemJavaCompiler().run(
                    null, null, null,
                    "-g", "--release", "8", "-d", classes.toString(), source.toString(),
                ),
            )
            JarOutputStream(Files.newOutputStream(input)).use { jar ->
                Files.list(classes).use { entries ->
                    jar.setLevel(if (resource == "one") 1 else 9)
                    entries.sorted(if (resource == "one") naturalOrder() else reverseOrder()).forEach {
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

        val firstLibrary = Files.createDirectory(directory.resolve("first"))
        val secondLibrary = Files.createDirectory(directory.resolve("second"))
        fun verify(hits: String, libraries: List<Path> = listOf(firstLibrary, secondLibrary)) {
            val cached = directory.resolve("cached.jar")
            val reference = directory.resolve("reference.jar")
            val cache = ClassResultCache(directory.resolve("cache"))
            SourcesGenerator.decompile(input, cached, libraries, cache)
            SingleFileSaver(reference.toFile()).use { saver ->
                val baseline = BaseDecompiler(
                    saver,
                    mapOf(IFernflowerPreferences.BYTECODE_SOURCE_MAPPING to "1"),
                    PrintStreamLogger(System.err),
                )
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
        verify("3/3 (100.0%)", listOf(secondLibrary, firstLibrary))
        Files.writeString(firstLibrary.resolve("marker"), "changed")
        verify("3/3 (100.0%)")
        Files.writeString(firstLibrary.resolve("fernflower_abstract_parameter_names.txt"), "")
        verify("0/3 (0.0%)")
    }
}

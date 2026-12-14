package net.msrandom.minecraftcodev.decompiler

import org.objectweb.asm.ClassReader
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/** First library wins, as in Vineflower StructContext. Only read classes used by the input. */
internal class LibraryIndex : AutoCloseable {
    class Entry(val hash: ByteArray, val parents: List<String>)

    private val archives = mutableListOf<ZipFile>()
    private val readers = mutableMapOf<String, () -> ByteArray>()
    private val resolved = mutableMapOf<String, Entry>()
    val metadata = mutableListOf<ByteArray>()

    fun add(path: Path): Boolean {
        if (Files.isDirectory(path)) {
            Files.walk(path).use { paths ->
                for (file in paths.iterator()) {
                    if (!Files.isRegularFile(file)) continue
                    val name = path.relativize(file).joinToString("/")
                    // DirectoryContextSource may recursively load child archives in filesystem order.
                    if (name.endsWith(".jar") || name.endsWith(".zip")) return false
                    register(name) { Files.readAllBytes(file) }
                }
            }
        } else {
            val name = path.fileName.toString()
            if (!name.endsWith(".jar") && !name.endsWith(".zip")) return false
            val zip = ZipFile(path.toFile())
            archives += zip
            for (entry in zip.entries().asSequence()) {
                if (entry.name.startsWith("META-INF/versions/")) continue
                register(entry.name) { zip.getInputStream(entry).use { it.readBytes() } }
            }
        }
        return true
    }

    private fun register(path: String, read: () -> ByteArray) {
        if (path == "fernflower_abstract_parameter_names.txt") metadata += fingerprint(read())
        if (path.endsWith(".class")) readers.putIfAbsent(path.removeSuffix(".class"), read)
    }

    fun lookup(name: String): Entry? {
        val read = readers[name] ?: return null
        return resolved.getOrPut(name) {
            val bytes = read()
            val reader = ClassReader(bytes)
            require(reader.className == name) { "Unexpected library class ${reader.className} at $name" }
            Entry(fingerprint(bytes), listOfNotNull(reader.superName) + reader.interfaces)
        }
    }

    override fun close() {
        archives.forEach { it.close() }
    }
}

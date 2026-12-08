package net.msrandom.minecraftcodev.remapper

import com.dynatrace.hash4j.hashing.Hashing
import net.fabricmc.tinyremapper.TinyRemapper
import net.msrandom.minecraftcodev.core.utils.ClassResultCache
import net.msrandom.minecraftcodev.core.utils.RawJarHashes
import net.msrandom.minecraftcodev.core.utils.operationCacheKey
import org.gradle.api.logging.Logging
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.Locale
import java.util.zip.ZipFile

private val cacheLogger = Logging.getLogger("MinecraftCodevRemap")
private fun digest(bytes: ByteArray) = Hashing.xxh3_128().hashBytesTo128Bits(bytes).toByteArray()

internal class RemapClassCache private constructor(
    private val store: ClassResultCache,
    private val context: ByteArray,
    private val keys: Map<String, ByteArray>,
    private val complex: Set<String>,
    private val fullContext: ByteArray,
) {
    private val hits = HashMap<String, ByteArray>()
    private var outputs = emptyMap<String, String>()

    private fun context(name: String) = if (name in complex) fullContext else context

    fun prepare(remapper: TinyRemapper): Boolean {
        outputs = keys.keys.associateBy { remapper.environment.remapper.map(it) }
        if (outputs.size != keys.size) return false
        for ((name, key) in keys) {
            val entry = store.lookup(context(name), key) ?: continue
            if (entry.size <= 16) continue
            val bytes = entry.copyOfRange(16, entry.size)
            if (digest(bytes).contentEquals(entry.copyOf(16))) hits[name] = bytes
        }
        return true
    }

    // TinyRemapper still analyzes every input. On a hit ASM skips fields and method
    // bodies, and the output consumer substitutes the previously transformed class.
    fun visitor(name: String, next: ClassVisitor): ClassVisitor = if (name !in hits) next else object : ClassVisitor(Opcodes.ASM9) {
        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
            next.visit(version, access, name, signature, superName, interfaces)
        }
        override fun visitEnd() = next.visitEnd()
    }

    fun result(output: String, bytes: ByteArray): ByteArray {
        val name = outputs.getValue(output)
        hits[name]?.let { return it }
        try {
            store.store(context(name), keys.getValue(name), digest(bytes) + bytes)
        } catch (failure: IOException) {
            cacheLogger.info("Could not store remapped class {}", name, failure)
        }
        return bytes
    }

    fun log() {
        val ratio = if (keys.isEmpty()) 0.0 else 100.0 * hits.size / keys.size
        cacheLogger.lifecycle(String.format(Locale.ROOT, "Remap class cache hits %d/%d (%.1f%%)", hits.size, keys.size, ratio))
    }

    companion object {
        fun scan(input: Path, directory: Path, mappings: Path, source: String, target: String, classpath: Iterable<File>): RemapClassCache? {
            val raw = linkedMapOf<String, ByteArray>()
            val shape = Hashing.xxh3_128().hashStream()
            val all = Hashing.xxh3_128().hashStream()
            val complex = mutableSetOf<String>()
            ZipFile(input.toFile()).use { zip ->
                val entries = zip.entries().asSequence().filter { !it.isDirectory }.sortedBy { it.name }.toList()
                if (entries.any { it.name.startsWith("META-INF/versions/") || it.name.endsWith("refmap.json") || it.name.endsWith(".kotlin_module") }) return null
                RawJarHashes(input).use { hashes ->
                    for (entry in entries.filter { it.name.endsWith(".class") }) {
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        val reader = ClassReader(bytes)
                        val name = reader.className
                        val constants = bytes.toString(Charsets.ISO_8859_1)
                        if (entry.name != "$name.class" || name in raw || reader.access and Opcodes.ACC_MODULE != 0 ||
                            "org/spongepowered/asm/mixin/" in constants || "Lkotlin/Metadata;" in constants) return null
                        val writer = ClassWriter(0)
                        var bridge = false
                        val visitor = object : ClassVisitor(Opcodes.ASM9, writer) {
                            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?) =
                                super.visitMethod(access, name, descriptor, signature, exceptions).also {
                                    if (access and Opcodes.ACC_BRIDGE != 0) bridge = true
                                }
                        }
                        reader.accept(visitor, ClassReader.SKIP_CODE)
                        val fingerprint = hashes.fingerprint(entry.name)
                        raw[name] = fingerprint
                        all.putString(name).putByteArray(fingerprint)
                        val simple = !bridge && reader.superName == "java/lang/Object" && reader.interfaces.isEmpty() &&
                            reader.access and Opcodes.ACC_INTERFACE == 0
                        if (!simple) complex.add(name)
                        shape.putString(name).putByteArray(if (simple) digest(writer.toByteArray()) else fingerprint)
                    }
                }
            }
            val context = operationCacheKey(buildList<Any> {
                add("remap-class-v1-$REMAP_OPERATION_VERSION")
                add(source)
                add(target)
                add(mappings)
                addAll(classpath.map(File::toPath))
                add(shape.get().toString())
            })
            return RemapClassCache(ClassResultCache(directory.resolve("remap-classes")), context.toByteArray(), raw, complex, context.toByteArray() + all.get().toByteArray())
        }
    }
}

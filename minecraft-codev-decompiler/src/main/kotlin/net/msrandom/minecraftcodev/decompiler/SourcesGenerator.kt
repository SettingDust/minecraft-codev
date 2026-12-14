package net.msrandom.minecraftcodev.decompiler

import net.msrandom.minecraftcodev.core.utils.ClassResultCache
import net.msrandom.minecraftcodev.core.utils.operationCacheKey
import org.jetbrains.java.decompiler.main.Fernflower
import org.jetbrains.java.decompiler.main.decompiler.SingleFileSaver
import org.jetbrains.java.decompiler.main.extern.IFernflowerLogger
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences
import org.jetbrains.java.decompiler.struct.StructClass
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Path

object SourcesGenerator {
    private val options = mapOf(IFernflowerPreferences.BYTECODE_SOURCE_MAPPING to "1")

    internal val environment by lazy {
        val implementation = Path.of(Fernflower::class.java.protectionDomain.codeSource.location.toURI())
        operationCacheKey(listOf(implementation, options.toSortedMap().toString(), System.lineSeparator()))
    }

    fun decompile(input: Path, output: Path, classpath: Collection<Path>) =
        decompile(input, output, classpath, null)

    internal fun decompile(input: Path, output: Path, classpath: Collection<Path>, cache: ClassResultCache?) {
        val groups = if (cache == null) emptyMap() else decompileGroups(input, classpath)
        val pending = mutableMapOf<GroupKey, ByteArray>()
        val logger = object : IFernflowerLogger() {
            @Volatile var failed = false
            override fun writeMessage(message: String, severity: Severity) {
                if (severity == Severity.ERROR) failed = true
            }
            override fun writeMessage(message: String, severity: Severity, t: Throwable?) =
                writeMessage(message, severity)
        }
        val saver = object : SingleFileSaver(output.toFile()) {
            override fun saveClassEntry(path: String, archive: String, qualifiedName: String, entry: String, content: String?, mapping: IntArray?) {
                super.saveClassEntry(path, archive, qualifiedName, entry, content, mapping)
                val key = groups[qualifiedName] ?: return
                if (content != null) pending[key] = encode(content, mapping)
            }

            fun replay(qualifiedName: String, entry: String, bytes: ByteArray) {
                DataInputStream(bytes.inputStream()).use { stream ->
                    val count = stream.readInt()
                    val mapping = if (count < 0) null else IntArray(count) { stream.readInt() }
                    super.saveClassEntry("", input.fileName.toString(), qualifiedName, entry, stream.readBytes().toString(Charsets.UTF_8), mapping)
                }
            }
        }
        saver.use {
            val engine = object : Fernflower(saver, options, logger) {
                override fun getClassEntryName(cl: StructClass, entry: String): String? {
                    val outputName = super.getClassEntryName(cl, entry) ?: return null
                    val key = groups[cl.qualifiedName] ?: return outputName
                    val bytes = cache?.lookup(key.context, key.input) ?: return outputName
                    // ContextUnit has opened the archive and copied its resource entries.
                    // Returning null leaves this root out of the parallel decompilation queue.
                    saver.replay(cl.qualifiedName, outputName, bytes)
                    return null
                }
            }
            try {
                classpath.forEach { engine.addLibrary(it.toFile()) }
                engine.addSource(input.toFile())
                engine.decompileContext()
            } finally {
                engine.clearContext()
            }
        }
        if (!logger.failed) pending.forEach { (key, bytes) -> cache?.store(key.context, key.input, bytes) }
    }

    private fun encode(content: String, mapping: IntArray?): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { stream ->
            stream.writeInt(mapping?.size ?: -1)
            mapping?.forEach(stream::writeInt)
            stream.write(content.toByteArray())
        }
        return bytes.toByteArray()
    }
}

package net.msrandom.minecraftcodev.decompiler

import com.dynatrace.hash4j.hashing.Hashing
import net.msrandom.minecraftcodev.core.utils.RawJarHashes
import net.msrandom.minecraftcodev.core.utils.operationCacheKey
import org.objectweb.asm.ClassReader
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

internal class GroupKey(val context: ByteArray, val input: ByteArray)

internal fun decompileGroups(input: Path, libraries: Collection<Path>): Map<String, GroupKey> {
    if (!Files.isRegularFile(input)) return emptyMap()
    val classpath = libraries.flatMap { listOf(it.fileName.toString(), it) }
    val common = Hashing.xxh3_128().hashStream().putString(operationCacheKey(classpath))
        .putString(System.getProperty("java.runtime.version"))
    val full = Hashing.xxh3_128().hashStream()
    val parents = mutableMapOf<String, String>()
    val related = mutableSetOf<String>()
    val fingerprints = linkedMapOf<String, ByteArray>()
    val independent = mutableSetOf<String>()

    fun root(name: String): String {
        var current = name
        while (true) {
            val parent = parents[current] ?: return current
            parents[parent]?.let { parents[current] = it }
            current = parent
        }
    }

    fun join(member: String, owner: String?) {
        if (owner == null) return
        related += member
        related += owner
        val from = root(member)
        val to = root(owner)
        if (from != to) parents[from] = to
    }

    ZipFile(input.toFile()).use { zip ->
        RawJarHashes(input).use { raw ->
            for (entry in zip.entries().asSequence()) {
                val name = entry.name
                if (name.startsWith("META-INF/versions/")) return emptyMap()
                if (!name.endsWith(".class")) {
                    if (name.endsWith("fernflower_abstract_parameter_names.txt") || name == "META-INF/MANIFEST.MF") {
                        common.putString(name).putByteArray(raw.fingerprint(name))
                    }
                    continue
                }

                val className = name.removeSuffix(".class")
                val node = ClassNode()
                val references = mutableSetOf<String>()
                val visitor = ClassRemapper(node, object : Remapper() {
                    override fun map(internalName: String): String {
                        references += internalName
                        return internalName
                    }
                })
                try {
                    zip.getInputStream(entry).use { ClassReader(it).accept(visitor, 0) }
                } catch (_: IllegalArgumentException) {
                    // Vineflower can support newer class versions than the ASM on the classpath.
                    return emptyMap()
                }
                if (className != node.name || className in fingerprints) return emptyMap()
                val fingerprint = raw.fingerprint(name)
                fingerprints[className] = fingerprint
                full.putByteArray(fingerprint)
                common.putString(className)
                if (className == "java/lang/Object") common.putByteArray(fingerprint)

                join(className, node.outerClass)
                join(className, node.nestHostClass)
                node.nestMembers?.forEach { join(it, className) }
                node.innerClasses.forEach { join(it.name, it.outerName) }

                // Only prove independence for ordinary classes with no foreign type references.
                // Remap visits descriptors, signatures, annotations, instructions, frames and constants.
                if (node.superName == "java/lang/Object" && node.interfaces.isEmpty() &&
                    references.all { it == className || it == "java/lang/Object" } &&
                    node.attrs.isNullOrEmpty() && node.fields.all { it.attrs.isNullOrEmpty() } &&
                    node.methods.all { it.attrs.isNullOrEmpty() } && node.innerClasses.isEmpty() &&
                    node.outerClass == null && node.nestHostClass == null && node.nestMembers.isNullOrEmpty()
                ) independent += className
            }
        }
    }

    val ambient = common.get().toByteArray()
    val conservative = Hashing.xxh3_128().hashStream().putByteArray(ambient).putByteArray(full.get().toByteArray()).get().toByteArray()
    val groups = mutableMapOf<String, GroupKey>()
    for (members in fingerprints.keys.groupBy(::root).values) {
        val single = members.singleOrNull()
        val context = if (single in independent && single !in related) ambient else conservative
        val group = Hashing.xxh3_128().hashStream()
        members.forEach { group.putByteArray(fingerprints.getValue(it)) }
        val digest = group.get().toByteArray()
        for (member in members) {
            // Unusual metadata can make Vineflower emit more than one source for a group.
            groups[member] = GroupKey(context, Hashing.xxh3_128().hashStream()
                .putByteArray(digest).putString(member).get().toByteArray())
        }
    }
    return groups
}

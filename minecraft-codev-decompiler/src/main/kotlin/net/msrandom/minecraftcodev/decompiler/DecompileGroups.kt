package net.msrandom.minecraftcodev.decompiler

import com.dynatrace.hash4j.hashing.Hashing
import org.objectweb.asm.ClassReader
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper
import org.objectweb.asm.tree.ClassNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

internal class GroupKey(val context: ByteArray, val input: ByteArray)

private val hasher = Hashing.xxh3_128()

internal fun fingerprint(bytes: ByteArray): ByteArray = hasher.hashBytesTo128Bits(bytes).toByteArray()

private class SourceClass(val hash: ByteArray, val references: Set<String>, val parents: List<String>)

internal fun decompileGroups(input: Path, libraries: Collection<Path>): Map<String, GroupKey> {
    if (!Files.isRegularFile(input)) return emptyMap()
    val common = hasher.hashStream().putString(SourcesGenerator.environment)
    val classes = mutableMapOf<String, SourceClass>()
    val owners = mutableMapOf<String, String>()

    fun root(name: String): String {
        var current = name
        while (true) {
            val parent = owners[current] ?: return current
            owners[parent]?.let { owners[current] = it }
            current = parent
        }
    }

    fun join(member: String, owner: String?) {
        if (owner == null) return
        val from = root(member)
        val to = root(owner)
        if (from != to) owners[from] = to
    }

    ZipFile(input.toFile()).use { zip ->
        for (entry in zip.entries().asSequence()) {
            val path = entry.name
            if (path.startsWith("META-INF/versions/")) return emptyMap()
            if (path == "fernflower_abstract_parameter_names.txt") {
                common.putString("input-parameters").putByteArray(zip.getInputStream(entry).use { fingerprint(it.readBytes()) })
            }
            if (!path.endsWith(".class")) continue
            val name = path.removeSuffix(".class")
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            val node = ClassNode()
            val references = mutableSetOf<String>()
            val visitor = ClassRemapper(
                node,
                object : Remapper() {
                    override fun map(internalName: String): String {
                        references += internalName
                        return internalName
                    }
                },
            )
            try {
                ClassReader(bytes).accept(visitor, 0)
            } catch (_: IllegalArgumentException) {
                // Vineflower may support class versions newer than our ASM.
                return emptyMap()
            }
            if (name != node.name || name in classes) return emptyMap()
            classes[name] = SourceClass(fingerprint(bytes), references, listOfNotNull(node.superName) + node.interfaces)
            join(name, node.outerClass)
            join(name, node.nestHostClass)
            node.nestMembers?.forEach { join(it, name) }
            node.innerClasses.forEach { join(it.name, it.outerName) }
        }
    }

    val groups = classes.keys.sorted().groupBy(::root)
    val hashes = groups.mapValues { (_, members) ->
        val hash = hasher.hashStream()
        for (name in members) hash.putString(name).putByteArray(classes.getValue(name).hash)
        hash.get().toByteArray()
    }

    LibraryIndex().use { index ->
        for (library in libraries) if (!index.add(library)) return emptyMap()
        index.metadata.forEach { common.putByteArray(it) }
        val context = common.get().toByteArray()
        val keys = mutableMapOf<String, GroupKey>()
        for ((owner, members) in groups) {
            val hash = hasher.hashStream().putByteArray(hashes.getValue(owner))
            val dependencies = sortedSetOf<String>()
            val pending = ArrayDeque<String>()
            val pkg = members.first().substringBeforeLast('/', "")
            for (member in members) {
                for (ref in classes.getValue(member).references) {
                    pending.add(ref)
                    // Vineflower checks for competing imports in the current and default packages.
                    val short = ref.substringAfterLast('/').substringBefore('$')
                    pending.add(short)
                    if (pkg.isNotEmpty()) pending.add("$pkg/$short")
                }
            }

            // Follow inheritance transitively, but not the entire call graph. A referenced
            // nested type depends on the bytecode of its enclosing source group too.
            while (pending.isNotEmpty()) {
                val name = pending.removeFirst()
                if (!dependencies.add(name)) continue
                val source = classes[name]
                if (source != null) {
                    pending.addAll(source.parents)
                } else {
                    val external = try {
                        index.lookup(name)
                    } catch (_: IllegalArgumentException) {
                        // Do not prevent Vineflower from reading a newer library class than ASM supports.
                        return emptyMap()
                    } ?: continue
                    pending.addAll(external.parents)
                }
            }
            for (name in dependencies) {
                val local = name in classes
                val bytes = if (local) hashes.getValue(root(name)) else index.lookup(name)?.hash ?: continue
                hash.putString(name).putBoolean(local).putByteArray(bytes)
            }
            val digest = hash.get().toByteArray()
            for (member in members) {
                keys[member] = GroupKey(context, hasher.hashStream().putByteArray(digest).putString(member).get().toByteArray())
            }
        }
        return keys
    }
}

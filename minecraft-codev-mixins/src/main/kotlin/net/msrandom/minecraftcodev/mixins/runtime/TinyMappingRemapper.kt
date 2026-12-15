package net.msrandom.minecraftcodev.mixins.runtime

import net.fabricmc.mappingio.MappingReader
import net.fabricmc.mappingio.tree.MemoryMappingTree
import net.fabricmc.mappingio.tree.MappingTreeView
import org.objectweb.asm.ClassReader
import org.spongepowered.asm.mixin.extensibility.IRemapper
import java.nio.file.Files
import java.nio.file.Paths

/** Resolve refmap members against the named class hierarchy visible to this Mixin operation. */
class TinyMappingRemapper @Throws(Exception::class) constructor(file: String?, sourceNamespace: String?, targetNamespace: String?) : IRemapper {
    private val tree = MemoryMappingTree()
    private val source: Int
    private val target: Int
    init {
        if (file == null || sourceNamespace.isNullOrBlank() || targetNamespace.isNullOrBlank())
            throw IllegalArgumentException("Incomplete mapping tuple: file/sourceNamespace/targetNamespace required")
        val path = Paths.get(file)
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) throw IllegalArgumentException("Unreadable mapping file: $path")
        MappingReader.read(path, tree)
        source = tree.getNamespaceId(sourceNamespace)
        target = tree.getNamespaceId(targetNamespace)
        if (source == MappingTreeView.NULL_NAMESPACE_ID || target == MappingTreeView.NULL_NAMESPACE_ID)
            throw IllegalArgumentException("Unknown mapping namespace: $sourceNamespace -> $targetNamespace")
    }
    private val parents = mutableMapOf<String, List<String>>()

    // Accessors resolve directly from the refmap without consulting the environment remapper.
    // SRG member ids are global, but preserve the original if different owners disagree.
    private val srgNames by lazy {
        val names = mutableMapOf<String, String?>()
        for (cls in tree.classes) {
            for (member in cls.methods.asSequence() + cls.fields.asSequence()) {
                val name = member.getName(source) ?: continue
                val mapped = member.getName(target)
                names[name] = if (name in names && names[name] != mapped) null else mapped
            }
        }
        names
    }

    private val srgMember = Regex("^(?:L[^;]+;)?([mf]_[0-9]+_)(?=[:(]|$)")

    internal fun remapSrgReference(reference: String): String {
        val member = srgMember.find(reference)?.groups?.get(1) ?: return reference
        val mapped = srgNames[member.value] ?: return reference
        return reference.replaceRange(member.range, mapped)
    }

    private fun parentsOf(owner: String): List<String> = parents.getOrPut(owner) {
        val resource = tree.mapClassName(owner, source, target) + ".class"
        javaClass.classLoader.getResourceAsStream(resource)?.use { stream ->
            val reader = ClassReader(stream)
            (listOfNotNull(reader.superName) + reader.interfaces).map { tree.mapClassName(it, target, source) }
        }.orEmpty()
    }

    private fun member(owner: String?, name: String?, descriptor: String?, field: Boolean): String? {
        if (name == null) return null
        val desc = descriptor?.let { tree.mapDesc(it, target, source) }
        fun candidates(cls: MappingTreeView.ClassMappingView) =
            (if (field) cls.fields else cls.methods).filter {
                name == it.getName(source) && (desc == null || desc == it.getDesc(source))
            }

        if (owner == null) return tree.classes.flatMap(::candidates).singleOrNull()?.getName(target) ?: name

        // Mixin may already have mapped the owner or descriptor before asking for the member.
        val start = tree.getClass(owner, source)?.getName(source) ?: tree.mapClassName(owner, target, source)
        val seen = mutableSetOf(start)
        var level = listOf(start)
        while (level.isNotEmpty()) {
            val matches = level.mapNotNull { tree.getClass(it, source) }.flatMap(::candidates)
            if (matches.isNotEmpty()) return matches.map { it.getName(target) }.distinct().singleOrNull() ?: name
            level = level.flatMap(::parentsOf).filter(seen::add)
        }
        return name
    }
    override fun mapMethodName(owner: String?, name: String?, descriptor: String?): String? = member(owner, name, descriptor, false)
    override fun mapFieldName(owner: String?, name: String?, descriptor: String?): String? = member(owner, name, descriptor, true)
    override fun map(name: String?): String? = name?.let { tree.mapClassName(it, source, target) }
    override fun unmap(name: String?): String? = name?.let { tree.mapClassName(it, target, source) }
    override fun mapDesc(descriptor: String?): String? = descriptor?.let { tree.mapDesc(it, source, target) }
    override fun unmapDesc(descriptor: String?): String? = descriptor?.let { tree.mapDesc(it, target, source) }
}

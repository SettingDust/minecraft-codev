package net.msrandom.minecraftcodev.mixins

import net.msrandom.minecraftcodev.mixins.runtime.TinyMappingRemapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Codev's member selection and namespace direction; mapping-io owns descriptor conversion. */
class MixinMappingTests {
    @TempDir lateinit var root: Path

    @Test fun srgRefmapMembersKeepOwnersDescriptorsAndAmbiguity() {
        val file = root.resolve("srg.tiny")
        java.nio.file.Files.write(file, listOf(
            "tiny\t2\t0\tsrg\tnamed",
            "c\tgame/Entity\tgame/Entity",
            "\tm\t()I\tm_5677_\tgetTypeName",
            "\tf\tI\tf_10_\tstate",
            "\tf\tI\tf_11_\tfirst",
            "c\tgame/Other\tgame/Other",
            "\tf\tI\tf_11_\tsecond",
        ))
        val mapper = TinyMappingRemapper(file.toString(), "srg", "named")
        assertEquals("getTypeName()I", mapper.remapSrgReference("m_5677_()I"))
        assertEquals("Lgame/Entity;state:I", mapper.remapSrgReference("Lgame/Entity;f_10_:I"))
        for (raw in listOf("f_11_:I", "m_0_()I", "game/m_5677_", "getTypeName()I")) {
            assertEquals(raw, mapper.remapSrgReference(raw))
        }
    }

    private fun observed(boundary: String, expected: String?, actual: String?) {
        assertEquals(expected, actual, boundary)
        println("OBSERVED $boundary -> $actual")
    }

    @Test
    fun exactOwnerOverloadDescriptorReverseAndMissing() {
        val mappings = OrdinaryInputs.copyMappingResource("mapping.tiny", root.resolve("mapping.tiny"))
        val r = TinyMappingRemapper(mappings.toString(), "src", "named")

        observed("method src/A.run(I)I", "tick", r.mapMethodName("src/A", "run", "(I)I"))
        observed("overload src/A.run(String)I", "label", r.mapMethodName("src/A", "run", "(Ljava/lang/String;)I"))
        observed("different owner src/B.run(I)I", "step", r.mapMethodName("src/B", "run", "(I)I"))
        observed("field src/A.s:I", "state", r.mapFieldName("src/A", "s", "I"))
        observed("missing owner+descriptor ambiguous", "run", r.mapMethodName(null, "run", null))
        observed("missing descriptor overload ambiguous", "run", r.mapMethodName("src/A", "run", null))
        observed("missing owner two candidates ambiguous", "run", r.mapMethodName(null, "run", "(I)I"))
        observed("missing owner+descriptor unique", "renamedUnique", r.mapMethodName(null, "unique", null))
        observed("missing descriptor unique", "renamedUnique", r.mapMethodName("src/A", "unique", null))
        observed("missing owner unique", "label", r.mapMethodName(null, "run", "(Ljava/lang/String;)I"))
        observed("null input member passthrough", null, r.mapMethodName("src/A", null, "(I)I"))
        observed("null target member passthrough", "nullName", r.mapMethodName("src/Null", "nullName", "()I"))
        observed("missing member passthrough", "absent", r.mapMethodName("missing", "absent", null))
        val reverse = TinyMappingRemapper(mappings.toString(), "named", "src")

        observed("reverse method tuple", "run", reverse.mapMethodName("game/A", "tick", "(I)I"))
        observed("reverse field tuple", "s", reverse.mapFieldName("game/A", "state", "I"))
    }

    private interface Contract
    private open class Parent : Contract
    private class Child : Parent()
    private interface Other
    private class Conflicting : Contract, Other

    @Test
    fun inheritedRefmapSelectorsUseOnlyTheTargetHierarchy() {
        fun path(type: Class<*>) = type.name.replace('.', '/')
        val child = path(Child::class.java)
        val file = root.resolve("inherited.tiny")
        java.nio.file.Files.write(file, listOf(
            "tiny\t2\t0\tintermediary\tnamed",
            "c\ta\t${path(Contract::class.java)}",
            "\tm\t()V\tm\tfinish",
            "\tm\t(La;)V\ttake\taccept",
            "c\tb\t${path(Parent::class.java)}",
            "\tf\tI\tf\tstate",
            "c\tc\t$child",
            "c\td\t${path(Other::class.java)}",
            "\tm\t()V\tm\tunrelated",
            "c\te\t${path(Conflicting::class.java)}",
        ))
        val r = TinyMappingRemapper(file.toString(), "intermediary", "named")
        assertEquals("finish", r.mapMethodName("c", "m", "()V"))
        assertEquals("finish", r.mapMethodName(child, "m", "()V"))
        assertEquals("finish", r.mapMethodName(child, "finish", "()V"))
        assertEquals("accept", r.mapMethodName(child, "take", "(L${path(Contract::class.java)};)V"))
        assertEquals("state", r.mapFieldName(child, "f", "I"))
        assertEquals("m", r.mapMethodName("e", "m", "()V"))
        assertEquals("m", r.mapMethodName("c", "m", "(I)V"))
        assertEquals("m", r.mapMethodName("unknown", "m", "()V"))
    }
}

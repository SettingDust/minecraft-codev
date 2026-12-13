package net.msrandom.minecraftcodev.accesswidener

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class AccessModifierClassVisitorTests {
    @Test
    fun `injected interfaces update class signature and interface table`() {
        val result = transform(
            signature = "Ljava/lang/Object;Ljava/lang/Runnable;",
            interfaces = arrayOf("java/lang/Runnable"),
            injectedInterface = "example/Injected<+Ljava/lang/CharSequence;>",
        )

        assertEquals(listOf("java/lang/Runnable", "example/Injected"), result.interfaces)
        assertEquals(
            "Ljava/lang/Object;Ljava/lang/Runnable;Lexample/Injected<+Ljava/lang/CharSequence;>;",
            result.signature,
        )
    }

    @Test
    fun `injected interfaces create a signature when the class had none`() {
        val result = transform(
            signature = null,
            interfaces = emptyArray(),
            injectedInterface = "example/Injected",
        )

        assertEquals(listOf("example/Injected"), result.interfaces)
        assertEquals("Ljava/lang/Object;Lexample/Injected;", result.signature)
    }

    @Test
    fun `already implemented interface is not duplicated`() {
        val result = transform(
            signature = "Ljava/lang/Object;Lexample/Injected;",
            interfaces = arrayOf("example/Injected"),
            injectedInterface = "example/Injected",
        )

        assertEquals(listOf("example/Injected"), result.interfaces)
        assertEquals("Ljava/lang/Object;Lexample/Injected;", result.signature)
    }

    private fun transform(
        signature: String?,
        interfaces: Array<String>,
        injectedInterface: String,
    ): ClassHeader {
        val source = ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Owner", signature, "java/lang/Object", interfaces)
            visitEnd()
        }
        val modifiers = AccessModifiers(namedSource = true).apply {
            visitInjectedInterface("example/Owner", injectedInterface, true)
        }
        val transformed = ClassWriter(0)
        ClassReader(source.toByteArray()).accept(
            AccessModifierClassVisitor(Opcodes.ASM9, transformed, modifiers),
            0,
        )

        var header: ClassHeader? = null
        ClassReader(transformed.toByteArray()).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String,
                    interfaces: Array<String?>,
                ) {
                    header = ClassHeader(signature, interfaces.filterNotNull())
                }
            },
            0,
        )
        return requireNotNull(header)
    }

    private data class ClassHeader(val signature: String?, val interfaces: List<String>)
}
package net.msrandom.minecraftcodev.accesswidener

import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.signature.SignatureReader
import org.objectweb.asm.signature.SignatureVisitor
import org.objectweb.asm.signature.SignatureWriter

class AccessModifierClassVisitor(
    api: Int,
    classVisitor: ClassVisitor,
    private val modifiers: AccessModifiers,
) : ClassVisitor(api, classVisitor) {
    private lateinit var className: String
    private var classAccess = 0

    override fun visit(
        version: Int,
        access: Int,
        name: String,
        signature: String?,
        superName: String,
        interfaces: Array<String?>,
    ) {
        className = name
        classAccess = access

        val originalInterfaces = interfaces.filterNotNull()
        val injectedInterfaces = modifiers.classes[name]?.injectedInterfaces.orEmpty().map { it.interfaceName }
        val injectedInterfacesToAdd = injectedInterfaces.filter { requested ->
            val index = originalInterfaces.indexOf(requested.substringBefore('<'))
            // A raw request accepts an existing specialization, but never silently change its contract.
            if (index >= 0 && '<' in requested) {
                val existing = signature?.let { interfaceSignature(it, index) } ?: "L${originalInterfaces[index]};"
                require(existing == "L$requested;") {
                    "Conflicting interface signatures on $name: existing $existing, requested L$requested;"
                }
            }
            index < 0
        }
        val updatedInterfaces = (originalInterfaces + injectedInterfacesToAdd.map { it.substringBefore('<') }).distinct()
        val updatedSignature = if (injectedInterfacesToAdd.isEmpty()) {
            signature
        } else {
            val baseSignature = signature ?: buildString {
                if (superName.isNotEmpty()) append('L').append(superName).append(';')
                for (interfaceName in originalInterfaces) append('L').append(interfaceName).append(';')
            }
            baseSignature + injectedInterfacesToAdd.joinToString("") { "L$it;" }
        }

        super.visit(
            version,
            modifiers.getClassAccess(access, name),
            name,
            updatedSignature,
            superName,
            updatedInterfaces.toTypedArray(),
        )
    }

    private fun interfaceSignature(signature: String, index: Int): String {
        val writer = SignatureWriter()
        var current = 0
        SignatureReader(signature).accept(object : SignatureVisitor(api) {
            override fun visitInterface(): SignatureVisitor =
                if (current++ == index) writer else this
        })
        return writer.toString()
    }

    override fun visitInnerClass(
        name: String,
        outerName: String?,
        innerName: String?,
        access: Int,
    ) = super.visitInnerClass(
        name,
        outerName,
        innerName,
        modifiers.getClassAccess(access, name),
    )

    override fun visitField(
        access: Int,
        name: String,
        descriptor: String,
        signature: String?,
        value: Any?,
    ): FieldVisitor =
        super.visitField(
            modifiers.getFieldAccess(access, className, name, descriptor),
            name,
            descriptor,
            signature,
            value,
        )

    override fun visitMethod(
        access: Int,
        name: String,
        descriptor: String,
        signature: String?,
        exceptions: Array<String>?,
    ): MethodVisitor =
        super.visitMethod(
            modifiers.getMethodAccess(access, className, name, descriptor),
            name,
            descriptor,
            signature,
            exceptions,
        )
}

package net.msrandom.minecraftcodev.accesswidener

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.msrandom.minecraftcodev.core.utils.RawJarHashes
import net.msrandom.minecraftcodev.core.utils.ClassResultCache
import net.msrandom.minecraftcodev.core.utils.cacheOrderedOperation
import net.msrandom.minecraftcodev.core.utils.getAsPath
import net.msrandom.minecraftcodev.core.utils.getLocalCacheDirectoryProvider
import net.msrandom.minecraftcodev.core.utils.toPath
import net.msrandom.minecraftcodev.core.utils.tryLink
import net.msrandom.minecraftcodev.core.utils.walk
import net.msrandom.minecraftcodev.core.utils.zipFileSystem
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.writeBytes

const val ACCESS_WIDEN_OPERATION_VERSION = 3

@CacheableTask
abstract class AccessWiden : DefaultTask() {
    abstract val inputFile: RegularFileProperty
        @Classpath
        get

    abstract val accessWideners: ConfigurableFileCollection
        @InputFiles
        @PathSensitive(PathSensitivity.RELATIVE)
        get

    abstract val namespace: Property<String>
        @Optional
        @Input
        get

    abstract val namedSource: Property<Boolean>
        @Optional
        @Input
        get

    abstract val outputFile: RegularFileProperty
        @OutputFile get

    abstract val cacheDirectory: DirectoryProperty
        @Internal get

    init {
        outputFile.convention(
            project.layout.file(
                inputFile.map {
                    temporaryDir.resolve("${it.asFile.nameWithoutExtension}-access-widened.${it.asFile.extension}")
                },
            ),
        )

        cacheDirectory.set(getLocalCacheDirectoryProvider(project))
    }

    private fun accessWiden(outputPath: Path, cache: ClassResultCache, hashes: RawJarHashes) {
        val input = inputFile.get().toPath()

        val accessModifiers = loadAccessWideners(
            accessWideners,
            namespace.takeIf(Property<*>::isPresent)?.get(),
            namedSource.getOrElse(false),
        )

        val headers = ClassResultCache(cacheDirectory.getAsPath().resolve("access-inner-classes-v1"))
        zipFileSystem(input).use { inputZip ->
            zipFileSystem(outputPath, true).use { outputZip ->
                inputZip.getPath("/").walk {
                    for (path in filter(Path::isRegularFile)) {
                        val name = path.toString()
                        val outputPath = outputZip.getPath(name)
                        outputPath.parent?.createDirectories()

                        if (!name.endsWith(".class")) {
                            path.copyTo(outputPath, StandardCopyOption.COPY_ATTRIBUTES)
                            continue
                        }

                        val className = name.substring(1, name.length - ".class".length)

                        if (!accessModifiers.canModifyAccess(className)) {
                            path.copyTo(outputPath, StandardCopyOption.COPY_ATTRIBUTES)
                            continue
                        }

                        val fingerprint = hashes.fingerprint(name.removePrefix("/"))
                        val context = ruleContext(path, className, fingerprint, headers, accessModifiers)
                        outputPath.writeBytes(cache.getOrCompute(context, fingerprint) {
                            val writer = ClassWriter(0)
                            path.inputStream().use { ClassReader(it) }.accept(AccessModifierClassVisitor(Opcodes.ASM9, writer, accessModifiers), 0)
                            writer.toByteArray()
                        })
                    }
                }
            }
        }
    }

    private fun ruleContext(
        path: Path,
        className: String,
        fingerprint: ByteArray,
        headers: ClassResultCache,
        accessModifiers: AccessModifiers,
    ): ByteArray {
        val referenced = headers.getOrCompute(byteArrayOf(), fingerprint) {
            val names = sortedSetOf<String>()
            val visitor = object : ClassVisitor(Opcodes.ASM9) {
                override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
                    names.add(name)
                }
            }
            path.inputStream().use { ClassReader(it) }.accept(visitor, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            Json.encodeToString(names.toList()).encodeToByteArray()
        }
        val rules = mutableMapOf(className to accessModifiers.classes.getValue(className))
        for (name in Json.decodeFromString<List<String>>(referenced.decodeToString())) {
            if (name == className) continue
            val model = accessModifiers.classes[name] ?: continue
            rules[name] = AccessModifiers.ClassModel(model.accessTransform)
        }
        return Json.encodeToString(rules).encodeToByteArray()
    }

    @TaskAction
    fun accessWiden() {
        val cacheKey = buildList<Any> {
            add(namespace.orNull?.let { "namespace=$it" } ?: "no namespace")
            add("namedSource=${namedSource.getOrElse(false)}")
            for (widener in accessWideners) {
                add(widener.extension)
                add(widener.toPath())
            }
            add(inputFile.getAsPath())
        }

        val cache = ClassResultCache(cacheDirectory.getAsPath().resolve("access-classes-v5"))
        cacheOrderedOperation(
            cacheDirectory.getAsPath(),
            "access-widen-$ACCESS_WIDEN_OPERATION_VERSION",
            cacheKey,
            outputFile.getAsPath(),
        ) { (output) ->
            val input = inputFile.getAsPath()
            if (accessWideners.isEmpty) {
                output.tryLink(input)
            } else {
                RawJarHashes(input).use { accessWiden(output, cache, it) }
            }
        }
        logger.lifecycle("Access widener class cache hits {}", cache.summary())
    }
}

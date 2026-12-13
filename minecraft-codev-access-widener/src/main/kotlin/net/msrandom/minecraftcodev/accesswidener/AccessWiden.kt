package net.msrandom.minecraftcodev.accesswidener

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
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

const val ACCESS_WIDEN_OPERATION_VERSION = 6

@CacheableTask
abstract class AccessWiden : DefaultTask() {
    abstract val inputFile: RegularFileProperty
        @Classpath
        get

    abstract val accessWideners: ConfigurableFileCollection
        @InputFiles
        @PathSensitive(PathSensitivity.RELATIVE)
        get

    /** Standalone JST data or fallback archives from the selected dependency components. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val dependencyInterfaceInjections: ConfigurableFileCollection

    /** Only declarations owned by this compilation may be exported as JST data. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val localAccessWideners: ConfigurableFileCollection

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

    abstract val neoForgeInterfaceInjectionData: RegularFileProperty
        @Optional
        @OutputFile get

    abstract val cacheDirectory: DirectoryProperty
        @Internal get

    init {
        localAccessWideners.convention(accessWideners.filter { it.isAccessWidenerFile() })
        outputFile.convention(
            project.layout.file(
                inputFile.map {
                    temporaryDir.resolve("${it.asFile.nameWithoutExtension}-access-widened.${it.asFile.extension}")
                },
            ),
        )

        cacheDirectory.set(getLocalCacheDirectoryProvider(project))
    }

    private fun accessWiden(outputPath: Path, accessModifiers: AccessModifiers) {
        val input = inputFile.get().toPath()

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

                        val reader = path.inputStream().use(::ClassReader)
                        val writer = ClassWriter(0)
                        reader.accept(AccessModifierClassVisitor(Opcodes.ASM9, writer, accessModifiers), 0)
                        outputPath.writeBytes(writer.toByteArray())
                    }
                }
            }
        }
    }

    @TaskAction
    fun accessWiden() {
        val injections = dependencyInterfaceInjections.files
        val shared = accessWideners.files.filterTo(hashSetOf()) { it.extension == "jar" && it in injections }
        val cacheKey = buildList<Any> {
            add(namespace.orNull?.let { "namespace=$it" } ?: "no namespace")
            add("namedSource=${namedSource.getOrElse(false)}")
            for (widener in accessWideners) {
                add(widener.extension)
                add(widener.toPath())
                // This JAR is already content-hashed. Selection changes when a variant takes precedence.
                if (widener in shared) add("read-embedded-interface-injection")
            }
            for (file in injections) {
                if (file in shared) continue
                add("dependency-interface-injection=${file.extension}")
                add(file.toPath())
            }
            add(inputFile.getAsPath())
        }

        cacheOrderedOperation(
            cacheDirectory.getAsPath(),
            "access-widen-$ACCESS_WIDEN_OPERATION_VERSION",
            cacheKey,
            outputFile.getAsPath(),
        ) { (output) ->
            val input = inputFile.getAsPath()
            if (accessWideners.isEmpty && injections.isEmpty()) {
                output.tryLink(input)
            } else {
                val accessModifiers = loadAccessWideners(
                    accessWideners, namespace.orNull, namedSource.getOrElse(false), shared,
                )
                for (file in injections) {
                    if (file in shared) continue
                    readInjectionData(file)?.let { accessModifiers.readInjectionData(file, it) }
                }
                accessWiden(output, accessModifiers)
            }
        }

        if (neoForgeInterfaceInjectionData.isPresent) {
            val output = neoForgeInterfaceInjectionData.get().asFile.toPath()
            output.parent.createDirectories()
            val local = loadAccessWideners(localAccessWideners, namespace.orNull, namedSource.getOrElse(false))
            output.writeText(local.toNeoForgeInterfaceInjectionData())
        }
    }
}

internal fun AccessModifiers.readInjectionData(file: File, json: String) {
    try {
        readNeoForgeInterfaceInjectionData(json)
    } catch (e: RuntimeException) {
        throw IllegalArgumentException("Invalid interface injection data in $file: ${e.message}", e)
    }
}

private fun readInjectionData(file: File): String? = when {
    file.extension.equals("json", ignoreCase = true) -> file.readText()
    file.extension.equals("jar", ignoreCase = true) -> ZipFile(file).use { zip ->
        zip.getEntry("META-INF/interfaceinjection.json")?.let { entry ->
            zip.getInputStream(entry).bufferedReader().use { it.readText() }
        }
    }
    else -> error("Expected interface injection JSON or dependency JAR: $file")
}

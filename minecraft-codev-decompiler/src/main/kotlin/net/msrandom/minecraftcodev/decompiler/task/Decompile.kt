package net.msrandom.minecraftcodev.decompiler.task

import net.msrandom.minecraftcodev.core.utils.ClassResultCache
import net.msrandom.minecraftcodev.core.utils.cacheOrderedOperation
import net.msrandom.minecraftcodev.core.utils.getAsPath
import net.msrandom.minecraftcodev.core.utils.getGlobalCacheDirectory
import net.msrandom.minecraftcodev.decompiler.SourcesGenerator
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.nio.file.Files

const val DECOMPILE_OPERATION_VERSION = 4

@CacheableTask
abstract class Decompile : DefaultTask() {
    abstract val inputFile: RegularFileProperty
        @Classpath
        get

    abstract val classpath: ConfigurableFileCollection
        @Classpath
        get

    abstract val outputFile: RegularFileProperty
        @OutputFile get

    abstract val cacheDirectory: DirectoryProperty
        @Internal get

    init {
        outputFile.convention(
            project.layout.file(
                inputFile.map {
                    temporaryDir.resolve("${it.asFile.nameWithoutExtension}-sources.${it.asFile.extension}")
                },
            ),
        )

        cacheDirectory.set(getGlobalCacheDirectory(project))
    }

    @TaskAction
    fun decompile() {
        val input = inputFile.getAsPath()

        // Empty source sets may declare a classes directory that their producer never creates.
        val libraries = classpath.files.map { it.toPath() }.filterNot { Files.notExists(it) }
        val directory = cacheDirectory.getAsPath()
        val inputs = listOf(SourcesGenerator.environment, input) + libraries
        cacheOrderedOperation(directory, "decompile-$DECOMPILE_OPERATION_VERSION", inputs, outputFile.getAsPath()) { (output) ->
            val cache = ClassResultCache(directory.resolve("vineflower-groups-$DECOMPILE_OPERATION_VERSION"))
            SourcesGenerator.decompile(input, output, libraries, cache)
            logger.lifecycle("Vineflower group cache hits {}", cache.summary())
        }
    }
}

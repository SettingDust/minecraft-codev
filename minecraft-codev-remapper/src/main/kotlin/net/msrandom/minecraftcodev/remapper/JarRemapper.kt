package net.msrandom.minecraftcodev.remapper

import net.msrandom.minecraftcodev.remapper.extra.kotlin.KotlinMetadataRemappingClassVisitor
import net.fabricmc.mappingio.tree.MappingTreeView
import net.fabricmc.tinyremapper.NonClassCopyMode
import net.fabricmc.tinyremapper.OutputConsumerPath
import net.fabricmc.tinyremapper.TinyRemapper
import net.fabricmc.tinyremapper.extension.mixin.MixinExtension
import net.msrandom.minecraftcodev.core.utils.zipFileSystem
import net.msrandom.minecraftcodev.remapper.extra.InnerClassRemapper
import net.msrandom.minecraftcodev.remapper.extra.SimpleFallbackRemapper
import org.gradle.api.logging.Logging
import java.io.IOException
import java.io.File
import java.nio.file.Path
import java.util.EnumSet
import java.util.concurrent.CompletableFuture
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries

const val REMAP_OPERATION_VERSION = 4

private fun hasRefmaps(path: Path) = zipFileSystem(path).use {
    it.getPath("/").listDirectoryEntries("*refmap.json").isNotEmpty()
}

object JarRemapper {
    @JvmOverloads
    @Synchronized
    fun remap(
        mappings: MappingTreeView,
        sourceNamespace: String,
        targetNamespace: String,
        input: Path,
        output: Path,
        classpath: Iterable<File>,
        cacheDirectory: Path? = null,
        mappingFile: Path? = null,
    ) {
        val sourceNamespaceId = mappings.getNamespaceId(sourceNamespace)
        val targetNamespaceId = mappings.getNamespaceId(targetNamespace)
        val logger = Logging.getLogger(JarRemapper::class.java)
        var cache = if (cacheDirectory != null && mappingFile != null) {
            try {
                RemapClassCache.scan(input, cacheDirectory, mappingFile, sourceNamespace, targetNamespace, classpath)
            } catch (failure: IOException) {
                logger.info("Could not index remap class cache", failure)
                null
            }
        } else null
        val builder = TinyRemapper
            .newRemapper()
            .extraPreApplyVisitor { cls, next -> cache?.visitor(cls.name, next) ?: next }
            .ignoreFieldDesc(true)
            .renameInvalidLocals(true)
            .rebuildSourceFilenames(true)
            .extension {
                it.extraPreApplyVisitor { cls, next ->
                    KotlinMetadataRemappingClassVisitor(cls.environment.remapper, next)
                }
            }
            .extraRemapper(
                InnerClassRemapper(
                    mappings,
                    sourceNamespaceId,
                    targetNamespaceId,
                ),
            )
            .extraRemapper(
                SimpleFallbackRemapper(
                    mappings,
                    sourceNamespaceId,
                    targetNamespaceId,
                )
            )
            .withMappings(mappingProvider(mappings, sourceNamespace, targetNamespace))

        val mixinExtensionTargets = if (hasRefmaps(input)) {
            EnumSet.of(MixinExtension.AnnotationTarget.HARD)
        } else {
            EnumSet.allOf(MixinExtension.AnnotationTarget::class.java)
        }

        val remapper = builder.extension(MixinExtension(mixinExtensionTargets)).build()

        try {
            OutputConsumerPath.Builder(output).build().use {
                val classpathFiles = classpath.map(File::toPath).filter {
                    // TODO This is not a good way of detecting directories
                    '.' in it.last().toString() || it.exists()
                }

                it.addNonClassFiles(input, NonClassCopyMode.FIX_META_INF, remapper)

                CompletableFuture.allOf(
                    remapper.readClassPathAsync(*classpathFiles.toTypedArray()),
                    remapper.readInputsAsync(input),
                ).join()

                val activeCache = cache?.takeIf { candidate ->
                    try {
                        candidate.prepare(remapper)
                    } catch (failure: IOException) {
                        logger.info("Could not read remap class cache", failure)
                        false
                    }
                }
                cache = activeCache
                if (activeCache == null) {
                    logger.lifecycle("Remap class cache hits 0/0 (0.0%), bypassed for {}", input)
                    remapper.apply(it)
                } else {
                    val outputConsumer = it
                    remapper.apply { name, bytes -> outputConsumer.accept(name, activeCache.result(name, bytes)) }
                    activeCache.log()
                }
            }

            zipFileSystem(output).use { fs ->
                remapFiles(remapper, mappings, fs, sourceNamespace, targetNamespace)
            }
        } finally {
            remapper.finish()
        }
    }
}

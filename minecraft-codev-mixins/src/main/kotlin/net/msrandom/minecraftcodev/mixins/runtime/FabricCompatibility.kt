package net.msrandom.minecraftcodev.mixins.runtime

import kotlinx.serialization.json.*
import net.fabricmc.loader.api.SemanticVersion
import net.fabricmc.loader.api.metadata.version.VersionInterval
import net.fabricmc.loader.api.metadata.version.VersionPredicate
import org.spongepowered.asm.mixin.FabricUtil
import org.spongepowered.asm.mixin.transformer.Config
import java.util.jar.JarFile

// Query only levels actually supported by the selected Mixin. Loader owns the version thresholds.
private val compatibilityLevels by lazy {
    val versions = try {
        Class.forName("net.fabricmc.loader.impl.launch.FabricMixinVersions")
    } catch (_: ClassNotFoundException) {
        // Older Loaders (including 0.16.14) kept these rules inside their private decorator.
        return@lazy listOf(
            SemanticVersion.parse("0.16.0") to FabricUtil.COMPATIBILITY_0_14_0,
            SemanticVersion.parse("0.12.0-") to FabricUtil.COMPATIBILITY_0_10_0,
        )
    }
    val threshold = versions.getMethod("getMinLoaderVersion", Int::class.javaPrimitiveType)
    FabricUtil::class.java.fields.asSequence()
        .filter { it.name.startsWith("COMPATIBILITY_") && it.type == Int::class.javaPrimitiveType }
        .map { it.getInt(null) }.distinct()
        .mapNotNull { level ->
            val version = threshold.invoke(null, level) as String? ?: return@mapNotNull null
            SemanticVersion.parse(version) to level
        }.sortedByDescending { it.first }.toList()
}

internal fun fabricCompatibility(mod: JsonObject): Int {
    var allowed = listOf(VersionInterval.INFINITE)
    for (kind in listOf("depends", "breaks")) {
        val dependencies = mod[kind] as? JsonObject ?: continue
        for (key in listOf("fabricloader", "fabric-loader")) {
            val value = dependencies[key] ?: continue
            val alternatives = if (value is JsonArray) value else listOf(value)
            val ranges = alternatives.fold(emptyList<VersionInterval>()) { union, predicate ->
                VersionInterval.or(union, VersionPredicate.parse(predicate.jsonPrimitive.content).interval)
            }
            allowed = VersionInterval.and(allowed, if (kind == "breaks") VersionInterval.not(ranges) else ranges)
        }
    }
    require(allowed.isNotEmpty()) { "No compatible Fabric Loader version for ${mod["id"]}" }
    val minimum = allowed.first().min ?: return FabricUtil.COMPATIBILITY_0_9_2
    return compatibilityLevels.firstOrNull { minimum >= it.first }?.second ?: FabricUtil.COMPATIBILITY_0_9_2
}

internal fun decorateFabricConfigs(configs: Set<Config>, owners: Map<String, String>) {
    for ((artifact, group) in configs.groupBy { owners[it.name] }) {
        if (artifact == null) continue
        val mod = JarFile(artifact).use { jar ->
            val entry = jar.getJarEntry("fabric.mod.json") ?: return@use null
            jar.getInputStream(entry).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        } ?: continue
        val id = mod["id"]?.jsonPrimitive?.content ?: continue
        val compatibility = fabricCompatibility(mod)
        for (config in group) {
            config.config.decorate(FabricUtil.KEY_MOD_ID, id)
            config.config.decorate(FabricUtil.KEY_COMPATIBILITY, compatibility)
        }
    }
}

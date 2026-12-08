import net.msrandom.minecraftcodev.core.MappingsNamespace
import net.msrandom.minecraftcodev.core.task.ResolveMinecraftClient
import net.msrandom.minecraftcodev.core.task.ResolveMinecraftCommon
import net.msrandom.minecraftcodev.core.task.ResolveMinecraftMappings
import net.msrandom.minecraftcodev.remapper.task.LoadMappings
import net.msrandom.minecraftcodev.remapper.task.RemapTask

plugins {
    java
    id("minecraft-codev-remapper")
}

repositories {
    maven(url = "https://libraries.minecraft.net/")
    mavenCentral()
}

val printCompileClasspath by tasks.registering {
    doLast {
        println()
        println(configurations.compileClasspath.get().joinToString("\n"))
    }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
}

val gameVersion = "1.18.2"

val resolveCommon by tasks.registering(ResolveMinecraftCommon::class) {
    minecraftVersion.set(gameVersion)
}

val resolveClient by tasks.registering(ResolveMinecraftClient::class) {
    minecraftVersion.set(gameVersion)
}

val resolveMappings by tasks.registering(ResolveMinecraftMappings::class) {
    minecraftVersion.set(gameVersion)
    server.set(false)
}

val loadMappings by tasks.registering(LoadMappings::class) {
    mappings.from(resolveMappings.flatMap { it.output })
    javaExecutable.set(javaToolchains.launcherFor(java.toolchain).map { it.executablePath })
}

val remapCommon by tasks.registering(RemapTask::class) {
    inputFile.set(resolveCommon.flatMap { it.output })
    classpath.from(resolveClient.flatMap { it.output })
    mappings.set(loadMappings.flatMap { it.output })
    sourceNamespace.set(MappingsNamespace.OBF)
}

val remapClient by tasks.registering(RemapTask::class) {
    inputFile.set(resolveClient.flatMap { it.output })
    classpath.from(resolveCommon.flatMap { it.output })
    mappings.set(loadMappings.flatMap { it.output })
    sourceNamespace.set(MappingsNamespace.OBF)
}

dependencies {
    implementation(files(remapCommon.flatMap { it.outputFile }, remapClient.flatMap { it.outputFile }))
}

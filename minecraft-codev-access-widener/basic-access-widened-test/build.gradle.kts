import net.msrandom.minecraftcodev.accesswidener.AccessWiden
import net.msrandom.minecraftcodev.core.task.ResolveMinecraftCommon

plugins {
    java
    id("minecraft-codev-access-widener")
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

val resolveCommon by tasks.registering(ResolveMinecraftCommon::class) {
    minecraftVersion.set("1.18.2")
}

val widenMinecraft by tasks.registering(AccessWiden::class) {
    inputFile.set(resolveCommon.flatMap { it.output })
    accessWideners.from(layout.projectDirectory.file("test.accessWidener"))
}

dependencies {
    implementation(files(widenMinecraft.flatMap { it.outputFile }))
}

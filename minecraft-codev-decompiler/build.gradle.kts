plugins {
    `kotlin-dsl`
    `java-gradle-plugin`
}

gradlePlugin {
    plugins.create("minecraftCodevDecompiler") {
        id = project.name
        description = "A Minecraft Codev module that provides ways of decompiling & generating sources."
        implementationClass = "net.msrandom.minecraftcodev.decompiler.MinecraftCodevDecompilerPlugin"
    }
}

dependencies {
    implementation(group = "org.vineflower", name = "vineflower", version = "1.10.1")
    implementation("org.ow2.asm:asm-commons:9.3")
    implementation("com.dynatrace.hash4j:hash4j:0.31.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.9.0-M1")

    implementation(projects.minecraftCodevCore)
}

tasks.test {
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.current()) })
}

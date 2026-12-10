plugins {
    `kotlin-dsl`
    `java-gradle-plugin`
}

gradlePlugin {
    plugins.create("minecraftCodevAccessWidener") {
        id = project.name
        description = "A Minecraft Codev module that allows applying access wideners to dependencies."
        implementationClass = "net.msrandom.minecraftcodev.accesswidener.MinecraftCodevAccessWidenerPlugin"
    }
}

dependencies {
    api(group = "net.fabricmc", name = "class-tweaker", version = "0.2")
    api(group = "org.cadixdev", name = "at", version = "0.1.0-rc1")

    implementation(projects.minecraftCodevCore)

    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.9.0-M1")
}

tasks.test {
    dependsOn(tasks.pluginUnderTestMetadata)
    javaLauncher.set(
        javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(JavaVersion.current().majorVersion))
        },
    )
}

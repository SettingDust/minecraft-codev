package net.msrandom.minecraftcodev.mixins

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class MixinProducerTests {
    @TempDir lateinit var root: Path

    private fun url(path: String) = Path.of(path).toUri().toURL()

    @Test fun projectEngineUsesLoaderThresholdsAndKeepsTheFirstCompleteEngine() {
        val runtime = System.getProperty("fixture.mixinRuntime").split(java.io.File.pathSeparator)
        val bundled = Path.of(org.spongepowered.asm.launch.MixinBootstrap::class.java.protectionDomain.codeSource.location.toURI())
        val partial = root.resolve("partial")
        val bootstrap = partial.resolve("org/spongepowered/asm/launch/MixinBootstrap.class")
        java.nio.file.Files.createDirectories(bootstrap.parent)
        java.nio.file.Files.createFile(bootstrap)
        assertEquals(null, projectMixinEngine(listOf(partial.toString())))
        val entries = listOf(partial.toString()) + runtime + bundled.toString()
        val engine = requireNotNull(projectMixinEngine(entries))
        assertEquals(runtime.single { it.contains("sponge-mixin-") }, engine)
        IsolatingMixinClassLoader(implementationInputs(engine).map(::url).toTypedArray(),
            entries.map(::url).toTypedArray(), url(engine)).use { loader ->
            val type = loader.loadClass("org.spongepowered.asm.launch.MixinBootstrap")
            assertEquals(url(engine), type.protectionDomain.codeSource.location)
            val json = loader.loadClass("kotlinx.serialization.json.Json").getField("Default").get(null)
            val parse = json.javaClass.getMethod("parseToJsonElement", String::class.java)
            val compat = loader.loadClass("net.msrandom.minecraftcodev.mixins.runtime.FabricCompatibilityKt")
                .getMethod("fabricCompatibility", loader.loadClass("kotlinx.serialization.json.JsonObject"))
            for ((version, level) in mapOf("0.8.2" to 9002, "0.17.3" to 16005, "0.18.4" to 17000, "0.19.0" to 17001)) {
                val mod = parse.invoke(json, """{"depends":{"fabricloader":">=$version"}}""")
                assertEquals(level, compat.invoke(null, mod))
            }
        }
    }

    @Test fun mixinExtrasCanLookUpLoggerOnLegacySpongeEngine() {
        val engine = System.getProperty("fixture.forgeMixin")
        IsolatingMixinClassLoader(implementationInputs(engine).map(::url).toTypedArray(),
            emptyArray(), url(engine)).use { loader ->
            val service = loader.loadClass("org.spongepowered.asm.service.MixinService")
                .getMethod("getService").invoke(null)
            val getLogger = service.javaClass.getMethod("getLogger", String::class.java)
            assertNotNull(getLogger.invoke(service, "MixinExtras"))
        }
    }

    @Test fun bootstrapAndApplyOneMixinThroughCodevProducer() {
        val fixture = MixinFixture(root)
        fixture.target = OrdinaryInputs.copyJar("target", root.resolve("target.jar"))
        val source = OrdinaryInputs.copyJar("smoke-source", root.resolve("smoke-source.jar"))
        val output = fixture.produce("startup", listOf(source.toString()), emptyList())
        assertEquals(42, fixture.value(output))
        val forge = fixture.produce("sponge", listOf(source.toString()), listOf(System.getProperty("fixture.forgeMixin")))
        assertEquals(42, fixture.value(forge))
    }

    @Test fun onlySelectedSourcesRegisterPluginsThroughMixin() {
        val fixture = MixinFixture(root)
        fixture.target = OrdinaryInputs.copyJar("target", root.resolve("target.jar"))
        val smoke = OrdinaryInputs.copyJar("smoke-source", root.resolve("smoke.jar"))
        val classes = root.resolve("classes")
        OrdinaryInputs.copyClasses("main", classes)
        val plugin = "demo.Bootstrap"
        val bootstrap = """{"minVersion":"0.8","package":"demo.bootstrap","plugin":"$plugin"}""".toByteArray()
        val ordinary = """{"required":true,"package":"demo.mixin","plugin":"$plugin","mixins":["Good"]}""".toByteArray()
        val source = fixture.jar("source.jar", mapOf(
            "fixture.list" to "source.json".toByteArray(), "source.json" to ordinary,
            "demo/mixin/Good.class" to fixture.read(smoke, "demo/mixin/Good.class"),
        ))
        fun dependency(list: String) = fixture.jar("$list.jar", mapOf(
            "demo/Bootstrap.class" to java.nio.file.Files.readAllBytes(classes.resolve("demo/Bootstrap.class")),
            list to "init.json\ninit.json".toByteArray(),
            "init.json" to bootstrap,
        ))
        val sources = listOf(source.toString())
        val dependency = dependency("fixture.list").toString()
        assertEquals(1, fixture.value(fixture.produce("classpath", sources, listOf(dependency))))
        val selected = sources + dependency
        assertEquals(listOf("source.json", "init.json"), discoverMixinConfigs(
            fixture.target.toString(), selected, linkedMapOf()))
        assertEquals(42, fixture.value(fixture.produce("enabled", selected, emptyList())))
        val clientOnly = dependency("fixture.client.list").toString()
        assertEquals(1, fixture.value(fixture.produce("server", sources + clientOnly, emptyList())))
    }

    @Test fun isolatedEngineDecoratesConfigFromItsDeclaringMod() {
        val fixture = MixinFixture(root)
        fixture.target = OrdinaryInputs.copyJar("target", root.resolve("target.jar"))
        val smoke = OrdinaryInputs.copyJar("smoke-source", root.resolve("smoke.jar"))
        val classes = root.resolve("classes")
        OrdinaryInputs.copyClasses("main", classes)
        val source = fixture.jar("legacy.jar", mapOf(
            "fixture.list" to "legacy.json".toByteArray(),
            "fabric.mod.json" to """{"id":"legacy","depends":{"fabricloader":">=0.8.2"}}""".toByteArray(),
            "legacy.json" to """{"required":true,"package":"demo.mixin","plugin":"demo.Bootstrap","mixins":["Good"]}""".toByteArray(),
            "demo/mixin/Good.class" to fixture.read(smoke, "demo/mixin/Good.class"),
            "demo/Bootstrap.class" to java.nio.file.Files.readAllBytes(classes.resolve("demo/Bootstrap.class")),
        ))
        val loader = net.fabricmc.loader.api.Version::class.java.protectionDomain.codeSource.location
        val output = fixture.produce("decorated", listOf(source.toString()), listOf(Path.of(loader.toURI()).toString()))
        assertEquals(42, fixture.value(output))
    }
}

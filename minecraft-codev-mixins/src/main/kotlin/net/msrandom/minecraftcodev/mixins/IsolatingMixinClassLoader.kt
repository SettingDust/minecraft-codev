package net.msrandom.minecraftcodev.mixins

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.tree.ClassNode
import java.io.*
import java.net.*
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.security.CodeSource
import java.security.ProtectionDomain
import java.security.cert.Certificate
import java.util.Collections
import java.util.Enumeration

/** One disposable implementation domain, with ordered task classes and resources. */
class IsolatingMixinClassLoader @JvmOverloads constructor(
    implementation: Array<URL>, inputs: Array<URL>, projectEngine: URL? = null
) : URLClassLoader(
    implementation.filterNot { it == projectEngine }.toTypedArray(), ClassLoader.getPlatformClassLoader()
) {
    // Never give task inputs to URLClassPath: it would insert Manifest Class-Path entries.
    private class ExplicitRoots(inputs: Array<URL>) : URLClassLoader(emptyArray(), null) {
        private val roots = inputs.map {
            require(it.protocol == "file") { "Non-local task input: $it" }
            Paths.get(it.toURI())
        }
        override fun findResource(name: String): URL? {
            archivePath(name)
            for (root in roots) {
                val attributes = attributes(root) ?: continue
                if (attributes.isDirectory) {
                    // A legal ZIP entry can be unrepresentable as a local filename (for example '?' on Windows).
                    val resource = try { root.resolve(name) } catch (unrepresentable: InvalidPathException) { continue }
                    if (attributes(resource) != null) return URL(resource.toUri().toASCIIString())
                } else {
                    val entry = java.util.jar.JarFile(root.toFile(), true, java.util.jar.JarFile.OPEN_READ,
                        java.util.jar.JarFile.runtimeVersion()).use { it.getJarEntry(name)?.realName } ?: continue
                    val encoded = URI(null, null, "/$entry", null).toASCIIString().substring(1)
                    val location = URL(root.toUri().toASCIIString())
                    return URL("jar:$location!/$encoded")
                }
            }
            return null
        }
    }
    private val task = ExplicitRoots(inputs)
    private val engine = projectEngine?.let { ExplicitRoots(arrayOf(it)) }

    private fun projectEngineClass(name: String) = engine != null &&
        (name.startsWith("org.spongepowered.asm.") || name.startsWith("org.spongepowered.include."))
    companion object {
        private const val RUNTIME = "net.msrandom.minecraftcodev.mixins.runtime."
        private fun archivePath(name: String) {
            require(name.isNotBlank() && name.none { it < ' ' } && !name.startsWith("/") && !name.contains('\\') && !name.contains(':') && name.split('/').none { it == "." || it == ".." }) { "Unsafe archive path: $name" }
        }
        private fun attributes(path: Path): BasicFileAttributes? = try {
            Files.readAttributes(path, BasicFileAttributes::class.java)
        } catch (absent: NoSuchFileException) { null }
        private fun uncached(resource: URL?): URL? {
            if (resource == null) return null
            try {
                // URL-based plugin reads must not leave JDK-global cached archive handles.
                return URL(null, resource.toExternalForm(), object : URLStreamHandler() {
                    override fun openConnection(ignored: URL): URLConnection = resource.openConnection().apply { useCaches = false }
                })
            } catch (failure: MalformedURLException) { throw IllegalStateException(failure) }
        }
        private fun stream(resource: URL): InputStream = resource.openConnection().apply { useCaches = false }.getInputStream()
        private fun owned(name: String): Boolean = name.startsWith(RUNTIME) || name.startsWith("kotlin.") || name.startsWith("kotlinx.serialization.") || name.startsWith("net.fabricmc.mappingio.") ||
            name.startsWith("org.spongepowered.asm.") || name.startsWith("org.spongepowered.include.") || name.startsWith("org.objectweb.asm.") ||
            name.startsWith("com.google.gson.") || name.startsWith("com.google.common.") || name.startsWith("com.google.thirdparty.")
    }
    // MixinExtras reflects over all public descriptors, even when looking up only getLogger.
    // Keep newer service hooks only if their return types exist in the selected engine.
    override fun findClass(name: String): Class<*> {
        if (name != RUNTIME + "IsolatedMixinService" || engine == null) return super.findClass(name)
        val resource = uncached(findResource(name.replace('.', '/') + ".class")) ?: throw ClassNotFoundException(name)
        val service = ClassNode()
        stream(resource).use { ClassReader(it).accept(service, 0) }
        service.methods.removeIf { method ->
            (method.name == "getAdviceProvider" || method.name == "getFeatureValidator") &&
                engine.findResource(org.objectweb.asm.Type.getReturnType(method.desc).internalName + ".class") == null
        }
        val writer = ClassWriter(0)
        service.accept(writer)
        val bytes = writer.toByteArray()
        return defineClass(name, bytes, 0, bytes.size)
    }

    @Synchronized
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        var found = findLoadedClass(name)
        if (found == null) {
            try { found = parent.loadClass(name) } catch (absent: ClassNotFoundException) {
                if (owned(name) && !projectEngineClass(name)) found = findClass(name)
                else {
                    val path = name.replace('.', '/') + ".class"
                    archivePath(path)
                    val domain = if (projectEngineClass(name)) engine!! else task
                    val resource = uncached(domain.findResource(path)) ?: throw absent
                    try {
                        stream(resource).use { stream ->
                            val bytes = stream.readAllBytes()
                            val origin = when (resource.protocol) {
                                "jar" -> (resource.openConnection() as JarURLConnection).jarFileURL
                                "file" -> {
                                    var root = Paths.get(resource.toURI())
                                    repeat(path.split('/').size) { root = root.parent }
                                    root.toUri().toURL()
                                }
                                else -> throw IllegalArgumentException("Untracked resource origin: $resource")
                            }
                            found = defineClass(name, bytes, 0, bytes.size, ProtectionDomain(CodeSource(origin, null as Array<Certificate>?), null))
                        }
                    } catch (failure: Exception) { throw ClassNotFoundException(name, failure) }
                }
            }
        }
        if (resolve) resolveClass(found)
        return found!!
    }
    override fun getResource(name: String): URL? {
        archivePath(name)
        // Upstream Sponge Mixin discovers its host through ServiceLoader, without Fabric selectors.
        val provider = when (name) {
            "META-INF/services/org.spongepowered.asm.service.IMixinService" -> "IsolatedMixinService"
            "META-INF/services/org.spongepowered.asm.service.IMixinServiceBootstrap" -> "IsolatedMixinServiceBootstrap"
            "META-INF/services/org.spongepowered.asm.service.IGlobalPropertyService" -> "IsolatedMixinGlobalPropertyService"
            else -> null
        }
        if (provider != null) return URL(null, "codev:/$name", object : URLStreamHandler() {
            override fun openConnection(url: URL) = object : URLConnection(url) {
                override fun connect() {}
                override fun getInputStream() = (RUNTIME + provider).byteInputStream()
            }
        })
        val type = name.replace('/', '.')
        if (projectEngineClass(type)) return uncached(engine!!.findResource(name))
        if (owned(type)) return uncached(findResource(name))
        val platform = parent.getResource(name)
        if (platform != null && platform.protocol == "jrt") return platform
        return uncached(task.findResource(name))
    }
    override fun getResources(name: String): Enumeration<URL> {
        val resource = getResource(name)
        return Collections.enumeration(if (resource == null) Collections.emptyList() else Collections.singletonList(resource))
    }
    @Throws(IOException::class)
    override fun close() { engine.use { task.use { super.close() } } }
}

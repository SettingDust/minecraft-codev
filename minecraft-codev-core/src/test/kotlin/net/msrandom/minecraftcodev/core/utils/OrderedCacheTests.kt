package net.msrandom.minecraftcodev.core.utils

import com.dynatrace.hash4j.file.FileHashing
import com.dynatrace.hash4j.hashing.Hashing
import org.apache.commons.compress.archivers.zip.ZipFile
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OrderedCacheTests {
    @TempDir lateinit var root: Path

    @Test fun historicalForgeKeyReadsExistingOutput() {
        val input = Files.writeString(root.resolve("input"), "input")
        val old = Files.createDirectories(root.resolve("cached-operations/forge/b466a260"))
        Files.writeString(old.resolve("result"), "old Forge output")
        val output = root.resolve("result")
        cacheExpensiveOperation(root, "forge", listOf(input, "forge", input), output) { error("historical cache miss") }
        assertEquals("old Forge output", Files.readString(output))
    }

    private fun query(key: List<Any>): String {
        val output = root.resolve("result")
        cacheOrderedOperation(root, "ordered", key, output) { (temp) -> Files.writeString(temp, temp.toString()) }
        return Files.readString(output)
    }

    @Test fun orderedInputsRemainStableAcrossParallelFileReads() {
        val files = (0 until 12).map { index ->
            val bytes = ByteArray(200000).also { Random(index.toLong()).nextBytes(it) }
            Files.write(root.resolve("file-$index"), bytes)
        }
        val first = query(files)
        repeat(20) { assertEquals(first, query(files)) }
        assertNotEquals(first, query(files.reversed()))
        assertNotEquals(first, query(files + listOf(files.first())))
        assertNotEquals(query(listOf(files.first(), "file-0")), query(listOf("file-0", files.first())))
        val file = Files.writeString(root.resolve("text"), "same")
        assertNotEquals(query(listOf("same")), query(listOf(file)))
    }

    @Test fun directoryKeyUsesSortedRelativeNamesAndContents() {
        val a = Files.createDirectory(root.resolve("a"))
        val b = Files.createDirectory(root.resolve("b"))
        val names = listOf("a.txt", "nested/b.txt")
        for ((dir, order) in listOf(a to names, b to names.reversed())) {
            for (name in order) {
                Files.createDirectories(dir.resolve(name).parent)
                Files.writeString(dir.resolve(name), name)
            }
        }
        val key = query(listOf(a))
        assertEquals(key, query(listOf(b)))
        Files.move(b.resolve("a.txt"), b.resolve("renamed"))
        assertNotEquals(key, query(listOf(b)))
        Files.writeString(a.resolve("nested/b.txt"), "changed")
        assertNotEquals(key, query(listOf(a)))
    }

    @Test fun rawFingerprintMatchesEntireCompressedStreamUnderConcurrency() {
        val jar = root.resolve("input.jar")
        val bytes = ByteArray(512000).also { Random(42).nextBytes(it) }
        ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
            zip.putNextEntry(ZipEntry("example.class"))
            zip.write(bytes)
        }
        val expected = ZipFile.builder().setPath(jar).get().use { zip ->
            val entry = zip.getEntry("example.class")
            val raw = zip.getRawInputStream(entry).use { it.readBytes() }
            val hash = FileHashing.imohash1_0_2(0, Long.MAX_VALUE)
                .hashInputStreamTo128Bits(raw.inputStream(), raw.size.toLong())
            Hashing.xxh3_128().hashStream().putInt(entry.method).putLong(entry.size).putLong(entry.crc)
                .putBytes(hash.toByteArray()).get().toByteArray()
        }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val reads = List(24) { Callable { RawJarHashes(jar).use { it.fingerprint("example.class") } } }
            pool.invokeAll(reads).forEach { assertArrayEquals(expected, it.get()) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun classResultSeparatesContextFromInputAndReportsHits() {
        val cache = ClassResultCache(root)
        fun lookup(context: String, input: String, result: String) = String(cache.getOrCompute(
            context.toByteArray(), input.toByteArray(),
        ) { result.toByteArray() })
        assertEquals("first", lookup("ab", "c", "first"))
        assertEquals("second", lookup("a", "bc", "second"))
        assertEquals("first", lookup("ab", "c", "unexpected"))
        assertEquals("1/3 (33.3%)", cache.summary())
        val key = byteArrayOf(1)
        assertNull(cache.lookup(key, key))
        cache.store(key, key, byteArrayOf())
        assertEquals("1/4 (25.0%)", cache.summary())
        assertArrayEquals(byteArrayOf(), cache.lookup(key, key))
        assertEquals("2/5 (40.0%)", cache.summary())
    }
}

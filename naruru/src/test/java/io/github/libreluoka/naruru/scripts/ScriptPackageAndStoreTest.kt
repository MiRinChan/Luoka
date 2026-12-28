package io.github.libreluoka.naruru.scripts

import io.github.libreluoka.naruru.scripts.ScriptPackageError.*
import io.github.libreluoka.naruru.ui.LogLevel
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptPackageAndStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val id = "dev.example"
    private val base = """{"manifest_version":1,"id":"dev.example","name":" Example "}"""
    private fun manifest(extra: String) = base.dropLast(1) + "," + extra + "}"

    private fun zip(json: String? = base, vararg files: Pair<String, ByteArray>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { out ->
            fun add(path: String, data: ByteArray) {
                out.putNextEntry(ZipEntry(path))
                out.write(data)
                out.closeEntry()
            }
            if (json != null) add("manifest.json", json.toByteArray())
            for ((path, data) in files) add(path, data)
        }
        return buffer.toByteArray()
    }

    private fun parse(json: String = base, code: String = "pass") =
        ScriptPackageValidator.parse(zip(json, "main.py" to code.toByteArray())).getOrThrow()

    private inline fun <reified T : ScriptPackageError> reject(bytes: ByteArray) {
        val error = ScriptPackageValidator.parse(bytes).exceptionOrNull()
        assertTrue("Expected " + T::class + ", got " + error, error is T)
    }

    @Test fun installAndReload() {
        val icon = byteArrayOf(1, 2, 3)
        val bytes = zip(
            manifest(""""icon":"assets/icon.png","triggers":["onStart","onStart","onUnlock"]"""),
            "main.py" to "pass".toByteArray(), "lib/util.py" to byteArrayOf(), "assets/icon.png" to icon,
        )
        val parsed = ScriptPackageValidator.parse(bytes).getOrThrow()
        assertArrayEquals(icon, parsed.iconBytes)
        val installed = ScriptRepository(temp.root).install(parsed, 10)
        assertFalse(installed.enabled)
        assertEquals("Example", installed.manifest.name)
        assertEquals("1.0.0", installed.manifest.version)
        assertEquals(listOf("onStart", "onUnlock"), installed.manifest.triggers)
        assertEquals(bytes.size, installed.packageSizeBytes)
        val repo = ScriptRepository(temp.root)
        assertEquals(listOf(installed), repo.list())
        assertEquals("pass", repo.entryFile(id)!!.readText())
        assertArrayEquals(icon, repo.iconFile(id)!!.readBytes())
        assertTrue(File(repo.packageDir(id), "lib/util.py").isFile)
    }

    @Test fun sizeAndCountLimits() {
        val max = ScriptPackageLimits.MAX_ZIP_BYTES
        val input = ByteArray(max + 9).inputStream()
        assertNull(ScriptPackageValidator.readBounded(input))
        assertEquals(8, input.available())
        assertEquals(max, ScriptPackageValidator.readBounded(ByteArray(max).inputStream())!!.size)
        reject<TooLarge>(zip(base, "main.py" to kotlin.random.Random(1).nextBytes(max + 1)))
        val budget = ScriptPackageLimits.MAX_UNCOMPRESSED_BYTES - base.toByteArray().size
        val source = ScriptPackageLimits.MAX_PYTHON_SOURCE_BYTES
        val main = "main.py" to ByteArray(source)
        assertTrue(ScriptPackageValidator.parse(zip(base, main, "asset" to ByteArray(budget - source))).isSuccess)
        reject<SourceTooLarge>(zip(base, "main.py" to ByteArray(source + 1)))
        reject<SourceTooLarge>(zip(base, "main.py" to byteArrayOf(), "lib/mod.py" to ByteArray(source + 1)))
        reject<UnpackedTooLarge>(zip(base, main, "asset" to ByteArray(budget - source + 1)))
        reject<UnpackedTooLarge>(zip(base, "assets/" to ByteArray(budget + 1)))
        reject<InvalidZip>(zip(base, *Array(128) { "file$it" to byteArrayOf() }))
    }

    // ZipOutputStream requires sizes up front for STORED entries.
    private fun streamingStored(flags: Int = 8, corrupt: Boolean = false): ByteArray {
        val out = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        val directory = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        for ((path, text) in listOf("manifest.json" to base, "main.py" to "pass")) {
            val name = path.toByteArray()
            val data = text.toByteArray()
            val crc = CRC32().apply { update(data) }.value.toInt()
            val local = out.position()
            out.putInt(0x04034b50).putShort(20).putShort(flags.toShort()).putShort(0).putInt(0)
                .putInt(0).putInt(0).putInt(0).putShort(name.size.toShort()).putShort(0).put(name)
            if (corrupt && path == "main.py") data[0] = 0
            out.put(data).putInt(0x08074b50).putInt(crc).putInt(data.size).putInt(data.size)
            directory.putInt(0x02014b50).putShort(20).putShort(20).putShort(flags.toShort())
                .putShort(0).putInt(0).putInt(crc).putInt(data.size).putInt(data.size)
                .putShort(name.size.toShort()).putInt(0).putInt(0).putInt(0).putInt(local).put(name)
        }
        val start = out.position()
        out.put(directory.array(), 0, directory.position())
        out.putInt(0x06054b50).putInt(0).putShort(2).putShort(2)
            .putInt(directory.position()).putInt(start).putShort(0)
        return out.array().copyOf(out.position())
    }

    @Test fun storedDescriptorsCheckContentAndEncryption() {
        val parsed = ScriptPackageValidator.parse(streamingStored()).getOrThrow()
        assertArrayEquals("pass".toByteArray(), parsed.files["main.py"])
        reject<InvalidZip>(streamingStored(corrupt = true))
        reject<InvalidZip>(streamingStored(flags = 9))
    }

    @Test fun deflatedOutputCannotExceedDeclaredSize() {
        val bytes = zip(base, "main.py" to ByteArray(65536))
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val directory = data.getInt(bytes.size - 6)
        val main = directory + 46 + "manifest.json".length
        // Keep the final descriptor and directory consistent but understate the output.
        data.putInt(directory - 4, 1)
        data.putInt(main + 24, 1)
        reject<InvalidZip>(bytes)
    }

    @Test fun logTimestampsSurviveReloadAlongsideLegacyRows() {
        File(temp.root, "logs.json").writeText(
            """[{"source":"old","message":"legacy","time":"12:00","level":"Info"}]"""
        )
        ScriptLogStore(temp.root).append(LogLevel.Info, "new", "event", id, 1000L)
        assertEquals(listOf(null, 1000L), ScriptLogStore(temp.root).entries().map { it.timestampMs })
    }

    @Test fun pathsAndCorruption() {
        for (path in listOf("../escape.py", "/abs.py", "a/../b.py", "a\\b.py", "./a", "a//b", "a\u0000b")) {
            reject<UnsafePath>(zip(base, path to byteArrayOf()))
        }
        reject<UnsafePath>(zip(base, "a" to byteArrayOf(), "a/b" to byteArrayOf()))
        reject<UnsafePath>(zip(base, "a/" to byteArrayOf(), "a" to byteArrayOf()))
        reject<InvalidZip>(byteArrayOf())
        val bytes = zip(base, "main.py" to byteArrayOf())
        reject<InvalidZip>(bytes.copyOf(bytes.size - 1))
        bytes[30 + "manifest.json".length] = (bytes[30 + "manifest.json".length].toInt() xor 1).toByte()
        reject<InvalidZip>(bytes)
    }

    @Test fun schemaErrors() {
        reject<MissingManifest>(zip(null, "main.py" to byteArrayOf()))
        for (json in listOf(
            "{", "{}", base + "null", base.replace("name", "other"), base.replace(" Example ", " "),
            base.replace(" Example ", "x".repeat(81)), base.replace(id, ""), base.replace(id, "a/b"),
            base.replace(id, "a..b"), manifest(""""entry":"../a.py""""), manifest(""""entry":"file.txt""""),
            manifest(""""icon":"/a""""), manifest(""""triggers":[" "]"""), manifest(""""triggers":[1]"""),
            manifest(""""name":"duplicate""""), manifest(""""author":null"""),
        )) reject<InvalidManifest>(zip(json))
        reject<UnsupportedVersion>(zip(base.replace(":1", ":2")))
        reject<UnsupportedVersion>(zip(manifest(""""min_luoka_api":2""")))
        reject<MissingEntry>(zip(base))
        reject<MissingIcon>(zip(manifest(""""icon":"icon.png""""), "main.py" to byteArrayOf()))
    }

    @Test fun updateTogglesAndDelete() {
        val repo = ScriptRepository(temp.root)
        repo.install(parse(manifest(""""triggers":["onStart","onBoot","background"]""")), 10)
        repo.setEnabled(id, true)
        repo.setTriggerEnabled(id, "onStart", false)
        assertNull(repo.setTriggerEnabled(id, "unknown", true))
        assertFalse("onStart" in ScriptRepository(temp.root).get(id)!!.enabledTriggers)
        val next = parse(manifest(""""version":"2","triggers":["onStart","onUnlock","background"]"""), "updated")
        repo.install(next, 20)
        val loaded = ScriptRepository(temp.root).get(id)!!
        assertTrue(loaded.enabled)
        assertEquals(setOf("background"), loaded.enabledTriggers)
        assertEquals(10L, loaded.installedAtMs)
        assertEquals(20L, loaded.updatedAtMs)
        assertEquals("2", loaded.manifest.version)
        assertEquals("updated", repo.entryFile(id)!!.readText())
        assertTrue(repo.delete(id))
        assertFalse(repo.packageDir(id).exists())
        assertNull(ScriptRepository(temp.root).get(id))
        assertFalse(repo.delete(id))
    }

    @Test fun failedSwapRestoresPreviousFiles() {
        val repo = ScriptRepository(temp.root)
        val old = repo.install(parse())
        val next = parse(code = "new")
        assertTrue(File(temp.root, "registry.json.tmp").mkdir())
        assertTrue(runCatching { repo.install(next) }.isFailure)
        assertEquals(old, repo.get(id))
        assertEquals("pass", repo.entryFile(id)!!.readText())
        val unsafe = next.copy(files = next.files + ("../escaped" to byteArrayOf()))
        assertThrows(IllegalArgumentException::class.java) { repo.install(unsafe) }
        assertFalse(File(temp.root, "packages/escaped").exists())
    }

    @Test fun recoverInterruptedUpgradeBeforeRegistryCommit() {
        val repo = ScriptRepository(temp.root)
        val old = repo.install(parse(), 10)
        val target = repo.packageDir(id)
        val backup = File(target.parentFile, ".backup-interrupted_$id")
        assertTrue(target.renameTo(backup))
        assertTrue(target.mkdir())
        File(target, "main.py").writeText("uncommitted")
        assertEquals(old, ScriptRepository(temp.root).get(id))
        assertEquals("pass", repo.entryFile(id)!!.readText())
        assertFalse(backup.exists())
    }

    @Test fun sortedListAndNestedEntry() {
        val repo = ScriptRepository(temp.root)
        for ((key, name) in listOf("zz" to "Alpha", "aa" to "alpha", "bb" to "Beta")) {
            val json = manifest(""""entry":"src/app.py","icon":"  """").replace(id, key).replace(" Example ", name)
            val bytes = zip(json, "src/app.py" to "pass".toByteArray())
            repo.install(ScriptPackageValidator.parse(bytes).getOrThrow())
            assertEquals("pass", repo.entryFile(key)!!.readText())
            assertNull(repo.iconFile(key))
        }
        assertEquals(listOf("aa", "zz", "bb"), repo.list().map { it.manifest.id })
    }

    @Test fun jsonRoundTripAndInvalidSyntax() {
        val value = ScriptJson.parse("""{"a":[null,true,false,-9,1.25e2,"\u4e2d\n\"\\"]}""")
        assertEquals(value, ScriptJson.parse(ScriptJson.stringify(value)))
        for (bad in listOf("[1,]", "01", "+1", "1.", "1e", "\"\\q\"", "\"\n\"", "[".repeat(100))) {
            assertThrows(IllegalArgumentException::class.java) { ScriptJson.parse(bad) }
        }
    }

    @Test fun corruptRegistryAndManifestAreIsolated() {
        val repo = ScriptRepository(temp.root)
        repo.install(parse())
        File(temp.root, "registry.json").writeText("{")
        assertTrue(repo.list().isEmpty())
        assertTrue(temp.root.list()!!.any { it.startsWith("registry.json.corrupt-") })
        repo.install(parse())
        repo.install(parse(base.replace(id, "healthy")))
        val manifest = File(repo.packageDir(id), "manifest.json")
        manifest.writeText("broken")
        assertEquals(listOf("healthy"), repo.list().map { it.manifest.id })
        repo.setEnabled("healthy", true)
        repo.install(parse(code = "fixed"))
        assertEquals("fixed", repo.entryFile(id)!!.readText())
        manifest.writeText("{}")
        assertTrue(repo.delete(id))
        assertFalse(repo.packageDir(id).exists())
        assertTrue(repo.get("healthy")!!.enabled)
    }

    @Test fun damagedStorageSelfHeals() {
        val kv = ScriptKvStore(temp.root)
        val file = File(temp.root, "storage/$id.json")
        kv.set(id, "k", "old")
        file.writeText("[")
        assertEquals("default", kv.get(id, "k", "default"))
        assertFalse(file.exists())
        file.writeText("[]")
        kv.set(id, "k", "new")
        assertEquals("new", kv.get(id, "k"))
        file.writeText("broken")
        kv.delete(id, "k")
        assertEquals("{}", file.readText())
    }

    @Test fun interruptedDeletionRecoversBeforeReinstall() {
        val repo = ScriptRepository(temp.root)
        val storage = ScriptKvStore(temp.root)
        val logs = ScriptLogStore(temp.root)
        for (beforeCommit in listOf(true, false)) {
            repo.install(parse())
            storage.set(id, "k", "old")
            logs.append(io.github.libreluoka.naruru.ui.LogLevel.Info, "source", "old", id)
            if (beforeCommit) {
                File(temp.root, "packages/.deleting-$id").createNewFile()
            } else {
                assertTrue(repo.delete(id))
                repo.packageDir(id).mkdirs()
            }
            assertEquals(listOf(id), repo.pendingDeletions())
            assertThrows(IllegalStateException::class.java) { repo.install(parse()) }
            ScriptRuntimeManager(ScriptRepository(temp.root), logs, storage,
                ScriptEngineRunner { _, _, _, _, _ -> ScriptResult(true) },
                { _, _ -> "" }, { _, _, _ -> }).close()
            assertTrue(repo.pendingDeletions().isEmpty())
            assertFalse(repo.packageDir(id).exists())
            assertNull(storage.get(id, "k"))
            assertTrue(logs.entries().isEmpty())
            assertTrue(repo.list().isEmpty())
        }
        repo.install(parse())
    }

    @Test fun failedLogCleanupKeepsMarkerUntilRetry() {
        val repo = ScriptRepository(temp.root)
        val storage = ScriptKvStore(temp.root)
        val logs = ScriptLogStore(temp.root)
        repo.install(parse())
        storage.set(id, "k", "old")
        logs.append(io.github.libreluoka.naruru.ui.LogLevel.Info, "source", "old", id)
        assertTrue(repo.delete(id))
        val file = File(temp.root, "logs.json")
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        assertThrows(java.io.IOException::class.java) { repo.completeDeletion(id, storage, logs) }
        assertNull(storage.get(id, "k"))
        assertEquals(listOf(id), repo.pendingDeletions())
        assertThrows(IllegalStateException::class.java) { repo.install(parse()) }
        assertTrue(file.delete())
        repo.completeDeletion(id, storage, logs)
        assertTrue(logs.entries().isEmpty())
        assertTrue(repo.pendingDeletions().isEmpty())
        repo.install(parse())
    }
}

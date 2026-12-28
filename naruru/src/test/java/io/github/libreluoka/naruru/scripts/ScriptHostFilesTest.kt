package io.github.libreluoka.naruru.scripts

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptHostFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private class Provider : ScriptHostFiles.Documents<Int> {
        val names = mutableMapOf<Int, String>()
        val data = mutableMapOf<Int, String>()
        var rejectTemp = false
        var rejectDelete = false
        var staging = true
        override fun supportsStaging() = staging
        var rejectRename = false
        var extension = false
        var failAt = -1
        var writes = 0
        var counter = 0

        override fun find(name: String) = names.entries.find { it.value == name }?.key
        override fun name(doc: Int) = names.getValue(doc)
        override fun create(name: String, mime: String): Int? {
            if (rejectTemp && name.startsWith(".")) return null
            names[++counter] = if (extension && name == "rish") "rish.sh" else name
            return counter
        }
        override fun rename(doc: Int, name: String): Int? {
            if (rejectRename) return null
            val id = ++counter
            names.remove(doc)
            names[id] = name
            data.remove(doc)?.let { data[id] = it }
            return id
        }
        override fun write(doc: Int, bytes: ByteArray) {
            if (++writes == failAt) throw IOException("full")
            data[doc] = bytes.decodeToString()
        }
        override fun delete(doc: Int): Boolean {
            if (rejectDelete) return false
            data.remove(doc)
            return names.remove(doc) != null
        }
    }

    private val batch = listOf("rish", "dex", "third").map { ScriptExportFile(it) to it.toByteArray() }

    @Test fun existingFilesAreNeverStagedAndPartialWritesAreReported() {
        val provider = Provider()
        batch.forEach { provider.create(it.first.name, "") }
        provider.failAt = 2
        val error = assertThrows(IOException::class.java) { ScriptHostFiles.publish(batch, provider) }
        assertTrue(error.message!!.contains("Written: [rish]. Possibly partial: dex. Untouched: [third]"))
        assertEquals(3, provider.counter)
        assertEquals(mapOf(1 to "rish"), provider.data)
    }

    @Test fun verifiesFinalNamesAndCleansUpOnFallback() {
        for (provider in listOf(Provider(), Provider().apply { rejectRename = true },
            Provider().apply { rejectTemp = true; extension = true })) {
            ScriptHostFiles.publish(batch, provider)
            assertEquals(3, provider.names.size)
            assertEquals(provider.names, provider.data)
        }
        val provider = Provider().apply { rejectRename = true; extension = true }
        val error = assertThrows(IOException::class.java) { ScriptHostFiles.publish(batch, provider) }
        assertEquals("Storage provider renamed rish to rish.sh", error.message)
        assertTrue(provider.names.isEmpty())
        provider.rejectTemp = true
        provider.extension = false
        provider.writes = 0
        provider.failAt = 2
        assertThrows(IOException::class.java) { ScriptHostFiles.publish(batch, provider) }
        assertTrue(provider.names.isEmpty())
    }

    @Test fun pickerIgnoresLateResultsAndUnrelatedFinishesAcrossRecreation() {
        val picker = PendingPicker<String>()
        val first = picker.begin()
        val stale = picker.claim("A")!!
        picker.abandon(first)
        assertTrue(first.isCancelled)
        val second = picker.begin()
        val restored = picker.claim("A")!!
        assertNull(picker.claim("B"))
        picker.cancelForOwner("B")
        picker.deliver("A", stale, "late")
        picker.deliver("B", restored, "wrong")
        assertFalse(second.isDone)
        picker.deliver("A", restored, "tree")
        assertEquals("tree", second.get())
        val third = picker.begin()
        picker.claim("A")
        picker.cancelForOwner("A")
        assertNull(third.get())
    }

    @Test fun listingMustBeCompleteBeforeInferringAbsence() {
        var clock = 0L
        val result = ScriptHostFiles.awaitListing({ clock }, { clock += 150 }) {
            if (clock == 0L) ScriptHostFiles.Listing(null, true) else ScriptHostFiles.Listing("tree", false)
        }
        assertEquals("tree", result)
        assertThrows(IOException::class.java) {
            ScriptHostFiles.awaitListing<String>({ clock }, { clock += 150 }) { ScriptHostFiles.Listing(null, true) }
        }
        assertThrows(IOException::class.java) { ScriptHostFiles.awaitListing<String> { null } }
    }

    @Test fun failedCleanupIsReportedAndUnsupportedStagingSkipsTempCreation() {
        val provider = Provider().apply { rejectRename = true; rejectDelete = true }
        val error = assertThrows(IOException::class.java) { ScriptHostFiles.publish(batch, provider) }
        assertTrue(error.message!!.contains("cleanup"))
        val fallback = Provider().apply { staging = false; rejectDelete = true }
        ScriptHostFiles.publish(batch, fallback)
        assertEquals(3, fallback.counter)
        assertEquals(fallback.names, fallback.data)
        val failed = Provider().apply { failAt = 1; rejectDelete = true }
        val primary = assertThrows(IOException::class.java) { ScriptHostFiles.publish(batch, failed) }
        assertTrue(primary.message!!.contains("full"))
        assertTrue(primary.message!!.contains("Export cleanup left temporary documents:"))
    }

    @Test fun cancellationBeforeOrAfterZipLeavesNoArchive() {
        val root = temp.newFolder()
        for (cancelAt in 1..2) {
            var checks = 0
            assertThrows(IllegalStateException::class.java) {
                ScriptHostFiles.share(root, RISH_SCRIPT_ID, "rish.zip", temp.root,
                    listOf(ScriptExportFile("rish", text = "text"))) { ++checks >= cancelAt }
            }
            assertFalse(root.walk().any { it.isFile })
        }
    }

    @Test fun cacheRetainsUniqueRecentArchivesAndDeletesWithScript() {
        val root = temp.newFolder("shares")
        val id = "dev.test"
        val shares = List(5) {
            ScriptHostFiles.share(root, id, "share.zip", temp.root, listOf(ScriptExportFile("a", text = "x")))
        }
        assertEquals(5, shares.distinct().size)
        assertEquals(4, shares.count { it.exists() })
        assertTrue(shares.last().exists())
        val expired = File(root, "dev.other/old.zip")
        expired.parentFile!!.mkdirs()
        expired.writeText("old")
        assertTrue(expired.setLastModified(1))
        val huge = File(root, "dev.other/large.zip")
        RandomAccessFile(huge, "rw").use { it.setLength(16L * 1024 * 1024 + 1) }
        ScriptHostFiles.pruneShares(root)
        assertFalse(expired.exists())
        assertFalse(huge.exists())
        val repo = ScriptRepository(temp.root, root)
        repo.packageDir(id).mkdirs()
        assertTrue(repo.delete(id))
        repo.completeDeletion(id, ScriptKvStore(temp.root), ScriptLogStore(temp.root))
        assertFalse(File(root, id).exists())
    }
}

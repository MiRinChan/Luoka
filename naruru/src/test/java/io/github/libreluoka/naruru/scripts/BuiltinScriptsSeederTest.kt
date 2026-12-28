package io.github.libreluoka.naruru.scripts

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BuiltinScriptsSeederTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun buildZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun seedsOnceEnabledAndRespectsUserDeletionOrDisable() {
        val repo = ScriptRepository(temp.root)
        val seeder = BuiltinScriptsSeeder(repo, temp.root)
        val manifest = """{"manifest_version":1,"id":"io.github.libreluoka.rish","name":"rish","triggers":[]}""".toByteArray()
        val zipBytes = buildZip(
            "manifest.json" to manifest,
            "main.py" to "def on_user_open(ctx): pass\n".toByteArray(),
            "assets/rish_shizuku.dex" to "DEX".toByteArray(),
        )

        val first = seeder.seed(BuiltinScriptsSeeder.Entry("rish.zip")) { zipBytes }
        assertTrue(first)
        val installed = repo.get("io.github.libreluoka.rish")!!
        assertTrue(installed.enabled)

        // User disables -> re-running seeder must not re-enable.
        repo.setEnabled("io.github.libreluoka.rish", false)
        assertFalse(seeder.seed(BuiltinScriptsSeeder.Entry("rish.zip")) { zipBytes })
        assertFalse(repo.get("io.github.libreluoka.rish")!!.enabled)

        // User deletes -> re-running seeder must not reinstall.
        repo.delete("io.github.libreluoka.rish")
        assertFalse(seeder.seed(BuiltinScriptsSeeder.Entry("rish.zip")) { zipBytes })
        assertNull(repo.get("io.github.libreluoka.rish"))
    }

    @Test fun uiAndRuntimeWaitForFirstInstallWithoutBlockingConstruction() {
        val repo = ScriptRepository(temp.root)
        val ready = CountDownLatch(1)
        val waiting = CountDownLatch(2)
        val hooks = LinkedBlockingQueue<String>()
        val engine = ScriptEngineRunner { _, _, hook, _, _ ->
            hooks.add(hook)
            ScriptResult(true)
        }
        ScriptRuntimeManager(repo, ScriptLogStore(temp.root), ScriptKvStore(temp.root), engine,
            { _, _ -> "" }, { _, _, _ -> }, awaitReady = {
                waiting.countDown()
                check(ready.await(5, TimeUnit.SECONDS))
            }).use { runtime ->
            try {
                runtime.runManual(RISH_SCRIPT_ID)
                runtime.openUiSession(RISH_SCRIPT_ID) {}
                assertTrue(waiting.await(3, TimeUnit.SECONDS))
                assertTrue(hooks.isEmpty())
                val manifest = """{"manifest_version":1,"id":"$RISH_SCRIPT_ID","name":"rish"}"""
                BuiltinScriptsSeeder(repo, temp.root).seed(BuiltinScriptsSeeder.Entry("rish.zip")) {
                    buildZip("manifest.json" to manifest.toByteArray(), "main.py" to byteArrayOf())
                }
            } finally {
                ready.countDown()
            }
            assertEquals(setOf("on_start", "on_user_open"), List(2) { hooks.poll(3, TimeUnit.SECONDS) }.toSet())
        }
    }

    @Test fun indexedUpgradePreservesDisableAndSkipsUnchangedOrUserManagedAssets() {
        val repo = ScriptRepository(temp.root)
        val seeder = BuiltinScriptsSeeder(repo, temp.root)
        val marker = File(temp.root, "seeded_builtins.json")
        fun install(version: String): Boolean {
            val manifest = """{"manifest_version":1,"id":"$RISH_SCRIPT_ID","name":"rish","version":"$version"}"""
            val zip = buildZip("manifest.json" to manifest.toByteArray(), "main.py" to byteArrayOf())
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(zip).joinToString("") { "%02x".format(it) }
            val entry = BuiltinScriptsSeeder.Entry("rish.zip", RISH_SCRIPT_ID, hash)
            val installed = seeder.seed(entry) { zip }
            assertFalse(seeder.seed(entry) { error("reopened unchanged package") })
            return installed
        }
        assertTrue(install("1"))
        repo.setEnabled(RISH_SCRIPT_ID, false)
        marker.saveJson(listOf(RISH_SCRIPT_ID))
        assertTrue(install("2"))
        assertTrue(install("3"))
        assertFalse(repo.get(RISH_SCRIPT_ID)!!.enabled)
        assertEquals("3", repo.get(RISH_SCRIPT_ID)!!.manifest.version)
        seeder.markUserReplaced(RISH_SCRIPT_ID)
        val changed = BuiltinScriptsSeeder.Entry("rish.zip", RISH_SCRIPT_ID, "new")
        assertFalse(seeder.seed(changed) { error("opened replaced package") })
        repo.delete(RISH_SCRIPT_ID)
        marker.saveJson(listOf(RISH_SCRIPT_ID))
        assertFalse(seeder.seed(changed) { error("opened legacy deletion") })
        seeder.markUserDeleted(RISH_SCRIPT_ID)
        assertFalse(seeder.seed(changed) { error("opened deleted package") })
    }

    @Test
    fun hostFilesRejectsUnsafeNamesAndBuildsValidZip() {
        val pkgDir = temp.newFolder("pkg")
        val assets = File(pkgDir, "assets").apply { mkdirs() }
        File(assets, "rish_shizuku.dex").writeBytes("FAKE-DEX".toByteArray())

        assertFalse(ScriptHostFiles.safeFileName("../evil"))
        assertFalse(ScriptHostFiles.safeFileName("sub/file"))
        assertThrows(IllegalArgumentException::class.java) {
            ScriptHostFiles.parseExportFiles(
                listOf(mapOf("name" to "ok", "asset" to "../escape")),
                pkgDir,
            )
        }

        val specs = ScriptHostFiles.parseExportFiles(
            listOf(
                mapOf("name" to "rish", "text" to "#!/system/bin/sh\n"),
                mapOf("name" to "rish_shizuku.dex", "asset" to "assets/rish_shizuku.dex"),
            ),
            pkgDir,
        )
        val shareDir = temp.newFolder("share")
        val archive = ScriptHostFiles.buildZipArchive(shareDir, "libreluoka-rish.zip", pkgDir, specs)
        ZipFile(archive).use { zip ->
            assertEquals("#!/system/bin/sh\n", zip.getInputStream(zip.getEntry("rish")).bufferedReader().readText())
            assertEquals("FAKE-DEX", zip.getInputStream(zip.getEntry("rish_shizuku.dex")).bufferedReader().readText())
        }
    }

    @Test
    fun builtinRishScriptMatchesPackageContract() {
        val startDir = System.getProperty("user.dir") ?: return
        val repoRoot = generateSequence(File(startDir).canonicalFile) { it.parentFile }
            .firstOrNull { File(it, "scripts/builtin/rish/manifest.json").isFile }
        if (repoRoot == null) return
        val rishDir = File(repoRoot, "scripts/builtin/rish")
        val manifestBytes = File(rishDir, "manifest.json").readBytes()
        val mainBytes = File(rishDir, "main.py").readBytes()
        val zipBytes = buildZip(
            "manifest.json" to manifestBytes,
            "main.py" to mainBytes,
            "assets/rish_shizuku.dex" to "DEX".toByteArray(),
        )
        val parsed = ScriptPackageValidator.parse(zipBytes).getOrThrow()
        assertEquals("io.github.libreluoka.rish", parsed.manifest.id)
        val code = mainBytes.decodeToString()
        assertTrue(code.contains("io.github.libreluoka.rish.RishMain"))
        assertFalse(code.contains("application/x-sh"))
        assertTrue(code.contains("chmod 400"))
        assertTrue(code.contains("RISH_APPLICATION_ID"))
    }

    private fun bundle(code: String): ByteArray {
        val manifest = """{"manifest_version":1,"id":"$RISH_SCRIPT_ID","name":"rish"}"""
        return buildZip("manifest.json" to manifest.toByteArray(), "main.py" to code.toByteArray())
    }

    @Test fun legacyMigrationAdoptsOnlyExactFiles() {
        for (variant in listOf("modified", "extra", "missing", "unchanged")) {
            val root = temp.newFolder(variant)
            val repo = ScriptRepository(root)
            val zip = bundle("original")
            repo.install(ScriptPackageValidator.parse(zip).getOrThrow())
            val registry = File(root, "registry.json")
            val data = ScriptJson.parse(registry.readText()) as Map<*, *>
            val row = (data["scripts"] as Map<*, *>)[RISH_SCRIPT_ID] as Map<*, *>
            registry.saveJson(mapOf("scripts" to mapOf(RISH_SCRIPT_ID to row.filterKeys { it != "builtinManaged" })))
            assertNull(repo.get(RISH_SCRIPT_ID)!!.builtinManaged)
            File(root, "seeded_builtins.json").saveJson(listOf(RISH_SCRIPT_ID))
            val main = File(repo.packageDir(RISH_SCRIPT_ID), "main.py")
            when (variant) {
                "modified" -> main.writeText("custom")
                "extra" -> File(main.parentFile, "extra").writeText("custom")
                "missing" -> assertTrue(main.delete())
            }
            val seeder = BuiltinScriptsSeeder(repo, root)
            val entry = BuiltinScriptsSeeder.Entry("rish.zip")
            assertFalse(seeder.seed(entry) { zip })
            assertEquals(variant == "unchanged", repo.get(RISH_SCRIPT_ID)!!.builtinManaged)
            assertEquals(variant == "unchanged", seeder.seed(entry) { bundle("upgrade") })
            if (variant == "modified") assertEquals("custom", main.readText())
        }
    }

    @Test fun replacementSurvivesRestartBeforeMarkerUpdate() {
        val repo = ScriptRepository(temp.root)
        val entry = BuiltinScriptsSeeder.Entry("rish.zip")
        assertTrue(BuiltinScriptsSeeder(repo, temp.root).seed(entry) { bundle("v1") })
        assertEquals(true, repo.get(RISH_SCRIPT_ID)!!.builtinManaged)
        repo.install(ScriptPackageValidator.parse(bundle("mine")).getOrThrow())
        val reopened = ScriptRepository(temp.root)
        assertEquals(false, reopened.get(RISH_SCRIPT_ID)!!.builtinManaged)
        assertFalse(BuiltinScriptsSeeder(reopened, temp.root).seed(entry) { bundle("v2") })
        assertEquals("mine", reopened.entryFile(RISH_SCRIPT_ID)!!.readText())
    }
}

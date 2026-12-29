package io.github.libreluoka.naruru.scripts

import android.content.Context
import android.util.Log
import io.github.libreluoka.naruru.CompatIo
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

class BuiltinScriptsSeeder(private val repository: ScriptRepository, root: File) {
    private val marker = File(root, "seeded_builtins.json")

    internal data class Entry(val asset: String, val id: String = "", val sha256: String = "")

    fun seedFromAssets(context: Context) {
        val assets = context.assets
        val entries = try {
            val json = assets.open("builtin_scripts/index.json").bufferedReader().use { it.readText() }
            (ScriptJson.parse(json) as List<*>).map {
                val row = it as Map<*, *>
                Entry(row["asset"] as String, row["id"] as String, row["sha256"] as String)
            }
        } catch (_: FileNotFoundException) {
            assets.list("builtin_scripts").orEmpty().filter { it.endsWith(".zip") }.map { Entry(it) }
        }
        for (entry in entries) {
            try {
                seed(entry) {
                    assets.open("builtin_scripts/${entry.asset}").use {
                        ScriptPackageValidator.readBounded(it)
                            ?: throw ScriptPackageError.TooLarge(ScriptPackageLimits.MAX_ZIP_BYTES + 1L)
                    }
                }
            } catch (error: Exception) {
                Log.w("BuiltinScriptsSeeder", "Cannot install ${entry.asset}", error)
            }
        }
    }

    private fun records(): MutableMap<String, Map<String, Any?>> {
        val result = mutableMapOf<String, Map<String, Any?>>()
        if (!marker.exists()) return result
        when (val raw = ScriptJson.parse(marker.readText())) {
            is List<*> -> {
                for (id in raw.filterIsInstance<String>()) {
                    val installed = repository.get(id)
                    result[id] = record(installed?.manifest?.version.orEmpty(), "") + ("deleted" to (installed == null))
                }
                marker.saveJson(result)
            }
            is Map<*, *> -> for ((key, row) in raw) {
                result[key as String] = (row as Map<*, *>).mapKeys { it.key as String }
            }
            else -> error("Invalid built-in script registry")
        }
        return result
    }

    private fun record(version: String, hash: String) = mapOf(
        "version" to version, "sha256" to hash, "deleted" to false, "replaced" to false,
    )

    @Synchronized
    private fun mark(id: String, flag: String) {
        val rows = records()
        val row = rows[id] ?: return
        rows[id] = row + (flag to true)
        marker.saveJson(rows)
    }

    fun markUserDeleted(id: String) = mark(id, "deleted")
    fun markUserReplaced(id: String) = mark(id, "replaced")

    @Synchronized
    internal fun seed(entry: Entry, load: () -> ByteArray): Boolean = repository.withRegistryLock {
        seedLocked(entry, load)
    }

    private fun matches(dir: File, parsed: ParsedScriptPackage): Boolean = runCatching {
        val files = dir.walkTopDown().onFail { _, error -> throw error }
            .onEnter {
                check(!CompatIo.isSymbolicLink(it))
                true
            }
            .filter { !it.isDirectory }.associateBy { it.relativeTo(dir).invariantSeparatorsPath }
        files.keys == parsed.files.keys && files.all { (path, file) ->
            val bytes = parsed.files.getValue(path)
            file.isFile && !CompatIo.isSymbolicLink(file) &&
                file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)
        }
    }.getOrDefault(false)

    private fun seedLocked(entry: Entry, load: () -> ByteArray): Boolean {
        val rows = records()
        fun skip(id: String, hash: String): Boolean {
            if (id.isEmpty()) return false
            val row = rows[id]
            val installed = repository.get(id)
            val flag = when {
                installed == null && row != null -> "deleted"
                installed?.builtinManaged == false -> "replaced"
                else -> null
            }
            if (flag != null) {
                if (row?.get(flag) != true) {
                    rows[id] = (row ?: record(installed?.manifest?.version.orEmpty(), "")) + (flag to true)
                    marker.saveJson(rows)
                }
                return true
            }
            return row?.get("deleted") == true || row?.get("replaced") == true ||
                (installed?.builtinManaged == true && hash.isNotEmpty() && row?.get("sha256") == hash)
        }
        if (skip(entry.id, entry.sha256)) return false
        val bytes = load()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(entry.sha256.isEmpty() || entry.sha256 == hash)
        val parsed = ScriptPackageValidator.parse(bytes).getOrThrow()
        val id = parsed.manifest.id
        require(entry.id.isEmpty() || id == entry.id)
        if (skip(id, hash)) return false
        val installed = repository.get(id)
        val metadata = record(parsed.manifest.version, hash)
        if (installed != null && installed.builtinManaged == null) {
            val verified = matches(repository.packageDir(id), parsed)
            repository.setBuiltinManaged(id, verified)
            rows[id] = metadata + ("replaced" to !verified)
            marker.saveJson(rows)
            return false
        }
        repository.install(parsed, builtinManaged = true)
        if (installed == null) repository.setEnabled(id, true)
        rows[id] = metadata
        marker.saveJson(rows)
        return true
    }
}

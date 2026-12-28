package io.github.libreluoka.naruru.scripts

import java.io.File
import java.util.UUID

class ScriptRepository(private val rootDir: File, private val shareCacheRoot: File? = null) {
    private val packagesDir = File(rootDir, "packages")
    private val registryFile = File(rootDir, "registry.json")

    fun packageDir(scriptId: String): File {
        require(ScriptPackageValidator.validId(scriptId))
        return File(packagesDir, scriptId)
    }

    fun entryFile(scriptId: String) = get(scriptId)?.manifest?.let { File(packageDir(it.id), it.entry) }
    fun iconFile(scriptId: String) = get(scriptId)?.manifest?.icon?.let { File(packageDir(scriptId), it) }

    private class Records : LinkedHashMap<String, InstalledScript>() {
        // Preserve unreadable packages across unrelated registry updates.
        val damaged = mutableMapOf<String, Any?>()
    }

    private fun read(): Records {
        val registry = registryFile.readJsonOrNull {
            require(it is Map<*, *> && it["scripts"] is Map<*, *>)
            it
        }.orEmpty()
        val records = (registry["scripts"] as? Map<*, *>).orEmpty()
        // The registry rename commits the swap. Recover interrupted swaps before reading manifests.
        packagesDir.listFiles()?.forEach { dir ->
            when {
                dir.name.startsWith(".staging-") -> dir.deleteRecursively()
                dir.name.startsWith(".backup-") -> {
                    val transaction = dir.name.substringAfter(".backup-")
                    val target = packageDir(transaction.substringAfter('_'))
                    if (transaction != registry["transaction"]) {
                        check(target.deleteRecursively())
                        check(dir.renameTo(target))
                    } else check(dir.deleteRecursively())
                }
                dir.name.startsWith(".pending-") -> {
                    val id = dir.name.removePrefix(".pending-")
                    if (id !in records) check(packageDir(id).deleteRecursively())
                    check(dir.delete())
                }
            }
        }
        val result = Records()
        for ((key, value) in records) {
            val id = key as String
            if (!ScriptPackageValidator.validId(id) || marker(id).exists()) continue
            try {
                result[id] = hydrate(id, value)
            } catch (_: Exception) {
                result.damaged[id] = value
            }
        }
        return result
    }

    private fun hydrate(id: String, value: Any?): InstalledScript {
        val row = value as Map<*, *>
        val manifest = ScriptPackageValidator.manifest(File(packageDir(id), "manifest.json").readBytes())
        require(manifest.id == id)
        return InstalledScript(
            manifest, row["enabled"] as Boolean,
            (row["enabledTriggers"] as List<*>).map { it as String }.toSet(),
            row["installedAtMs"] as Long, row["updatedAtMs"] as Long,
            (row["packageSizeBytes"] as Long).toInt(), row["builtinManaged"] as? Boolean,
        )
    }

    private fun save(records: Records, transaction: String? = null) {
        val scripts = records.damaged + records.mapValues { (_, item) ->
            mapOf(
                "enabled" to item.enabled, "enabledTriggers" to item.enabledTriggers,
                "installedAtMs" to item.installedAtMs, "updatedAtMs" to item.updatedAtMs,
                "packageSizeBytes" to item.packageSizeBytes, "builtinManaged" to item.builtinManaged,
            )
        }
        val tmp = File(rootDir, "registry.json.tmp")
        tmp.outputStream().use {
            it.write(ScriptJson.stringify(mapOf("transaction" to transaction, "scripts" to scripts)).toByteArray())
            it.fd.sync()
        }
        check(tmp.renameTo(registryFile))
    }

    internal fun <T> withRegistryLock(action: () -> T): T = synchronized(lock, action)

    internal fun setBuiltinManaged(id: String, managed: Boolean) =
        update(id) { it.copy(builtinManaged = managed) }

    fun install(
        parsed: ParsedScriptPackage,
        nowMs: Long = System.currentTimeMillis(),
        builtinManaged: Boolean = false,
    ): InstalledScript = synchronized(lock) {
        val records = read()
        val manifest = parsed.manifest
        val id = manifest.id
        val target = packageDir(id)
        check(!marker(id).exists()) { "Script deletion pending" }
        val replacing = target.exists()
        val previous = records[id]
        val pending = File(packagesDir, ".pending-$id")
        val triggers = manifest.triggers.filterTo(linkedSetOf()) {
            previous == null || it in previous.enabledTriggers
        }
        val installed = InstalledScript(
            manifest, previous?.enabled ?: false, triggers, previous?.installedAtMs ?: nowMs, nowMs, parsed.packageSizeBytes, builtinManaged,
        )
        val transaction = UUID.randomUUID().toString() + "_" + id
        val staging = File(packagesDir, ".staging-$id-$nowMs")
        val backup = File(packagesDir, ".backup-$transaction")
        check(staging.mkdirs())
        try {
            val prefix = staging.canonicalPath + File.separator
            for ((path, bytes) in parsed.files) {
                require(ScriptPackageValidator.safePath(path))
                val file = File(staging, path)
                require(file.canonicalPath.startsWith(prefix))
                file.parentFile!!.mkdirs()
                file.outputStream().use {
                    it.write(bytes)
                    it.fd.sync()
                }
            }
            require(ScriptPackageValidator.manifest(File(staging, "manifest.json").readBytes()) == manifest)
            require(File(staging, manifest.entry).isFile)
            manifest.icon?.let { require(File(staging, it).isFile) }
            if (replacing) check(target.renameTo(backup))
            else check(!target.exists() && pending.createNewFile())
            try {
                check(staging.renameTo(target))
                records[id] = installed
                save(records, transaction)
            } catch (error: Exception) {
                if (!staging.exists()) check(target.deleteRecursively())
                if (replacing) check(backup.renameTo(target))
                throw error
            }
            pending.delete()
            backup.deleteRecursively()
            installed
        } finally {
            staging.deleteRecursively()
        }
    }

    fun list(): List<InstalledScript> = synchronized(lock) {
        read().values.sortedWith(compareBy<InstalledScript, String>(String.CASE_INSENSITIVE_ORDER) {
            it.manifest.name
        }.thenBy { it.manifest.id })
    }

    fun get(scriptId: String): InstalledScript? = synchronized(lock) { read()[scriptId] }

    private fun update(id: String, change: (InstalledScript) -> InstalledScript?): InstalledScript? = synchronized(lock) {
        val records = read()
        val item = change(records[id] ?: return null) ?: return null
        records[id] = item
        save(records)
        item
    }

    fun setEnabled(scriptId: String, enabled: Boolean) = update(scriptId) { it.copy(enabled = enabled) }

    fun setTriggerEnabled(scriptId: String, trigger: String, enabled: Boolean) = update(scriptId) {
        if (trigger !in it.manifest.triggers) return@update null
        it.copy(enabledTriggers = if (enabled) it.enabledTriggers + trigger else it.enabledTriggers - trigger)
    }

    private fun marker(id: String): File {
        require(ScriptPackageValidator.validId(id))
        return File(packagesDir, ".deleting-$id")
    }

    fun pendingDeletions(): List<String> = synchronized(lock) {
        packagesDir.listFiles().orEmpty().filter { it.name.startsWith(".deleting-") }
            .map { it.name.removePrefix(".deleting-") }.filter(ScriptPackageValidator::validId)
    }

    fun delete(scriptId: String): Boolean = synchronized(lock) {
        val records = read()
        val target = packageDir(scriptId)
        val pending = marker(scriptId)
        if (records.remove(scriptId) == null && scriptId !in records.damaged && !target.exists()) return false
        records.damaged.remove(scriptId)
        check(packagesDir.isDirectory || packagesDir.mkdirs())
        check(pending.exists() || pending.createNewFile())
        save(records)
        check(target.deleteRecursively())
        true
    }

    internal fun completeDeletion(id: String, storage: ScriptKvStore, logs: ScriptLogStore) = synchronized(lock) {
        val pending = marker(id)
        if (!pending.exists()) return@synchronized
        // read() omits marked rows even if the process died before the registry commit.
        save(read())
        check(packageDir(id).deleteRecursively())
        shareCacheRoot?.let { ScriptHostFiles.clearShares(it, id) }
        storage.clearForScript(id)
        logs.clearForScript(id)
        check(pending.delete())
    }

    private companion object {
        val lock = Any()
    }
}

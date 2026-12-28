package io.github.libreluoka.naruru.scripts

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal inline fun <T> File.readJsonOrNull(decode: (Any?) -> T): T? {
    if (!exists()) return null
    return try {
        decode(ScriptJson.parse(readText()))
    } catch (_: Exception) {
        if (!renameTo(File(parentFile, "$name.corrupt-${System.currentTimeMillis()}"))) delete()
        null
    }
}

internal fun File.saveJson(value: Any?, limit: Int = Int.MAX_VALUE) {
    val bytes = ScriptJson.stringify(value).toByteArray()
    require(bytes.size <= limit) { "Script storage limit exceeded" }
    parentFile!!.mkdirs()
    val temp = File.createTempFile("script", ".tmp", parentFile)
    try {
        temp.writeBytes(bytes)
        Files.move(temp.toPath(), toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        temp.delete()
    }
}

class ScriptKvStore(private val rootDir: File) {
    private fun file(id: String): File {
        require(ScriptPackageValidator.validId(id))
        return File(rootDir, "storage/$id.json")
    }

    private fun read(id: String): MutableMap<String, Any?> {
        return file(id).readJsonOrNull { raw ->
            (raw as Map<*, *>).entries.associateTo(mutableMapOf()) { it.key as String to it.value }
        } ?: mutableMapOf()
    }

    @Synchronized fun get(id: String, key: String, default: Any? = null) = read(id).getOrDefault(key, default)

    @Synchronized fun set(id: String, key: String, value: Any?) {
        file(id).saveJson(read(id).apply { put(key, value) }, 256 * 1024)
    }

    @Synchronized fun delete(id: String, key: String) {
        file(id).saveJson(read(id).apply { remove(key) }, 256 * 1024)
    }

    @Synchronized fun clearForScript(id: String) {
        Files.deleteIfExists(file(id).toPath())
    }
}

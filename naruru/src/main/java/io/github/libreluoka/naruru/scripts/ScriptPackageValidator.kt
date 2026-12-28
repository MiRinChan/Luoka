package io.github.libreluoka.naruru.scripts

import io.github.libreluoka.naruru.scripts.ScriptPackageError.*
import io.github.libreluoka.naruru.scripts.ScriptPackageLimits.MAX_ZIP_BYTES
import io.github.libreluoka.naruru.scripts.ScriptPackageLimits.MAX_ENTRY_COUNT
import io.github.libreluoka.naruru.scripts.ScriptPackageLimits.MAX_UNCOMPRESSED_BYTES
import io.github.libreluoka.naruru.scripts.ScriptPackageLimits.SUPPORTED_MANIFEST_VERSION
import io.github.libreluoka.naruru.scripts.ScriptPackageLimits.CURRENT_LUOKA_API
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater

object ScriptPackageValidator {
    private val identifier = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{1,127}")

    internal fun validId(id: String) = identifier.matches(id) && ".." !in id

    internal fun safePath(path: String) =
        '\\' !in path && '\u0000' !in path && !path.startsWith("/") &&
            // Bound recursive directory creation and cleanup on device.
            path.count { it == '/' } < 128 && path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

    fun readBounded(input: InputStream, maxBytes: Int = MAX_ZIP_BYTES): ByteArray? {
        require(maxBytes in 0 until Int.MAX_VALUE)
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val remaining = maxBytes - output.size()
            val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
            if (count < 0) return output.toByteArray()
            if (count > remaining) return null
            output.write(buffer, 0, count)
        }
    }

    fun parse(zipBytes: ByteArray): Result<ParsedScriptPackage> = try {
        if (zipBytes.size > MAX_ZIP_BYTES) throw TooLarge(zipBytes.size.toLong())
        val files = unpack(zipBytes)
        for ((path, bytes) in files) {
            if (path.endsWith(".py") && bytes.size > ScriptPackageLimits.MAX_PYTHON_SOURCE_BYTES) {
                throw SourceTooLarge(path, ScriptPackageLimits.MAX_PYTHON_SOURCE_BYTES)
            }
        }
        val manifest = manifest(files["manifest.json"] ?: throw MissingManifest)
        if (manifest.entry !in files) throw MissingEntry(manifest.entry)
        manifest.icon?.let { if (it !in files) throw MissingIcon(it) }
        Result.success(ParsedScriptPackage(manifest, files, zipBytes.size))
    } catch (error: ScriptPackageError) {
        Result.failure(error)
    } catch (error: Exception) {
        Result.failure(InvalidZip(error.message.orEmpty()))
    }

    private fun unpack(bytes: ByteArray): Map<String, ByteArray> {
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val entries = centralDirectory(data)
        val files = linkedMapOf<String, ByteArray>()
        var remaining = MAX_UNCOMPRESSED_BYTES
        var nextLocal = 0
        for (entry in entries.sortedBy { it.local }) {
            val local = entry.local
            require(local == nextLocal && local <= data.limit() - 30)
            require(data.getInt(local) == 0x04034b50)
            require(data.shortAt(local + 6) == entry.flags && data.shortAt(local + 8) == entry.method)
            val nameEnd = local + 30 + data.shortAt(local + 26)
            val start = nameEnd + data.shortAt(local + 28)
            require(start <= data.limit() && entry.compressed in 0..(data.limit() - start))
            require(bytes.decodeToString(local + 30, nameEnd, true) == entry.name)
            nextLocal = start + entry.compressed
            if (entry.flags and 8 == 0) {
                require(entry.matches(data, local + 14))
            } else {
                // The descriptor signature is optional and can also occur as a CRC.
                if (!entry.matches(data, nextLocal)) {
                    require(data.getInt(nextLocal) == 0x08074b50)
                    nextLocal += 4
                    require(entry.matches(data, nextLocal))
                }
                nextLocal += 12
            }
            require(entry.size >= 0)
            if (entry.size > remaining) throw UnpackedTooLarge()
            val content = when (entry.method) {
                0 -> {
                    require(entry.compressed == entry.size)
                    bytes.copyOfRange(start, start + entry.size)
                }
                8 -> inflate(bytes, start, entry.compressed, entry.size)
                else -> throw InvalidZip("Unsupported compression method")
            }
            require(CRC32().apply { update(content) }.value == entry.crc)
            remaining -= content.size
            if (!entry.name.endsWith('/')) files[entry.name] = content
        }
        require(nextLocal == data.limit())
        return files
    }

    private fun inflate(bytes: ByteArray, start: Int, compressed: Int, size: Int): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes, start, compressed)
            val output = ByteArray(size)
            var written = 0
            while (written < size) {
                val count = inflater.inflate(output, written, size - written)
                require(count > 0)
                written += count
            }
            // An exact fill (including zero bytes) may still need the final block marker.
            if (!inflater.finished()) require(inflater.inflate(ByteArray(1)) == 0)
            require(inflater.finished() && inflater.remaining == 0)
            return output
        } finally {
            inflater.end()
        }
    }

    private data class Metadata(
        val name: String, val flags: Int, val method: Int, val crc: Long,
        val compressed: Int, val size: Int, val local: Int,
    ) {
        fun matches(data: ByteBuffer, at: Int) = at <= data.limit() - 12 &&
            data.getInt(at) == crc.toInt() && data.getInt(at + 4) == compressed && data.getInt(at + 8) == size
    }

    private fun ByteBuffer.shortAt(at: Int) = getShort(at).toInt() and 0xffff

    // Limit subsequent local record reads to the region before the central directory.
    private fun centralDirectory(data: ByteBuffer): List<Metadata> {
        val bytes = data.array()
        val end = (bytes.size - 22 downTo maxOf(0, bytes.size - 65557)).first {
            data.getInt(it) == 0x06054b50 && it + 22 + data.shortAt(it + 20) == bytes.size
        }
        val count = data.shortAt(end + 10)
        require(count in 1..MAX_ENTRY_COUNT && data.shortAt(end + 8) == count && data.getInt(end + 4) == 0)
        val directory = data.getInt(end + 16)
        require(directory in 0..end && data.getInt(end + 12) == end - directory)
        var offset = directory
        val paths = mutableSetOf<String>()
        val entries = List(count) {
            require(offset <= end - 46 && data.getInt(offset) == 0x02014b50)
            val flags = data.shortAt(offset + 8)
            require(flags and 1 == 0 && data.shortAt(offset + 34) == 0)
            val nameEnd = offset + 46 + data.shortAt(offset + 28)
            val name = bytes.decodeToString(offset + 46, nameEnd, throwOnInvalidSequence = true)
            val path = name.removeSuffix("/")
            if (!safePath(path) || !paths.add(path)) throw UnsafePath(name)
            val entry = Metadata(name, flags, data.shortAt(offset + 10),
                data.getInt(offset + 16).toLong() and 0xffffffffL, data.getInt(offset + 20),
                data.getInt(offset + 24), data.getInt(offset + 42))
            offset = nameEnd + data.shortAt(offset + 30) + data.shortAt(offset + 32)
            entry
        }
        require(offset == end)
        for ((name) in entries) {
            if (!name.endsWith('/') && paths.any { it.startsWith("$name/") }) throw UnsafePath(name)
        }
        data.limit(directory)
        return entries
    }

    internal fun manifest(bytes: ByteArray): ScriptManifest = try {
        val obj = ScriptJson.parse(bytes.decodeToString(throwOnInvalidSequence = true)) as Map<*, *>
        fun string(key: String, default: String = "") =
            if (key in obj) obj[key] as String else default
        val version = obj["manifest_version"] as Long
        val api = if ("min_luoka_api" in obj) obj["min_luoka_api"] as Long else 1L
        if (version != SUPPORTED_MANIFEST_VERSION.toLong()) throw UnsupportedVersion("manifest_version")
        if (api > CURRENT_LUOKA_API) throw UnsupportedVersion("min_luoka_api")
        require(api >= 1)
        val id = string("id")
        require(validId(id))
        val name = string("name").trim()
        require(name.length in 1..80)
        val entry = string("entry", "main.py")
        require(safePath(entry) && entry.endsWith(".py"))
        val icon = string("icon").ifBlank { null }
        require(icon == null || safePath(icon))
        val triggers = if ("triggers" in obj) (obj["triggers"] as List<*>).map {
            require(it is String && it.isNotBlank())
            it
        }.distinct() else emptyList()
        ScriptManifest(
            version.toInt(), id, name, string("version", "1.0.0"), string("description"),
            string("author"), entry, icon, api.toInt(), triggers,
        )
    } catch (error: UnsupportedVersion) {
        throw error
    } catch (error: Exception) {
        throw InvalidManifest(error.message.orEmpty())
    }
}

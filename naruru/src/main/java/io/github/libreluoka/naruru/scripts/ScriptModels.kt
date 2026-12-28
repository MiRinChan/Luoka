package io.github.libreluoka.naruru.scripts

object ScriptPackageLimits {
    const val MAX_ZIP_BYTES = 1024 * 1024
    const val MAX_UNCOMPRESSED_BYTES = 4 * 1024 * 1024
    const val MAX_PYTHON_SOURCE_BYTES = 2 * 1024 * 1024
    const val MAX_ENTRY_COUNT = 128
    const val SUPPORTED_MANIFEST_VERSION = 1
    const val CURRENT_LUOKA_API = 1
}

object ScriptTriggers {
    const val ON_START = "onStart"
    const val ON_UNLOCK = "onUnlock"
    const val ON_BOOT = "onBoot"
    const val BACKGROUND = "background"
    val ALL = listOf(ON_START, ON_UNLOCK, ON_BOOT, BACKGROUND)
}

data class ScriptManifest(
    val manifestVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val author: String,
    val entry: String,
    val icon: String?,
    val minLuokaApi: Int,
    val triggers: List<String>,
)

sealed class ScriptPackageError : Exception() {
    data class SourceTooLarge(val path: String, val maxBytes: Int) : ScriptPackageError()
    data class TooLarge(val actualBytes: Long, val maxBytes: Int = ScriptPackageLimits.MAX_ZIP_BYTES) : ScriptPackageError()
    data class InvalidZip(val reason: String) : ScriptPackageError()
    data class UnsafePath(val entryName: String) : ScriptPackageError()
    data class UnpackedTooLarge(val maxBytes: Int = ScriptPackageLimits.MAX_UNCOMPRESSED_BYTES) : ScriptPackageError()
    object MissingManifest : ScriptPackageError()
    data class InvalidManifest(val reason: String) : ScriptPackageError()
    data class UnsupportedVersion(val reason: String) : ScriptPackageError()
    data class MissingEntry(val path: String) : ScriptPackageError()
    data class MissingIcon(val path: String) : ScriptPackageError()
}

data class ParsedScriptPackage(
    val manifest: ScriptManifest,
    val files: Map<String, ByteArray>,
    val packageSizeBytes: Int,
) {
    val iconBytes: ByteArray? get() = manifest.icon?.let { files[it] }
}

data class InstalledScript(
    val manifest: ScriptManifest,
    val enabled: Boolean,
    val enabledTriggers: Set<String>,
    val installedAtMs: Long,
    val updatedAtMs: Long,
    val packageSizeBytes: Int,
    val builtinManaged: Boolean? = null,
)

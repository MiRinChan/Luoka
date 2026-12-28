package io.github.libreluoka.naruru.scripts

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import io.github.libreluoka.naruru.NaruruBridge
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ScriptExportFile(
    val name: String,
    val mime: String = "application/octet-stream",
    val text: String? = null,
    val assetPath: String? = null,
)

interface ScriptHostServices {
    fun locale(): String = Locale.getDefault().toLanguageTag()
    fun copyToClipboard(text: String) = Unit
    fun exportToDirectory(packageDir: File, files: List<ScriptExportFile>, cancelled: () -> Boolean): List<String>? =
        throw UnsupportedOperationException("Directory export unavailable")
    fun shareZip(
        scriptId: String,
        packageDir: File,
        archiveName: String,
        files: List<ScriptExportFile>,
        title: String,
        cancelled: () -> Boolean = { false },
    ) {
        throw UnsupportedOperationException("Archive sharing unavailable")
    }

    object Unsupported : ScriptHostServices
}

interface ScriptActivityBridge {
    fun currentLocaleTag(): String
    fun launchDirectoryPicker()
    fun startActivityChooser(intent: Intent, cancelled: () -> Boolean)
}

object ScriptHostFiles {
    private const val MAX_FILE_COUNT = 16
    private const val MAX_TOTAL_BYTES = 8 * 1024 * 1024

    fun safeFileName(name: String): Boolean =
        name.length in 1..128 &&
            '/' !in name && '\\' !in name && '\u0000' !in name &&
            name != "." && name != ".."

    fun parseExportFiles(raw: Any?, packageDir: File): List<ScriptExportFile> {
        val items = raw as? List<*> ?: throw IllegalArgumentException("files must be a list")
        require(items.size in 1..MAX_FILE_COUNT) { "files count must be between 1 and $MAX_FILE_COUNT" }
        val seen = HashSet<String>(items.size)
        val result = ArrayList<ScriptExportFile>(items.size)
        for (item in items) {
            val map = item as? Map<*, *> ?: throw IllegalArgumentException("file entry must be an object")
            val name = (map["name"] as? String).orEmpty()
            require(safeFileName(name) && seen.add(name)) { "Invalid or duplicate export filename: $name" }
            val mime = (map["mime"] as? String)?.takeIf { it.isNotBlank() && it.length <= 128 }
                ?: "application/octet-stream"
            val text = map["text"] as? String
            val asset = map["asset"] as? String
            require((text != null) xor (asset != null)) { "Export entry $name must specify either text or asset" }
            if (asset != null) {
                resolvePackageAsset(packageDir, asset)
            }
            result += ScriptExportFile(name = name, mime = mime, text = text, assetPath = asset)
        }
        return result
    }

    fun resolvePackageAsset(packageDir: File, assetPath: String): File {
        require(ScriptPackageValidator.safePath(assetPath)) { "Unsafe asset path: $assetPath" }
        val root = packageDir.canonicalFile
        val target = File(root, assetPath).canonicalFile
        require(target.path.startsWith(root.path + File.separator) && target.isFile) {
            "Missing script asset: $assetPath"
        }
        return target
    }

    fun readPayloads(packageDir: File, files: List<ScriptExportFile>): List<Pair<ScriptExportFile, ByteArray>> {
        var total = 0L
        return files.map { spec ->
            val bytes = when {
                spec.text != null -> spec.text.toByteArray(StandardCharsets.UTF_8)
                spec.assetPath != null -> {
                    val file = resolvePackageAsset(packageDir, spec.assetPath)
                    require(file.length() <= MAX_TOTAL_BYTES) { "Asset exceeds export limit: ${spec.assetPath}" }
                    file.readBytes()
                }
                else -> throw IllegalArgumentException("Missing content for ${spec.name}")
            }
            total += bytes.size
            require(total <= MAX_TOTAL_BYTES) { "Export exceeds 8 MiB limit" }
            spec to bytes
        }
    }

    fun buildZipArchive(
        targetDir: File,
        archiveName: String,
        packageDir: File,
        files: List<ScriptExportFile>,
    ): File {
        require(safeFileName(archiveName) && archiveName.endsWith(".zip", ignoreCase = true)) {
            "Invalid archive name: $archiveName"
        }
        val payloads = readPayloads(packageDir, files)
        if (!targetDir.isDirectory && !targetDir.mkdirs()) {
            throw IOException("Cannot create share directory")
        }
        val tmp = File(targetDir, "$archiveName.tmp")
        val target = File(targetDir, archiveName)
        if (tmp.exists() && !tmp.delete()) throw IOException("Cannot replace temporary archive")
        try {
            ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                for ((spec, bytes) in payloads) {
                    zos.putNextEntry(ZipEntry(spec.name))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        } catch (error: IOException) {
            if (tmp.exists() && !tmp.delete()) tmp.deleteOnExit()
            throw error
        }
        if (target.exists() && !target.delete()) throw IOException("Cannot replace archive")
        if (!tmp.renameTo(target)) throw IOException("Cannot publish archive")
        return target
    }

    fun writeToDocumentTree(
        context: Context,
        treeUri: Uri,
        packageDir: File,
        files: List<ScriptExportFile>,
    ): List<String> {
        val payloads = readPayloads(packageDir, files)
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        return publish(payloads, object : Documents<Uri> {
            override fun find(name: String) = findChildDocument(resolver, treeUri, treeDocId, name)
            override fun create(name: String, mime: String) =
                DocumentsContract.createDocument(resolver, parentUri, mime, name)
            override fun rename(doc: Uri, name: String) = DocumentsContract.renameDocument(resolver, doc, name)
            override fun name(doc: Uri): String {
                val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                return resolver.query(doc, columns, null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: throw IOException("Cannot verify document name")
            }
            override fun supportsStaging(): Boolean {
                val columns = arrayOf(DocumentsContract.Document.COLUMN_FLAGS)
                val required = DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                    DocumentsContract.Document.FLAG_SUPPORTS_RENAME
                return runCatching {
                    resolver.query(parentUri, columns, null, null, null)?.use {
                        it.moveToFirst() && (it.getInt(0) and required) == required
                    } == true
                }.getOrDefault(false)
            }
            override fun delete(doc: Uri) = DocumentsContract.deleteDocument(resolver, doc)
            override fun write(doc: Uri, bytes: ByteArray) {
                resolver.openOutputStream(doc, "wt")?.use {
                    it.write(bytes)
                    it.flush()
                } ?: throw IOException("Cannot open document for writing")
            }
        })
    }

    internal interface Documents<D : Any> {
        fun find(name: String): D?
        fun create(name: String, mime: String): D?
        fun rename(doc: D, name: String): D?
        fun name(doc: D): String
        fun supportsStaging(): Boolean = true
        fun delete(doc: D): Boolean
        fun write(doc: D, bytes: ByteArray)
    }

    internal fun <D : Any> publish(payloads: List<Pair<ScriptExportFile, ByteArray>>, docs: Documents<D>): List<String> {
        val names = payloads.map { it.first.name }
        val existing = names.associateWith(docs::find)
        val created = mutableSetOf<D>()
        val staged = mutableMapOf<String, D>()
        val published = mutableSetOf<D>()
        val written = mutableListOf<String>()
        var touching: String? = null
        var failure: Exception? = null

        fun rename(doc: D, name: String): D? {
            val moved = runCatching { docs.rename(doc, name) }.getOrNull() ?: return null
            created.remove(doc)
            created.add(moved)
            return moved
        }

        fun verify(doc: D, name: String): D {
            if (docs.name(doc) == name) return doc
            val fixed = rename(doc, name) ?: doc
            val actualName = docs.name(fixed)
            if (actualName != name) throw IOException("Storage provider renamed $name to $actualName")
            return fixed
        }

        try {
            if (docs.supportsStaging()) {
                for ((spec, bytes) in payloads) {
                    if (existing[spec.name] != null) continue
                    val tmp = ".${UUID.randomUUID()}.luoka.tmp"
                    val doc = runCatching { docs.create(tmp, "application/octet-stream") }.getOrNull() ?: continue
                    created.add(doc)
                    val checked = try {
                        verify(doc, tmp)
                    } catch (_: IOException) {
                        continue
                    }
                    docs.write(checked, bytes)
                    staged[spec.name] = checked
                }
            }
            // Publish new files first. Keep existing URIs and permissions intact.
            for ((spec, bytes) in payloads) {
                if (existing[spec.name] != null) continue
                val moved = staged[spec.name]?.let { rename(it, spec.name) }
                if (moved != null) {
                    published.add(verify(moved, spec.name))
                } else {
                    val doc = docs.create(spec.name, spec.mime) ?: throw IOException("Cannot create ${spec.name}")
                    created.add(doc)
                    val target = verify(doc, spec.name)
                    docs.write(target, bytes)
                    published.add(target)
                }
            }
            for ((spec, bytes) in payloads) {
                val doc = existing[spec.name] ?: continue
                touching = spec.name
                docs.write(doc, bytes)
                written.add(spec.name)
                touching = null
            }
            created.removeAll(published)
        } catch (error: Exception) {
            failure = if (written.isEmpty() && touching == null) error else {
                val untouched = names.filter { it !in written && it != touching }
                IOException("${error.message}. Written: $written. Possibly partial: $touching. Untouched: $untouched", error)
            }
        } finally {
            val leftovers = created.filterNot { doc -> runCatching { docs.delete(doc) }.getOrDefault(false) }
            if (leftovers.isNotEmpty()) {
                val cleanupMessage = "Export cleanup left temporary documents: $leftovers"
                failure = failure?.let { IOException("${it.message}. $cleanupMessage", it) }
                    ?: IOException(cleanupMessage)
            }
        }
        failure?.let { throw it }
        return names
    }

    @Synchronized
    internal fun share(
        root: File,
        id: String,
        name: String,
        pkg: File,
        files: List<ScriptExportFile>,
        cancelled: () -> Boolean = { false },
    ): File {
        check(!cancelled()) { "Share cancelled" }
        require(ScriptPackageValidator.validId(id))
        val dir = File(File(root, id), UUID.randomUUID().toString())
        try {
            val archive = buildZipArchive(dir, name, pkg, files)
            check(!cancelled()) { "Share cancelled" }
            pruneShares(root, archive)
            return archive
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
    }

    @Synchronized
    internal fun clearShares(root: File, id: String) {
        require(ScriptPackageValidator.validId(id))
        check(File(root, id).deleteRecursively())
    }

    @Synchronized
    internal fun pruneShares(root: File, newest: File? = null) {
        val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
        var remaining = 16L * 1024 * 1024
        val counts = mutableMapOf<String, Int>()
        val archives = root.walkTopDown().filter { it.isFile }
            .sortedWith(compareByDescending<File> { it == newest }.thenByDescending { it.lastModified() })
        for (file in archives) {
            val id = file.relativeTo(root).path.substringBefore(File.separatorChar)
            val count = counts[id] ?: 0
            if (file.lastModified() < cutoff || count >= 4 || file.length() > remaining) {
                file.delete()
            } else {
                counts[id] = count + 1
                remaining -= file.length()
            }
        }
        root.walkBottomUp().filter { it.isDirectory && it != root }.forEach { it.delete() }
    }

    private fun findChildDocument(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocId: String,
        targetName: String,
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        return awaitListing {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (targetName == cursor.getString(1)) {
                        val id = cursor.getString(0) ?: throw IOException("Missing document ID")
                        return@use Listing(DocumentsContract.buildDocumentUriUsingTree(treeUri, id), false)
                    }
                }
                Listing(null, cursor.extras?.getBoolean(DocumentsContract.EXTRA_LOADING) == true)
            }
        }
    }

    internal data class Listing<out D>(val found: D?, val loading: Boolean)

    internal fun <D> awaitListing(
        now: () -> Long = { System.nanoTime() / 1_000_000 },
        pause: () -> Unit = { Thread.sleep(150) },
        query: () -> Listing<D>?,
    ): D? {
        val deadline = now() + 5000
        while (true) {
            val page = query() ?: throw IOException("Cannot list destination folder")
            if (page.found != null || !page.loading) return page.found
            if (now() >= deadline) throw IOException("Destination folder listing incomplete")
            pause()
        }
    }
}

internal class PendingPicker<T> {
    private var request: CompletableFuture<T?>? = null
    private var generation = 0L
    private var owner: String? = null

    @Synchronized fun begin(): CompletableFuture<T?> {
        check(request == null) { "Directory picker still open" }
        generation++
        return CompletableFuture<T?>().also { request = it }
    }

    @Synchronized fun needsLaunch() = request != null && owner == null

    @Synchronized fun claim(ownerId: String): Long? {
        if (!needsLaunch()) return null
        owner = ownerId
        return generation
    }

    @Synchronized fun deliver(ownerId: String, token: Long, value: T?) {
        if (owner != ownerId || token != generation) return
        val future = request ?: return
        request = null
        owner = null
        future.complete(value)
    }

    @Synchronized fun cancelForOwner(ownerId: String) = deliver(ownerId, generation, null)

    @Synchronized fun abandon(future: CompletableFuture<T?>) {
        if (request !== future) return
        request = null
        owner = null
        generation++
        future.cancel(false)
    }
}

class AndroidScriptHostServices(context: Context) : ScriptHostServices {
    private val appContext = context.applicationContext
    private val activityRef = AtomicReference<WeakReference<ScriptActivityBridge>?>(null)
    private val pickerLock = Any()
    private val picker = PendingPicker<Uri>()

    fun deliverDirectoryPickerResult(owner: String, generation: Long, uri: Uri?) =
        picker.deliver(owner, generation, uri)

    fun cancelDirectoryPickerForOwner(owner: String) = picker.cancelForOwner(owner)

    fun claimPicker(bridge: ScriptActivityBridge, owner: String): Long? =
        if (activityRef.get()?.get() === bridge) picker.claim(owner) else null

    fun attachActivity(bridge: ScriptActivityBridge) {
        activityRef.set(WeakReference(bridge))
        if (picker.needsLaunch()) bridge.launchDirectoryPicker()
    }

    fun detachActivity(bridge: ScriptActivityBridge) {
        activityRef.updateAndGet { existing ->
            if (existing?.get() === bridge) null else existing
        }
    }

    override fun locale(): String =
        activityRef.get()?.get()?.currentLocaleTag()
            ?: appContext.resources.configuration.locales[0]?.toLanguageTag()
            ?: Locale.getDefault().toLanguageTag()

    override fun copyToClipboard(text: String) {
        NaruruBridge.copyToClipboard(appContext, text.take(65536))
    }

    override fun exportToDirectory(
        packageDir: File,
        files: List<ScriptExportFile>,
        cancelled: () -> Boolean,
    ): List<String>? = synchronized(pickerLock) {
        // Validate payloads upfront before opening the system picker.
        ScriptHostFiles.readPayloads(packageDir, files)
        val future = picker.begin()
        val uri = try {
            activityRef.get()?.get()?.launchDirectoryPicker()
            val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
            while (!future.isDone) {
                check(!cancelled()) { "Export cancelled" }
                check(System.nanoTime() < deadline) { "Directory picker timed out" }
                try {
                    future.get(150, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    // The result can arrive through a recreated Activity.
                }
            }
            check(!cancelled()) { "Export cancelled" }
            future.get() ?: return@synchronized null
        } finally {
            picker.abandon(future)
        }
        ScriptHostFiles.writeToDocumentTree(appContext, uri, packageDir, files)
    }

    override fun shareZip(
        scriptId: String,
        packageDir: File,
        archiveName: String,
        files: List<ScriptExportFile>,
        title: String,
        cancelled: () -> Boolean,
    ) {
        require(ScriptPackageValidator.validId(scriptId))
        val shareDir = File(appContext.cacheDir, "script-share")
        val archive = ScriptHostFiles.share(shareDir, scriptId, archiveName, packageDir, files, cancelled)
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            archive,
        )
        val shareIntent = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(shareIntent, title.ifBlank { archiveName })
        val bridge = checkNotNull(activityRef.get()?.get()) { "Foreground Luoka window required" }
        fun cancelledAndCleaned(): Boolean {
            if (!cancelled()) return false
            archive.parentFile?.deleteRecursively()
            return true
        }
        check(!cancelledAndCleaned()) { "Share cancelled" }
        bridge.startActivityChooser(chooser, ::cancelledAndCleaned)
    }
}

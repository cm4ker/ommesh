package dev.cm4ker.meshnet.app.ui.screens

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-surviving I/O scope for Storage Access Framework document writes so leaving
 * a settings screen mid-write never truncates a newly created file to 0 bytes.
 */
internal val ExportDocumentIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

internal enum class SafExportKind { HISTORY, BACKUP, KEY }

internal data class PendingSafExport(
    val kind: SafExportKind,
    val token: String,
    val radioKey: String? = null,
    val hasValidatedKey: Boolean = false
)

internal data class SafExportOutcome(
    val seq: Int,
    val kind: SafExportKind,
    val written: Boolean,
    val toastKey: String
)

/**
 * Activity-scoped Storage Access Framework exporter registered unconditionally on
 * `MainActivity`. Keeping the `CreateDocument` launcher outside nested Composables
 * guarantees the system file-picker result is still delivered and written even when
 * the settings subpage unmounts, the radio disconnects, or Android recreates the
 * Activity / process while `DocumentsUI` is in the foreground.
 */
internal interface SafDocumentExporter {
    val busyKind: StateFlow<SafExportKind?>
    val lastOutcome: StateFlow<SafExportOutcome?>
    fun launch(fileName: String, request: PendingSafExport): Boolean
    fun consumeOutcome(seq: Int)
}

internal val LocalSafDocumentExporter = staticCompositionLocalOf<SafDocumentExporter?> { null }

internal fun encodePendingSafExport(request: PendingSafExport): String = buildString {
    append(request.kind.name)
    append('\n')
    append(request.token)
    append('\n')
    append(if (request.hasValidatedKey) '1' else '0')
    append('\n')
    append(request.radioKey.orEmpty())
}

internal fun decodePendingSafExport(raw: String?): PendingSafExport? {
    if (raw.isNullOrEmpty()) return null
    val parts = raw.split('\n', limit = 4)
    if (parts.size < 3) return null
    val kind = runCatching { SafExportKind.valueOf(parts[0]) }.getOrNull() ?: return null
    val token = parts[1].takeIf { it.isNotBlank() } ?: return null
    val hasValidatedKey = parts[2] == "1"
    val radioKey = parts.getOrNull(3)?.takeIf { it.isNotBlank() }
    return PendingSafExport(
        kind = kind,
        token = token,
        radioKey = radioKey,
        hasValidatedKey = hasValidatedKey
    )
}

/** Success means the provider accepted every byte, flushed, and closed the document without error. */
internal fun writeBackupDocument(payload: String, open: () -> OutputStream?): Boolean {
    if (payload.isBlank()) return false
    return runCatching {
        val stream = open() ?: return false
        stream.use { out ->
            val writer = out.bufferedWriter(Charsets.UTF_8)
            writer.write(payload)
            writer.flush()
            out.flush()
        }
    }.isSuccess
}

/**
 * Streams a staged non-empty file to the provider without duplicating the payload in JVM heap.
 * Returns true only when every byte was copied, flushed, and the stream closed cleanly.
 */
internal fun writeStagedDocument(source: File, open: () -> OutputStream?): Boolean {
    if (!source.isFile) return false
    val expected = source.length()
    if (expected <= 0L) return false
    return runCatching {
        val stream = open() ?: return false
        var copied = 0L
        stream.use { out ->
            source.inputStream().use { input ->
                copied = input.copyTo(out, bufferSize = 16 * 1024)
            }
            out.flush()
        }
        copied == expected
    }.getOrDefault(false)
}

/**
 * Opens a SAF document for overwriting (`"wt"` truncates existing files on Android 10+),
 * falling back to `"w"` for third-party document providers that reject the truncate flag.
 */
internal fun openSafDocumentForWrite(resolver: ContentResolver, uri: Uri): OutputStream? =
    runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
        ?: runCatching { resolver.openOutputStream(uri, "w") }.getOrNull()

/**
 * Removes the 0-byte placeholder that `ACTION_CREATE_DOCUMENT` created when writing could not
 * complete, so a failed export never leaves an empty file behind in Downloads or Drive.
 */
internal fun deleteDocumentQuietly(resolver: ContentResolver, uri: Uri) {
    runCatching { DocumentsContract.deleteDocument(resolver, uri) }
}

/**
 * Holds pending SAF export payloads outside Compose `remember` so Activity recreation or
 * layout changes while the system file picker is open cannot drop the payload and leave a
 * 0-byte file on disk.
 *
 * - Chat history (no private key, potentially tens of megabytes) is staged to a private
 *   cache file so it survives even full process death and streams without heap duplication.
 * - Full backups and private keys stay in process memory so key material is never written
 *   to cache storage, while still surviving Activity recreation and Composable disposal.
 */
internal object PendingExportStore {
    private const val STAGING_DIR = "pending-exports"
    private const val STALE_MS = 60L * 60L * 1000L
    private val TOKEN_PATTERN = Regex("^[0-9a-fA-F-]{36}$")
    private val memoryPayloads = ConcurrentHashMap<String, String>()

    fun stageInMemory(payload: String): String? {
        if (payload.isBlank()) return null
        val token = UUID.randomUUID().toString()
        memoryPayloads[token] = payload
        return token
    }

    fun takeFromMemory(token: String?): String? {
        if (token.isNullOrBlank()) return null
        return memoryPayloads.remove(token)
    }

    fun discardInMemory(token: String?) {
        if (!token.isNullOrBlank()) memoryPayloads.remove(token)
    }

    fun stageToDisk(cacheDir: File, payload: String, nowMs: Long = System.currentTimeMillis()): String? {
        if (payload.isBlank()) return null
        val dir = File(cacheDir, STAGING_DIR)
        pruneStale(cacheDir, nowMs)
        return runCatching {
            if (!dir.exists() && !dir.mkdirs()) return null
            val token = UUID.randomUUID().toString()
            val tmp = File(dir, "$token.tmp")
            val target = File(dir, "$token.json")
            tmp.outputStream().use { out ->
                val writer = out.bufferedWriter(Charsets.UTF_8)
                writer.write(payload)
                writer.flush()
                out.flush()
            }
            if (tmp.length() <= 0L) {
                tmp.delete()
                return null
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            if (target.isFile && target.length() > 0L) token else {
                target.delete()
                null
            }
        }.getOrNull()
    }

    fun stagedFile(cacheDir: File, token: String?): File? {
        if (token == null || !TOKEN_PATTERN.matches(token)) return null
        val file = File(File(cacheDir, STAGING_DIR), "$token.json")
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    fun discardDisk(cacheDir: File, token: String?) {
        if (token == null || !TOKEN_PATTERN.matches(token)) return
        runCatching {
            val dir = File(cacheDir, STAGING_DIR)
            File(dir, "$token.json").delete()
            File(dir, "$token.tmp").delete()
        }
    }

    fun pruneStale(cacheDir: File, nowMs: Long = System.currentTimeMillis()) {
        val dir = File(cacheDir, STAGING_DIR)
        if (!dir.isDirectory) return
        val cutoff = nowMs - STALE_MS
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }
}

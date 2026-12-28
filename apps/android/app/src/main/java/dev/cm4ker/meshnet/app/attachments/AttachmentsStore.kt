package dev.cm4ker.meshnet.app.attachments

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1-to-1 port of `apps/web/src/lib/attachments.ts`:
 * S3 bucket settings (device-local), AWS SigV4 presigned PUT, photo compression
 * (max 1600 px, <= 400 KB, upright, EXIF-free), streaming upload with progress,
 * and bucket read/write test.
 */
data class AttachmentsSettings(
    val enabled: Boolean = false,
    val endpoint: String = "",
    val bucket: String = "",
    val region: String = "",
    val accessKey: String = "",
    val secretKey: String = "",
    val publicBase: String = "",
    val pathStyle: Boolean? = null
)

enum class AttachErrorCode {
    NOT_CONFIGURED,
    TOO_BIG,
    NETWORK,
    REFUSED,
    READ,
    PHOTO
}

class AttachException(
    val code: AttachErrorCode,
    val status: Int = 0
) : Exception(code.name)

enum class AttachKind { PHOTO, FILE }

data class PickedAttachment(
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val size: Long
)

data class CompressedPhoto(
    val bytes: ByteArray,
    val name: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val thumb: Bitmap?
)

/** A raw attachment entry extracted from Android's clipboard or IME rich-content insertion. */
sealed interface ClipboardAttachSource {
    data class ContentUri(val uri: Uri, val fallbackMime: String = "") : ClipboardAttachSource
    data class InlineBytes(val bytes: ByteArray, val mimeType: String, val name: String) : ClipboardAttachSource
}

/** Result of copying a clipboard/IME attachment into app cache while temporary URI grants are valid. */
sealed interface StagedClipboardItem {
    data class Ready(val kind: AttachKind, val picked: PickedAttachment) : StagedClipboardItem
    data class TooBig(val kind: AttachKind, val name: String, val size: Long) : StagedClipboardItem
    data object Unreadable : StagedClipboardItem
}

object AttachmentsEngine {
    const val MAX_FILE_BYTES: Long = 25L * 1024L * 1024L
    const val MAX_PHOTO_BYTES: Long = 40L * 1024L * 1024L
    const val MAX_SIDE: Int = 1600
    const val TARGET_BYTES: Int = 400 * 1024

    internal const val PREFS_NAME = "ommesh_attachments"
    private const val ALGORITHM = "AWS4-HMAC-SHA256"
    private const val SERVICE = "s3"
    private const val EXPIRES_S = 900

    private val rng = SecureRandom()
    private val extRegex = Regex("\\.([a-z0-9]{1,8})$", RegexOption.IGNORE_CASE)
    private val ipv4Regex = Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "heic", "heif", "bmp", "avif")
    private val dataImageRegex = Regex("data:(image/[a-z0-9.+-]+);base64,([A-Za-z0-9+/=\\s]+)", RegexOption.IGNORE_CASE)
    private const val PASTE_CACHE_DIR = "attach_paste"
    private const val PASTE_CACHE_TTL_MS = 60L * 60L * 1000L

    private val _settings = MutableStateFlow(AttachmentsSettings())
    val settings: StateFlow<AttachmentsSettings> = _settings.asStateFlow()
    @Volatile
    private var loaded = false

    fun load(context: Context): AttachmentsSettings {
        if (loaded) return _settings.value
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasPathStyle = p.contains("path_style")
        val s = AttachmentsSettings(
            enabled = p.getBoolean("enabled", false),
            endpoint = p.getString("endpoint", "").orEmpty(),
            bucket = p.getString("bucket", "").orEmpty(),
            region = p.getString("region", "").orEmpty(),
            accessKey = p.getString("access_key", "").orEmpty(),
            secretKey = p.getString("secret_key", "").orEmpty(),
            publicBase = p.getString("public_base", "").orEmpty(),
            pathStyle = if (hasPathStyle) p.getBoolean("path_style", false) else null
        )
        _settings.value = s
        loaded = true
        return s
    }

    fun update(context: Context, transform: (AttachmentsSettings) -> AttachmentsSettings) {
        val current = load(context)
        val next = transform(current)
        _settings.value = next
        val editor = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("enabled", next.enabled)
            .putString("endpoint", next.endpoint)
            .putString("bucket", next.bucket)
            .putString("region", next.region)
            .putString("access_key", next.accessKey)
            .putString("secret_key", next.secretKey)
            .putString("public_base", next.publicBase)
        if (next.pathStyle != null) {
            editor.putBoolean("path_style", next.pathStyle)
        } else {
            editor.remove("path_style")
        }
        editor.apply()
    }

    fun attachmentsReady(s: AttachmentsSettings = _settings.value): Boolean =
        s.enabled &&
            s.endpoint.trim().isNotEmpty() &&
            s.bucket.trim().isNotEmpty() &&
            s.region.trim().isNotEmpty() &&
            s.accessKey.trim().isNotEmpty() &&
            s.secretKey.trim().isNotEmpty()

    fun publicBase(s: AttachmentsSettings = _settings.value): String {
        val pub = s.publicBase.trim()
        if (pub.isNotEmpty()) return pub.trimEnd('/')
        val ep = s.endpoint.trim().trimEnd('/')
        return "$ep/${s.bucket.trim()}"
    }

    fun linkFor(key: String, s: AttachmentsSettings = _settings.value): String =
        "${publicBase(s)}/$key"

    fun hostOf(s: AttachmentsSettings = _settings.value): String =
        runCatching { URI(publicBase(s)).host.orEmpty() }.getOrDefault("")

    private fun normalizedPort(uri: URI): Int {
        val port = uri.port
        if (port == -1) return -1
        val isHttp = uri.scheme.equals("http", ignoreCase = true)
        val isHttps = uri.scheme.equals("https", ignoreCase = true)
        return if ((isHttp && port == 80) || (isHttps && port == 443)) -1 else port
    }

    fun autoPathStyle(s: AttachmentsSettings): Boolean =
        runCatching {
            val uri = URI(s.endpoint.trim())
            val host = uri.host.orEmpty().lowercase(Locale.US)
            normalizedPort(uri) != -1 || ipv4Regex.matches(host)
        }.getOrDefault(false)

    private fun shortId(): String {
        val bytes = ByteArray(4)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun keyFor(kind: AttachKind, name: String, mimeType: String = ""): String {
        val fromName = extRegex.find(name)?.groupValues?.get(1)?.lowercase(Locale.US).orEmpty()
        val fromType = mimeType.substringAfter('/', "").replace(Regex("[^a-z0-9]", RegexOption.IGNORE_CASE), "").lowercase(Locale.US)
        val ext = if (kind == AttachKind.PHOTO) {
            if (fromName == "png" || fromType == "png") "png" else "jpg"
        } else {
            fromName.ifEmpty { fromType.ifEmpty { "bin" } }
        }
        val dir = if (kind == AttachKind.PHOTO) "p" else "f"
        return "$dir/${shortId()}.$ext"
    }

    fun extensionBadge(name: String): String =
        (extRegex.find(name)?.groupValues?.get(1) ?: "FILE").uppercase(Locale.US).take(4)

    fun sizeText(bytes: Long): String {
        val symbols = DecimalFormatSymbols(Locale.forLanguageTag("ru-RU"))
        val fmt = DecimalFormat("#.#", symbols)
        return if (bytes >= 1024L * 1024L) {
            "${fmt.format(bytes / 1024.0 / 1024.0)} МБ"
        } else {
            "${fmt.format(max(1.0, bytes / 1024.0))} КБ"
        }
    }

    fun inspectUri(context: Context, uri: Uri): PickedAttachment {
        var name = ""
        var size = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx).orEmpty()
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        val mime = context.contentResolver.getType(uri).orEmpty()
        if (name.isBlank()) {
            val sub = mime.substringAfter('/', "").replace(Regex("[^a-z0-9]", RegexOption.IGNORE_CASE), "").lowercase(Locale.US)
            name = "file.${sub.ifEmpty { "bin" }}"
        }
        if (size < 0L) {
            size = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
            }.getOrDefault(0L)
        }
        return PickedAttachment(uri = uri, name = name, mimeType = mime, size = max(0L, size))
    }

    /* ---------- Clipboard & IME rich-content image/file paste ---------- */

    private fun hasImageExtension(name: String): Boolean {
        val ext = extRegex.find(name)?.groupValues?.get(1)?.lowercase(Locale.US) ?: return false
        return ext in imageExtensions
    }

    /** A photo goes the photo's way wherever it came from; anything else goes as a file. */
    fun kindOf(mimeType: String, name: String = ""): AttachKind {
        val norm = mimeType.trim().lowercase(Locale.US)
        if (norm.startsWith("image/")) return AttachKind.PHOTO
        if ((norm.isEmpty() || norm == "*/*" || norm == "application/octet-stream" || norm == "text/uri-list") &&
            hasImageExtension(name)
        ) {
            return AttachKind.PHOTO
        }
        return AttachKind.FILE
    }

    /**
     * Gives an unnamed pasted screenshot or file a clear filename derived from its MIME type,
     * matching `nameOfPaste` in `apps/web/src/lib/attachments.ts`.
     */
    fun nameOfPaste(name: String, mimeType: String): String {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) return trimmed
        val sub = mimeType.substringAfter('/', "")
            .replace(Regex("[^a-z0-9]", RegexOption.IGNORE_CASE), "")
            .lowercase(Locale.US)
        val ext = when (sub) {
            "jpeg" -> "jpg"
            "" -> "bin"
            else -> sub
        }
        return "clipboard.$ext"
    }

    /** Only local content/file URIs can be staged as attachments; web URLs stay text. */
    fun isAttachableUriScheme(scheme: String?): Boolean =
        scheme.equals("content", ignoreCase = true) || scheme.equals("file", ignoreCase = true)

    /** Rejects plain text and Android cursor/intent URIs so normal text paste stays text. */
    fun isAttachableClipMime(mimeType: String, name: String = ""): Boolean {
        val norm = mimeType.trim().lowercase(Locale.US)
        if (norm.startsWith("image/")) return true
        if (norm.startsWith("vnd.android.cursor.")) return false
        if (norm == "text/plain" || norm == "text/html" || norm == "text/vnd.android.intent") {
            return hasImageExtension(name)
        }
        return true
    }

    /** Decodes standard RFC 4648 Base64 without relying on API 26+ `java.util.Base64`. */
    internal fun decodeBase64(input: String): ByteArray? {
        val out = ByteArrayOutputStream((input.length * 3) / 4 + 4)
        var acc = 0
        var bits = 0
        for (ch in input) {
            val v = when (ch) {
                in 'A'..'Z' -> ch.code - 'A'.code
                in 'a'..'z' -> ch.code - 'a'.code + 26
                in '0'..'9' -> ch.code - '0'.code + 52
                '+', '-' -> 62
                '/', '_' -> 63
                '=', ' ', '\n', '\r', '\t' -> continue
                else -> return null
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** Extracts a `data:image/...;base64,...` payload from raw clipboard text or HTML `<img src=...>`. */
    internal fun parseDataImage(text: String): Triple<String, String, ByteArray>? {
        val match = dataImageRegex.find(text) ?: return null
        val mime = match.groupValues[1].lowercase(Locale.US)
        val payload = match.groupValues[2]
        // Reject oversized payloads before allocating the decoded byte array.
        if ((payload.length.toLong() * 3L) / 4L > MAX_PHOTO_BYTES + 1024L) return null
        val bytes = decodeBase64(payload) ?: return null
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_PHOTO_BYTES) return null
        return Triple(mime, nameOfPaste("", mime), bytes)
    }

    private fun resolveClipItemMime(context: Context, uri: Uri, description: ClipDescription?): String {
        val fromResolver = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().trim()
        if (fromResolver.isNotEmpty() && fromResolver != "*/*" && fromResolver != "application/octet-stream") {
            return fromResolver
        }
        if (description != null) {
            for (i in 0 until description.mimeTypeCount) {
                val m = description.getMimeType(i).orEmpty().trim()
                if (m.startsWith("image/", ignoreCase = true) && !m.endsWith("/*")) return m
            }
            if (description.hasMimeType("image/*")) return "image/*"
            for (i in 0 until description.mimeTypeCount) {
                val m = description.getMimeType(i).orEmpty().trim()
                if (m.isNotEmpty() && !m.startsWith("text/", ignoreCase = true) && m != "*/*") return m
            }
        }
        return fromResolver
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        val fromCursor = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx).orEmpty() else ""
                } else ""
            }.orEmpty()
        }.getOrDefault("")
        if (fromCursor.isNotBlank()) return fromCursor
        val segment = uri.lastPathSegment.orEmpty().substringAfterLast('/')
        return if (extRegex.containsMatchIn(segment)) segment else ""
    }

    fun isAttachableClipItem(context: Context, item: ClipData.Item, description: ClipDescription?): Boolean {
        val uri = item.uri ?: return false
        if (!isAttachableUriScheme(uri.scheme)) return false
        val mime = resolveClipItemMime(context, uri, description)
        val name = queryDisplayName(context, uri)
        return isAttachableClipMime(mime, name)
    }

    fun extractClipboardSources(
        context: Context,
        clip: ClipData?,
        allowInlineDataUri: Boolean = true
    ): List<ClipboardAttachSource> {
        if (clip == null || clip.itemCount == 0) return emptyList()
        val out = mutableListOf<ClipboardAttachSource>()
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val uri = item.uri
            if (uri != null && isAttachableUriScheme(uri.scheme)) {
                val mime = resolveClipItemMime(context, uri, clip.description)
                val name = queryDisplayName(context, uri)
                if (isAttachableClipMime(mime, name)) {
                    out.add(ClipboardAttachSource.ContentUri(uri, mime))
                }
            }
        }
        if (out.isNotEmpty() || !allowInlineDataUri) return out

        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val html = item.htmlText
            if (!html.isNullOrBlank()) {
                parseDataImage(html)?.let { (mime, name, bytes) ->
                    out.add(ClipboardAttachSource.InlineBytes(bytes, mime, name))
                }
            }
            if (out.isEmpty()) {
                val raw = item.text?.toString().orEmpty()
                if (raw.contains("data:image/", ignoreCase = true)) {
                    parseDataImage(raw)?.let { (mime, name, bytes) ->
                        out.add(ClipboardAttachSource.InlineBytes(bytes, mime, name))
                    }
                }
            }
        }
        return out
    }

    fun readClipboardSources(context: Context): List<ClipboardAttachSource> {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return emptyList()
        if (!cm.hasPrimaryClip()) return emptyList()
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return emptyList()
        return extractClipboardSources(context, clip, allowInlineDataUri = true)
    }

    private fun pasteCacheDir(context: Context): File =
        File(context.cacheDir, PASTE_CACHE_DIR).apply { mkdirs() }

    private fun sweepOldPasteFiles(dir: File, keep: File? = null) {
        val cutoff = System.currentTimeMillis() - PASTE_CACHE_TTL_MS
        dir.listFiles()?.forEach { f ->
            if (f != keep && f.isFile && f.lastModified() < cutoff) {
                runCatching { f.delete() }
            }
        }
    }

    /** Deletes a temporary clipboard file created by [stageClipboardSource], leaving user files untouched. */
    fun cleanupStagedTempFile(context: Context, uri: Uri?) {
        if (uri == null || !uri.scheme.equals("file", ignoreCase = true)) return
        val path = uri.path ?: return
        runCatching {
            val dir = File(context.cacheDir, PASTE_CACHE_DIR).canonicalFile
            val target = File(path).canonicalFile
            if (target.parentFile == dir && target.isFile) {
                target.delete()
            }
        }
    }

    /**
     * Copies a clipboard or IME image/file into app cache immediately while its temporary URI
     * permission is active, enforcing size limits as bytes stream and sniffing the image format
     * when the source omits a MIME type.
     */
    suspend fun stageClipboardSource(context: Context, source: ClipboardAttachSource): StagedClipboardItem =
        withContext(Dispatchers.IO) {
            val dir = pasteCacheDir(context)
            sweepOldPasteFiles(dir)
            when (source) {
                is ClipboardAttachSource.InlineBytes -> {
                    if (source.bytes.isEmpty()) return@withContext StagedClipboardItem.Unreadable
                    if (source.bytes.size.toLong() > MAX_PHOTO_BYTES) {
                        return@withContext StagedClipboardItem.TooBig(
                            AttachKind.PHOTO,
                            source.name,
                            source.bytes.size.toLong()
                        )
                    }
                    val file = File(dir, "clip_${System.currentTimeMillis()}_${shortId()}.tmp")
                    runCatching {
                        FileOutputStream(file).use { it.write(source.bytes) }
                    }.onFailure {
                        runCatching { file.delete() }
                        return@withContext StagedClipboardItem.Unreadable
                    }
                    StagedClipboardItem.Ready(
                        kind = AttachKind.PHOTO,
                        picked = PickedAttachment(
                            uri = Uri.fromFile(file),
                            name = source.name,
                            mimeType = source.mimeType,
                            size = source.bytes.size.toLong()
                        )
                    )
                }
                is ClipboardAttachSource.ContentUri -> {
                    val uri = source.uri
                    val rawName = queryDisplayName(context, uri)
                    val resolverMime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().trim()
                    var mime = when {
                        resolverMime.isNotEmpty() && resolverMime != "*/*" -> resolverMime
                        source.fallbackMime.isNotEmpty() && source.fallbackMime != "*/*" -> source.fallbackMime
                        else -> resolverMime
                    }
                    val hintedKind = kindOf(mime, rawName)
                    val streamCap = max(MAX_PHOTO_BYTES, MAX_FILE_BYTES)
                    val tempFile = File(dir, "clip_${System.currentTimeMillis()}_${shortId()}.tmp")
                    var totalBytes = 0L
                    var exceededCap = false
                    val copiedOk = runCatching {
                        val input = context.contentResolver.openInputStream(uri) ?: return@runCatching false
                        input.use { stream ->
                            FileOutputStream(tempFile).use { out ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = stream.read(buf)
                                    if (n <= 0) break
                                    totalBytes += n
                                    if (totalBytes > streamCap) {
                                        exceededCap = true
                                        return@runCatching false
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        true
                    }.getOrElse {
                        if (it is kotlinx.coroutines.CancellationException) {
                            runCatching { tempFile.delete() }
                            throw it
                        }
                        false
                    }
                    if (exceededCap) {
                        runCatching { tempFile.delete() }
                        return@withContext StagedClipboardItem.TooBig(
                            hintedKind,
                            nameOfPaste(rawName, mime),
                            totalBytes
                        )
                    }
                    if (!copiedOk || totalBytes <= 0L) {
                        runCatching { tempFile.delete() }
                        return@withContext StagedClipboardItem.Unreadable
                    }

                    // Sniff image headers when the clipboard provider gave a wildcard or generic MIME.
                    if (mime.isBlank() || mime == "*/*" || mime == "image/*" ||
                        mime.equals("application/octet-stream", ignoreCase = true) ||
                        mime.equals("text/uri-list", ignoreCase = true)
                    ) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        runCatching { BitmapFactory.decodeFile(tempFile.path, bounds) }
                        if (bounds.outWidth > 0 && bounds.outHeight > 0 && !bounds.outMimeType.isNullOrBlank()) {
                            mime = bounds.outMimeType
                        }
                    }

                    val finalKind = kindOf(mime, rawName)
                    val finalName = nameOfPaste(rawName, mime)
                    val limit = if (finalKind == AttachKind.PHOTO) MAX_PHOTO_BYTES else MAX_FILE_BYTES
                    if (totalBytes > limit) {
                        runCatching { tempFile.delete() }
                        return@withContext StagedClipboardItem.TooBig(finalKind, finalName, totalBytes)
                    }
                    StagedClipboardItem.Ready(
                        kind = finalKind,
                        picked = PickedAttachment(
                            uri = Uri.fromFile(tempFile),
                            name = finalName,
                            mimeType = mime,
                            size = totalBytes
                        )
                    )
                }
            }
        }

    /* ---------- AWS SigV4 presigned PUT ---------- */

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun sha256Hex(text: String): String =
        hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun hmacSha256(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
    }

    private fun signingKey(secret: String, date: String, region: String): ByteArray {
        val byDate = hmacSha256("AWS4$secret".toByteArray(Charsets.UTF_8), date)
        val byRegion = hmacSha256(byDate, region)
        val byService = hmacSha256(byRegion, SERVICE)
        return hmacSha256(byService, "aws4_request")
    }

    private fun encodeRfc3986(value: String): String =
        URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")

    private data class Target(val host: String, val path: String, val secure: Boolean)

    private fun targetFor(s: AttachmentsSettings, key: String): Target {
        val uri = URI(s.endpoint.trim())
        val bucket = s.bucket.trim()
        val host = uri.host.orEmpty().lowercase(Locale.US)
        require(host.isNotEmpty()) { "missing endpoint host" }
        val port = normalizedPort(uri)
        val hostWithPort = if (port != -1) "$host:$port" else host
        val pathStyle = s.pathStyle ?: autoPathStyle(s)
        return Target(
            host = if (pathStyle) hostWithPort else "$bucket.$hostWithPort",
            path = if (pathStyle) "/$bucket/$key" else "/$key",
            secure = !uri.scheme.equals("http", ignoreCase = true)
        )
    }

    fun presignPut(s: AttachmentsSettings, key: String, at: Date = Date()): String {
        if (!attachmentsReady(s)) throw AttachException(AttachErrorCode.NOT_CONFIGURED)
        val target = runCatching { targetFor(s, key) }.getOrElse { throw AttachException(AttachErrorCode.NETWORK) }
        val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val amzDate = fmt.format(at)
        val date = amzDate.substring(0, 8)
        val region = s.region.trim()
        val scope = "$date/$region/$SERVICE/aws4_request"
        val query = listOf(
            "X-Amz-Algorithm" to ALGORITHM,
            "X-Amz-Content-Sha256" to "UNSIGNED-PAYLOAD",
            "X-Amz-Credential" to "${s.accessKey.trim()}/$scope",
            "X-Amz-Date" to amzDate,
            "X-Amz-Expires" to EXPIRES_S.toString(),
            "X-Amz-SignedHeaders" to "host"
        ).map { (k, v) -> encodeRfc3986(k) to encodeRfc3986(v) }
            .sortedBy { it.first }
            .joinToString("&") { (k, v) -> "$k=$v" }

        val canonicalRequest = listOf(
            "PUT",
            target.path,
            query,
            "host:${target.host}",
            "",
            "host",
            "UNSIGNED-PAYLOAD"
        ).joinToString("\n")

        val stringToSign = listOf(
            ALGORITHM,
            amzDate,
            scope,
            sha256Hex(canonicalRequest)
        ).joinToString("\n")

        val signature = hex(hmacSha256(signingKey(s.secretKey.trim(), date, region), stringToSign))
        val scheme = if (target.secure) "https" else "http"
        return "$scheme://${target.host}${target.path}?$query&X-Amz-Signature=$signature"
    }

    /* ---------- Photo compression (upright, max 1600px, <= 400KB, no EXIF) ---------- */

    /**
     * Reads image dimensions with `inJustDecodeBounds = true`.
     * Note: Android's `BitmapFactory.decodeStream` always returns `null` when `inJustDecodeBounds`
     * is set, populating only `bounds.outWidth` and `bounds.outHeight` (#233).
     */
    internal fun decodePhotoBounds(
        openStream: () -> InputStream?,
        decode: (InputStream, BitmapFactory.Options) -> Unit = { stream, opts ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    ): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = openStream() ?: throw AttachException(AttachErrorCode.PHOTO)
        stream.use { decode(it, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw AttachException(AttachErrorCode.PHOTO)
        }
        return bounds.outWidth to bounds.outHeight
    }

    suspend fun compressPhoto(context: Context, picked: PickedAttachment): CompressedPhoto = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val (origWidth, origHeight) = decodePhotoBounds(
            openStream = { resolver.openInputStream(picked.uri) }
        )

        var sample = 1
        val maxDim = max(origWidth, origHeight)
        while (maxDim / (sample * 2) >= MAX_SIDE) sample *= 2

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        var decoded = resolver.openInputStream(picked.uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            ?: throw AttachException(AttachErrorCode.PHOTO)

        // Apply EXIF orientation so the photo is upright; re-encoding strips all EXIF (including GPS).
        val orientation = runCatching {
            resolver.openInputStream(picked.uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.preScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.preScale(-1f, 1f) }
        }
        if (!matrix.isIdentity) {
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated != decoded) decoded.recycle()
            decoded = rotated
        }

        val scale = min(1f, MAX_SIDE.toFloat() / max(decoded.width, decoded.height).toFloat())
        var width = max(1, (decoded.width * scale).roundToInt())
        var height = max(1, (decoded.height * scale).roundToInt())
        val keepTransparency = picked.mimeType.equals("image/png", ignoreCase = true) ||
            picked.name.endsWith(".png", ignoreCase = true)
        val outFormat = if (keepTransparency) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val outMime = if (keepTransparency) "image/png" else "image/jpeg"

        val thumbScale = min(1f, 128f / max(decoded.width, decoded.height).toFloat())
        val thumbW = max(1, (decoded.width * thumbScale).roundToInt())
        val thumbH = max(1, (decoded.height * thumbScale).roundToInt())
        val rawThumb = Bitmap.createScaledBitmap(decoded, thumbW, thumbH, true)
        // Android returns `decoded` itself when target dimensions match; copy so recycling `decoded`
        // in finally does not invalidate the returned preview bitmap.
        val thumb = if (rawThumb === decoded) {
            decoded.copy(decoded.config ?: Bitmap.Config.ARGB_8888, false)
        } else {
            rawThumb
        }

        var best: ByteArray? = null
        var bestW = width
        var bestH = height
        var returned = false
        try {
            val qualities = if (keepTransparency) listOf(100) else listOf(82, 70, 60, 50, 40)
            for (round in 0 until 3) {
                coroutineContext.ensureActive()
                val surface = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(surface)
                if (!keepTransparency) {
                    canvas.drawColor(Color.WHITE)
                }
                val scaled = if (decoded.width == width && decoded.height == height) {
                    decoded
                } else {
                    Bitmap.createScaledBitmap(decoded, width, height, true)
                }
                canvas.drawBitmap(scaled, 0f, 0f, null)
                if (scaled !== decoded) scaled.recycle()

                try {
                    for (q in qualities) {
                        coroutineContext.ensureActive()
                        val baos = ByteArrayOutputStream()
                        if (!surface.compress(outFormat, q, baos)) {
                            throw AttachException(AttachErrorCode.PHOTO)
                        }
                        val bytes = baos.toByteArray()
                        if (best == null || bytes.size < best.size) {
                            best = bytes
                            bestW = width
                            bestH = height
                        }
                        if (bytes.size <= TARGET_BYTES) {
                            returned = true
                            return@withContext CompressedPhoto(bytes, picked.name, outMime, width, height, thumb)
                        }
                    }
                } finally {
                    surface.recycle()
                }
                width = max(1, (width * 0.8f).roundToInt())
                height = max(1, (height * 0.8f).roundToInt())
            }
            val finalBytes = best ?: throw AttachException(AttachErrorCode.PHOTO)
            returned = true
            return@withContext CompressedPhoto(
                bytes = finalBytes,
                name = picked.name,
                mimeType = outMime,
                width = bestW,
                height = bestH,
                thumb = thumb
            )
        } finally {
            if (!returned && thumb != null && thumb !== decoded) {
                thumb.recycle()
            }
            if (thumb !== decoded || !returned) {
                decoded.recycle()
            }
        }
    }

    /* ---------- Streaming HTTP PUT ---------- */

    suspend fun putBytes(
        url: String,
        contentLength: Long,
        openStream: () -> InputStream,
        fileName: String,
        contentType: String,
        onProgress: (Float) -> Unit
    ) = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("Content-Type", contentType.ifBlank { "application/octet-stream" })
            setRequestProperty("Content-Disposition", "inline; filename*=UTF-8''${encodeRfc3986(fileName)}")
            if (contentLength >= 0L) {
                setFixedLengthStreamingMode(contentLength)
            } else {
                setChunkedStreamingMode(16 * 1024)
            }
        }
        try {
            openStream().use { input ->
                conn.outputStream.use { output ->
                    val buf = ByteArray(16 * 1024)
                    var sent = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        sent += n
                        if (contentLength > 0L) {
                            onProgress((sent.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    output.flush()
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw AttachException(AttachErrorCode.REFUSED, code)
            }
            onProgress(1f)
        } catch (e: AttachException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            throw AttachException(AttachErrorCode.NETWORK)
        } finally {
            conn.disconnect()
        }
    }

    /** Puts a small test object in and reads it back via publicBase. */
    suspend fun testBucket(s: AttachmentsSettings): Long = withContext(Dispatchers.IO) {
        val probe = s.copy(enabled = true)
        if (!attachmentsReady(probe)) throw AttachException(AttachErrorCode.NOT_CONFIGURED)
        val started = System.nanoTime()
        val key = "t/${shortId()}.txt"
        val putUrl = presignPut(probe, key)
        val payload = "ommesh".toByteArray(Charsets.UTF_8)
        putBytes(
            url = putUrl,
            contentLength = payload.size.toLong(),
            openStream = { payload.inputStream() },
            fileName = "ommesh-test.txt",
            contentType = "text/plain",
            onProgress = {}
        )
        val readUrl = linkFor(key, probe)
        val conn = (URL(readUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            useCaches = false
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw AttachException(AttachErrorCode.READ, code)
        } catch (e: AttachException) {
            throw e
        } catch (_: Throwable) {
            throw AttachException(AttachErrorCode.READ, 0)
        } finally {
            conn.disconnect()
        }
        (System.nanoTime() - started) / 1_000_000L
    }
}

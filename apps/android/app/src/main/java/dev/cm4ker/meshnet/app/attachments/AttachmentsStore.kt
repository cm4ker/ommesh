package dev.cm4ker.meshnet.app.attachments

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

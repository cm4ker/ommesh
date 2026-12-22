package dev.cm4ker.meshnet.app.text

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.util.Base64
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.cm4ker.meshnet.core.domainExtractWebLinks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class LinkPreviewKind {
    PAGE, PICTURE, FILE, NONE
}

@Immutable
data class LinkPreviewFile(
    val name: String,
    val ext: String,
    val size: Long,
    val mime: String
) {
    /** Alias matching `preview.ommesh.ru`'s `file.mark` badge field. */
    val mark: String get() = ext
}

data class LinkPreviewParsed(
    val kind: LinkPreviewKind,
    val host: String = "",
    val title: String? = null,
    val description: String? = null,
    val large: Boolean = false,
    val video: Boolean = false,
    val durationSec: Int? = null,
    val file: LinkPreviewFile? = null,
    val imageBase64: String? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val refused: String? = null
)

@Immutable
data class LinkPreviewData(
    val url: String,
    val kind: LinkPreviewKind,
    val host: String,
    val title: String?,
    val description: String?,
    val large: Boolean,
    val video: Boolean,
    val durationSec: Int?,
    val file: LinkPreviewFile?,
    val bitmap: Bitmap?,
    val imageWidth: Int,
    val imageHeight: Int,
    val imageBitmap: ImageBitmap? = bitmap?.asImageBitmap(),
    val refusedReason: String? = null
)

/**
 * 1-to-1 port of `apps/web/src/lib/linkPreview.ts`, `linkPreviewParse.ts`, and `linkFetch.ts`:
 * Fetches link metadata + inline base64 thumbnail from `https://preview.ommesh.ru/v1/preview`,
 * enforces public-internet URL validation (`linkAllowed`), persists up to 500 previews with a
 * 24-hour TTL to `cacheDir/link_previews_v1.json`, handles `refused` responses + explicit [retry],
 * rate-limits automatic fetches to 20 req/min, and sends zero cookies/referrer.
 */
object LinkPreviewStore {
    const val ENDPOINT = "https://preview.ommesh.ru/v1/preview"
    const val DISK_CACHE_FILE = "link_previews_v1.json"
    const val MAX_MEMORY_ENTRIES = 160
    const val MAX_DISK_ENTRIES = 500
    const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    const val AUTO_RATE_LIMIT_PER_MIN = 20
    const val AUTO_RATE_WINDOW_MS = 60_000L
    private const val TIMEOUT_MS = 10_000

    /** Local host/TLD suffixes refused both here and by `preview.ommesh.ru` (`linkPreviewParse.ts`). */
    private val LOCAL_NAMES = listOf(
        "localhost", "local", "lan", "home", "internal", "intranet",
        "corp", "private", "localdomain", "home.arpa", "test"
    )
    private val IPV4_REGEX = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)\\.(\\d+)$")
    private val IPV6_MAPPED_V4_REGEX = Regex("^::ffff:(\\d+\\.\\d+\\.\\d+\\.\\d+)$")
    private val IPV6_PRIVATE_PREFIX_REGEX = Regex(
        "^(::|::1|::ffff:|f[cd]|fe[89ab]|fec|fed|fee|fef|ff|64:ff9b:|2002:|2001:0?:|2001:db8:|100::)"
    )
    private val STATUS_REASON_REGEX = Regex("^status (\\d+)")

    private data class DiskEntry(
        val atMs: Long,
        val parsed: LinkPreviewParsed
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cacheLock = Any()
    private val memCache = object : LinkedHashMap<String, LinkPreviewData>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinkPreviewData>?): Boolean =
            size > MAX_MEMORY_ENTRIES
    }
    private val diskEntries = LinkedHashMap<String, DiskEntry>()
    @Volatile
    private var diskFile: File? = null
    private var diskDirty = false

    private val failedReasons = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap<String, Deferred<LinkPreviewData?>>()
    private val fetchPermits = Semaphore(4)

    private val rateLock = Any()
    private val autoRequestTimestamps = ArrayDeque<Long>()

    /** Initializes persistent disk cache under `context.cacheDir/link_previews_v1.json`. */
    fun init(context: Context) {
        init(File(context.applicationContext.cacheDir, DISK_CACHE_FILE))
    }

    /** Initializes persistent disk cache backed by [cacheFile] (also used in unit tests). */
    fun init(cacheFile: File, nowMs: Long = System.currentTimeMillis()) {
        synchronized(cacheLock) {
            diskFile = cacheFile
            diskEntries.clear()
            diskDirty = false
            if (!cacheFile.exists()) return
            runCatching {
                val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
                val loaded = ArrayList<Pair<String, DiskEntry>>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val url = keys.next()
                    val item = root.optJSONObject(url) ?: continue
                    val atMs = item.optLong("at", 0L)
                    if (atMs <= 0L || nowMs - atMs >= CACHE_TTL_MS) continue
                    val parsed = parseJsonObject(item) ?: continue
                    if (parsed.refused != null) continue
                    loaded.add(url to DiskEntry(atMs, parsed))
                }
                loaded.sortBy { it.second.atMs }
                val trimmed = if (loaded.size > MAX_DISK_ENTRIES) {
                    loaded.takeLast(MAX_DISK_ENTRIES)
                } else {
                    loaded
                }
                for ((url, entry) in trimmed) {
                    diskEntries[url] = entry
                }
            }
        }
    }

    fun clearCache(deleteDiskFile: Boolean = false) {
        synchronized(cacheLock) {
            memCache.clear()
            diskEntries.clear()
            diskDirty = false
            if (deleteDiskFile) {
                diskFile?.let { runCatching { it.delete() } }
            }
        }
        failedReasons.clear()
        resetRateLimiter()
    }

    fun flushDiskCache() {
        val target: File
        val snapshot: Map<String, DiskEntry>
        synchronized(cacheLock) {
            target = diskFile ?: return
            if (!diskDirty && target.exists()) return
            pruneDiskLocked()
            snapshot = LinkedHashMap(diskEntries)
            diskDirty = false
        }
        writeDiskSnapshot(target, snapshot)
    }

    /**
     * Serializes and persists dirty link previews on `Dispatchers.IO` so `onStop()` never blocks
     * the Android main thread (#232).
     */
    fun flushDiskCacheAsync() {
        val shouldFlush = synchronized(cacheLock) {
            val target = diskFile ?: return
            diskDirty || !target.exists()
        }
        if (!shouldFlush) return
        scope.launch { flushDiskCache() }
    }

    fun extractUrls(text: String, maxCount: Int = 3): List<String> {
        if (!text.contains("http://") && !text.contains("https://")) return emptyList()
        return domainExtractWebLinks(text).take(maxCount)
    }

    /**
     * 1-to-1 port of `linkAllowed` in `apps/web/src/lib/linkPreviewParse.ts`:
     * allows only `http://` and `https://`, default/standard ports (empty, 80, 443),
     * no userinfo credentials, and a public internet hostname or literal IP.
     */
    fun linkAllowed(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val parsed = runCatching { URL(trimmed) }.getOrNull() ?: return false
        val scheme = parsed.protocol.lowercase(Locale.US)
        if (scheme != "https" && scheme != "http") return false
        if (!parsed.userInfo.isNullOrEmpty()) return false
        val port = parsed.port
        if (port != -1 && port != 80 && port != 443) return false
        val host = parsed.host?.lowercase(Locale.US).orEmpty()
        if (host.isEmpty()) return false
        if (host.startsWith("[") && host.endsWith("]")) {
            return isPublicIpv6(host.substring(1, host.length - 1))
        }
        val v4Match = IPV4_REGEX.matchEntire(host)
        if (v4Match != null) {
            val octets = (1..4).map { v4Match.groupValues[it].toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return isPublicIpv4(octets[0], octets[1], octets[2])
        }
        if (!host.contains('.')) return false
        val name = host.removeSuffix(".")
        if (name.isEmpty() || !name.contains('.')) return false
        return LOCAL_NAMES.none { local -> name == local || name.endsWith(".$local") }
    }

    private fun isPublicIpv4(a: Int, b: Int, c: Int): Boolean {
        val privateOrSpecial = a == 0 ||
            a == 10 ||
            a == 127 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 0 && (c == 0 || c == 2)) ||
            (a == 192 && b == 168) ||
            (a == 198 && (b == 18 || b == 19)) ||
            (a == 198 && b == 51 && c == 100) ||
            (a == 203 && b == 0 && c == 113) ||
            a >= 224
        return !privateOrSpecial
    }

    private fun isPublicIpv6(host: String): Boolean {
        if (host.isEmpty() || host.contains('%')) return false
        val mapped = IPV6_MAPPED_V4_REGEX.matchEntire(host)
        if (mapped != null) {
            val m = IPV4_REGEX.matchEntire(mapped.groupValues[1]) ?: return false
            val octets = (1..4).map { m.groupValues[it].toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return isPublicIpv4(octets[0], octets[1], octets[2])
        }
        if (host == "::" || host == "::1") return false
        // Reject expanded all-zero loopback/unspecified addresses too
        val parts = host.split(':')
        if (parts.all { it.isEmpty() || it.all { ch -> ch == '0' } }) return false
        if (parts.size == 8 &&
            parts.take(7).all { it.all { ch -> ch == '0' } } &&
            parts.last().trimStart('0') == "1"
        ) return false
        return !IPV6_PRIVATE_PREFIX_REGEX.containsMatchIn(host)
    }

    fun parseJson(raw: String): LinkPreviewParsed? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { parseJsonObject(JSONObject(trimmed)) }.getOrNull()
    }

    private fun parseJsonObject(obj: JSONObject): LinkPreviewParsed? {
        if (obj.has("refused") && !obj.isNull("refused")) {
            val reason = obj.optString("refused", "").ifBlank { "network" }
            return LinkPreviewParsed(kind = LinkPreviewKind.NONE, refused = reason)
        }
        val kind = when (obj.optString("kind").lowercase(Locale.US)) {
            "page" -> LinkPreviewKind.PAGE
            "picture" -> LinkPreviewKind.PICTURE
            "file" -> LinkPreviewKind.FILE
            else -> LinkPreviewKind.NONE
        }
        if (kind == LinkPreviewKind.NONE) {
            return LinkPreviewParsed(kind = LinkPreviewKind.NONE)
        }
        val host = obj.optString("host", "")
        val title = obj.optString("title", "").ifBlank { null }
        val description = obj.optString("description", "").ifBlank { null }
        val large = obj.optBoolean("large", false)
        val video = obj.optBoolean("video", false)
        val durationSec = if (obj.has("duration") && !obj.isNull("duration")) {
            obj.optInt("duration", -1).takeIf { it > 0 }
        } else null

        val fileObj = obj.optJSONObject("file")
        val file = if (fileObj != null) {
            val badge = fileObj.optString("mark", "").ifBlank { fileObj.optString("ext", "") }.uppercase(Locale.US)
            LinkPreviewFile(
                name = fileObj.optString("name", ""),
                ext = badge,
                size = if (fileObj.isNull("size")) 0L else fileObj.optLong("size", 0L),
                mime = fileObj.optString("mime", "")
            )
        } else null

        val imgObj = obj.optJSONObject("image")
        val imgData = imgObj?.optString("data", "")?.ifBlank { null }
        val imgW = imgObj?.optInt("width", 0) ?: 0
        val imgH = imgObj?.optInt("height", 0) ?: 0

        return LinkPreviewParsed(
            kind = kind,
            host = host,
            title = title,
            description = description,
            large = large,
            video = video,
            durationSec = durationSec,
            file = file,
            imageBase64 = imgData,
            imageWidth = imgW,
            imageHeight = imgH
        )
    }

    /** Localized refusal text matching `apps/web/src/lib/linkPreview.ts#refusalText`. */
    fun refusalText(reason: String, lang: String = OmmeshI18n.currentLang): String {
        return when (reason) {
            "address" -> OmmeshI18n.t("chats.preview.address", lang = lang)
            "redirects" -> OmmeshI18n.t("chats.preview.redirects", lang = lang)
            "timeout" -> OmmeshI18n.t("chats.preview.timeout", lang = lang)
            "busy" -> OmmeshI18n.t("chats.preview.busy", lang = lang)
            else -> {
                val m = STATUS_REASON_REGEX.find(reason)
                if (m != null) OmmeshI18n.t("chats.preview.status", "code" to m.groupValues[1], lang = lang)
                else OmmeshI18n.t("chats.preview.network", lang = lang)
            }
        }
    }

    fun formatFileSizeRu(bytes: Long): String {
        if (bytes <= 0L) return ""
        val ru = Locale.forLanguageTag("ru")
        return when {
            bytes < 1024L -> "$bytes Б"
            bytes < 1024L * 1024L -> String.format(ru, "%.0f КБ", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(ru, "%.1f МБ", bytes / (1024.0 * 1024.0))
            else -> String.format(ru, "%.2f ГБ", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatFileSize(bytes: Long, lang: String = OmmeshI18n.currentLang): String {
        if (bytes <= 0L) return ""
        if (lang == OmmeshI18n.LANG_RU) return formatFileSizeRu(bytes)
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> OmmeshI18n.t("chats.preview.kb", "size" to String.format(Locale.US, "%.0f", bytes / 1024.0), lang = lang)
            else -> OmmeshI18n.t("chats.preview.mb", "size" to String.format(Locale.US, "%.1f", bytes / (1024.0 * 1024.0)), lang = lang)
        }
    }

    fun formatDuration(sec: Int): String {
        if (sec <= 0) return ""
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun lastFailure(url: String): String? = failedReasons[url]

    /**
     * Checks in-memory LRU and persisted disk cache (honoring the 24h TTL).
     * Never performs network I/O.
     */
    fun peek(url: String, nowMs: Long = System.currentTimeMillis()): LinkPreviewData? {
        synchronized(cacheLock) {
            memCache[url]?.let { return it }
            val entry = diskEntries[url] ?: return null
            if (nowMs - entry.atMs >= CACHE_TTL_MS) {
                diskEntries.remove(url)
                diskDirty = true
                return null
            }
            val materialized = materialize(url, entry.parsed)
            memCache[url] = materialized
            return materialized
        }
    }

    fun put(data: LinkPreviewData, persist: Boolean = false, nowMs: Long = System.currentTimeMillis()) {
        val parsed = LinkPreviewParsed(
            kind = data.kind,
            host = data.host,
            title = data.title,
            description = data.description,
            large = data.large,
            video = data.video,
            durationSec = data.durationSec,
            file = data.file,
            imageBase64 = null,
            imageWidth = data.imageWidth,
            imageHeight = data.imageHeight
        )
        failedReasons.remove(data.url)
        var toWrite: Pair<File, Map<String, DiskEntry>>? = null
        synchronized(cacheLock) {
            memCache[data.url] = data
            if (persist) {
                diskEntries[data.url] = DiskEntry(nowMs, parsed)
                pruneDiskLocked()
                diskDirty = true
                diskFile?.let { f -> toWrite = f to LinkedHashMap(diskEntries) }
            }
        }
        toWrite?.let { (f, snap) -> writeDiskSnapshot(f, snap) }
    }

    /** Persists a parsed response (including optional base64 thumbnail) into memory and disk cache. */
    internal fun putParsed(
        url: String,
        parsed: LinkPreviewParsed,
        nowMs: Long = System.currentTimeMillis()
    ): LinkPreviewData {
        val data = materialize(url, parsed)
        failedReasons.remove(url)
        var toWrite: Pair<File, Map<String, DiskEntry>>? = null
        synchronized(cacheLock) {
            memCache[url] = data
            diskEntries[url] = DiskEntry(nowMs, parsed)
            pruneDiskLocked()
            diskDirty = true
            diskFile?.let { f -> toWrite = f to LinkedHashMap(diskEntries) }
        }
        toWrite?.let { (f, snap) -> writeDiskSnapshot(f, snap) }
        return data
    }

    /** Sliding-window automatic rate limiter (20 requests per 60 seconds). */
    fun tryConsumeAutoToken(nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(rateLock) {
            while (autoRequestTimestamps.isNotEmpty() && nowMs - autoRequestTimestamps.first() >= AUTO_RATE_WINDOW_MS) {
                autoRequestTimestamps.removeFirst()
            }
            if (autoRequestTimestamps.size >= AUTO_RATE_LIMIT_PER_MIN) return false
            autoRequestTimestamps.addLast(nowMs)
            return true
        }
    }

    fun autoQuotaRemaining(nowMs: Long = System.currentTimeMillis()): Int {
        synchronized(rateLock) {
            while (autoRequestTimestamps.isNotEmpty() && nowMs - autoRequestTimestamps.first() >= AUTO_RATE_WINDOW_MS) {
                autoRequestTimestamps.removeFirst()
            }
            return (AUTO_RATE_LIMIT_PER_MIN - autoRequestTimestamps.size).coerceAtLeast(0)
        }
    }

    fun resetRateLimiter() {
        synchronized(rateLock) {
            autoRequestTimestamps.clear()
        }
    }

    /**
     * Pre-seeds realistic image, page, video, and file previews for stress-testing mixed rich
     * message scrolling (so every preview card renders full GPU bitmaps without external rate limits).
     */
    fun seedStressRichPreviews() {
        fun makePhotoBitmap(w: Int, h: Int, topColor: Int, botColor: Int, accentColor: Int, seed: Int): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, 0f, h.toFloat(), topColor, botColor, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
            val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentColor
                strokeWidth = 4f
                style = Paint.Style.FILL
                alpha = 180
            }
            val barCount = 12
            val barW = w.toFloat() / barCount
            for (i in 0 until barCount) {
                val frac = 0.25f + (((i * 37 + seed * 19) % 60) / 100f)
                canvas.drawRect(
                    i * barW + 4f,
                    h * (1f - frac),
                    (i + 1) * barW - 4f,
                    h.toFloat(),
                    wavePaint
                )
            }
            bmp.prepareToDraw()
            return bmp
        }

        val samples = listOf(
            LinkPreviewData(
                url = "https://img.ommesh.ru/tower-ridge.jpg",
                kind = LinkPreviewKind.PICTURE,
                host = "img.ommesh.ru",
                title = "Мачта ретранслятора на гребне",
                description = null,
                large = true,
                video = false,
                durationSec = null,
                file = null,
                bitmap = makePhotoBitmap(480, 300, 0xFF1E3A5F.toInt(), 0xFF0F172A.toInt(), 0xFF38BDF8.toInt(), 1),
                imageWidth = 480,
                imageHeight = 300
            ),
            LinkPreviewData(
                url = "https://img.ommesh.ru/antenna-sunset.webp",
                kind = LinkPreviewKind.PICTURE,
                host = "img.ommesh.ru",
                title = "Антенна 869 МГц на закате",
                description = null,
                large = true,
                video = false,
                durationSec = null,
                file = null,
                bitmap = makePhotoBitmap(480, 320, 0xFF7C2D12.toInt(), 0xFF1E1B4B.toInt(), 0xFFFB923C.toInt(), 2),
                imageWidth = 480,
                imageHeight = 320
            ),
            LinkPreviewData(
                url = "https://en.wikipedia.org/wiki/LoRa",
                kind = LinkPreviewKind.PAGE,
                host = "en.wikipedia.org",
                title = "LoRa — Long Range low-power wireless",
                description = "Physical proprietary radio communication technique based on chirp spread spectrum modulation.",
                large = false,
                video = false,
                durationSec = null,
                file = null,
                bitmap = makePhotoBitmap(160, 160, 0xFF14532D.toInt(), 0xFF052E16.toInt(), 0xFF4ADE80.toInt(), 3),
                imageWidth = 160,
                imageHeight = 160
            ),
            LinkPreviewData(
                url = "https://video.ommesh.ru/field-test-sf11",
                kind = LinkPreviewKind.PAGE,
                host = "video.ommesh.ru",
                title = "Полевой тест связи SF11 / 28 км через ретранслятор",
                description = "Замер SNR и RSSI по маршруту Омск — Маркса — Пойма",
                large = true,
                video = true,
                durationSec = 248,
                file = null,
                bitmap = makePhotoBitmap(480, 270, 0xFF312E81.toInt(), 0xFF0F172A.toInt(), 0xFFA78BFA.toInt(), 4),
                imageWidth = 480,
                imageHeight = 270
            ),
            LinkPreviewData(
                url = "https://files.ommesh.ru/omsk-repeaters-2026.gpx",
                kind = LinkPreviewKind.FILE,
                host = "files.ommesh.ru",
                title = "omsk-repeaters-2026.gpx",
                description = null,
                large = false,
                video = false,
                durationSec = null,
                file = LinkPreviewFile("omsk-repeaters-2026.gpx", "GPX", 184_320L, "application/gpx+xml"),
                bitmap = null,
                imageWidth = 0,
                imageHeight = 0
            )
        )
        synchronized(cacheLock) {
            for (item in samples) {
                if (!memCache.containsKey(item.url)) {
                    memCache[item.url] = item
                }
            }
        }
    }

    /**
     * Fetches a preview for [url].
     * - Refuses local/private/credentialed/non-HTTP(S) URLs immediately without calling the server.
     * - Returns cached memory or 24h disk entry if present.
     * - In automatic mode (`manual = false`), skips URLs that previously failed and enforces the
     *   20 req/min rate limit. Manual taps (`manual = true`) bypass the automatic rate limit.
     */
    suspend fun fetch(url: String, manual: Boolean = false): LinkPreviewData? {
        if (!linkAllowed(url)) {
            failedReasons[url] = "address"
            return null
        }
        peek(url)?.let { return it }
        if (!manual && failedReasons.containsKey(url)) return null

        val existing = inFlight[url]
        if (existing != null) return existing.await()

        if (!manual && !tryConsumeAutoToken()) return null

        val deferred = CompletableDeferred<LinkPreviewData?>()
        val prev = inFlight.putIfAbsent(url, deferred)
        if (prev != null) return prev.await()

        scope.launch {
            try {
                val data = fetchPermits.withPermit { fetchBlocking(url) }
                deferred.complete(data)
            } catch (_: Throwable) {
                failedReasons[url] = "network"
                deferred.complete(null)
            } finally {
                inFlight.remove(url, deferred)
            }
        }
        return deferred.await()
    }

    /** Clears any recorded failure for [url] and fetches immediately (manual priority). */
    suspend fun retry(url: String): LinkPreviewData? {
        failedReasons.remove(url)
        synchronized(cacheLock) {
            val cur = memCache[url]
            if (cur != null && cur.kind == LinkPreviewKind.NONE) {
                memCache.remove(url)
            }
            val disk = diskEntries[url]
            if (disk != null && disk.parsed.kind == LinkPreviewKind.NONE) {
                diskEntries.remove(url)
                diskDirty = true
            }
        }
        return fetch(url, manual = true)
    }

    private fun fetchBlocking(url: String): LinkPreviewData? {
        peek(url)?.let { return it }
        val encoded = URLEncoder.encode(url, "UTF-8")
        val conn = (URL("$ENDPOINT?url=$encoded").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            useCaches = false
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code == 429) {
                failedReasons[url] = "busy"
                return null
            }
            if (code !in 200..299) {
                failedReasons[url] = "status $code"
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = parseJson(body)
            if (parsed == null) {
                failedReasons[url] = "network"
                return null
            }
            if (parsed.refused != null) {
                failedReasons[url] = parsed.refused
                return null
            }
            putParsed(url, parsed)
        } catch (_: SocketTimeoutException) {
            failedReasons[url] = "timeout"
            null
        } catch (_: Throwable) {
            failedReasons[url] = "network"
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun materialize(url: String, parsed: LinkPreviewParsed): LinkPreviewData {
        val bmp = parsed.imageBase64?.let { b64 ->
            runCatching {
                val rawBytes = decodeBase64(b64) ?: return@runCatching null
                decodeBoundedBitmap(rawBytes)
            }.getOrNull()
        }
        return LinkPreviewData(
            url = url,
            kind = parsed.kind,
            host = parsed.host,
            title = parsed.title,
            description = parsed.description,
            large = parsed.large,
            video = parsed.video,
            durationSec = parsed.durationSec,
            file = parsed.file,
            bitmap = bmp,
            imageWidth = parsed.imageWidth,
            imageHeight = parsed.imageHeight,
            imageBitmap = bmp?.asImageBitmap(),
            refusedReason = parsed.refused
        )
    }

    private fun decodeBase64(b64: String): ByteArray? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                java.util.Base64.getMimeDecoder().decode(b64)
            } else {
                Base64.decode(b64, Base64.DEFAULT)
            }
        }.getOrNull() ?: runCatching {
            java.util.Base64.getMimeDecoder().decode(b64)
        }.getOrNull()
    }

    private fun decodeBoundedBitmap(rawBytes: ByteArray, maxDim: Int = 640): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
            sample *= 2
        }
        val decOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decOpts) ?: return null
        bmp.prepareToDraw()
        return bmp
    }

    private fun pruneDiskLocked() {
        if (diskEntries.size <= MAX_DISK_ENTRIES) return
        val targetSize = (MAX_DISK_ENTRIES * 0.9).toInt()
        val ordered = diskEntries.entries.sortedBy { it.value.atMs }
        val toRemove = (diskEntries.size - targetSize).coerceAtLeast(0)
        for (i in 0 until toRemove) {
            diskEntries.remove(ordered[i].key)
        }
    }

    private fun writeDiskSnapshot(target: File, snapshot: Map<String, DiskEntry>) {
        runCatching {
            val root = JSONObject()
            for ((url, entry) in snapshot) {
                val p = entry.parsed
                val obj = JSONObject()
                    .put("at", entry.atMs)
                    .put("kind", p.kind.name.lowercase(Locale.US))
                    .put("host", p.host)
                    .put("large", p.large)
                    .put("video", p.video)
                if (p.title != null) obj.put("title", p.title)
                if (p.description != null) obj.put("description", p.description)
                if (p.durationSec != null) obj.put("duration", p.durationSec)
                if (p.file != null) {
                    obj.put(
                        "file",
                        JSONObject()
                            .put("name", p.file.name)
                            .put("mark", p.file.ext)
                            .put("size", p.file.size)
                            .put("mime", p.file.mime)
                    )
                }
                if (p.imageBase64 != null) {
                    obj.put(
                        "image",
                        JSONObject()
                            .put("data", p.imageBase64)
                            .put("width", p.imageWidth)
                            .put("height", p.imageHeight)
                    )
                }
                root.put(url, obj)
            }
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

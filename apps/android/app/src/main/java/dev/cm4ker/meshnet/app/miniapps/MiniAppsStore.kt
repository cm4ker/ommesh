package dev.cm4ker.meshnet.app.miniapps

import android.content.Context
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.core.domainOmappDecodeJson
import dev.cm4ker.meshnet.core.domainOmappParseCatalogJson
import dev.cm4ker.meshnet.core.domainOmappSha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.ceil

/**
 * Host-side IPC token bucket preventing a buggy or malicious mini-app from spamming RPC sends
 * into the transport queue (burst 4, clamped to <= 10/min), matching `sandbox.ts:163-187`.
 */
class RateLimiter(
    maxPacketsPerMin: Int? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    val ratePerMin: Int = (maxPacketsPerMin ?: 10).coerceIn(1, 10)
    val maxBurst: Int = minOf(4, ratePerMin)
    val refillMs: Long = ceil(60_000.0 / ratePerMin.toDouble()).toLong()

    private var tokens: Double = maxBurst.toDouble()
    private var lastMs: Long = nowMs()

    @Synchronized
    fun take(): Boolean {
        val now = nowMs()
        val elapsed = (now - lastMs).coerceAtLeast(0L)
        if (elapsed > 0L) {
            val gained = elapsed.toDouble() / refillMs.toDouble()
            tokens = minOf(maxBurst.toDouble(), tokens + gained)
            lastMs = now
        }
        if (tokens < 1.0) return false
        tokens -= 1.0
        return true
    }
}

data class MiniAppActivityBadge(
    val text: String,
    val tone: String = "neutral"
)

data class MiniAppActivity(
    val id: String,
    val peerKeyPrefix: String? = null,
    val title: String,
    val subtitle: String,
    val badge: MiniAppActivityBadge? = null,
    val needsAttention: Boolean = false,
    val updatedAt: Long = 0L
)

data class PendingMiniAppPacket(
    val appId: Int,
    val peerPrefix: String,
    val peerName: String,
    val payload: ByteArray,
    val timestamp: Long,
    val snr: Double,
    val hops: Int?,
    val receivedAt: Long = System.currentTimeMillis(),
    val radioKey: String,
    val recordId: String = ""
)

data class MiniAppCatalogItem(
    val id: String,
    val appId: Int,
    val version: String,
    val name: String,
    val description: String,
    val author: String,
    val scope: String,
    val permissions: List<String>,
    val sizeBytes: Int,
    val sha256: String,
    val file: String,
    val iconSvg: String? = null,
    val verified: Boolean = false,
    val minProtocol: Int? = null,
    val origin: String = MiniAppsStore.ORIGIN_REMOTE,
    val builtinAssetPath: String? = null,
    val nameLocalized: Map<String, String> = emptyMap(),
    val descriptionLocalized: Map<String, String> = emptyMap()
) {
    fun localizedName(lang: String = OmmeshI18n.currentLang): String =
        MiniAppsStore.pickFromMap(nameLocalized, lang).ifBlank { name }

    fun localizedDescription(lang: String = OmmeshI18n.currentLang): String =
        MiniAppsStore.pickFromMap(descriptionLocalized, lang).ifBlank { description }
}

data class MiniAppPackage(
    val id: String,
    val appId: Int,
    val version: String,
    val name: String,
    val description: String,
    val author: String,
    val scope: String,
    val permissions: List<String>,
    val html: String,
    val iconSvg: String,
    val workerJs: String? = null,
    val backgroundNotices: Boolean = false,
    val minProtocol: Int? = null,
    val maxPacketsPerMin: Int? = null,
    val sizeBytes: Int = 0,
    val source: String = MiniAppsStore.SOURCE_CATALOG,
    val installedAt: Long = 0L,
    val nameLocalized: Map<String, String> = emptyMap(),
    val descriptionLocalized: Map<String, String> = emptyMap()
) {
    fun localizedName(lang: String = OmmeshI18n.currentLang): String =
        MiniAppsStore.pickFromMap(nameLocalized, lang).ifBlank { name }

    fun localizedDescription(lang: String = OmmeshI18n.currentLang): String =
        MiniAppsStore.pickFromMap(descriptionLocalized, lang).ifBlank { description }
}

data class MiniAppsState(
    val catalog: List<MiniAppCatalogItem> = emptyList(),
    val installed: Map<String, MiniAppPackage> = emptyMap(),
    val loadingCatalog: Boolean = false,
    val catalogError: String? = null,
    val activities: Map<String, List<MiniAppActivity>> = emptyMap(),
    val pending: Map<Int, List<PendingMiniAppPacket>> = emptyMap(),
    val grants: Map<String, List<String>> = emptyMap()
) {
    /** Total count of items needing attention across installed apps and uninstalled invites. */
    val totalActivitiesCount: Int
        get() {
            var count = 0
            for (list in activities.values) {
                for (item in list) if (item.needsAttention) count++
            }
            for (pkts in pending.values) {
                if (pkts.isNotEmpty()) count++
            }
            return count
        }

    /** Count of installed mini-apps with a newer SemVer available in [catalog]. */
    val availableUpdatesCount: Int
        get() = MiniAppsStore.countCatalogUpdates(installed, catalog)
}

/**
 * 1-to-1 port of `apps/web/src/lib/miniapps/{store,catalog,remoteCatalog}.ts`:
 * Loads bundled offline mini-apps (`assets/miniapps/builtin_index.json`), merges with the hosted
 * catalog (`cm4ker.github.io/ommesh-miniapps`), enforces strict SHA-256 + manifest + appId
 * integrity checks, SemVer updates, radio-scoped 1 MiB KV storage with permission checks,
 * Peer Grants, hub activities, and a 32-packet pending inbox for uninstalled apps.
 */
object MiniAppsStore {
    const val DEFAULT_BASE_URL = "https://cm4ker.github.io/ommesh-miniapps"
    const val FALLBACK_BASE_URL = "https://raw.githubusercontent.com/cm4ker/ommesh-miniapps/gh-pages"
    const val MAX_OMAPP_BYTES = 512 * 1024
    const val MAX_APP_KV_BYTES = 1_048_576 // 1 MiB per app
    const val MAX_PENDING_PER_APP = 32

    const val ORIGIN_BUILTIN = "builtin"
    const val ORIGIN_REMOTE = "remote"
    const val SOURCE_CATALOG = "catalog"
    const val SOURCE_SIDELOAD = "sideload"

    const val BUILTIN_INDEX_ASSET = "miniapps/builtin_index.json"
    const val FALLBACK_ICON_SVG =
        """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="4" y="4" width="16" height="16" rx="3"/><path d="M9 9h6v6H9z"/></svg>"""

    private const val BUILTIN_DIR = "miniapps"
    private const val META_FILE = "installed_meta.json"
    private const val UNINSTALLED_BUILTINS_FILE = "uninstalled_builtins.json"
    private val DIGITS_REGEX = Regex("^\\d+$")

    private val lock = Any()
    private val _state = MutableStateFlow(MiniAppsState())
    val state: StateFlow<MiniAppsState> = _state.asStateFlow()
    internal data class ReplaySignal(val arrivals: Long = 0, val installs: Long = 0, val resumes: Long = 0)
    private val _retrySignal = MutableStateFlow(ReplaySignal())
    internal val retrySignal = _retrySignal.asStateFlow()
    internal fun requestRetry(installed: Boolean = false, resume: Boolean = false) = synchronized(lock) {
        val old = _retrySignal.value
        _retrySignal.value = old.copy(
            arrivals = if (!installed && !resume) old.arrivals + 1 else old.arrivals,
            installs = if (installed) old.installs + 1 else old.installs,
            resumes = if (resume) old.resumes + 1 else old.resumes
        )
    }


    val availableUpdatesCount: Int get() = _state.value.availableUpdatesCount
    val totalActivitiesCount: Int get() = _state.value.totalActivitiesCount

    @Volatile
    private var loaded = false

    @Volatile
    private var activeRadioKey: String = "local"

    @Volatile
    private var builtinCatalog: List<MiniAppCatalogItem> = emptyList()

    @Volatile
    private var cachedRemoteCatalog: List<MiniAppCatalogItem> = emptyList()

    @Volatile
    private var pendingOpenActivity: Pair<String, String>? = null

    @Volatile
    private var packetReplayHandler: (suspend (MiniAppPackage, PendingMiniAppPacket) -> Boolean)? = null
    private var inbox: RadioMiniAppInbox? = null

    fun sha256Hex(bytes: ByteArray): String = domainOmappSha256Hex(bytes)

    fun isValidSha256Hex(hex: String): Boolean {
        val clean = hex.trim()
        return clean.length == 64 && clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    /** Matches `^[a-z0-9][a-z0-9._-]{1,80}\.omapp$` (`omapp.rs#is_valid_omapp_filename`). */
    fun isValidOmappFilename(file: String): Boolean {
        if (!file.endsWith(".omapp")) return false
        val stem = file.removeSuffix(".omapp")
        if (stem.length !in 2..81) return false
        val first = stem[0]
        if (!(first in 'a'..'z' || first in '0'..'9')) return false
        for (i in 1 until stem.length) {
            val ch = stem[i]
            if (!(ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '_' || ch == '-')) return false
        }
        return true
    }

    /**
     * Exact SemVer ordering matching `apps/web/src/lib/version.ts#compareVersions`:
     * numbers by value, release after prereleases, prerelease parts one by one,
     * ignoring `+build` metadata. Returns -1, 0, or 1.
     */
    fun compareVersions(a: String, b: String): Int {
        val aNoBuild = a.substringBefore('+')
        val bNoBuild = b.substringBefore('+')
        val dashA = aNoBuild.indexOf('-')
        val dashB = bNoBuild.indexOf('-')
        val coreA = if (dashA >= 0) aNoBuild.substring(0, dashA) else aNoBuild
        val preA = if (dashA >= 0) aNoBuild.substring(dashA + 1) else ""
        val coreB = if (dashB >= 0) bNoBuild.substring(0, dashB) else bNoBuild
        val preB = if (dashB >= 0) bNoBuild.substring(dashB + 1) else ""

        val x = coreA.split('.').map { it.toLongOrNull() ?: 0L }
        val y = coreB.split('.').map { it.toLongOrNull() ?: 0L }
        val maxCore = maxOf(x.size, y.size)
        for (i in 0 until maxCore) {
            val xi = x.getOrElse(i) { 0L }
            val yi = y.getOrElse(i) { 0L }
            if (xi != yi) return if (xi > yi) 1 else -1
        }

        if (preA.isEmpty() || preB.isEmpty()) {
            return when {
                preA.isNotEmpty() -> -1
                preB.isNotEmpty() -> 1
                else -> 0
            }
        }
        val p = preA.split('.')
        val q = preB.split('.')
        val maxPre = maxOf(p.size, q.size)
        for (i in 0 until maxPre) {
            if (i >= p.size) return -1
            if (i >= q.size) return 1
            val pi = p[i]
            val qi = q[i]
            val m = DIGITS_REGEX.matches(pi)
            val n = DIGITS_REGEX.matches(qi)
            if (m && n) {
                val pn = pi.toLongOrNull() ?: 0L
                val qn = qi.toLongOrNull() ?: 0L
                if (pn != qn) return if (pn > qn) 1 else -1
            } else if (m != n) {
                return if (m) -1 else 1
            } else if (pi != qi) {
                return if (pi < qi) -1 else 1
            }
        }
        return 0
    }

    fun hasCatalogUpdate(installed: MiniAppPackage?, item: MiniAppCatalogItem): Boolean {
        if (installed == null) return false
        return compareVersions(item.version, installed.version) > 0
    }

    fun countCatalogUpdates(
        installed: Map<String, MiniAppPackage>,
        items: List<MiniAppCatalogItem>
    ): Int {
        var count = 0
        for (item in items) {
            if (hasCatalogUpdate(installed[item.id], item)) count++
        }
        return count
    }

    fun pickFromMap(map: Map<String, String>, lang: String = OmmeshI18n.currentLang): String {
        if (map.isEmpty()) return ""
        val norm = if (lang.lowercase(Locale.US).startsWith("ru")) "ru" else "en"
        val other = if (norm == "ru") "en" else "ru"
        return map[norm]?.takeIf { it.isNotBlank() }
            ?: map[other]?.takeIf { it.isNotBlank() }
            ?: map["en"]?.takeIf { it.isNotBlank() }
            ?: map["ru"]?.takeIf { it.isNotBlank() }
            ?: map["default"]?.takeIf { it.isNotBlank() }
            ?: map.values.firstOrNull { it.isNotBlank() }.orEmpty()
    }

    fun parseLocalizedMap(obj: JSONObject, key: String): Map<String, String> {
        val raw = obj.opt(key) ?: return emptyMap()
        if (raw is String) return if (raw.isNotBlank()) mapOf("default" to raw) else emptyMap()
        if (raw is JSONObject) {
            val out = LinkedHashMap<String, String>()
            val it = raw.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (!raw.isNull(k)) {
                    val v = raw.optString(k, "")
                    if (v.isNotBlank()) out[k] = v
                }
            }
            return out
        }
        return emptyMap()
    }

    fun pickLocalized(
        obj: JSONObject,
        key: String,
        lang: String = OmmeshI18n.currentLang
    ): String {
        val raw = obj.opt(key) ?: return ""
        if (raw is String) return raw
        if (raw is JSONObject) {
            return pickFromMap(parseLocalizedMap(obj, key), lang)
        }
        return ""
    }

    fun parseCatalogJson(
        raw: String,
        origin: String = ORIGIN_REMOTE,
        builtinDirPrefix: String? = null
    ): List<MiniAppCatalogItem> {
        val normalized = domainOmappParseCatalogJson(raw) ?: return emptyList()
        val root = JSONObject(normalized)
        val arr = root.optJSONArray("apps") ?: return emptyList()
        val lang = OmmeshI18n.currentLang
        val out = ArrayList<MiniAppCatalogItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            val file = o.optString("file", "").trim()
            if (id.isEmpty() || file.isEmpty()) continue
            val permsArr = o.optJSONArray("permissions") ?: JSONArray()
            val perms = buildList {
                for (j in 0 until permsArr.length()) {
                    val p = permsArr.optString(j)
                    if (p.isNotBlank()) add(p)
                }
            }
            val iconSvg = if (o.has("iconSvg") && !o.isNull("iconSvg")) {
                o.optString("iconSvg", "").trim().ifEmpty { null }
            } else {
                null
            }
            val minProtocol = if (o.has("minProtocol") && !o.isNull("minProtocol")) {
                o.optInt("minProtocol")
            } else {
                null
            }
            val nameMap = parseLocalizedMap(o, "name")
            val descMap = parseLocalizedMap(o, "description")
            val assetPath = if (origin == ORIGIN_BUILTIN) {
                val prefix = builtinDirPrefix?.trimEnd('/') ?: BUILTIN_DIR
                "$prefix/$file"
            } else {
                null
            }
            out.add(
                MiniAppCatalogItem(
                    id = id,
                    appId = o.optInt("appId", 0),
                    version = o.optString("version", "1.0.0"),
                    name = pickFromMap(nameMap, lang).ifBlank { id },
                    description = pickFromMap(descMap, lang),
                    author = o.optString("author", ""),
                    scope = o.optString("scope", "standalone"),
                    permissions = perms,
                    sizeBytes = o.optInt("sizeBytes", 0),
                    sha256 = o.optString("sha256", "").lowercase(Locale.US),
                    file = file,
                    iconSvg = iconSvg,
                    verified = o.optBoolean("verified", false),
                    minProtocol = minProtocol,
                    origin = origin,
                    builtinAssetPath = assetPath,
                    nameLocalized = nameMap,
                    descriptionLocalized = descMap
                )
            )
        }
        return out
    }

    /**
     * Merges offline built-in catalog items with remote catalog items (`remoteCatalog.ts:101-158`).
     * Keeps the built-in entry when the remote version is older or equal for instant offline install.
     */
    fun mergeCatalogs(
        builtin: List<MiniAppCatalogItem>,
        remote: List<MiniAppCatalogItem>
    ): List<MiniAppCatalogItem> {
        val byId = LinkedHashMap<String, MiniAppCatalogItem>()
        for (b in builtin) {
            byId[b.id] = b.copy(
                origin = ORIGIN_BUILTIN,
                iconSvg = b.iconSvg ?: FALLBACK_ICON_SVG
            )
        }
        for (r in remote) {
            val existing = byId[r.id]
            if (existing != null && compareVersions(r.version, existing.version) <= 0) {
                continue
            }
            byId[r.id] = r.copy(
                origin = ORIGIN_REMOTE,
                iconSvg = r.iconSvg ?: existing?.iconSvg ?: FALLBACK_ICON_SVG,
                builtinAssetPath = existing?.builtinAssetPath
            )
        }
        return byId.values.toList()
    }

    fun decodeOmapp(raw: String): MiniAppPackage {
        val bytes = raw.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_OMAPP_BYTES) {
            "mini-app bundle exceeds $MAX_OMAPP_BYTES bytes"
        }
        val validated = domainOmappDecodeJson(bytes)
            ?: error("invalid .omapp package or manifest")
        val root = JSONObject(validated)
        require(root.optString("format") == "omapp-v1") { "unsupported .omapp package format" }
        val m = root.optJSONObject("manifest") ?: error("missing manifest")
        val id = m.optString("id", "").trim()
        require(id.isNotEmpty()) { "invalid manifest id" }
        val html = root.optString("html", "")
        require(html.isNotBlank()) { "mini-app package has no html entry" }
        val permsArr = m.optJSONArray("permissions") ?: JSONArray()
        val perms = buildList {
            for (j in 0 until permsArr.length()) {
                val p = permsArr.optString(j)
                if (p.isNotBlank()) add(p)
            }
        }
        val workerJs = if (root.has("workerJs") && !root.isNull("workerJs")) {
            root.optString("workerJs", "").ifBlank { null }
        } else {
            null
        }
        val minProtocol = if (m.has("minProtocol") && !m.isNull("minProtocol")) {
            m.optInt("minProtocol")
        } else {
            null
        }

        // Rust's domainOmappDecodeJson drops optional extension fields (`backgroundNotices`, `limits`),
        // so read them safely from the validated source JSON's manifest object.
        val rawManifest = runCatching { JSONObject(raw).optJSONObject("manifest") }.getOrNull()
        val bgRaw = rawManifest?.opt("backgroundNotices")
        val hasBackgroundNotices = when (bgRaw) {
            is Boolean -> bgRaw
            is JSONObject -> true
            else -> false
        }
        val limitsObj = rawManifest?.optJSONObject("limits")
        val maxPacketsPerMin = if (limitsObj != null && limitsObj.has("maxPacketsPerMin") && !limitsObj.isNull("maxPacketsPerMin")) {
            limitsObj.optInt("maxPacketsPerMin").takeIf { it > 0 }
        } else {
            null
        }

        val nameMap = parseLocalizedMap(m, "name")
        val descMap = parseLocalizedMap(m, "description")
        val lang = OmmeshI18n.currentLang
        return MiniAppPackage(
            id = id,
            appId = m.optInt("appId", 0),
            version = m.optString("version", "1.0.0"),
            name = pickFromMap(nameMap, lang).ifBlank { id },
            description = pickFromMap(descMap, lang),
            author = m.optString("author", ""),
            scope = m.optString("scope", "standalone"),
            permissions = perms,
            html = html,
            iconSvg = root.optString("iconSvg", ""),
            workerJs = workerJs,
            backgroundNotices = hasBackgroundNotices,
            minProtocol = minProtocol,
            maxPacketsPerMin = maxPacketsPerMin,
            sizeBytes = bytes.size,
            nameLocalized = nameMap,
            descriptionLocalized = descMap
        )
    }

    /**
     * Strictly verifies catalog package bytes: requires valid 64-hex SHA-256 digest, verifies digest
     * match, decodes `.omapp`, checks `pkg.id == item.id && pkg.appId == item.appId`, and rejects
     * duplicate non-zero `appId` colliding with another installed app.
     */
    fun verifyAndDecodeCatalogBytes(
        bytes: ByteArray,
        item: MiniAppCatalogItem,
        existingInstalled: Map<String, MiniAppPackage> = _state.value.installed
    ): MiniAppPackage {
        require(bytes.isNotEmpty() && bytes.size <= MAX_OMAPP_BYTES) {
            "unexpected package size (${bytes.size} B)"
        }
        require(isValidSha256Hex(item.sha256)) {
            "missing or invalid SHA-256 digest in catalog entry"
        }
        val actual = sha256Hex(bytes)
        require(actual.equals(item.sha256.trim(), ignoreCase = true)) {
            "package integrity check failed (SHA-256 mismatch)"
        }
        val pkg = decodeOmapp(String(bytes, Charsets.UTF_8))
        require(pkg.id == item.id && pkg.appId == item.appId) {
            "package manifest does not match catalog entry"
        }
        checkAppIdCollision(pkg, existingInstalled)
        return pkg.copy(
            sizeBytes = bytes.size,
            source = SOURCE_CATALOG,
            installedAt = System.currentTimeMillis()
        )
    }

    /** Validates a sideloaded `.omapp` JSON payload and rejects duplicate non-zero `appId`. */
    fun validateSideloadPackage(
        raw: String,
        existingInstalled: Map<String, MiniAppPackage> = _state.value.installed
    ): MiniAppPackage {
        val pkg = decodeOmapp(raw)
        checkAppIdCollision(pkg, existingInstalled)
        return pkg.copy(
            sizeBytes = raw.toByteArray(Charsets.UTF_8).size,
            source = SOURCE_SIDELOAD,
            installedAt = System.currentTimeMillis()
        )
    }

    private fun checkAppIdCollision(
        pkg: MiniAppPackage,
        existingInstalled: Map<String, MiniAppPackage>
    ) {
        if (pkg.appId == 0) return
        val conflict = existingInstalled.values.firstOrNull { it.appId == pkg.appId && it.id != pkg.id }
        if (conflict != null) {
            throw IllegalArgumentException(
                "appId 0x${pkg.appId.toString(16)} is already used by ${conflict.id}"
            )
        }
    }

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "miniapps").apply { if (!exists()) mkdirs() }

    private fun safeSlug(appId: String): String =
        appId.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "unknown" }

    fun radioKeyPrefix(radioKey: String): String {
        val clean = radioKey.trim().lowercase(Locale.US)
            .filter { it in '0'..'9' || it in 'a'..'z' || it == '_' || it == '-' }
            .take(12)
        return clean.ifEmpty { "local" }
    }

    private fun readInstalledMeta(rootDir: File): MutableMap<String, Pair<String, Long>> {
        val f = File(rootDir, META_FILE)
        val out = LinkedHashMap<String, Pair<String, Long>>()
        if (!f.exists()) return out
        runCatching {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val it = o.keys()
            while (it.hasNext()) {
                val id = it.next()
                val entry = o.optJSONObject(id) ?: continue
                val source = entry.optString("source", SOURCE_CATALOG)
                val installedAt = entry.optLong("installedAt", 0L)
                out[id] = source to installedAt
            }
        }
        return out
    }

    private fun writeInstalledMeta(rootDir: File, installed: Map<String, MiniAppPackage>) {
        val o = JSONObject()
        for ((id, pkg) in installed) {
            o.put(
                id,
                JSONObject()
                    .put("source", pkg.source)
                    .put("installedAt", pkg.installedAt)
            )
        }
        runCatching { File(rootDir, META_FILE).writeText(o.toString(), Charsets.UTF_8) }
    }

    private fun readUninstalledBuiltins(rootDir: File): MutableSet<String> {
        val f = File(rootDir, UNINSTALLED_BUILTINS_FILE)
        val out = LinkedHashSet<String>()
        if (!f.exists()) return out
        runCatching {
            val arr = JSONArray(f.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val id = arr.optString(i, "").trim()
                if (id.isNotEmpty()) out.add(id)
            }
        }
        return out
    }

    private fun writeUninstalledBuiltins(rootDir: File, ids: Set<String>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        runCatching { File(rootDir, UNINSTALLED_BUILTINS_FILE).writeText(arr.toString(), Charsets.UTF_8) }
    }

    private fun loadBuiltinCatalog(context: Context): List<MiniAppCatalogItem> {
        val raw = runCatching {
            context.applicationContext.assets.open(BUILTIN_INDEX_ASSET)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        }.getOrNull() ?: return emptyList()
        return parseCatalogJson(raw, origin = ORIGIN_BUILTIN, builtinDirPrefix = BUILTIN_DIR)
    }

    fun ensureLoaded(context: Context) {
        synchronized(lock) {
            if (loaded) return
            val appCtx = context.applicationContext
            val rootDir = dir(appCtx)

            inbox = RadioMiniAppInbox(rootDir)
            val builtins = loadBuiltinCatalog(appCtx)
            builtinCatalog = builtins

            val catFile = File(rootDir, "catalog.json")
            val remote = if (catFile.exists()) {
                runCatching { parseCatalogJson(catFile.readText(Charsets.UTF_8), origin = ORIGIN_REMOTE) }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            cachedRemoteCatalog = remote

            val mergedCatalog = mergeCatalogs(builtins, remote)
            val meta = readInstalledMeta(rootDir)
            val uninstalledBuiltins = readUninstalledBuiltins(rootDir)

            val installed = LinkedHashMap<String, MiniAppPackage>()
            rootDir.listFiles()
                ?.filter { it.name.startsWith("pkg_") && it.name.endsWith(".omapp") }
                ?.forEach { f ->
                    runCatching {
                        val rawText = f.readText(Charsets.UTF_8)
                        val decoded = decodeOmapp(rawText)
                        val m = meta[decoded.id]
                        installed[decoded.id] = decoded.copy(
                            source = m?.first ?: SOURCE_CATALOG,
                            installedAt = m?.second ?: f.lastModified()
                        )
                    }
                }

            // Auto-install bundled offline apps on first launch (unless user uninstalled them),
            // and silently update built-in catalog apps when bundled version is newer.
            var metaDirty = false
            for (item in builtins) {
                val assetPath = item.builtinAssetPath ?: continue
                val existing = installed[item.id]
                val shouldInstall = existing == null && item.id !in uninstalledBuiltins
                val shouldUpdate = existing != null &&
                    existing.source == SOURCE_CATALOG &&
                    (compareVersions(item.version, existing.version) > 0 ||
                        (compareVersions(item.version, existing.version) == 0 &&
                            existing.sizeBytes != item.sizeBytes))
                if (!shouldInstall && !shouldUpdate) continue

                runCatching {
                    val bytes = appCtx.assets.open(assetPath).use { it.readBytes() }
                    val pkg = verifyAndDecodeCatalogBytes(bytes, item, installed)
                    val preservedInstalledAt = existing?.installedAt?.takeIf { it > 0L } ?: pkg.installedAt
                    val finalPkg = pkg.copy(installedAt = preservedInstalledAt)
                    File(rootDir, "pkg_${finalPkg.id}.omapp").writeBytes(bytes)
                    installed[finalPkg.id] = finalPkg
                    metaDirty = true
                }
            }
            if (metaDirty) {
                writeInstalledMeta(rootDir, installed)
            }

            // Load persisted grants
            val grantsMap = LinkedHashMap<String, List<String>>()
            for (id in installed.keys) {
                val g = readGrantsFromDisk(rootDir, id)
                if (g.isNotEmpty()) grantsMap[id] = g
            }

            // Load persisted activities for active radio
            val activitiesMap = readActivitiesFromDisk(rootDir, activeRadioKey)

            _state.value = _state.value.copy(
                catalog = mergedCatalog,
                installed = installed,
                activities = activitiesMap,
                grants = grantsMap
            )
            loaded = true
        }
    }

    fun setActiveRadioKey(context: Context, radioKey: String) {
        ensureLoaded(context)
        val norm = miniAppRadioKey(radioKey).orEmpty()
        synchronized(lock) {
            if (activeRadioKey == norm) return
            val acts = readActivitiesFromDisk(dir(context), norm)
            val pending = if (norm.isEmpty()) emptyMap() else inbox!!.listAll(norm)
            activeRadioKey = norm
            _state.value = _state.value.copy(activities = acts, pending = pending)
        }
    }

    fun findInstalledByAppId(appId: Int): MiniAppPackage? {
        if (appId == 0) return null
        return _state.value.installed.values.firstOrNull { it.appId == appId }
    }

    fun findCatalogByAppId(appId: Int): MiniAppCatalogItem? {
        if (appId == 0) return null
        return _state.value.catalog.firstOrNull { it.appId == appId }
    }

    fun findCatalogById(id: String): MiniAppCatalogItem? =
        _state.value.catalog.firstOrNull { it.id == id }

    fun setPendingOpenActivity(appId: String, activityId: String?) {
        pendingOpenActivity = if (activityId.isNullOrBlank()) null else (appId to activityId)
    }

    fun consumePendingOpenActivity(appId: String): String? {
        val cur = pendingOpenActivity ?: return null
        if (cur.first != appId) return null
        pendingOpenActivity = null
        return cur.second
    }

    fun setPacketReplayHandler(handler: (suspend (MiniAppPackage, PendingMiniAppPacket) -> Boolean)?) {
        packetReplayHandler = handler
    }

    private fun fetchBytes(urlStr: String): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 12_000
            instanceFollowRedirects = true
        }
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.readBytes()
        } finally {
            conn.disconnect()
        }
    }

    suspend fun refreshCatalog(context: Context): Result<Int> {
        ensureLoaded(context)
        _state.value = _state.value.copy(loadingCatalog = true, catalogError = null)
        return withContext(Dispatchers.IO) {
            runCatching {
                val bytes = runCatching { fetchBytes("$DEFAULT_BASE_URL/catalog.json") }
                    .getOrElse { fetchBytes("$FALLBACK_BASE_URL/catalog.json") }
                val raw = String(bytes, Charsets.UTF_8)
                val parsed = parseCatalogJson(raw, origin = ORIGIN_REMOTE)
                require(parsed.isNotEmpty()) { "invalid catalog.json schema" }
                File(dir(context), "catalog.json").writeText(raw, Charsets.UTF_8)
                cachedRemoteCatalog = parsed
                val merged = mergeCatalogs(builtinCatalog, parsed)
                _state.value = _state.value.copy(
                    catalog = merged,
                    loadingCatalog = false,
                    catalogError = null
                )
                merged.size
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    loadingCatalog = false,
                    catalogError = err.message ?: "offline"
                )
            }
        }
    }

    suspend fun installFromCatalog(context: Context, item: MiniAppCatalogItem): Result<MiniAppPackage> {
        ensureLoaded(context)
        return withContext(Dispatchers.IO) {
            runCatching {
                val appCtx = context.applicationContext
                val bytes = if (item.origin == ORIGIN_BUILTIN && !item.builtinAssetPath.isNullOrBlank()) {
                    appCtx.assets.open(item.builtinAssetPath).use { it.readBytes() }
                } else {
                    require(isValidOmappFilename(item.file)) { "invalid remote catalog entry" }
                    require(isValidSha256Hex(item.sha256)) { "missing or invalid SHA-256 digest in catalog entry" }
                    runCatching { fetchBytes("$DEFAULT_BASE_URL/${item.file}") }
                        .getOrElse { fetchBytes("$FALLBACK_BASE_URL/${item.file}") }
                }
                val pkg = verifyAndDecodeCatalogBytes(bytes, item, _state.value.installed)
                persistInstalledPackage(appCtx, pkg, bytes)
                // Installation has already succeeded. An unavailable or failed replay is a
                // separate state; the inbox remains available for an explicit retry.
                requestRetry(installed = true)
                pkg
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    fun installSideload(context: Context, raw: String): Result<MiniAppPackage> {
        ensureLoaded(context)
        return runCatching {
            val appCtx = context.applicationContext
            val pkg = validateSideloadPackage(raw, _state.value.installed)
            persistInstalledPackage(appCtx, pkg, raw.toByteArray(Charsets.UTF_8))
            requestRetry(installed = true)
            pkg
        }
    }

    /**
     * Installs [pkg] and immediately replays any buffered pending packets for `pkg.appId`.
     * Returns the list of replayed pending packets.
     */
    suspend fun installAndReplay(
        context: Context,
        pkg: MiniAppPackage,
        rawJson: String? = null,
        source: String = pkg.source,
        replayHandler: (suspend (MiniAppPackage, PendingMiniAppPacket) -> Boolean)? = null
    ): List<PendingMiniAppPacket> {
        ensureLoaded(context)
        val appCtx = context.applicationContext
        checkAppIdCollision(pkg, _state.value.installed)
        val bytes = rawJson?.toByteArray(Charsets.UTF_8)
        val finalPkg = pkg.copy(
            source = source,
            sizeBytes = bytes?.size ?: pkg.sizeBytes,
            installedAt = System.currentTimeMillis()
        )
        if (bytes != null) {
            persistInstalledPackage(appCtx, finalPkg, bytes)
        } else {
            synchronized(lock) {
                val updated = _state.value.installed + (finalPkg.id to finalPkg)
                writeInstalledMeta(dir(appCtx), updated)
                _state.value = _state.value.copy(installed = updated)
            }
        }
        return replayPendingInternal(finalPkg, replayHandler ?: packetReplayHandler)
    }

    private fun persistInstalledPackage(context: Context, pkg: MiniAppPackage, rawBytes: ByteArray) {
        synchronized(lock) {
            val rootDir = dir(context)
            File(rootDir, "pkg_${pkg.id}.omapp").writeBytes(rawBytes)
            val uninstalled = readUninstalledBuiltins(rootDir)
            if (uninstalled.remove(pkg.id)) {
                writeUninstalledBuiltins(rootDir, uninstalled)
            }
            val updated = _state.value.installed + (pkg.id to pkg)
            writeInstalledMeta(rootDir, updated)
            _state.value = _state.value.copy(installed = updated)
        }
    }

    private suspend fun replayPendingInternal(
        pkg: MiniAppPackage,
        handler: (suspend (MiniAppPackage, PendingMiniAppPacket) -> Boolean)?
    ): List<PendingMiniAppPacket> {
        if (pkg.appId == 0 || handler == null) return emptyList()
        val key = miniAppRadioKey(activeRadioKey) ?: return emptyList()
        val store = synchronized(lock) { inbox } ?: return emptyList()
        return try {
            store.replay(key, pkg.appId, { activeRadioKey }) { pkt -> handler(pkg, pkt) }
        } finally {
            synchronized(lock) {
                if (activeRadioKey == key) _state.value = _state.value.copy(pending = store.listAll(key))
            }
        }
    }

    suspend fun retryPending(context: Context, pkg: MiniAppPackage): List<PendingMiniAppPacket> =
        withContext(Dispatchers.IO) { ensureLoaded(context); replayPendingInternal(pkg, packetReplayHandler) }

    internal suspend fun retryPendingForRadio(
        context: Context,
        radioKey: String,
        pkg: MiniAppPackage,
        isRadioReady: () -> Boolean = { true }
    ): List<PendingMiniAppPacket> = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val handler = packetReplayHandler ?: return@withContext emptyList()
        val key = miniAppRadioKey(radioKey) ?: return@withContext emptyList()
        if (pkg.appId == 0) return@withContext emptyList()
        val store = synchronized(lock) { inbox } ?: return@withContext emptyList()
        try {
            store.replay(key, pkg.appId, { if (isRadioReady()) key else null }) { pkt -> handler(pkg, pkt) }
        } finally {
            synchronized(lock) {
                if (activeRadioKey == key) _state.value = _state.value.copy(pending = store.listAll(key))
            }
        }
    }

    internal fun pendingForRadio(context: Context, radioKey: String): Map<Int, List<PendingMiniAppPacket>> {
        ensureLoaded(context)
        val key = miniAppRadioKey(radioKey) ?: return emptyMap()
        val store = synchronized(lock) { inbox } ?: return emptyMap()
        return store.listAll(key)
    }

    internal fun pendingPacketsForRadio(context: Context, radioKey: String, appId: Int): List<PendingMiniAppPacket> {
        ensureLoaded(context)
        val key = miniAppRadioKey(radioKey) ?: return emptyList()
        if (appId !in 1..65535) return emptyList()
        val store = synchronized(lock) { inbox } ?: return emptyList()
        return store.list(key, appId)
    }

    internal fun hasPendingForRadio(context: Context, radioKey: String, appId: Int): Boolean =
        pendingPacketsForRadio(context, radioKey, appId).isNotEmpty()

    fun uninstall(context: Context, id: String) {
        ensureLoaded(context)
        synchronized(lock) {
            val rootDir = dir(context)
            val slug = safeSlug(id)
            File(rootDir, "pkg_$id.omapp").delete()
            File(rootDir, "kv_$id.json").delete()
            File(rootDir, "kv_$slug.json").delete()
            // Remove all radio-namespaced KV files for this app.
            rootDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("kv_") && f.name.endsWith("_$slug.json")) {
                    f.delete()
                }
            }
            File(rootDir, "grants_$id.json").delete()
            File(rootDir, "grants_$slug.json").delete()

            // Remove persisted activities for this app across all radio activity files.
            rootDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("activities_") && f.name.endsWith(".json")) {
                    runCatching {
                        val o = JSONObject(f.readText(Charsets.UTF_8))
                        if (o.has(id)) {
                            o.remove(id)
                            f.writeText(o.toString(), Charsets.UTF_8)
                        }
                    }
                }
            }

            // Record built-in uninstall so offline auto-seed does not re-install it on next launch.
            if (builtinCatalog.any { it.id == id }) {
                val uninstalled = readUninstalledBuiltins(rootDir)
                if (uninstalled.add(id)) {
                    writeUninstalledBuiltins(rootDir, uninstalled)
                }
            }

            val updatedInstalled = _state.value.installed - id
            writeInstalledMeta(rootDir, updatedInstalled)
            _state.value = _state.value.copy(
                installed = updatedInstalled,
                activities = _state.value.activities - id,
                grants = _state.value.grants - id
            )
        }
    }

    // ---- Scoped per-(radioKey, appId) KV storage with permission & 1 MiB quota enforcement ----

    // Existing installs used only six bytes for KV and activities. Migrate an old file only
    // when the already-known radio databases identify its owner unambiguously.
    private fun radioFile(dir: File, radioKey: String, name: (String) -> String, global: File? = null): File {
        val prefix = radioKeyPrefix(radioKey)
        val key = miniAppRadioKey(radioKey) ?: return File(dir, name(prefix))
        val full = File(dir, name(key))
        if (full.exists()) return full
        val short = File(dir, name(prefix))
        if (!short.exists() && global?.exists() != true) return full
        val known = File(dir.parentFile, "radios").listFiles().orEmpty()
            .filter { it.extension == "db" }.mapNotNull { miniAppRadioKey(it.nameWithoutExtension) }.toSet()
        val previous = when {
            short.exists() && known.filter { it.startsWith(prefix) }.toSet() == setOf(key) -> short
            !short.exists() && global?.exists() == true && known == setOf(key) -> global
            else -> null
        }
        if (previous != null && !previous.renameTo(full)) throw java.io.IOException("Could not migrate mini-app state")
        return full
    }

    private fun kvFileInDir(rootDir: File, radioKey: String, appId: String): File =
        radioFile(rootDir, radioKey, { "kv_${it}_${safeSlug(appId)}.json" }, legacyKvFileInDir(rootDir, appId))

    private fun legacyKvFileInDir(rootDir: File, appId: String): File =
        File(rootDir, "kv_${safeSlug(appId)}.json")

    private fun checkStoragePermission(appId: String, permissions: Collection<String>?) {
        val effective = permissions ?: _state.value.installed[appId]?.permissions ?: return
        if ("storage" !in effective) {
            throw SecurityException("permission denied: storage")
        }
    }

    private fun loadKvObjectInDir(rootDir: File, radioKey: String, appId: String): JSONObject {
        val scoped = kvFileInDir(rootDir, radioKey, appId)
        val source = when {
            scoped.exists() -> scoped
            miniAppRadioKey(radioKey) == null && legacyKvFileInDir(rootDir, appId).exists() -> legacyKvFileInDir(rootDir, appId)
            else -> return JSONObject()
        }
        return JSONObject(source.readText(Charsets.UTF_8))
    }

    private fun writeKvObjectInDir(rootDir: File, radioKey: String, appId: String, obj: JSONObject) {
        val encoded = obj.toString().toByteArray(Charsets.UTF_8)
        if (encoded.size > MAX_APP_KV_BYTES) {
            throw IllegalStateException("mini-app storage quota exceeded (1 MiB)")
        }
        if (!rootDir.exists()) rootDir.mkdirs()
        atomicMiniAppWrite(kvFileInDir(rootDir, radioKey, appId), encoded)
    }

    internal fun applyWorkerStorage(context: Context, pkg: MiniAppPackage, key: String, output: MiniAppWorkerOutput) {
        if (output.storageSet.isEmpty() && output.storageDelete.isEmpty()) return
        checkStoragePermission(pkg.id, pkg.permissions)
        synchronized(lock) {
            val rootDir = dir(context)
            val state = loadKvObjectInDir(rootDir, key, pkg.id)
            output.storageSet.forEach { (k, v) -> state.put(k, v) }
            output.storageDelete.forEach { state.remove(it) }
            writeKvObjectInDir(rootDir, key, pkg.id, state)
        }
    }

    fun kvGetInDir(
        rootDir: File,
        radioKey: String,
        appId: String,
        key: String,
        permissions: Collection<String>? = null
    ): String? {
        checkStoragePermission(appId, permissions)
        synchronized(lock) {
            val o = loadKvObjectInDir(rootDir, radioKey, appId)
            return if (o.has(key) && !o.isNull(key)) o.optString(key) else null
        }
    }

    fun kvSetInDir(
        rootDir: File,
        radioKey: String,
        appId: String,
        key: String,
        value: String,
        permissions: Collection<String>? = null
    ) {
        checkStoragePermission(appId, permissions)
        synchronized(lock) {
            val o = loadKvObjectInDir(rootDir, radioKey, appId)
            o.put(key, value)
            writeKvObjectInDir(rootDir, radioKey, appId, o)
        }
    }

    fun kvDeleteInDir(
        rootDir: File,
        radioKey: String,
        appId: String,
        key: String,
        permissions: Collection<String>? = null
    ) {
        checkStoragePermission(appId, permissions)
        synchronized(lock) {
            val scoped = kvFileInDir(rootDir, radioKey, appId)
            val legacy = legacyKvFileInDir(rootDir, appId)
            if (!scoped.exists() && !legacy.exists()) return
            val o = loadKvObjectInDir(rootDir, radioKey, appId)
            if (!o.has(key)) return
            o.remove(key)
            writeKvObjectInDir(rootDir, radioKey, appId, o)
        }
    }

    fun kvListInDir(
        rootDir: File,
        radioKey: String,
        appId: String,
        permissions: Collection<String>? = null
    ): List<String> {
        checkStoragePermission(appId, permissions)
        synchronized(lock) {
            val o = loadKvObjectInDir(rootDir, radioKey, appId)
            return buildList {
                val it = o.keys()
                while (it.hasNext()) add(it.next())
            }
        }
    }

    fun kvReadAllParsedInDir(
        rootDir: File,
        radioKey: String,
        appId: String,
        permissions: Collection<String>? = null
    ): JSONObject {
        checkStoragePermission(appId, permissions)
        synchronized(lock) {
            val rawMap = loadKvObjectInDir(rootDir, radioKey, appId)
            val parsed = JSONObject()
            val it = rawMap.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = rawMap.opt(k)
                if (v is String) {
                    val decoded = runCatching { JSONTokener(v).nextValue() }.getOrElse { v }
                    parsed.put(k, decoded)
                } else {
                    parsed.put(k, v)
                }
            }
            return parsed
        }
    }

    fun kvGet(
        context: Context,
        appId: String,
        key: String,
        radioKey: String = "",
        permissions: Collection<String>? = null
    ): String? = kvGetInDir(dir(context), radioKey.ifBlank { activeRadioKey }, appId, key, permissions)

    fun kvSet(
        context: Context,
        appId: String,
        key: String,
        value: String,
        radioKey: String = "",
        permissions: Collection<String>? = null
    ) = kvSetInDir(dir(context), radioKey.ifBlank { activeRadioKey }, appId, key, value, permissions)

    fun kvDelete(
        context: Context,
        appId: String,
        key: String,
        radioKey: String = "",
        permissions: Collection<String>? = null
    ) = kvDeleteInDir(dir(context), radioKey.ifBlank { activeRadioKey }, appId, key, permissions)

    fun kvList(
        context: Context,
        appId: String,
        radioKey: String = "",
        permissions: Collection<String>? = null
    ): List<String> = kvListInDir(dir(context), radioKey.ifBlank { activeRadioKey }, appId, permissions)

    fun kvReadAllParsed(
        context: Context,
        appId: String,
        radioKey: String = "",
        permissions: Collection<String>? = null
    ): JSONObject = kvReadAllParsedInDir(dir(context), radioKey.ifBlank { activeRadioKey }, appId, permissions)

    // ---- Peer Grants ----

    private fun grantsFile(rootDir: File, appId: String): File = File(rootDir, "grants_${safeSlug(appId)}.json")

    private fun readGrantsFromDisk(rootDir: File, appId: String): List<String> {
        val f = grantsFile(rootDir, appId)
        val fallback = File(rootDir, "grants_$appId.json")
        val target = if (f.exists()) f else if (fallback.exists()) fallback else return emptyList()
        return runCatching {
            val arr = JSONArray(target.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val p = arr.optString(i).trim().lowercase(Locale.US)
                    if (p.length >= 12) add(p.take(12))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun grantedPeers(context: Context, appId: String): List<String> {
        synchronized(lock) {
            return readGrantsFromDisk(dir(context), appId)
        }
    }

    fun hasPeerGrant(context: Context, appId: String, peerPrefix: String): Boolean {
        val clean = peerPrefix.trim().lowercase(Locale.US).take(12)
        if (clean.length < 12) return false
        val cached = _state.value.grants[appId]
        if (cached != null && clean in cached) return true
        return clean in grantedPeers(context, appId)
    }

    fun hasPeerGrant(appId: String, peerPrefix: String): Boolean {
        val clean = peerPrefix.trim().lowercase(Locale.US).take(12)
        if (clean.length < 12) return false
        val list = _state.value.grants[appId] ?: return false
        return clean in list
    }

    fun grantPeer(context: Context, appId: String, keyPrefix: String) {
        val clean = keyPrefix.trim().lowercase(Locale.US).take(12)
        if (clean.length < 12) return
        synchronized(lock) {
            val rootDir = dir(context)
            val cur = readGrantsFromDisk(rootDir, appId).toMutableSet()
            if (cur.add(clean)) {
                val arr = JSONArray()
                cur.forEach { arr.put(it) }
                grantsFile(rootDir, appId).writeText(arr.toString(), Charsets.UTF_8)
            }
            val list = cur.toList()
            _state.value = _state.value.copy(grants = _state.value.grants + (appId to list))
        }
    }

    /** In-memory peer grant helper (used by unit tests without Android Context). */
    internal fun grantPeerInMemory(appId: String, keyPrefix: String) {
        val clean = keyPrefix.trim().lowercase(Locale.US).take(12)
        if (clean.length < 12) return
        synchronized(lock) {
            val prev = _state.value.grants[appId].orEmpty()
            if (clean !in prev) {
                _state.value = _state.value.copy(grants = _state.value.grants + (appId to (prev + clean)))
            }
        }
    }

    // ---- Activities (hub "Needs your action" & tab badge) ----

    private fun activitiesFile(rootDir: File, radioKey: String): File =
        radioFile(rootDir, radioKey, { "activities_${it}.json" })

    fun parseActivitiesJson(raw: String): List<MiniAppActivity> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return parseActivitiesJsonArray(arr)
    }

    fun parseActivitiesJsonArray(arr: JSONArray): List<MiniAppActivity> {
        val now = System.currentTimeMillis()
        val limit = minOf(arr.length(), 64)
        val out = ArrayList<MiniAppActivity>(limit)
        for (i in 0 until limit) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").take(64)
            if (id.isEmpty()) continue
            val badgeObj = o.optJSONObject("badge")
            val badge = if (badgeObj != null) {
                val text = badgeObj.optString("text", "").take(32)
                if (text.isNotEmpty()) {
                    MiniAppActivityBadge(text = text, tone = badgeObj.optString("tone", "neutral"))
                } else null
            } else null
            val peerPrefix = if (o.has("peerKeyPrefix") && !o.isNull("peerKeyPrefix")) {
                o.optString("peerKeyPrefix", "").trim().lowercase(Locale.US).take(12).ifEmpty { null }
            } else null
            val updatedAt = o.optLong("updatedAt", now).takeIf { it > 0L } ?: now
            out.add(
                MiniAppActivity(
                    id = id,
                    peerKeyPrefix = peerPrefix,
                    title = o.optString("title", "").take(80),
                    subtitle = o.optString("subtitle", "").take(120),
                    badge = badge,
                    needsAttention = o.optBoolean("needsAttention", false),
                    updatedAt = updatedAt
                )
            )
        }
        return out
    }

    private fun activitiesToJsonArray(list: List<MiniAppActivity>): JSONArray {
        val arr = JSONArray()
        for (a in list.take(64)) {
            val o = JSONObject()
                .put("id", a.id.take(64))
                .put("title", a.title.take(80))
                .put("subtitle", a.subtitle.take(120))
                .put("needsAttention", a.needsAttention)
                .put("updatedAt", a.updatedAt)
            a.peerKeyPrefix?.let { o.put("peerKeyPrefix", it) }
            a.badge?.let { b ->
                o.put("badge", JSONObject().put("text", b.text).put("tone", b.tone))
            }
            arr.put(o)
        }
        return arr
    }

    private fun readActivitiesFromDisk(rootDir: File, radioKey: String): Map<String, List<MiniAppActivity>> {
        val f = activitiesFile(rootDir, radioKey)
        if (!f.exists()) return emptyMap()
        val out = LinkedHashMap<String, List<MiniAppActivity>>()
        runCatching {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val it = o.keys()
            while (it.hasNext()) {
                val appId = it.next()
                val arr = o.optJSONArray(appId) ?: continue
                out[appId] = parseActivitiesJsonArray(arr)
            }
        }
        return out
    }

    fun setActivities(
        context: Context,
        appId: String,
        list: List<MiniAppActivity>,
        radioKey: String = ""
    ) {
        val rk = radioKey.ifBlank { activeRadioKey }
        val now = System.currentTimeMillis()
        val clean = list.take(64).map { a ->
            a.copy(
                id = a.id.take(64),
                title = a.title.take(80),
                subtitle = a.subtitle.take(120),
                updatedAt = if (a.updatedAt > 0L) a.updatedAt else now
            )
        }
        synchronized(lock) {
            val rootDir = dir(context)
            val file = activitiesFile(rootDir, rk)
            val root = if (file.exists()) {
                JSONObject(file.readText(Charsets.UTF_8))
            } else {
                JSONObject()
            }
            root.put(appId, activitiesToJsonArray(clean))
            atomicMiniAppWrite(file, root.toString().toByteArray(Charsets.UTF_8))

            if (rk == activeRadioKey) {
                _state.value = _state.value.copy(
                    activities = _state.value.activities + (appId to clean)
                )
            }
        }
    }

    // ---- Pending packet inbox for uninstalled/unknown appIds (max 32 per appId) ----

    fun bufferPendingPacket(context: Context, packet: PendingMiniAppPacket): Boolean {
        ensureLoaded(context)
        synchronized(lock) {
            val store = checkNotNull(inbox)
            val displaced = store.enqueue(packet)
            if (activeRadioKey == packet.radioKey) {
                _state.value = _state.value.copy(pending = _state.value.pending +
                    (packet.appId to store.list(packet.radioKey, packet.appId)))
            }
            return displaced
        }
    }

    fun pendingPackets(appId: Int): List<PendingMiniAppPacket> =
        _state.value.pending[appId].orEmpty()

    internal fun resetForTest() {
        synchronized(lock) {
            loaded = false
            inbox = null
            activeRadioKey = "local"
            builtinCatalog = emptyList()
            cachedRemoteCatalog = emptyList()
            pendingOpenActivity = null
            packetReplayHandler = null
            _state.value = MiniAppsState()
            _retrySignal.value = ReplaySignal()
        }
    }
}

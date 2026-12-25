package dev.cm4ker.meshnet.app.session

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.RequiresApi
import dev.cm4ker.meshnet.app.BuildConfig
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.sign

data class AppStopRecord(
    val atMs: Long,
    val what: String,
    val reason: String,
    val detail: String? = null
)

data class DiagnosticReportParts(
    val app: String,
    val agent: String,
    /** Minutes ahead of UTC (e.g. +180 for UTC+3). */
    val zoneMin: Int,
    val radio: List<String>,
    val now: String? = null,
    val stops: List<String> = emptyList(),
    val log: List<LogEntry> = emptyList()
)

enum class ReportErrorCode {
    BAD_REQUEST,
    ORIGIN,
    TOO_MANY,
    OFF,
    GITHUB,
    NETWORK
}

class ReportException(val code: ReportErrorCode) :
    Exception("report: ${code.name.lowercase(Locale.US)}")

data class ReportResult(
    val url: String,
    val number: Int
)

/**
 * 1-to-1 port of `apps/web/src/lib/report.ts` and `AppExits.java`:
 * Builds a redacted plain-text diagnostic bundle (app version, Android SDK, radio hardware/air
 * parameters without private identity/keys/location/PIN/messages, recent `ApplicationExitInfo`
 * crash stops on API 30+, and redacted logs) and posts anonymous reports to `preview.ommesh.ru`.
 */
object DiagnosticReport {
    const val REPORT_URL = "https://preview.ommesh.ru/v1/report"
    private const val TIMEOUT_MS = 30_000
    private const val MAX_STOPS = 5

    private val REFUSED_CMD_REGEX = Regex("asked this radio to run \".*\"; not run$", setOf(RegexOption.DOT_MATCHES_ALL))
    private val SENSITIVE_CLI_REGEX = Regex(
        """(?i)\b(password|guest\.password|ro\.password|prv\.key|wifi\.pass|wifi\.pwd|bridge\.secret|pin)\s+\S+"""
    )

    fun appLine(
        version: String = BuildConfig.VERSION_NAME,
        lang: String = OmmeshI18n.currentLang,
        forPlay: Boolean = BuildConfig.FOR_PLAY,
        installerPkg: String? = null
    ): String {
        val platform = if (forPlay || installerPkg == UpdateChecker.PLAY_STORE_PACKAGE) {
            "android (play)"
        } else {
            "android"
        }
        return "Ommesh $version · $platform · $lang"
    }

    fun agentLine(): String {
        val release = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() } ?: "?"
        val sdk = Build.VERSION.SDK_INT
        val mfr = Build.MANUFACTURER?.takeIf { it.isNotBlank() }.orEmpty()
        val model = Build.MODEL?.takeIf { it.isNotBlank() }.orEmpty()
        val device = listOf(mfr, model).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "Android" }
        return "Android $release (API $sdk; $device)"
    }

    fun mcrsBoardName(board: Int): String? = when (board and 0xFF) {
        1 -> "heltec-v4"
        2 -> "heltec-v3"
        3 -> "xiao-c6"
        4 -> "t-echo"
        5 -> "promicro"
        6 -> "heltec-paper"
        7 -> "heltec-t114"
        8 -> "t3s3"
        9 -> "heltec-t096"
        10 -> "heltec-mesh-pocket"
        else -> null
    }

    fun mcrsRoleName(role: Int): String? = when (role and 0xFF) {
        1 -> "repeater"
        2 -> "companion"
        else -> null
    }

    /**
     * Port of `radioLines` in `apps/web/src/lib/report.ts`:
     * Describes radio link, firmware, MCRS capabilities, capacity, and LoRa air parameters
     * while NEVER including radio name, public key, coordinates, PIN, messages, or channel keys.
     */
    fun radioLines(
        snapshot: SessionSnapshot,
        transportKind: String? = null,
        sharedWithAnotherApp: Boolean = false
    ): List<String> {
        val lines = ArrayList<String>()
        val statusStr = snapshot.status.name.lowercase(Locale.US)
        val linkStr = transportKind?.takeIf { it.isNotBlank() } ?: "none"
        val sharedNote = if (sharedWithAnotherApp) ", another app is on the radio too" else ""
        lines.add("link: $linkStr, $statusStr$sharedNote")

        val device = snapshot.deviceInfo
        if (device != null) {
            lines.add("firmware: ${device.firmwareVersion} (${device.buildDate}), protocol ${device.firmwareVerCode}, ${device.manufacturer}")
            val mcrs = snapshot.mcrs
            if (mcrs != null) {
                val target = listOfNotNull(mcrsBoardName(mcrs.board), mcrsRoleName(mcrs.role)).joinToString("/")
                val build = if (mcrs.counter > 0L) "#${mcrs.counter}" else "local"
                val targetPart = if (target.isNotEmpty()) ", $target" else ""
                val protoName = if (mcrs.version >= 4) "MCEP" else "MCRS"
                val detail = if (mcrs.version >= 4) "${mcrs.features.size} features" else "caps 0x${mcrs.caps.toString(16)}"
                lines.add("ommesh-fw: ${mcrs.productVersion} ($build), $protoName v${mcrs.version}$targetPart, $detail")
            }
            val repeat = when (device.repeatEnabled) {
                null -> "unknown"
                true -> "yes"
                false -> "no"
            }
            val hash = device.pathHashMode?.let { "${it + 1} byte(s)" } ?: "unknown"
            lines.add("passes others' packets on: $repeat; route hash: $hash")
            lines.add("contacts: ${snapshot.contacts.size} of ${device.maxContacts}; channels: ${snapshot.channels.size} of ${device.maxChannels}")
        }

        val self = snapshot.selfInfo
        if (self != null) {
            val freqMhz = String.format(Locale.US, "%.3f", self.frequencyKhz / 1000.0)
            val bwKhz = formatTrimmedNumber(self.bandwidthHz / 1000.0)
            lines.add("air: $freqMhz MHz, $bwKhz kHz, SF${self.spreadingFactor}, CR 4/${self.codingRate}, ${self.txPower} of ${self.maxTxPower} dBm")
        }

        if (snapshot.floodRegionLoaded) {
            lines.add("region: ${if (snapshot.floodRegion.isNullOrBlank()) "none" else "set"}")
        }
        return lines
    }

    /** Strips private commands/secrets from a log line (`redact` in `apps/web/src/lib/report.ts`). */
    fun redact(text: String): String {
        val step1 = REFUSED_CMD_REGEX.replace(text, "asked this radio to run a command; not run")
        return SENSITIVE_CLI_REGEX.replace(step1) { mr -> "${mr.groupValues[1]} ***" }
    }

    /** Formats [parts] into the exact plain-text report format expected by `preview.ommesh.ru/v1/report`. */
    fun formatReportText(
        parts: DiagnosticReportParts,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val signChar = if (parts.zoneMin >= 0) "+" else "-"
        val absMin = abs(parts.zoneMin)
        val hours = absMin / 60
        val mins = absMin % 60
        val zone = if (mins != 0) {
            String.format(Locale.US, "UTC%s%d:%02d", signChar, hours, mins)
        } else {
            "UTC$signChar$hours"
        }

        val out = ArrayList<String>()
        out.add("app: ${parts.app}")
        out.add("agent: ${parts.agent}")
        out.add("times: $zone")
        out.add("")
        out.add("radio:")
        for (line in parts.radio) out.add("  $line")
        if (!parts.now.isNullOrBlank()) {
            out.add("  now: ${parts.now}")
        }
        if (parts.stops.isNotEmpty()) {
            out.add("")
            out.add("app stopped:")
            for (stop in parts.stops) out.add("  $stop")
        }
        out.add("")
        out.add("log:")
        for (entry in parts.log) {
            out.add("${formatStamp(entry.timestampMs, timeZone)} ${redact(entry.line)}")
        }
        return out.joinToString("\n")
    }

    /**
     * Reads recent Android process exit reasons (`ApplicationExitInfo` on API 30+,
     * matching `apps/mobile/android/app/src/main/java/dev/cm4ker/meshnet/AppExits.java`).
     */
    fun recentStops(context: Context, limit: Int = MAX_STOPS): List<AppStopRecord> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return recentStopsApi30(context, limit)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun recentStopsApi30(context: Context, limit: Int): List<AppStopRecord> {
        val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        val pkg = context.packageName
        val exits = runCatching {
            am.getHistoricalProcessExitReasons(pkg, 0, limit * 3)
        }.getOrElse { emptyList() }

        val out = ArrayList<AppStopRecord>()
        for (exit in exits) {
            if (exit.processName != pkg) continue
            out.add(
                AppStopRecord(
                    atMs = exit.timestamp,
                    what = "app",
                    reason = exitReasonLabel(exit.reason),
                    detail = exitDetail(exit)
                )
            )
        }
        return out.sortedByDescending { it.atMs }.take(limit)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun exitReasonLabel(code: Int): String = when (code) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
        ApplicationExitInfo.REASON_SIGNALED -> "killed"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "killed for memory"
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed"
        ApplicationExitInfo.REASON_ANR -> "stopped responding"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "stopped for using too much"
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED -> "stopped by you"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"
        ApplicationExitInfo.REASON_OTHER -> "stopped by the system"
        else -> "stopped ($code)"
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitDetail(exit: ApplicationExitInfo): String {
        val importance = exit.importance
        val where = when {
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "on screen"
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "linked in the background"
            else -> "in the background"
        }
        val desc = exit.description?.trim().orEmpty()
        return if (desc.isEmpty()) where else "$where; $desc"
    }

    fun formatStopLine(stop: AppStopRecord, timeZone: TimeZone = TimeZone.getDefault()): String {
        val detailSuffix = if (!stop.detail.isNullOrBlank()) " (${stop.detail})" else ""
        return "${formatStamp(stop.atMs, timeZone)} ${stop.what}: ${stop.reason}$detailSuffix"
    }

    /** Builds the complete redacted diagnostic text bundle for the current session state. */
    fun buildReport(
        context: Context,
        snapshot: SessionSnapshot,
        logs: List<LogEntry>,
        transportKind: String? = null,
        nowInfo: String? = null,
        sharedWithAnotherApp: Boolean = false
    ): String {
        val tz = TimeZone.getDefault()
        val nowMs = System.currentTimeMillis()
        val zoneMin = tz.getOffset(nowMs) / 60_000
        val stops = recentStops(context, MAX_STOPS).map { formatStopLine(it, tz) }
        val installerPkg = UpdateChecker.installerPackage(context)
        return formatReportText(
            parts = DiagnosticReportParts(
                app = appLine(installerPkg = installerPkg),
                agent = agentLine(),
                zoneMin = zoneMin,
                radio = radioLines(snapshot, transportKind, sharedWithAnotherApp),
                now = nowInfo,
                stops = stops,
                log = logs
            ),
            timeZone = tz
        )
    }

    /**
     * Posts an anonymous bug report to `POST https://preview.ommesh.ru/v1/report`
     * with zero cookies and no referrer (`sendReport` in `apps/web/src/lib/report.ts`).
     */
    suspend fun sendReport(
        description: String,
        report: String,
        app: String = appLine()
    ): Result<ReportResult> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("description", description)
            .put("report", report)
            .put("app", app)
            .toString()
            .toByteArray(Charsets.UTF_8)

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(REPORT_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val rawBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val body = runCatching { JSONObject(rawBody) }.getOrNull()

            if (code in 200..299 && body != null) {
                val url = body.optString("url", "")
                val number = body.optInt("number", -1)
                if (url.isNotEmpty() && number >= 0) {
                    return@withContext Result.success(ReportResult(url = url, number = number))
                }
            }
            val errCode = when (body?.optString("error", "")) {
                "bad-request" -> ReportErrorCode.BAD_REQUEST
                "origin" -> ReportErrorCode.ORIGIN
                "too-many" -> ReportErrorCode.TOO_MANY
                "off" -> ReportErrorCode.OFF
                else -> ReportErrorCode.GITHUB
            }
            Result.failure(ReportException(errCode))
        } catch (_: Throwable) {
            Result.failure(ReportException(ReportErrorCode.NETWORK))
        } finally {
            conn?.disconnect()
        }
    }

    internal fun formatStamp(atMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        sdf.timeZone = timeZone
        return sdf.format(Date(atMs))
    }

    private fun formatTrimmedNumber(value: Double): String {
        val formatted = String.format(Locale.US, "%.3f", value)
        return formatted.trimEnd('0').trimEnd('.')
    }
}

/* ---------- GitHub Release APK Update Checker (`newBuild.ts`, `version.ts`, `news.ts`) ---------- */

data class ReleaseNewsThing(
    val title: String,
    val text: String
)

data class ReleaseNewsItem(
    val kind: String,
    val show: String? = null,
    val things: Map<String, ReleaseNewsThing> = emptyMap(),
    val fixes: Map<String, String> = emptyMap()
)

data class ReleaseInfo(
    val version: String,
    val date: String,
    val items: List<ReleaseNewsItem>
)

data class NewBuildState(
    val latest: String? = null,
    val news: ReleaseInfo? = null,
    val checkedAtMs: Long = 0L,
    val checking: Boolean = false,
    val hiddenUntilMs: Long = 0L
)

/**
 * 1-to-1 port of `apps/web/src/lib/newBuild.ts`, `version.ts`, and `news.ts`:
 * Checks GitHub releases for `cm4ker/ommesh` with a 6-hour cache window and 24-hour strip dismiss.
 */
object UpdateChecker {
    const val RELEASES_BASE = "https://github.com/cm4ker/ommesh/releases"
    const val PLAY_STORE_PACKAGE = "com.android.vending"
    const val CHECK_PERIOD_MS = 6L * 60L * 60_000L
    const val HIDE_STRIP_MS = 24L * 60L * 60_000L
    private const val TIMEOUT_MS = 15_000

    private const val KEY_HIDDEN_UNTIL = "new_build_hidden_until"
    private const val KEY_CACHED_AT = "new_build_cached_at"
    private const val KEY_CACHED_VERSION = "new_build_cached_version"
    private const val KEY_CACHED_NEWS_JSON = "new_build_cached_news_json"

    private val FEED_VERSION_REGEX = Regex("""\d+\.\d+\.\d+(?:-[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?""")
    private val SEMVER_CORE_REGEX = Regex("^\\d+\\.\\d+\\.\\d+$")
    private val ISO_DATE_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val DIGITS_ONLY_REGEX = Regex("^\\d+$")

    private val _state = MutableStateFlow(NewBuildState())
    val state: StateFlow<NewBuildState> = _state.asStateFlow()

    /** Installer package name reported by Android, or `null` if unavailable. */
    fun installerPackage(context: Context): String? = runCatching {
        val pm = context.packageManager
        val pkg = context.packageName
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val info = pm.getInstallSourceInfo(pkg)
            info.installingPackageName ?: info.initiatingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(pkg)
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * Whether this build checks GitHub Releases for newer APKs (`looksForBuilds` in `newBuild.ts`).
     * Google Play builds update solely through the store: they use Play App Signing (so GitHub APKs
     * fail to install over them) and linking to sideloaded APKs violates Play policy.
     */
    fun looksForBuilds(
        forPlayBuild: Boolean = BuildConfig.FOR_PLAY,
        installerPkg: String? = null
    ): Boolean = !forPlayBuild && installerPkg != PLAY_STORE_PACKAGE

    fun looksForBuilds(context: Context): Boolean =
        looksForBuilds(forPlayBuild = BuildConfig.FOR_PLAY, installerPkg = installerPackage(context))

    fun isDevBuild(version: String = BuildConfig.VERSION_NAME): Boolean =
        version.contains("-dev.")

    fun releaseFeedUrl(version: String = BuildConfig.VERSION_NAME): String =
        if (isDevBuild(version)) "$RELEASES_BASE/download/dev/latest.json"
        else "$RELEASES_BASE/latest/download/latest.json"

    fun newestApkUrl(version: String = BuildConfig.VERSION_NAME): String =
        if (isDevBuild(version)) "$RELEASES_BASE/download/dev/Ommesh_android.apk"
        else "$RELEASES_BASE/latest/download/Ommesh_android.apk"

    /**
     * Exact SemVer comparator matching `apps/web/src/lib/version.ts#compareVersions`:
     * numbers by value, stable release > prerelease, numeric prerelease identifiers < word identifiers.
     */
    fun compareVersions(a: String, b: String): Int {
        val noBuildA = a.substringBefore('+')
        val noBuildB = b.substringBefore('+')
        val dashA = noBuildA.indexOf('-')
        val dashB = noBuildB.indexOf('-')
        val coreA = if (dashA >= 0) noBuildA.substring(0, dashA) else noBuildA
        val preA = if (dashA >= 0) noBuildA.substring(dashA + 1) else null
        val coreB = if (dashB >= 0) noBuildB.substring(0, dashB) else noBuildB
        val preB = if (dashB >= 0) noBuildB.substring(dashB + 1) else null

        val x = coreA.split('.').map { it.toIntOrNull() ?: 0 }
        val y = coreB.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }) - (y.getOrElse(i) { 0 })
            if (d != 0) return d.sign
        }

        if (preA == null || preB == null) {
            return when {
                preA != null -> -1
                preB != null -> 1
                else -> 0
            }
        }
        val p = preA.split('.')
        val q = preB.split('.')
        for (i in 0 until maxOf(p.size, q.size)) {
            if (i >= p.size) return -1
            if (i >= q.size) return 1
            val pi = p[i]
            val qi = q[i]
            val isNumP = DIGITS_ONLY_REGEX.matches(pi)
            val isNumQ = DIGITS_ONLY_REGEX.matches(qi)
            when {
                isNumP && isNumQ -> {
                    val d = (pi.toLongOrNull() ?: 0L).compareTo(qi.toLongOrNull() ?: 0L)
                    if (d != 0) return d.sign
                }
                isNumP != isNumQ -> return if (isNumP) -1 else 1
                pi != qi -> return if (pi < qi) -1 else 1
            }
        }
        return 0
    }

    /** `0.7.0` for `0.7.0-dev.250.1` or `0.7.0-native`. */
    fun baseVersion(version: String): String =
        version.substringBefore('+').substringBefore('-')

    /** Port of `parseRelease` in `apps/web/src/lib/news.ts`. */
    fun parseRelease(obj: JSONObject?): ReleaseInfo? {
        if (obj == null) return null
        val version = obj.optString("version", "")
        val date = obj.optString("date", "")
        val itemsArr = obj.optJSONArray("items") ?: return null
        if (!SEMVER_CORE_REGEX.matches(version) || !ISO_DATE_REGEX.matches(date)) return null

        val parsed = ArrayList<ReleaseNewsItem>()
        for (i in 0 until itemsArr.length()) {
            val item = itemsArr.optJSONObject(i) ?: continue
            val kind = item.optString("kind", "")
            val show = if (item.has("show") && !item.isNull("show")) item.optString("show").ifBlank { null } else null
            if (kind == "new") {
                val things = LinkedHashMap<String, ReleaseNewsThing>()
                val keys = item.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "kind" || k == "show") continue
                    val w = item.optJSONObject(k) ?: continue
                    val title = w.optString("title", "")
                    val text = w.optString("text", "")
                    if (title.isNotEmpty() && text.isNotEmpty()) {
                        things[k] = ReleaseNewsThing(title, text)
                    }
                }
                if (things.containsKey("en")) {
                    parsed.add(ReleaseNewsItem(kind = "new", show = show, things = things))
                }
            } else if (kind == "fix") {
                val fixes = LinkedHashMap<String, String>()
                val keys = item.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "kind" || k == "show") continue
                    val w = item.opt(k)
                    if (w is String && w.isNotEmpty()) {
                        fixes[k] = w
                    }
                }
                if (fixes.containsKey("en")) {
                    parsed.add(ReleaseNewsItem(kind = "fix", show = show, fixes = fixes))
                }
            }
        }
        return if (parsed.isNotEmpty()) ReleaseInfo(version = version, date = date, items = parsed) else null
    }

    fun isStripShown(
        state: NewBuildState = _state.value,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = state.latest != null && nowMs >= state.hiddenUntilMs

    /** Restores cached update state from [prefs] without performing network I/O. */
    fun restoreCached(
        prefs: SharedPreferences,
        currentVersion: String = BuildConfig.VERSION_NAME
    ): NewBuildState {
        val hiddenUntil = prefs.getLong(KEY_HIDDEN_UNTIL, 0L)
        val cachedAt = prefs.getLong(KEY_CACHED_AT, 0L)
        val cachedVersion = prefs.getString(KEY_CACHED_VERSION, null)
        val cachedNews = prefs.getString(KEY_CACHED_NEWS_JSON, null)?.let { raw ->
            runCatching { parseRelease(JSONObject(raw)) }.getOrNull()
        }
        val effectiveCurrent = currentVersion.removeSuffix("-native")
        val later = cachedVersion?.takeIf { compareVersions(it, effectiveCurrent) > 0 }
        val news = if (later != null && cachedNews != null && compareVersions(cachedNews.version, baseVersion(currentVersion)) > 0) {
            cachedNews
        } else null
        val restored = NewBuildState(
            latest = later,
            news = news,
            checkedAtMs = cachedAt,
            checking = false,
            hiddenUntilMs = hiddenUntil
        )
        _state.value = restored
        return restored
    }

    fun hideStrip(prefs: SharedPreferences, nowMs: Long = System.currentTimeMillis()) {
        val until = nowMs + HIDE_STRIP_MS
        prefs.edit().putLong(KEY_HIDDEN_UNTIL, until).apply()
        _state.value = _state.value.copy(hiddenUntilMs = until)
    }

    /** Processes a parsed feed response (`{ version, news }`), updating state and optional cache. */
    fun applyFeedJson(
        rawJson: String,
        currentVersion: String = BuildConfig.VERSION_NAME,
        nowMs: Long = System.currentTimeMillis(),
        prefs: SharedPreferences? = null
    ): NewBuildState {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull()
        val reported = obj?.opt("version") as? String
        // An incomplete 200 response is not a successful check. Keep any known update and its cache age.
        if (reported == null || !FEED_VERSION_REGEX.matches(reported)) {
            return _state.value.copy(checking = false).also { _state.value = it }
        }
        val newsObj = obj.optJSONObject("news")
        val effectiveCurrent = currentVersion.removeSuffix("-native")
        val later = reported.takeIf { compareVersions(it, effectiveCurrent) > 0 }
        val parsedNews = if (later != null) parseRelease(newsObj) else null
        val freshNews = parsedNews?.takeIf { compareVersions(it.version, baseVersion(currentVersion)) > 0 }

        prefs?.edit()?.apply {
            putLong(KEY_CACHED_AT, nowMs)
            putString(KEY_CACHED_VERSION, reported)
            if (newsObj != null) putString(KEY_CACHED_NEWS_JSON, newsObj.toString()) else remove(KEY_CACHED_NEWS_JSON)
        }?.apply()

        val next = _state.value.copy(
            latest = later,
            news = freshNews,
            checkedAtMs = nowMs,
            checking = false
        )
        _state.value = next
        return next
    }

    /**
     * Checks the GitHub release feed for a newer APK unless a cached check within [CHECK_PERIOD_MS]
     * is still fresh (unless [force] is true). Fails quietly offline.
     */
    suspend fun checkForBuild(
        prefs: SharedPreferences? = null,
        currentVersion: String = BuildConfig.VERSION_NAME,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        enabled: Boolean = looksForBuilds()
    ): NewBuildState {
        if (!enabled) return _state.value
        if (prefs != null && _state.value.checkedAtMs == 0L) {
            restoreCached(prefs, currentVersion)
        }
        val cur = _state.value
        if (cur.checking) return cur
        if (!force && cur.checkedAtMs > 0L && nowMs - cur.checkedAtMs < CHECK_PERIOD_MS) {
            return cur
        }
        _state.value = cur.copy(checking = true)

        val feedUrl = releaseFeedUrl(currentVersion)
        val raw = withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(feedUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    instanceFollowRedirects = true
                    useCaches = false
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode !in 200..299) null
                else conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (_: Throwable) {
                null
            } finally {
                conn?.disconnect()
            }
        }
        return if (raw != null) {
            applyFeedJson(raw, currentVersion, System.currentTimeMillis(), prefs)
        } else {
            val done = _state.value.copy(checking = false)
            _state.value = done
            done
        }
    }

    internal fun resetForTest() {
        _state.value = NewBuildState()
    }
}

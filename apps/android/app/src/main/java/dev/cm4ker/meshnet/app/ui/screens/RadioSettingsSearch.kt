package dev.cm4ker.meshnet.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.model.AllowedRepeatFreq
import dev.cm4ker.meshnet.app.model.McepFeatures
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.NewYearController
import dev.cm4ker.meshnet.app.ui.components.NewYearSchedule
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// ---- Protocol constants matching packages/meshcore/src/protocol/codes.ts ----

internal object MeshProtocolConsts {
    const val CONTACT_FLAG_FAVOURITE = 0x01
    const val CONTACT_FLAG_TELEM_BASE = 0x02
    const val CONTACT_FLAG_TELEM_LOC = 0x04
    const val CONTACT_FLAG_TELEM_ENV = 0x08
    const val CONTACT_FLAG_TELEM_MASK = CONTACT_FLAG_TELEM_BASE or CONTACT_FLAG_TELEM_LOC or CONTACT_FLAG_TELEM_ENV
    const val CONTACT_FLAG_REMOTE_CLI = 0x10

    const val TELEM_DENY = 0
    const val TELEM_ALLOW_FLAGS = 1
    const val TELEM_ALLOW_ALL = 2

    const val ADVERT_LOC_NONE = 0
    const val ADVERT_LOC_SHARE = 1
    const val ADVERT_LOC_PREFS = 2

    const val AUTO_ADD_OVERWRITE_OLDEST = 0x01
    const val AUTO_ADD_CHAT = 0x02
    const val AUTO_ADD_REPEATER = 0x04
    const val AUTO_ADD_ROOM = 0x08
    const val AUTO_ADD_SENSOR = 0x10
    const val AUTO_ADD_KIND_BITS = AUTO_ADD_CHAT or AUTO_ADD_REPEATER or AUTO_ADD_ROOM or AUTO_ADD_SENSOR

    const val WIFI_SSID_MAX = 32
    const val WIFI_PASSWORD_MAX = 63

    const val KEY_FORMAT = "ommesh-key"
    const val KEY_VERSION = 1
    const val KEY_DIGITS = 128

    // PayloadType from packages/meshcore/src/protocol/packet.ts
    const val PAYLOAD_REQ = 0
    const val PAYLOAD_RESPONSE = 1
    const val PAYLOAD_TXT_MSG = 2
    const val PAYLOAD_ACK = 3
    const val PAYLOAD_ADVERT = 4
    const val PAYLOAD_GROUP_TEXT = 5
    const val PAYLOAD_GROUP_DATA = 6
    const val PAYLOAD_ANON_REQ = 7
    const val PAYLOAD_PATH = 8
    const val PAYLOAD_TRACE = 9
    const val PAYLOAD_MULTIPART = 10
    const val PAYLOAD_CONTROL = 11
    const val PAYLOAD_RAW_CUSTOM = 15

    // DIRECT_LADDER_MS from packages/meshcore/src/session.ts
    val DIRECT_LADDER_MS = longArrayOf(0L, 0L, 45_000L, 120_000L, 300_000L, 720_000L)

    const val GITHUB_REPO_URL = "https://github.com/cm4ker/ommesh"
    const val GITHUB_NEW_ISSUE_URL = "https://github.com/cm4ker/ommesh/issues/new"
    const val GITHUB_CHANGELOG_URL = "https://github.com/cm4ker/ommesh/blob/main/CHANGELOG.md"
}

// ---- Flash-highlight state for jumping straight to a setting row from search ----

class SettingFlashState {
    var activeId by mutableStateOf<String?>(null)
        private set
    var seq by mutableLongStateOf(0L)
        private set

    fun trigger(id: String?) {
        activeId = id
        seq++
    }

    fun clearIfMatches(id: String, expectedSeq: Long) {
        if (activeId == id && seq == expectedSeq) {
            activeId = null
        }
    }
}

val LocalSettingFlash = compositionLocalOf { SettingFlashState() }

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.settingFlashTarget(id: String): Modifier = composed {
    val flash = LocalSettingFlash.current
    val c = LocalOmmeshColors.current
    val requester = remember { BringIntoViewRequester() }
    val isTarget = flash.activeId == id
    val currentSeq = flash.seq
    var lit by remember(id, currentSeq) { mutableStateOf(isTarget) }

    LaunchedEffect(isTarget, currentSeq) {
        if (isTarget) {
            lit = true
            delay(80)
            runCatching { requester.bringIntoView() }
            delay(1_850)
            lit = false
            delay(250)
            flash.clearIfMatches(id, currentSeq)
        } else {
            lit = false
        }
    }

    val bgColor by animateColorAsState(
        targetValue = if (lit) c.accent.copy(alpha = 0.22f) else Color.Transparent,
        animationSpec = tween(durationMillis = if (lit) 180 else 450),
        label = "settingFlash_$id"
    )

    this
        .bringIntoViewRequester(requester)
        .background(bgColor, c.shape(10.dp))
}

// ---- Pure protocol & formatting helpers (also unit-tested directly) ----

fun isContactTrusted(flags: Int): Boolean =
    (flags and MeshProtocolConsts.CONTACT_FLAG_TELEM_MASK) != 0

fun canRemoteControl(flags: Int): Boolean =
    (flags and MeshProtocolConsts.CONTACT_FLAG_REMOTE_CLI) != 0

/** Port of `repeatAllowed` in `apps/web/src/lib/radioNetwork.ts`. */
fun repeatAllowed(freqKhz: Int, allowed: List<AllowedRepeatFreq>?): Boolean {
    if (allowed.isNullOrEmpty()) return true
    return allowed.any { freqKhz in it.lowerKhz..it.upperKhz }
}

/** Port of `repeatFreqsText` in `apps/web/src/lib/radioNetwork.ts`. */
fun repeatFreqsText(allowed: List<AllowedRepeatFreq>?): String {
    if (allowed.isNullOrEmpty()) return ""
    return allowed.joinToString(", ") { r ->
        val lo = formatMhzShort(r.lowerKhz)
        val hi = formatMhzShort(r.upperKhz)
        if (r.lowerKhz == r.upperKhz) lo else "$lo–$hi"
    }
}

private fun formatMhzShort(khz: Int): String {
    val s = String.format(Locale.US, "%.3f", khz / 1000.0)
    return s.trimEnd('0').trimEnd('.')
}

/** Port of `placeOpen` in `apps/web/src/lib/privacy.ts`. */
fun placeOpen(self: SelfInfo?, hasGps: Boolean = true): Boolean {
    if (self == null) return false
    if (self.advertLocPolicy == MeshProtocolConsts.ADVERT_LOC_SHARE) return true
    return hasGps && self.telemetryModeLocation != MeshProtocolConsts.TELEM_DENY
}

/** Port of `trustUsed` in `apps/web/src/lib/privacy.ts`. */
fun trustUsed(self: SelfInfo?): Boolean {
    if (self == null) return false
    return self.telemetryModeBase == MeshProtocolConsts.TELEM_ALLOW_FLAGS ||
        self.telemetryModeLocation == MeshProtocolConsts.TELEM_ALLOW_FLAGS ||
        self.telemetryModeEnvironment == MeshProtocolConsts.TELEM_ALLOW_FLAGS
}

/** Port of `triesSpanMs` in `apps/web/src/lib/sendTries.ts`. */
fun triesSpanMs(n: Int): Long {
    val clamped = n.coerceIn(OmmeshAppPrefs.SEND_TRIES_MIN, OmmeshAppPrefs.SEND_TRIES_MAX)
    val ladder = MeshProtocolConsts.DIRECT_LADDER_MS
    var span = 0L
    for (made in 1 until clamped) {
        span += if (made < ladder.size) ladder[made] else ladder.last()
    }
    return span
}

/** Port of `triesPhrase` in `apps/web/src/lib/sendTries.ts`. */
fun triesPhrase(n: Int, lang: String = OmmeshI18n.currentLang): String {
    if (n <= 1) return OmmeshI18n.t("radio.messages.sentOnce", lang = lang)
    val span = triesSpanMs(n)
    return if (span < 60_000L) {
        OmmeshI18n.t("radio.messages.triesMinute", count = n, lang = lang)
    } else {
        val minutes = (span / 60_000.0).roundToInt().coerceAtLeast(1)
        OmmeshI18n.t("radio.messages.triesOver", "minutes" to minutes, count = n, lang = lang)
    }
}

/** Port of `pinFault` in `apps/web/src/lib/blePin.ts`. Returns i18n key when invalid, null when OK or incomplete. */
fun pinFaultKey(digits: String): String? {
    if (digits.startsWith('0')) return "radio.pin.zero"
    return null
}

fun isValidOwnPin(digits: String): Boolean =
    digits.length == 6 && digits.all { it in '0'..'9' } && !digits.startsWith('0')

/** Port of `keyDigits` in `apps/web/src/lib/keyFile.ts`. */
fun keyDigits(text: String): String =
    text.replace(Regex("\\s+"), "").replace(Regex("^0x", RegexOption.IGNORE_CASE), "")

sealed class ParsedPrivateKey {
    data class Found(
        val privateKeyHex: String,
        val publicKeyHex: String?,
        val name: String?,
        val savedMs: Long?
    ) : ParsedPrivateKey()

    data class Fault(
        val code: String,
        val digits: Int = 0
    ) : ParsedPrivateKey()
}

/**
 * Port of `readKey` / `fromDigits` in `apps/web/src/lib/keyFile.ts` and
 * `private_key_fault` in `crates/meshcore-protocol/src/identity.rs`.
 */
fun readPrivateKeyText(raw: String): ParsedPrivateKey {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ParsedPrivateKey.Fault("empty")
    if (trimmed.startsWith("{")) {
        val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return ParsedPrivateKey.Fault("notKey")
        val target = if (obj.optString("format") == "ommesh-backup") {
            val k = obj.optJSONObject("key") ?: return ParsedPrivateKey.Fault("notKey")
            JSONObject(k.toString()).apply {
                put("format", MeshProtocolConsts.KEY_FORMAT)
                if (obj.has("saved")) put("saved", obj.opt("saved"))
            }
        } else {
            obj
        }
        val format = target.optString("format", "")
        val priv = target.optString("privateKey", "")
        if (format != MeshProtocolConsts.KEY_FORMAT || priv.isEmpty()) {
            return ParsedPrivateKey.Fault("notKey")
        }
        val ver = target.optInt("version", 1)
        if (ver > MeshProtocolConsts.KEY_VERSION) {
            return ParsedPrivateKey.Fault("newer")
        }
        val name = target.optString("name", "").trim().ifEmpty { null }
        val pubFromFile = target.optString("publicKey", "").trim().lowercase(Locale.ROOT)
            .takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
        val savedMs = parseIsoDateMs(target.optString("saved", ""))
        return parsePrivateKeyDigits(keyDigits(priv), pubFromFile, name, savedMs)
    }
    return parsePrivateKeyDigits(keyDigits(trimmed), null, null, null)
}

private fun parsePrivateKeyDigits(
    digits: String,
    publicKeyFromFile: String?,
    name: String?,
    savedMs: Long?
): ParsedPrivateKey {
    if (!digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
        return ParsedPrivateKey.Fault("notHex")
    }
    if (digits.length != MeshProtocolConsts.KEY_DIGITS) {
        return ParsedPrivateKey.Fault("length", digits.length)
    }
    val lower = digits.lowercase(Locale.ROOT)
    val b0 = lower.substring(0, 2).toInt(16)
    val b31 = lower.substring(62, 64).toInt(16)
    // Clamping check matching LocalIdentity::validatePrivateKey & identity.rs:
    // (first & 7) == 0 && (last & 0x80) == 0 && (last & 0x40) != 0
    if ((b0 and 7) != 0 || (b31 and 0x80) != 0 || (b31 and 0x40) == 0) {
        return ParsedPrivateKey.Fault("shape")
    }
    if (publicKeyFromFile != null) {
        val lead = publicKeyFromFile.substring(0, 2).toInt(16)
        if (lead == 0x00 || lead == 0xff) {
            return ParsedPrivateKey.Fault("prefix")
        }
    }
    return ParsedPrivateKey.Found(
        privateKeyHex = lower,
        publicKeyHex = publicKeyFromFile,
        name = name,
        savedMs = savedMs
    )
}

private fun parseIsoDateMs(raw: String?): Long? {
    if (raw.isNullOrBlank()) return null
    val patterns = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ssXXX"
    )
    for (p in patterns) {
        val parsed = runCatching {
            SimpleDateFormat(p, Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.parse(raw)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return null
}

enum class AirTone { MSG, ADV, SVC }

fun airPacketTypeName(payloadType: Int): String = when (payloadType) {
    MeshProtocolConsts.PAYLOAD_REQ -> "REQ"
    MeshProtocolConsts.PAYLOAD_RESPONSE -> "RESPONSE"
    MeshProtocolConsts.PAYLOAD_TXT_MSG -> "TXT_MSG"
    MeshProtocolConsts.PAYLOAD_ACK -> "ACK"
    MeshProtocolConsts.PAYLOAD_ADVERT -> "ADVERT"
    MeshProtocolConsts.PAYLOAD_GROUP_TEXT -> "GRP_TXT"
    MeshProtocolConsts.PAYLOAD_GROUP_DATA -> "GRP_DATA"
    MeshProtocolConsts.PAYLOAD_ANON_REQ -> "ANON_REQ"
    MeshProtocolConsts.PAYLOAD_PATH -> "PATH"
    MeshProtocolConsts.PAYLOAD_TRACE -> "TRACE"
    MeshProtocolConsts.PAYLOAD_MULTIPART -> "MULTIPART"
    MeshProtocolConsts.PAYLOAD_CONTROL -> "CONTROL"
    MeshProtocolConsts.PAYLOAD_RAW_CUSTOM -> "RAW"
    else -> "TYPE $payloadType"
}

fun airPacketTone(payloadType: Int): AirTone = when (payloadType) {
    MeshProtocolConsts.PAYLOAD_TXT_MSG,
    MeshProtocolConsts.PAYLOAD_GROUP_TEXT,
    MeshProtocolConsts.PAYLOAD_GROUP_DATA -> AirTone.MSG
    MeshProtocolConsts.PAYLOAD_ADVERT -> AirTone.ADV
    else -> AirTone.SVC
}

fun formatClockMinutes(totalMin: Int): String {
    val norm = ((totalMin % (24 * 60)) + (24 * 60)) % (24 * 60)
    return String.format(Locale.US, "%02d:%02d", norm / 60, norm % 60)
}

fun formatTimeHHmm(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

fun formatDateShort(ms: Long, lang: String = OmmeshI18n.currentLang): String {
    val cal = Calendar.getInstance()
    val nowYear = cal.get(Calendar.YEAR)
    cal.timeInMillis = ms
    val yr = cal.get(Calendar.YEAR)
    val loc = if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US
    val pat = if (yr == nowYear) "d MMM" else "d MMM yyyy"
    return SimpleDateFormat(pat, loc).format(Date(ms))
}

fun formatDateTimeShort(ms: Long, lang: String = OmmeshI18n.currentLang): String {
    val loc = if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US
    return SimpleDateFormat("d MMM, HH:mm", loc).format(Date(ms))
}

fun quietStatusText(
    prefs: OmmeshAppPrefs,
    nowMs: Long = System.currentTimeMillis(),
    lang: String = OmmeshI18n.currentLang
): String? {
    val ends = prefs.quietEndsAt(nowMs) ?: return null
    return if (ends >= OmmeshAppPrefs.QUIET_FOREVER) {
        OmmeshI18n.t("radio.quiet.statusAlways", lang = lang)
    } else {
        OmmeshI18n.t("radio.quiet.statusUntil", "time" to formatTimeHHmm(ends), lang = lang)
    }
}

fun signalName(id: String, lang: String = OmmeshI18n.currentLang): String = when (id) {
    OmmeshAppPrefs.SIGNAL_CHIRP -> OmmeshI18n.t("radio.signals.chirp", lang = lang)
    OmmeshAppPrefs.SIGNAL_ROGER -> OmmeshI18n.t("radio.signals.roger", lang = lang)
    OmmeshAppPrefs.SIGNAL_HOP -> OmmeshI18n.t("radio.signals.hop", lang = lang)
    OmmeshAppPrefs.SIGNAL_SONAR -> OmmeshI18n.t("radio.signals.sonar", lang = lang)
    else -> OmmeshI18n.t("radio.signals.none", lang = lang)
}

fun signalHint(id: String, lang: String = OmmeshI18n.currentLang): String = when (id) {
    OmmeshAppPrefs.SIGNAL_CHIRP -> OmmeshI18n.t("radio.signals.chirpHint", lang = lang)
    OmmeshAppPrefs.SIGNAL_ROGER -> OmmeshI18n.t("radio.signals.rogerHint", lang = lang)
    OmmeshAppPrefs.SIGNAL_HOP -> OmmeshI18n.t("radio.signals.hopHint", lang = lang)
    OmmeshAppPrefs.SIGNAL_SONAR -> OmmeshI18n.t("radio.signals.sonarHint", lang = lang)
    else -> OmmeshI18n.t("radio.signals.noneHint", lang = lang)
}

fun soundSummaryText(prefs: OmmeshAppPrefs, lang: String = OmmeshI18n.currentLang): String {
    val all = setOf(prefs.soundDirect, prefs.soundChats, prefs.soundNodes, prefs.soundApps)
    return if (all.size == 1 && prefs.perChatSound.isEmpty()) {
        signalName(all.first(), lang)
    } else {
        OmmeshI18n.t("radio.sound.mixed", lang = lang)
    }
}

fun notificationsSummaryText(
    prefs: OmmeshAppPrefs,
    nowMs: Long = System.currentTimeMillis(),
    lang: String = OmmeshI18n.currentLang
): String {
    quietStatusText(prefs, nowMs, lang)?.let { return it }
    if (!prefs.notificationsEnabled) return OmmeshI18n.t("common.off", lang = lang)
    val directOn = prefs.directEnabled
    val chats = prefs.channelsLevel
    val nodes = prefs.nodesLevel
    if (!directOn && chats == OmmeshAppPrefs.LEVEL_OFF && nodes == OmmeshAppPrefs.NODE_LEVEL_OFF && !prefs.appsEnabled) {
        return OmmeshI18n.t("common.off", lang = lang)
    }
    if (directOn && chats == OmmeshAppPrefs.LEVEL_ALL && nodes != OmmeshAppPrefs.NODE_LEVEL_OFF) {
        return OmmeshI18n.t("radio.notifications.all", lang = lang)
    }
    if (directOn && chats == OmmeshAppPrefs.LEVEL_MENTIONS) {
        return OmmeshI18n.t("radio.notifications.mentions", lang = lang)
    }
    return OmmeshI18n.t("radio.notifications.custom", lang = lang)
}

fun backgroundTitle(id: String, lang: String = OmmeshI18n.currentLang): String {
    val key = when (id) {
        "doodles" -> "radio.background.doodles"
        "planets" -> "radio.background.planets"
        "botanical" -> "radio.background.botanical"
        "science" -> "radio.background.science"
        "blocks" -> "radio.background.blocks"
        "expedition" -> "radio.background.expedition"
        "damask" -> "radio.background.damask"
        "confetti" -> "radio.background.confetti"
        else -> "radio.background.none"
    }
    return OmmeshI18n.t(key, lang = lang)
}

fun safeExportFileName(prefix: String, radioName: String, nowMs: Long = System.currentTimeMillis()): String {
    val slug = radioName.replace(Regex("[\\\\/:*?\"<>|\\s.]+"), "-").trim('-').ifEmpty { "radio" }
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
    return "$prefix-$slug-$date.json"
}

fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}

// ---- Parent hierarchy & Page metadata for all 37 Web RadioPages ----

internal data class RadioPageMeta(
    val titleKey: String,
    val icon: ImageVector,
    val parent: SettingsSubPage? = null
)

internal val RADIO_PARENTS: Map<SettingsSubPage, SettingsSubPage> = mapOf(
    SettingsSubPage.REMOVED to SettingsSubPage.CONTACTS,
    SettingsSubPage.TRUSTED to SettingsSubPage.PRIVACY,
    SettingsSubPage.REMOTE to SettingsSubPage.PRIVACY,
    SettingsSubPage.CONSOLE to SettingsSubPage.ADVANCED,
    SettingsSubPage.KEY to SettingsSubPage.BACKUP,
    SettingsSubPage.PIN to SettingsSubPage.CONNECTION,
    SettingsSubPage.WIFI to SettingsSubPage.CONNECTION,
    SettingsSubPage.QUIET to SettingsSubPage.NOTIFICATIONS,
    SettingsSubPage.SOUND to SettingsSubPage.NOTIFICATIONS,
    SettingsSubPage.SOUND_DIRECT to SettingsSubPage.SOUND,
    SettingsSubPage.SOUND_CHATS to SettingsSubPage.SOUND,
    SettingsSubPage.SOUND_NODES to SettingsSubPage.SOUND,
    SettingsSubPage.SOUND_APPS to SettingsSubPage.SOUND,
    SettingsSubPage.BLOCKED to SettingsSubPage.MESSAGES,
    SettingsSubPage.ATTACHMENTS_SERVER to SettingsSubPage.ATTACHMENTS,
    SettingsSubPage.HISTORY to SettingsSubPage.BACKUP,
    SettingsSubPage.RESTORE to SettingsSubPage.BACKUP,
    SettingsSubPage.BACKGROUND to SettingsSubPage.APPEARANCE,
    SettingsSubPage.PEOPLE to SettingsSubPage.ABOUT,
    SettingsSubPage.NEWS to SettingsSubPage.ABOUT,
    SettingsSubPage.REPORT to SettingsSubPage.ABOUT
)

internal fun radioPageIcon(page: SettingsSubPage): ImageVector = when (page) {
    SettingsSubPage.NAME -> OmmeshIcons.Person
    SettingsSubPage.FREQUENCY -> OmmeshIcons.Radio
    SettingsSubPage.READINGS -> OmmeshIcons.Gauge
    SettingsSubPage.PRIVACY, SettingsSubPage.TRUSTED, SettingsSubPage.REMOTE -> OmmeshIcons.Shield
    SettingsSubPage.CONTACTS, SettingsSubPage.REMOVED -> OmmeshIcons.Users
    SettingsSubPage.ADVANCED -> OmmeshIcons.Sliders
    SettingsSubPage.CONSOLE -> OmmeshIcons.Terminal
    SettingsSubPage.KEY -> OmmeshIcons.Key
    SettingsSubPage.PIN -> OmmeshIcons.Bluetooth
    SettingsSubPage.WIFI -> OmmeshIcons.Wifi
    SettingsSubPage.COMPANION_ALERTS, SettingsSubPage.NOTIFICATIONS -> OmmeshIcons.Bell
    SettingsSubPage.SPOOLER -> OmmeshIcons.Spooler
    SettingsSubPage.QUIET -> OmmeshIcons.Moon
    SettingsSubPage.SOUND,
    SettingsSubPage.SOUND_DIRECT,
    SettingsSubPage.SOUND_CHATS,
    SettingsSubPage.SOUND_NODES,
    SettingsSubPage.SOUND_APPS -> OmmeshIcons.Sound
    SettingsSubPage.MESSAGES -> OmmeshIcons.TextIcon
    SettingsSubPage.BLOCKED -> OmmeshIcons.Block
    SettingsSubPage.ATTACHMENTS, SettingsSubPage.ATTACHMENTS_SERVER -> OmmeshIcons.Attach
    SettingsSubPage.HISTORY, SettingsSubPage.BACKUP, SettingsSubPage.RESTORE -> OmmeshIcons.FileIcon
    SettingsSubPage.APPEARANCE -> OmmeshIcons.Palette
    SettingsSubPage.BACKGROUND -> OmmeshIcons.Picture
    SettingsSubPage.CONNECTION -> OmmeshIcons.Radio
    SettingsSubPage.AIR -> OmmeshIcons.Waves
    SettingsSubPage.LOG -> OmmeshIcons.Log
    SettingsSubPage.POWER -> OmmeshIcons.Power
    SettingsSubPage.ABOUT, SettingsSubPage.PEOPLE, SettingsSubPage.NEWS, SettingsSubPage.REPORT -> OmmeshIcons.Info
}

// ---- Settings search index (1-to-1 port of apps/web/src/lib/settingsSearch.ts) ----

data class SettingSearchContext(
    val online: Boolean,
    val firmware: Int,
    val hasWifi: Boolean,
    val hasAlerts: Boolean = false,
    val hasSpooler: Boolean = false,
    val hasGps: Boolean,
    val hasConsole: Boolean,
    val trustUsed: Boolean,
    val lookalikesOn: Boolean,
    val hasResetRoutes: Boolean,
    val canShareRadio: Boolean,
    val isThroughPhone: Boolean = false,
    val looksForBuilds: Boolean = true
) {
    companion object {
        fun from(
            snapshot: SessionSnapshot,
            prefs: OmmeshAppPrefs,
            hasGps: Boolean,
            canShareRadio: Boolean,
            looksForBuilds: Boolean = true
        ): SettingSearchContext {
            val fw = snapshot.deviceInfo?.firmwareVerCode ?: 0
            val throughPhone = snapshot.peer == "computer"
            val mcep = snapshot.mcrs
            val hasWifi = snapshot.wifiState != null ||
                (if (mcep != null) mcep.hasFeature(McepFeatures.WIFI, 1) else fw >= 14)
            val hasAlerts = mcep?.hasFeature(McepFeatures.ALERTS, 1) == true ||
                snapshot.companionAlerts.discovery == "supported"
            val hasSpooler = mcep?.hasFeature(McepFeatures.SPOOLER_CLIENT, 1) == true
            return SettingSearchContext(
                online = snapshot.status == SessionStatus.READY,
                firmware = fw,
                hasWifi = hasWifi,
                hasAlerts = hasAlerts,
                hasSpooler = hasSpooler,
                hasGps = hasGps,
                hasConsole = fw >= 14 || snapshot.customVars["smartui_cli"] == "1",
                trustUsed = trustUsed(snapshot.selfInfo),
                lookalikesOn = prefs.lookalikesExact,
                hasResetRoutes = snapshot.routing.resetAfterMin != null,
                canShareRadio = canShareRadio && !throughPhone,
                isThroughPhone = throughPhone,
                looksForBuilds = looksForBuilds
            )
        }
    }
}

data class SettingIndexEntry(
    val id: String,
    val page: SettingsSubPage,
    val labelKey: String,
    val wordsKeys: List<String> = emptyList(),
    val targetId: String = id,
    val onlyWhen: (SettingSearchContext) -> Boolean = { true }
)

data class SettingSearchHit(
    val entry: SettingIndexEntry,
    val label: String,
    val place: String,
    val icon: ImageVector,
    val score: Int
)

/** Full catalog of ~95 indexed settings matching `apps/web/src/lib/settingsSearch.ts`. */
val SETTINGS_INDEX: List<SettingIndexEntry> = listOf(
    // ---- THIS RADIO ----
    SettingIndexEntry("name", SettingsSubPage.NAME, "radio.titles.name", listOf("radio.search.words.name")),
    SettingIndexEntry("name.field", SettingsSubPage.NAME, "radio.name.name", listOf("radio.search.words.name")),

    SettingIndexEntry("companionAlerts", SettingsSubPage.COMPANION_ALERTS, "radio.titles.companionAlerts", listOf("radio.search.words.notifications", "radio.titles.sound"), onlyWhen = { it.hasAlerts }),
    SettingIndexEntry("spooler", SettingsSubPage.SPOOLER, "radio.titles.spooler", listOf("radio.spooler.mainGroup", "radio.spooler.statusGroup"), onlyWhen = { it.hasSpooler }),
    SettingIndexEntry("frequency", SettingsSubPage.FREQUENCY, "radio.titles.frequency", listOf("radio.search.words.frequency", "radio.search.words.preset")),
    SettingIndexEntry("frequency.preset", SettingsSubPage.FREQUENCY, "radio.frequency.preset", listOf("radio.search.words.preset")),
    SettingIndexEntry("frequency.freq", SettingsSubPage.FREQUENCY, "radio.frequency.frequency", listOf("radio.search.words.frequency")),
    SettingIndexEntry("frequency.bw", SettingsSubPage.FREQUENCY, "radio.frequency.bandwidth", listOf("radio.search.words.bandwidth")),
    SettingIndexEntry("frequency.sf", SettingsSubPage.FREQUENCY, "radio.frequency.spreadingFactor", listOf("radio.search.words.spreadingFactor")),
    SettingIndexEntry("frequency.cr", SettingsSubPage.FREQUENCY, "radio.frequency.codingRate", listOf("radio.search.words.codingRate")),
    SettingIndexEntry("frequency.tx", SettingsSubPage.FREQUENCY, "radio.frequency.txPower", listOf("radio.search.words.txPower")),
    SettingIndexEntry("frequency.repeat", SettingsSubPage.FREQUENCY, "radio.frequency.repeat", listOf("radio.search.words.repeat")),
    SettingIndexEntry("frequency.hash", SettingsSubPage.FREQUENCY, "radio.frequency.hash", listOf("radio.search.words.hash")),
    SettingIndexEntry("frequency.region", SettingsSubPage.FREQUENCY, "radio.region.title", listOf("radio.search.words.region")),

    SettingIndexEntry("readings", SettingsSubPage.READINGS, "radio.titles.readings", listOf("radio.search.words.readings")),
    SettingIndexEntry("readings.battery", SettingsSubPage.READINGS, "radio.readings.battery", listOf("radio.search.words.readings")),
    SettingIndexEntry("readings.board", SettingsSubPage.READINGS, "radio.readings.board", listOf("radio.search.words.readings")),
    SettingIndexEntry("readings.sensors", SettingsSubPage.READINGS, "radio.titles.sensors", listOf("radio.search.words.readings")),

    SettingIndexEntry("contacts", SettingsSubPage.CONTACTS, "radio.titles.contacts", listOf("radio.search.words.contacts")),
    SettingIndexEntry("contacts.keep", SettingsSubPage.CONTACTS, "contacts.newNodes.keep", listOf("radio.search.words.autoAdd", "radio.search.words.contacts")),
    SettingIndexEntry("contacts.kinds", SettingsSubPage.CONTACTS, "contacts.newNodes.kinds", listOf("radio.search.words.autoAdd")),
    SettingIndexEntry("contacts.howFar", SettingsSubPage.CONTACTS, "contacts.newNodes.howFar", listOf("radio.search.words.autoAdd")),
    SettingIndexEntry("contacts.whenFull", SettingsSubPage.CONTACTS, "contacts.newNodes.whenFull", listOf("radio.search.words.contacts", "radio.search.words.tidy")),
    SettingIndexEntry("contacts.tidy", SettingsSubPage.CONTACTS, "contacts.tidy.removeAfter", listOf("radio.search.words.tidy")),
    SettingIndexEntry("contacts.cleanUp", SettingsSubPage.CONTACTS, "contacts.memory.cleanUp", listOf("radio.search.words.tidy", "radio.search.words.contacts")),
    SettingIndexEntry("removed", SettingsSubPage.REMOVED, "radio.titles.removed", listOf("radio.search.words.tidy", "radio.search.words.contacts")),

    SettingIndexEntry("privacy", SettingsSubPage.PRIVACY, "radio.titles.privacy", listOf("radio.search.words.place", "radio.search.words.telemetry")),
    SettingIndexEntry("privacy.follow", SettingsSubPage.PRIVACY, "radio.position.follow", listOf("radio.search.words.place")),
    SettingIndexEntry("privacy.lat", SettingsSubPage.PRIVACY, "radio.position.latitude", listOf("radio.search.words.place")),
    SettingIndexEntry("privacy.lon", SettingsSubPage.PRIVACY, "radio.position.longitude", listOf("radio.search.words.place")),
    SettingIndexEntry("privacy.useDevice", SettingsSubPage.PRIVACY, "radio.position.useDevice", listOf("radio.search.words.place")),
    SettingIndexEntry("privacy.share", SettingsSubPage.PRIVACY, "radio.privacy.share", listOf("radio.search.words.place")),
    SettingIndexEntry("privacy.readings", SettingsSubPage.PRIVACY, "radio.privacy.readings", listOf("radio.search.words.telemetry", "radio.search.words.readings")),
    SettingIndexEntry("privacy.location", SettingsSubPage.PRIVACY, "radio.privacy.location", listOf("radio.search.words.place", "radio.search.words.telemetry"), onlyWhen = { it.hasGps }),
    SettingIndexEntry("privacy.sensors", SettingsSubPage.PRIVACY, "radio.privacy.sensors", listOf("radio.search.words.telemetry", "radio.search.words.readings")),
    SettingIndexEntry("trusted", SettingsSubPage.TRUSTED, "radio.titles.trusted", listOf("radio.search.words.telemetry"), onlyWhen = { it.trustUsed }),
    SettingIndexEntry("remote", SettingsSubPage.REMOTE, "radio.titles.remote", listOf("radio.search.words.remote", "radio.search.words.console"), onlyWhen = { it.firmware >= 14 }),

    SettingIndexEntry("advanced", SettingsSubPage.ADVANCED, "radio.titles.advanced", listOf("radio.search.words.firmware")),
    SettingIndexEntry("console", SettingsSubPage.CONSOLE, "radio.titles.console", listOf("radio.search.words.console"), onlyWhen = { it.hasConsole }),
    SettingIndexEntry("advanced.firmware", SettingsSubPage.ADVANCED, "radio.advanced.firmware", listOf("radio.search.words.firmware")),
    SettingIndexEntry("advanced.board", SettingsSubPage.ADVANCED, "radio.advanced.board", listOf("radio.search.words.firmware")),
    SettingIndexEntry("advanced.capacity", SettingsSubPage.ADVANCED, "radio.advanced.capacity", listOf("radio.search.words.contacts")),
    SettingIndexEntry("advanced.publicKey", SettingsSubPage.ADVANCED, "radio.advanced.publicKey", listOf("radio.search.words.key")),
    SettingIndexEntry("advanced.clock", SettingsSubPage.ADVANCED, "radio.advanced.setClock", listOf("radio.search.words.clock")),

    // ---- THIS APP: NOTIFICATIONS, QUIET, SOUND ----
    SettingIndexEntry("notifications", SettingsSubPage.NOTIFICATIONS, "radio.titles.notifications", listOf("radio.search.words.notifications")),
    SettingIndexEntry("notifications.direct", SettingsSubPage.NOTIFICATIONS, "radio.notifications.direct", listOf("radio.search.words.notifications")),
    SettingIndexEntry("notifications.chats", SettingsSubPage.NOTIFICATIONS, "radio.notifications.chats", listOf("radio.search.words.notifications")),
    SettingIndexEntry("notifications.nodes", SettingsSubPage.NOTIFICATIONS, "radio.notifications.nodes", listOf("radio.search.words.notifications")),
    SettingIndexEntry("notifications.apps", SettingsSubPage.NOTIFICATIONS, "radio.notifications.apps", listOf("radio.search.words.notifications")),
    SettingIndexEntry("notifications.system", SettingsSubPage.NOTIFICATIONS, "radio.notifications.systemSettings", listOf("radio.search.words.notifications")),

    SettingIndexEntry("quiet", SettingsSubPage.QUIET, "radio.titles.quiet", listOf("radio.search.words.quiet")),
    SettingIndexEntry("quiet.nightly", SettingsSubPage.QUIET, "radio.quiet.nightly", listOf("radio.search.words.quiet")),
    SettingIndexEntry("quiet.from", SettingsSubPage.QUIET, "radio.quiet.from", listOf("radio.search.words.quiet")),
    SettingIndexEntry("quiet.to", SettingsSubPage.QUIET, "radio.quiet.to", listOf("radio.search.words.quiet")),
    SettingIndexEntry("quiet.days", SettingsSubPage.QUIET, "radio.quiet.days", listOf("radio.search.words.quiet")),
    SettingIndexEntry("quiet.favourites", SettingsSubPage.QUIET, "radio.quiet.favourites", listOf("radio.search.words.quiet")),
    SettingIndexEntry("quiet.mentions", SettingsSubPage.QUIET, "radio.quiet.mentions", listOf("radio.search.words.quiet")),

    SettingIndexEntry("sound", SettingsSubPage.SOUND, "radio.titles.sound", listOf("radio.search.words.sound")),
    SettingIndexEntry("sound.direct", SettingsSubPage.SOUND_DIRECT, "radio.notifications.direct", listOf("radio.search.words.sound")),
    SettingIndexEntry("sound.chats", SettingsSubPage.SOUND_CHATS, "radio.notifications.chats", listOf("radio.search.words.sound")),
    SettingIndexEntry("sound.nodes", SettingsSubPage.SOUND_NODES, "radio.notifications.nodes", listOf("radio.search.words.sound")),
    SettingIndexEntry("sound.apps", SettingsSubPage.SOUND_APPS, "radio.notifications.apps", listOf("radio.search.words.sound")),

    // ---- THIS APP: MESSAGES & BLOCKED ----
    SettingIndexEntry("messages", SettingsSubPage.MESSAGES, "radio.titles.messages", listOf("radio.search.words.lookalikes", "radio.search.words.routes")),
    SettingIndexEntry("messages.openAtUnread", SettingsSubPage.MESSAGES, "radio.messages.openAtUnread", listOf("radio.search.words.unread")),
    SettingIndexEntry("blocked", SettingsSubPage.BLOCKED, "radio.titles.blocked", listOf("radio.search.words.blocked")),
    SettingIndexEntry("messages.lookalikes", SettingsSubPage.MESSAGES, "radio.messages.lookalikes", listOf("radio.search.words.lookalikes")),
    SettingIndexEntry("messages.near", SettingsSubPage.MESSAGES, "radio.messages.near", listOf("radio.search.words.lookalikes"), onlyWhen = { it.lookalikesOn }),
    SettingIndexEntry("messages.cursive", SettingsSubPage.MESSAGES, "radio.messages.cursive", listOf("radio.search.words.lookalikes"), onlyWhen = { it.lookalikesOn }),
    SettingIndexEntry("messages.readCyrillic", SettingsSubPage.MESSAGES, "radio.messages.readCyrillic", listOf("radio.search.words.readCyrillic")),
    SettingIndexEntry("messages.previews", SettingsSubPage.MESSAGES, "radio.messages.previews", listOf("radio.search.words.previews")),
    SettingIndexEntry("messages.sendTries", SettingsSubPage.MESSAGES, "radio.messages.sendTries", listOf("radio.search.words.sendTries")),
    SettingIndexEntry("messages.forgetRoutes", SettingsSubPage.MESSAGES, "radio.messages.forgetRoutes", listOf("radio.search.words.routes")),
    SettingIndexEntry("messages.routesNodes", SettingsSubPage.MESSAGES, "radio.messages.routesNodes", listOf("radio.search.words.routes"), onlyWhen = { it.hasResetRoutes }),

    // ---- THIS APP: ATTACHMENTS ----
    SettingIndexEntry("attachments", SettingsSubPage.ATTACHMENTS, "radio.titles.attachments", listOf("radio.search.words.attachments")),
    SettingIndexEntry("attachments.enabled", SettingsSubPage.ATTACHMENTS, "radio.attachments.enabled", listOf("radio.search.words.attachments")),
    SettingIndexEntry("attachments.server", SettingsSubPage.ATTACHMENTS_SERVER, "radio.titles.attachmentsServer", listOf("radio.search.words.attachments")),

    // ---- THIS APP: BACKUP, RESTORE, KEY, HISTORY ----
    SettingIndexEntry("backup", SettingsSubPage.BACKUP, "radio.titles.backup", listOf("radio.search.words.backup", "radio.search.words.history")),
    SettingIndexEntry("backup.save", SettingsSubPage.BACKUP, "radio.backup.save", listOf("radio.search.words.backup")),
    SettingIndexEntry("restore", SettingsSubPage.RESTORE, "radio.titles.restore", listOf("radio.search.words.backup")),
    SettingIndexEntry("key.save", SettingsSubPage.BACKUP, "radio.key.save", listOf("radio.search.words.key", "radio.search.words.backup")),
    SettingIndexEntry("key", SettingsSubPage.KEY, "radio.titles.key", listOf("radio.search.words.key", "radio.search.words.backup")),
    SettingIndexEntry("history", SettingsSubPage.HISTORY, "radio.titles.history", listOf("radio.search.words.history")),
    SettingIndexEntry("history.save", SettingsSubPage.HISTORY, "radio.history.save", listOf("radio.search.words.history")),
    SettingIndexEntry("history.bringIn", SettingsSubPage.HISTORY, "radio.history.bringIn", listOf("radio.search.words.history")),

    // ---- THIS APP: APPEARANCE & BACKGROUND ----
    SettingIndexEntry("appearance", SettingsSubPage.APPEARANCE, "radio.titles.appearance", listOf("radio.search.words.theme", "radio.search.words.language")),
    SettingIndexEntry("appearance.language", SettingsSubPage.APPEARANCE, "common.language", listOf("radio.search.words.language")),
    SettingIndexEntry("appearance.pressure", SettingsSubPage.APPEARANCE, "radio.appearance.pressure", listOf("radio.search.words.pressure")),
    SettingIndexEntry("appearance.temperature", SettingsSubPage.APPEARANCE, "radio.appearance.temperature", listOf("radio.search.words.temperature")),
    SettingIndexEntry("appearance.theme", SettingsSubPage.APPEARANCE, "radio.appearance.theme", listOf("radio.search.words.theme")),
    SettingIndexEntry("background", SettingsSubPage.BACKGROUND, "radio.titles.background", listOf("radio.search.words.background")),
    SettingIndexEntry("background.strength", SettingsSubPage.BACKGROUND, "radio.background.strength", listOf("radio.search.words.background")),
    SettingIndexEntry("background.scale", SettingsSubPage.BACKGROUND, "radio.background.scale", listOf("radio.search.words.background")),
    SettingIndexEntry("appearance.textSize", SettingsSubPage.APPEARANCE, "radio.appearance.textSize", listOf("radio.search.words.textSize")),
    SettingIndexEntry("appearance.largeEmoji", SettingsSubPage.APPEARANCE, "radio.appearance.largeEmoji", listOf("radio.search.words.emoji")),
    SettingIndexEntry(
        "appearance.holidaySnow",
        SettingsSubPage.APPEARANCE,
        "radio.appearance.holidaySnow",
        listOf("radio.search.words.holiday"),
        onlyWhen = { NewYearSchedule.isHolidaySeason() || NewYearController.state.value.forceSnow }
    ),
    SettingIndexEntry(
        "appearance.holidayFireworks",
        SettingsSubPage.APPEARANCE,
        "radio.appearance.holidayFireworks",
        listOf("radio.search.words.holiday"),
        onlyWhen = { NewYearSchedule.isHolidaySeason() || NewYearController.state.value.forceSnow }
    ),

    // ---- THIS APP: CONNECTION, PIN, WIFI ----
    SettingIndexEntry("connection", SettingsSubPage.CONNECTION, "radio.titles.connection", listOf("radio.search.words.connection")),
    SettingIndexEntry("connection.autoConnect", SettingsSubPage.CONNECTION, "radio.connection.reconnectAtLaunch", listOf("radio.search.words.autoConnect", "radio.search.words.connection")),
    SettingIndexEntry("pin", SettingsSubPage.PIN, "radio.titles.pin", listOf("radio.search.words.pin")),
    SettingIndexEntry("wifi", SettingsSubPage.WIFI, "radio.titles.wifi", listOf("radio.search.words.wifi"), onlyWhen = { it.hasWifi }),
    SettingIndexEntry("connection.share", SettingsSubPage.CONNECTION, "radio.connection.share", listOf("radio.search.words.share"), onlyWhen = { it.canShareRadio }),
    SettingIndexEntry("connection.sharedSettings", SettingsSubPage.CONNECTION, "radio.connection.sharedSettings", listOf("radio.search.words.sharedSettings"), onlyWhen = { it.canShareRadio || it.isThroughPhone }),
    SettingIndexEntry("connection.disconnect", SettingsSubPage.CONNECTION, "radio.connection.disconnect", listOf("radio.search.words.connection")),

    // ---- DIAGNOSTICS & POWER ----
    SettingIndexEntry("air", SettingsSubPage.AIR, "radio.titles.air", listOf("radio.search.words.air")),
    SettingIndexEntry("log", SettingsSubPage.LOG, "radio.titles.log", listOf("radio.search.words.log")),
    SettingIndexEntry("log.record", SettingsSubPage.LOG, "radio.log.record", listOf("radio.search.words.log", "radio.search.words.air")),

    SettingIndexEntry("power", SettingsSubPage.POWER, "radio.titles.power", listOf("radio.search.words.reboot", "radio.search.words.reset", "radio.search.words.forget")),
    SettingIndexEntry("power.reboot", SettingsSubPage.POWER, "radio.power.reboot", listOf("radio.search.words.reboot")),
    SettingIndexEntry("power.off", SettingsSubPage.POWER, "radio.power.off", listOf("radio.search.words.off"), onlyWhen = { it.firmware >= 14 }),
    SettingIndexEntry("power.reset", SettingsSubPage.POWER, "radio.power.reset", listOf("radio.search.words.reset")),
    SettingIndexEntry("power.forget", SettingsSubPage.POWER, "radio.power.forget", listOf("radio.search.words.forget")),

    // ---- ABOUT, PEOPLE, NEWS, REPORT ----
    SettingIndexEntry("about", SettingsSubPage.ABOUT, "radio.titles.about", listOf("radio.search.words.firmware")),
    SettingIndexEntry("news", SettingsSubPage.NEWS, "radio.titles.news", listOf("radio.search.words.news")),
    SettingIndexEntry("about.updates", SettingsSubPage.ABOUT, "app.newBuild.newest", listOf("radio.search.words.news", "radio.search.words.firmware"), onlyWhen = { it.looksForBuilds }),
    SettingIndexEntry("about.privacy", SettingsSubPage.ABOUT, "app.privacy.title", listOf("radio.search.words.place")),
    SettingIndexEntry("people", SettingsSubPage.PEOPLE, "radio.titles.people", listOf("radio.search.words.news")),
    SettingIndexEntry("report", SettingsSubPage.REPORT, "radio.titles.report", listOf("radio.search.words.report"))
)

private val COMBINING_DIACRITICS = Regex("\\p{Mn}+")

/** Fold text for locale-friendly prefix & substring matching (ё -> е, strip diacritics, lowercase). */
fun foldSearchText(raw: String): String {
    val nfd = Normalizer.normalize(raw.lowercase(Locale.ROOT).replace('ё', 'е'), Normalizer.Form.NFD)
    return COMBINING_DIACRITICS.replace(nfd, "").trim()
}

/** Breadcrumb path matching `placeOf` in `apps/web/src/lib/settingsSearch.ts` (e.g. `Connection › Bluetooth`). */
fun settingPlace(page: SettingsSubPage, lang: String = OmmeshI18n.currentLang): String {
    val chain = ArrayList<String>(4)
    var cur: SettingsSubPage? = page
    var guard = 0
    while (cur != null && guard++ < 8) {
        chain.add(OmmeshI18n.t(cur.titleKey, lang = lang))
        cur = RADIO_PARENTS[cur]
    }
    return chain.asReversed().joinToString(" › ")
}

/**
 * Relevance score matching `apps/web/src/lib/settingsSearch.ts`:
 * 100 exact label, 80 label prefix, 60 word-boundary in label, 45 substring in label,
 * 35 place match, 20 synonym/word match.
 */
fun rankSetting(query: String, label: String, place: String, words: String): Int {
    val q = foldSearchText(query)
    if (q.isEmpty()) return 0
    val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val fLabel = foldSearchText(label)
    val fPlace = foldSearchText(place)
    val fWords = foldSearchText(words)
    val combined = "$fLabel $fPlace $fWords"
    if (tokens.any { it !in combined }) return 0

    return when {
        fLabel == q -> 100
        fLabel.startsWith(q) -> 80
        fLabel.split(Regex("[\\s/›·,()\\-]+")).any { it.startsWith(q) } -> 60
        q in fLabel -> 45
        q in fPlace -> 35
        tokens.all { it in fLabel } -> 40
        tokens.any { it in fWords } -> 20
        else -> 15
    }
}

fun findSettings(
    query: String,
    ctx: SettingSearchContext,
    lang: String = OmmeshI18n.currentLang
): List<SettingSearchHit> {
    val q = foldSearchText(query)
    if (q.isEmpty()) return emptyList()
    val hits = ArrayList<SettingSearchHit>()
    for (entry in SETTINGS_INDEX) {
        if (!entry.onlyWhen(ctx)) continue
        val label = OmmeshI18n.t(entry.labelKey, lang = lang)
        val place = settingPlace(entry.page, lang)
        val words = entry.wordsKeys.joinToString(" ") { key ->
            val en = OmmeshI18n.t(key, lang = "en")
            val cur = OmmeshI18n.t(key, lang = lang)
            if (en == cur) cur else "$cur $en"
        }
        val score = rankSetting(q, label, place, words)
        if (score > 0) {
            hits.add(
                SettingSearchHit(
                    entry = entry,
                    label = label,
                    place = place,
                    icon = radioPageIcon(entry.page),
                    score = score
                )
            )
        }
    }
    return hits.sortedWith(
        compareByDescending<SettingSearchHit> { it.score }
            .thenBy { it.label.length }
            .thenBy { it.label.lowercase(Locale.ROOT) }
    )
}

/** Live setting value for search results, matching `settingValue` in `apps/web/src/components/SettingsFind.tsx`. */
private fun settingLiveValue(
    entry: SettingIndexEntry,
    snapshot: SessionSnapshot?,
    lang: String
): String? {
    if (snapshot == null) return null
    return when (entry.id) {
        "name", "name.field" -> snapshot.selfInfo?.name?.takeIf { it.isNotBlank() }
        "frequency.tx" -> snapshot.selfInfo?.txPower?.toString()
        "frequency.region" -> {
            val reg = snapshot.floodRegion?.takeIf { it.isNotBlank() }
            when {
                reg != null -> "#$reg"
                snapshot.deviceInfo != null -> OmmeshI18n.t("radio.region.none", lang = lang)
                else -> null
            }
        }
        "advanced.firmware" -> snapshot.deviceInfo?.firmwareVersion?.takeIf { it.isNotBlank() }
        "pin" -> snapshot.deviceInfo?.blePin?.let { p ->
            if (p == 0) OmmeshI18n.t("radio.connection.blePinRandom", lang = lang)
            else OmmeshI18n.t("radio.connection.blePinValue", "pin" to String.format(Locale.US, "%06d", p), lang = lang)
        }
        "wifi" -> snapshot.wifiState?.let { w ->
            when {
                !w.enabled -> OmmeshI18n.t("radio.connection.wifiOff", lang = lang)
                !w.ip.isNullOrBlank() -> w.ip
                else -> OmmeshI18n.t("radio.connection.wifiAway", lang = lang)
            }
        }
        else -> null
    }
}

@Composable
internal fun SettingsSearchResults(
    query: String,
    hits: List<SettingSearchHit>,
    onPick: (SettingSearchHit) -> Unit,
    snapshot: SessionSnapshot? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    if (hits.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = i18n("radio.search.nothing"),
                color = c.textMuted,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
        }
        return
    }
    val foldedQuery = remember(query) { foldSearchText(query) }
    val markBg = c.warning.copy(alpha = 0.34f)
    OmmeshGroup {
        hits.forEachIndexed { idx, hit ->
            if (idx > 0) OmmeshRowDivider()
            val liveValue = settingLiveValue(hit.entry, snapshot, lang)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onPick(hit) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    MarkedSearchText(
                        text = hit.label,
                        foldedQuery = foldedQuery,
                        textColor = c.text,
                        markBackground = markBg
                    )
                    if (hit.place.isNotBlank() && hit.place != hit.label) {
                        Text(
                            text = hit.place,
                            color = c.textFaint,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                    }
                }
                if (!liveValue.isNullOrBlank()) {
                    Text(
                        text = liveValue,
                        color = c.textMuted,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.End,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 195.dp)
                    )
                }
                OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
            }
        }
    }
}

/**
 * Exact `<mark>` highlighting matching `Marked.tsx` & `screens.css:212-216`:
 * amber 34%-alpha background pill, inheriting foreground text color.
 */
@Composable
private fun MarkedSearchText(
    text: String,
    foldedQuery: String,
    textColor: Color,
    markBackground: Color
) {
    val annotated = remember(text, foldedQuery, textColor, markBackground) {
        val tokens = foldedQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            buildAnnotatedString {
                withStyle(SpanStyle(color = textColor)) { append(text) }
            }
        } else {
            // Map each character index in `text` to its 1-char folded form (preserving exact UTF-16 offsets)
            val foldedChars = CharArray(text.length) { i ->
                val ch = text[i].lowercaseChar()
                if (ch == 'ё') 'е' else ch
            }
            val folded = String(foldedChars)
            val rawRanges = ArrayList<IntRange>()
            for (tok in tokens) {
                var from = 0
                while (from < folded.length) {
                    val at = folded.indexOf(tok, from)
                    if (at < 0) break
                    val end = (at + tok.length).coerceAtMost(text.length)
                    if (end > at) rawRanges.add(at until end)
                    from = at + tok.length.coerceAtLeast(1)
                }
            }
            if (rawRanges.isEmpty()) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = textColor)) { append(text) }
                }
            } else {
                rawRanges.sortBy { it.first }
                val merged = ArrayList<IntRange>()
                for (r in rawRanges) {
                    val last = merged.lastOrNull()
                    if (last != null && r.first <= last.last + 1) {
                        merged[merged.lastIndex] = last.first..maxOf(last.last, r.last)
                    } else {
                        merged.add(r)
                    }
                }
                buildAnnotatedString {
                    var cursor = 0
                    for (r in merged) {
                        if (r.first > cursor) {
                            withStyle(SpanStyle(color = textColor)) {
                                append(text.substring(cursor, r.first))
                            }
                        }
                        val endExcl = (r.last + 1).coerceAtMost(text.length)
                        withStyle(SpanStyle(color = textColor, background = markBackground)) {
                            append(text.substring(r.first, endExcl))
                        }
                        cursor = endExcl
                    }
                    if (cursor < text.length) {
                        withStyle(SpanStyle(color = textColor)) {
                            append(text.substring(cursor))
                        }
                    }
                }
            }
        }
    }
    Text(
        text = annotated,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(min = 0.dp)
    )
}

@Composable
internal fun RadioTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: OmmeshButtonVariant = OmmeshButtonVariant.DEFAULT,
    size: OmmeshButtonSize = OmmeshButtonSize.SM,
    enabled: Boolean = true,
    busy: Boolean = false,
    icon: ImageVector? = null
) {
    val c = LocalOmmeshColors.current
    val textColor = when (variant) {
        OmmeshButtonVariant.PRIMARY -> c.accentContrast
        OmmeshButtonVariant.DANGER -> c.danger
        OmmeshButtonVariant.GHOST -> c.text
        OmmeshButtonVariant.DEFAULT -> c.text
    }
    val textSize = when (size) {
        OmmeshButtonSize.SM -> 12.sp
        OmmeshButtonSize.DEFAULT -> 13.5.sp
        OmmeshButtonSize.LG -> 15.sp
    }
    val iconSize = if (size == OmmeshButtonSize.LG) 17.dp else 15.dp
    OmmeshButton(
        onClick = onClick,
        modifier = modifier,
        variant = variant,
        size = size,
        enabled = enabled,
        busy = busy
    ) {
        if (icon != null) {
            OmmeshIcon(icon, tint = textColor, size = iconSize)
        }
        Text(
            text = text,
            color = textColor,
            fontSize = textSize,
            fontWeight = if (variant == OmmeshButtonVariant.PRIMARY) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

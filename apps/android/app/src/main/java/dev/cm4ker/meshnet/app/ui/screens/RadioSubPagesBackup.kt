package dev.cm4ker.meshnet.app.ui.screens

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Shader
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.BuildConfig
import dev.cm4ker.meshnet.app.model.DomainHelpers
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.RelayShareStatus
import dev.cm4ker.meshnet.app.model.RestorePlanSummary
import dev.cm4ker.meshnet.app.model.McepFeatures
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.radio.BleRelayServer
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.RadioSessionManager
import dev.cm4ker.meshnet.app.session.RadioSlotSummary
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.ChatBackdropCanvas
import dev.cm4ker.meshnet.app.ui.components.NewYearController
import dev.cm4ker.meshnet.app.ui.components.NewYearSchedule
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshConfirmDialog
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshInfoRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectOption
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshSpinner
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitchRow
import dev.cm4ker.meshnet.app.ui.components.formatAgoPhrase
import dev.cm4ker.meshnet.app.ui.components.formatDayLabel
import dev.cm4ker.meshnet.app.ui.theme.AllOmmeshThemes
import dev.cm4ker.meshnet.app.ui.theme.LCD_FONT_SIZE_ADJUST
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.localizedName
import dev.cm4ker.meshnet.app.ui.theme.senderNameColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

// =========================================================================
// BLANK RADIO STRIP (used on RadioHome matching BackupPage.tsx)
// =========================================================================

private const val PREF_BLANK_SEEN_JSON = "ommesh_blank_seen_json"
private const val PREF_KEY_SAVED_JSON = "ommesh_key_saved_at_json"
// Old backup timestamps were written even when the file chooser was cancelled.
internal const val VERIFIED_FULL_BACKUP_PREFIX = "verified_full_backup_at:"

internal fun isBlankRadioCandidate(context: Context, snapshot: SessionSnapshot): Boolean {
    if (snapshot.status != SessionStatus.READY) return false
    val self = snapshot.selfInfo ?: return false
    if (snapshot.contacts.isNotEmpty()) return false
    if (snapshot.channels.size > 1) return false
    if (snapshot.messages.values.any { list -> list.any { it.direction == MessageDirection.OUT } }) {
        return false
    }
    val sp = context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    val seen = sp.getStringSet(PREF_BLANK_SEEN_JSON, emptySet()).orEmpty()
    return self.publicKey.lowercase(Locale.ROOT) !in seen
}

internal fun dismissBlankRadio(context: Context, key: String) {
    val sp = context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    val next = sp.getStringSet(PREF_BLANK_SEEN_JSON, emptySet()).orEmpty() + key.lowercase(Locale.ROOT)
    sp.edit().putStringSet(PREF_BLANK_SEEN_JSON, next).apply()
}

private fun readKeySavedAt(context: Context, key: String): Long? {
    if (key.isBlank()) return null
    val sp = context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    val root = runCatching { JSONObject(sp.getString(PREF_KEY_SAVED_JSON, "{}") ?: "{}") }.getOrNull() ?: return null
    return root.optLong(key.lowercase(Locale.ROOT), 0L).takeIf { it > 0L }
}

internal fun recordKeySavedAt(context: Context, key: String, atMs: Long = System.currentTimeMillis()) {
    if (key.isBlank()) return
    val sp = context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    val root = runCatching { JSONObject(sp.getString(PREF_KEY_SAVED_JSON, "{}") ?: "{}") }.getOrDefault(JSONObject())
    root.put(key.lowercase(Locale.ROOT), atMs)
    sp.edit().putString(PREF_KEY_SAVED_JSON, root.toString()).apply()
}

internal fun readVerifiedFullBackupAt(context: Context, key: String): Long? =
    context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        .getLong(VERIFIED_FULL_BACKUP_PREFIX + key.lowercase(Locale.ROOT), 0L)
        .takeIf { it > 0L }

@Composable
internal fun BlankRadioStrip(
    snapshot: SessionSnapshot,
    onOpenRestore: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val self = snapshot.selfInfo ?: return
    var dismissedTick by remember { mutableIntStateOf(0) }

    // Legacy "moved" markers were written before the destination confirmed its key.
    // They are not evidence that it is safe to reset the source radio.
    val blank = remember(
        snapshot.status, snapshot.selfInfo?.publicKey, snapshot.contacts.size,
        snapshot.channels.size, snapshot.messages.size, dismissedTick
    ) {
        isBlankRadioCandidate(context, snapshot)
    }
    if (blank) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(c.shape(10.dp))
                .background(c.accentSubtle)
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = i18n("radio.backup.blank"),
                color = c.text,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = i18n("radio.backup.restore"),
                color = c.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(c.shape(4.dp))
                    .clickable(onClick = onOpenRestore)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
            OmmeshIconButton(
                onClick = {
                    dismissBlankRadio(context, self.publicKey)
                    dismissedTick++
                },
                size = 28.dp
            ) {
                OmmeshIcon(
                    imageVector = OmmeshIcons.Close,
                    tint = c.textMuted,
                    size = 16.dp,
                    contentDescription = i18n("common.close")
                )
            }
        }
    }
}

// =========================================================================
// 1. BACKUP SUBPAGE ("Copy and move")
// =========================================================================

@Composable
internal fun BackupSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onExportHistoryJson: ((String?) -> Unit) -> Unit,
    onOpenRestore: () -> Unit,
    onOpenKey: () -> Unit,
    onOpenHistory: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val context = LocalContext.current
    val safExporter = LocalSafDocumentExporter.current
    val safBusy = safExporter?.busyKind?.collectAsState()?.value
    val safOutcome = safExporter?.lastOutcome?.collectAsState()?.value
    val prefs by AppSettingsStore.prefs.collectAsState()
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY

    var exporting by remember { mutableStateOf(false) }
    var pendingSaveKey by remember { mutableStateOf(false) }
    var keySavedTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(safOutcome?.seq) {
        val outcome = safOutcome ?: return@LaunchedEffect
        if (outcome.kind == SafExportKind.BACKUP || outcome.kind == SafExportKind.KEY) {
            safExporter?.consumeOutcome(outcome.seq)
            if (outcome.kind == SafExportKind.KEY && outcome.written) {
                keySavedTick++
            }
            onShowToast(OmmeshI18n.t(outcome.toastKey))
        }
    }

    fun launchSaveKey(name: String, publicKey: String, privateKey: String) {
        val payload = JSONObject()
            .put("format", MeshProtocolConsts.KEY_FORMAT)
            .put("version", MeshProtocolConsts.KEY_VERSION)
            .put(
                "saved",
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.format(Date())
            )
            .put("by", "Ommesh ${BuildConfig.VERSION_NAME}")
            .put("name", name)
            .put("publicKey", publicKey)
            .put("privateKey", privateKey)
            .toString(2) + "\n"
        val token = PendingExportStore.stageInMemory(payload)
        if (token == null) {
            onShowToast(OmmeshI18n.t("radio.backup.androidSaveFailed"))
            return
        }
        val launched = safExporter?.launch(
            safeExportFileName("ommesh-key", name),
            PendingSafExport(SafExportKind.KEY, token, radioKey = publicKey)
        ) == true
        if (!launched) {
            PendingExportStore.discardInMemory(token)
            onShowToast(OmmeshI18n.t("radio.backup.androidSaveFailed"))
        }
    }

    LaunchedEffect(snapshot.exportedPrivateKey, pendingSaveKey) {
        val key = snapshot.exportedPrivateKey
        if (pendingSaveKey && !key.isNullOrBlank() && self != null) {
            pendingSaveKey = false
            launchSaveKey(self.name, self.publicKey, key)
        }
    }

    LaunchedEffect(pendingSaveKey) {
        if (pendingSaveKey) {
            delay(5_000L)
            if (pendingSaveKey) {
                pendingSaveKey = false
                onShowToast(OmmeshI18n.t("radio.key.closed"))
            }
        }
    }

    val totalMsgs = remember(snapshot.messages) { snapshot.messages.values.sumOf { it.size } }
    val lastSaved = self?.let { prefs.lastBackupAt(it.publicKey) }
    val keySavedAt = remember(self?.publicKey, keySavedTick) {
        self?.let { readKeySavedAt(context, it.publicKey) }
    }
    val summaryParts = buildList {
        add(i18n(if (!snapshot.exportedPrivateKey.isNullOrBlank()) "radio.backup.hasKey" else "radio.backup.hasNoKey"))
        add(i18n("radio.backup.channels", count = snapshot.channels.size))
        add(i18n("radio.backup.contacts", count = snapshot.contacts.size))
        add(i18n("radio.backup.messages", count = totalMsgs))
    }.joinToString(", ")

    val note = listOfNotNull(
        lastSaved?.let { i18n("radio.backup.savedOn", "when" to formatAgoPhrase(it)) },
        self?.let { i18n("radio.backup.note", "name" to it.name.ifBlank { it.publicKey.take(8) }) }
    ).joinToString(" ").ifBlank { null }

    // Group 1: Whole radio copy & restore
    OmmeshGroup(
        title = self?.name?.takeIf { it.isNotBlank() },
        note = note
    ) {
        Box(modifier = Modifier.settingFlashTarget("backup.save")) {
            OmmeshActionRow(
                label = i18n("radio.backup.save"),
                hint = summaryParts,
                icon = OmmeshIcons.Down,
                busy = exporting || safBusy == SafExportKind.BACKUP,
                disabled = !online || self == null || exporting || safBusy != null,
                onClick = {
                    val radio = self ?: return@OmmeshActionRow
                    val radioName = radio.name
                    exporting = true
                    fun launchBackupPicker(json: String, radioKey: String?, hasValidatedKey: Boolean) {
                        val token = PendingExportStore.stageInMemory(json)
                        if (token == null) {
                            onShowToast(OmmeshI18n.t("radio.backup.androidSaveFailed"))
                            return
                        }
                        val launched = safExporter?.launch(
                            safeExportFileName("ommesh-backup", radioName),
                            PendingSafExport(
                                kind = SafExportKind.BACKUP,
                                token = token,
                                radioKey = radioKey,
                                hasValidatedKey = hasValidatedKey
                            )
                        ) == true
                        if (!launched) {
                            PendingExportStore.discardInMemory(token)
                            onShowToast(OmmeshI18n.t("radio.backup.androidSaveFailed"))
                        }
                    }
                    if (controller != null) {
                        controller.exportFullBackupJson { json, plan ->
                            exporting = false
                            if (json == null || plan == null ||
                                !plan.radioKey.equals(radio.publicKey, ignoreCase = true)
                            ) {
                                onShowToast(OmmeshI18n.t("radio.backup.androidSaveFailed"))
                            } else {
                                launchBackupPicker(json, plan.radioKey, plan.hasPrivateKey)
                            }
                        }
                    } else {
                        onExportHistoryJson { json ->
                            exporting = false
                            if (!json.isNullOrBlank()) {
                                launchBackupPicker(json, null, false)
                            } else {
                                onShowToast(OmmeshI18n.t("radio.backup.androidSaveFailed"))
                            }
                        }
                    }
                }
            )
        }
        OmmeshRowDivider()
        OmmeshActionRow(
            icon = OmmeshIcons.Up,
            label = i18n("radio.backup.restore"),
            hint = i18n("radio.backup.restoreHint"),
            disabled = !online,
            onClick = onOpenRestore
        )
    }

    // Group 2: Only a part (Save key direct action, Restore key, Chat history)
    OmmeshGroup(title = i18n("radio.backup.part")) {
        Box(modifier = Modifier.settingFlashTarget("key.save")) {
            OmmeshActionRow(
                icon = OmmeshIcons.Key,
                label = i18n("radio.key.save"),
                hint = keySavedAt?.let { i18n("radio.key.savedOn", "when" to formatAgoPhrase(it)) }
                    ?: i18n("radio.key.neverSaved"),
                busy = pendingSaveKey || safBusy == SafExportKind.KEY,
                disabled = !online || self == null || controller == null || pendingSaveKey || safBusy != null,
                onClick = {
                    val s = self ?: return@OmmeshActionRow
                    val key = snapshot.exportedPrivateKey
                    if (!key.isNullOrBlank()) {
                        launchSaveKey(s.name, s.publicKey, key)
                    } else {
                        pendingSaveKey = true
                        controller?.exportPrivateKey()
                    }
                }
            )
        }
        OmmeshRowDivider()
        OmmeshLinkRow(
            icon = OmmeshIcons.Up,
            label = i18n("radio.titles.key"),
            hint = i18n("radio.key.restoreHint"),
            onClick = onOpenKey
        )
        OmmeshRowDivider()
        OmmeshLinkRow(
            icon = OmmeshIcons.FileIcon,
            label = i18n("radio.titles.history"),
            hint = i18n("radio.backup.historyHint"),
            onClick = onOpenHistory
        )
    }
}

// =========================================================================
// 2. RESTORE SUBPAGE (interactive checklist; identity changes use the separate key page)
// =========================================================================

private data class BackupFileMeta(
    val appName: String,
    val settingsLabel: String?,
    val channelNames: List<String>
)

private fun parseBackupFileMeta(obj: JSONObject, lang: String): BackupFileMeta {
    val appName = obj.optString("by", "").ifBlank { "Ommesh" }
    val radioObj = obj.optJSONObject("radio")
    val settingsObj = radioObj?.optJSONObject("settings")
    val rfObj = settingsObj?.optJSONObject("radio")
    val presetStr = rfObj?.let { rf ->
        val freqKhz = rf.optLong("frequencyKhz", 0L).takeIf { it > 0L }
            ?: rf.optLong("freqKhz", 0L).takeIf { it > 0L }
        val bwHz = rf.optLong("bandwidthHz", 0L).takeIf { it > 0L }
            ?: rf.optLong("bwHz", 0L).takeIf { it > 0L }
        val sf = rf.optInt("spreadingFactor", 0).takeIf { it > 0 }
            ?: rf.optInt("sf", 0).takeIf { it > 0 }
        val cr = rf.optInt("codingRate", 0).takeIf { it > 0 }
            ?: rf.optInt("cr", 0).takeIf { it > 0 }
        if (freqKhz != null && bwHz != null && sf != null && cr != null) {
            DomainHelpers.presetLabel(freqKhz, bwHz, sf, cr, ru = lang == "ru")
        } else null
    }
    val txStr = if (settingsObj != null && settingsObj.has("txPower") && !settingsObj.isNull("txPower")) {
        OmmeshI18n.t("radio.restore.dbm", "tx" to settingsObj.optInt("txPower"), lang = lang)
    } else null
    val settingsLabel = listOfNotNull(presetStr, txStr).joinToString(" · ").ifBlank { null }

    val channelNames = buildList {
        val arr = radioObj?.optJSONArray("channels")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val name = arr.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                if (name.isNotEmpty()) add(name)
            }
        }
    }
    return BackupFileMeta(
        appName = appName,
        settingsLabel = settingsLabel,
        channelNames = channelNames
    )
}

@Composable
internal fun RestoreSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onOpenKey: () -> Unit,
    onDoneNavigateBack: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY

    var pickedJson by remember(self?.publicKey) { mutableStateOf<String?>(null) }
    var plan by remember(self?.publicKey) { mutableStateOf<RestorePlanSummary?>(null) }
    var fileMeta by remember { mutableStateOf<BackupFileMeta?>(null) }
    var chosenParts by remember { mutableStateOf<Set<String>>(emptySet()) }
    var restoring by remember { mutableStateOf(false) }
    var restoringParts by remember { mutableStateOf<Set<String>>(emptySet()) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val openBackupContract = remember { ActivityResultContracts.OpenDocument() }
    val pickLauncher = rememberLauncherForActivityResult(openBackupContract) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        errorText = null
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val content = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
                if (content.isNullOrBlank()) {
                    return@withContext Triple<String?, RestorePlanSummary?, String?>(
                        null, null, OmmeshI18n.t("radio.backup.notBackup")
                    ) to null
                }
                val parsedObj = runCatching { JSONObject(content) }.getOrNull()
                if (parsedObj == null || parsedObj.optString("format") != "ommesh-backup") {
                    return@withContext Triple<String?, RestorePlanSummary?, String?>(
                        null, null, OmmeshI18n.t("radio.backup.notBackup")
                    ) to null
                }
                if (parsedObj.optInt("version", 1) > 1) {
                    return@withContext Triple<String?, RestorePlanSummary?, String?>(
                        null, null, OmmeshI18n.t("radio.backup.newer")
                    ) to null
                }
                val computed = controller?.planBackupRestore(content)
                if (computed == null) {
                    return@withContext Triple<String?, RestorePlanSummary?, String?>(
                        null, null, OmmeshI18n.t("radio.backup.notBackup")
                    ) to null
                }
                Triple<String?, RestorePlanSummary?, String?>(content, computed, null) to
                    parseBackupFileMeta(parsedObj, lang)
            }
            val (triple, meta) = loaded
            val (content, computed, err) = triple
            if (err != null || content == null || computed == null) {
                errorText = err ?: OmmeshI18n.t("radio.backup.notBackup")
                return@launch
            }
            pickedJson = content
            plan = computed
            fileMeta = meta
            chosenParts = computed.availableParts.toSet()
        }
    }

    if (plan == null) {
        OmmeshGroup(note = i18n("radio.restore.pickNote")) {
            OmmeshActionRow(
                label = i18n("radio.restore.pick"),
                icon = OmmeshIcons.FileIcon,
                disabled = !online,
                onClick = { pickLauncher.launch(arrayOf("application/json", "*/*")) }
            )
        }
        errorText?.let { err ->
            Text(
                text = err,
                color = c.danger,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
        }
        return
    }

    val p = plan!!
    val meta = fileMeta
    val radioLabel = p.radioName.ifBlank { p.radioKey.take(10) }

    // Structured progress step list while writing (matches Web RestoreSteps)
    if (restoring) {
        val steps = remember(restoringParts, p.sameRadio) {
            buildList {
                if ("settings" in restoringParts) add("radio.restore.stepSettings")
                if ("channels" in restoringParts) add("radio.restore.stepChannels")
                if ("contacts" in restoringParts) add("radio.restore.stepContacts")
                if ("chats" in restoringParts || "app" in restoringParts) add("radio.restore.stepChats")
            }
        }
        OmmeshGroup(
            title = i18n("radio.restore.writing", "name" to radioLabel),
            note = i18n("radio.restore.keepNear")
        ) {
            var needDivider = false
            steps.forEachIndexed { idx, stepKey ->
                if (needDivider) OmmeshRowDivider()
                needDivider = true
                val active = idx == 0
                OmmeshLinkRow(
                    leading = {
                        Box(
                            modifier = Modifier.width(20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (active) {
                                OmmeshSpinner(size = 14.dp, color = c.accent)
                            }
                        }
                    },
                    label = i18n(stepKey),
                    value = if (active) i18n("radio.restore.stepNow") else null,
                    showChevron = false,
                    onClick = null
                )
            }
        }
        return
    }

    fun startRestore(partsToRun: Set<String>) {
        val json = pickedJson ?: return
        val expectedKey = self?.publicKey ?: return
        val live = controller ?: return
        restoringParts = partsToRun
        restoring = true
        live.restoreBackupParts(json, partsToRun.toList(), expectedKey) { ok, skippedScoped ->
            restoring = false
            if (ok) {
                val writesRadio = partsToRun.any { it == "settings" || it == "contacts" || it == "channels" }
                onShowToast(if (skippedScoped) OmmeshI18n.tr(
                    "Часть настроек профиля пропущена. После чтения каналов откройте копию под её исходным ключом и выберите только настройки приложения.",
                    "Some profile settings were skipped. Once channels are loaded, reopen the backup under its original identity and select app settings only."
                ) else if (writesRadio) OmmeshI18n.tr(
                    "Команды восстановления отправлены. Проверьте настройки на радио.",
                    "Restore commands sent. Check the settings on the radio."
                ) else OmmeshI18n.t("radio.backup.done"))
                onDoneNavigateBack()
            } else {
                onShowToast(OmmeshI18n.tr(
                    "Восстановление не подтверждено. Проверьте связь и место на телефоне, затем выберите копию снова.",
                    "Restore not confirmed. Check the connection and free space, then select the backup again."
                ))
            }
        }
    }

    // Parts checklist group (Saved {when} in group note; zero orphan top dividers)
    val groupNote = if (p.savedMs > 0L) {
        i18n("radio.restore.from", "when" to formatAgoPhrase(p.savedMs), "app" to (meta?.appName ?: "Ommesh"))
    } else null

    OmmeshGroup(
        title = i18n("radio.restore.whose", "name" to radioLabel),
        note = groupNote
    ) {
        var needDivider = false

        if (p.sameRadio) {
            needDivider = true
            OmmeshInfoRow(
                label = i18n("radio.restore.same", "name" to p.radioName),
                hint = i18n("radio.restore.sameHint"),
                value = ""
            )
        } else if (p.hasPrivateKey) {
            needDivider = true
            OmmeshLinkRow(
                icon = OmmeshIcons.Key,
                label = i18n("radio.titles.key"),
                hint = OmmeshI18n.tr(
                    "Для переноса переписки выберите этот файл на экране ключа. После перезагрузки подключитесь заново и снова откройте копию.",
                    "To move chats, select this file on the key screen. After reboot, reconnect and open the backup again."
                ),
                onClick = onOpenKey
            )
        }

        // 2. Settings (with preset/tx detail & current radio hint)
        if ("settings" in p.availableParts) {
            if (needDivider) OmmeshRowDivider()
            needDivider = true
            val settingsTitle = meta?.settingsLabel?.let {
                i18n("radio.restore.settings", "value" to it)
            } ?: i18n("radio.restore.settingsOnly")
            val currentHint = self?.let { s ->
                val curPreset = DomainHelpers.presetLabel(
                    s.frequencyKhz,
                    s.bandwidthHz,
                    s.spreadingFactor,
                    s.codingRate,
                    ru = lang == "ru"
                )
                val curTx = i18n("radio.restore.dbm", "tx" to s.txPower)
                i18n("radio.restore.now", "value" to "$curPreset · $curTx")
            }
            OmmeshSwitchRow(
                label = settingsTitle,
                hint = currentHint,
                checked = "settings" in chosenParts,
                onCheckedChange = { on ->
                    chosenParts = if (on) chosenParts + "settings" else chosenParts - "settings"
                }
            )
        }

        // 3. Channels (with channel names list hint)
        if ("channels" in p.availableParts) {
            if (needDivider) OmmeshRowDivider()
            needDivider = true
            OmmeshSwitchRow(
                label = i18n("radio.backup.channels", count = p.totalChannels),
                hint = meta?.channelNames?.takeIf { it.isNotEmpty() }?.joinToString(", "),
                checked = "channels" in chosenParts,
                onCheckedChange = { on ->
                    chosenParts = if (on) chosenParts + "channels" else chosenParts - "channels"
                }
            )
        }

        // 4. Contacts (with overflow info)
        if ("contacts" in p.availableParts) {
            if (needDivider) OmmeshRowDivider()
            needDivider = true
            val fit = (p.contactsToAdd - p.overflow).coerceAtLeast(0)
            val label = if (p.overflow > 0) {
                i18n("radio.restore.contactsFit", "fit" to fit, count = p.contactsToAdd)
            } else {
                i18n("radio.backup.contacts", count = p.contactsToAdd)
            }
            val hint = when {
                p.overflow > 0 -> i18n("radio.restore.contactsOver", count = p.overflow)
                p.room != null -> i18n("radio.restore.contactsRoom", "count" to p.room)
                else -> i18n("radio.restore.contactsHint")
            }
            OmmeshSwitchRow(
                label = label,
                hint = hint,
                checked = "contacts" in chosenParts,
                onCheckedChange = { on ->
                    chosenParts = if (on) chosenParts + "contacts" else chosenParts - "contacts"
                }
            )
        }

        // 5. Chats
        if ("chats" in p.availableParts) {
            if (needDivider) OmmeshRowDivider()
            needDivider = true
            OmmeshSwitchRow(
                label = i18n("radio.backup.messages", count = p.messages),
                hint = i18n("radio.restore.messagesHint", count = p.chats),
                checked = "chats" in chosenParts,
                onCheckedChange = { on ->
                    chosenParts = if (on) chosenParts + "chats" else chosenParts - "chats"
                }
            )
        }

        // 6. App settings
        if ("app" in p.availableParts) {
            if (needDivider) OmmeshRowDivider()
            needDivider = true
            OmmeshSwitchRow(
                label = i18n("radio.restore.app"),
                hint = i18n("radio.restore.appHint"),
                checked = "app" in chosenParts,
                onCheckedChange = { on ->
                    chosenParts = if (on) chosenParts + "app" else chosenParts - "app"
                }
            )
        }
    }

    // Footer CTA: single PRIMARY LG button with UpIcon(17dp) matching Web .page-actions
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.End
    ) {
        OmmeshButton(
            variant = OmmeshButtonVariant.PRIMARY,
            size = OmmeshButtonSize.LG,
            enabled = online && controller != null && chosenParts.isNotEmpty(),
            onClick = { startRestore(chosenParts) }
        ) {
            OmmeshIcon(OmmeshIcons.Up, tint = c.accentContrast, size = 17.dp)
            Text(if (!p.sameRadio && p.hasPrivateKey) i18n("radio.restore.withoutKey") else i18n("radio.restore.apply"))
        }
    }

}

// =========================================================================
// 3. HISTORY SUBPAGE (Ommesh JSON + Official MeshCore SQLite .db/.sqlite)
// =========================================================================

private sealed class PendingHistoryImport {
    data class OmmeshJson(
        val json: String,
        val messagesCount: Int,
        val chatsCount: Int,
        val contactsCount: Int,
        val heardCount: Int,
        val fromSec: Long?,
        val toSec: Long?,
        val leftChannels: List<Pair<String, Int>>,
        val leftConsole: Int
    ) : PendingHistoryImport()

    data class MeshcoreSqlite(val tempFile: File, val fileName: String) : PendingHistoryImport()
}

private fun inspectOmmeshHistoryJson(rawText: String, snapshot: SessionSnapshot): PendingHistoryImport.OmmeshJson? {
    val obj = runCatching { JSONObject(rawText) }.getOrNull() ?: return null
    val fmt = obj.optString("format", "")
    if (fmt != "ommesh-history" && fmt != "ommesh-backup") return null
    val histObj = obj.optJSONObject("history") ?: obj
    val msgsArr = histObj.optJSONArray("messages")
    val contactsObj = histObj.optJSONObject("contacts")
    val contactsArr = histObj.optJSONArray("contacts")
    val removedObj = histObj.optJSONObject("removed")
    val removedArr = histObj.optJSONArray("removed")
    val heardArr = histObj.optJSONArray("heard")
    val heardObj = histObj.optJSONObject("heard")

    val existingChIndices = snapshot.channels.map { it.index }.toSet()
    val fileChNames = HashMap<Int, String>()
    val chArr = histObj.optJSONArray("channels") ?: obj.optJSONObject("radio")?.optJSONArray("channels")
    if (chArr != null) {
        for (i in 0 until chArr.length()) {
            val ch = chArr.optJSONObject(i) ?: continue
            val idx = ch.optInt("index", i)
            val name = ch.optString("name", "").trim()
            if (name.isNotEmpty()) fileChNames[idx] = name
        }
    }

    var msgCount = 0
    var leftConsole = 0
    var minSec: Long? = null
    var maxSec: Long? = null
    val chats = HashSet<String>()
    val missingChCounts = LinkedHashMap<String, Int>()

    if (msgsArr != null) {
        for (i in 0 until msgsArr.length()) {
            val m = msgsArr.optJSONObject(i) ?: continue
            val txtType = m.optInt("txtType", 0)
            val conv = m.optString("conversation", "")
            if (txtType == 1 || txtType == 2 || conv.startsWith("cli:")) {
                leftConsole++
                continue
            }
            if (conv.startsWith("ch:")) {
                val chIdx = conv.removePrefix("ch:").toIntOrNull()
                if (chIdx != null && existingChIndices.isNotEmpty() && chIdx !in existingChIndices) {
                    val chLabel = fileChNames[chIdx] ?: "#$chIdx"
                    missingChCounts[chLabel] = (missingChCounts[chLabel] ?: 0) + 1
                    continue
                }
            }
            msgCount++
            if (conv.isNotEmpty()) chats.add(conv)
            val rawTs = m.optLong("timestamp", 0L).takeIf { it > 0L }
                ?: m.optLong("receivedAt", 0L).takeIf { it > 0L }
            if (rawTs != null) {
                val sec = if (rawTs > 10_000_000_000L) rawTs / 1000L else rawTs
                if (minSec == null || sec < minSec) minSec = sec
                if (maxSec == null || sec > maxSec) maxSec = sec
            }
        }
    }

    val contactsCount = (contactsObj?.length() ?: contactsArr?.length() ?: 0) +
        (removedObj?.length() ?: removedArr?.length() ?: 0)
    val heardCount = heardArr?.length() ?: heardObj?.length() ?: 0

    return PendingHistoryImport.OmmeshJson(
        json = rawText,
        messagesCount = msgCount,
        chatsCount = chats.size,
        contactsCount = contactsCount,
        heardCount = heardCount,
        fromSec = minSec,
        toSec = maxSec,
        leftChannels = missingChCounts.entries.map { it.key to it.value },
        leftConsole = leftConsole
    )
}

@Composable
internal fun HistorySubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onExportHistoryJson: ((String?) -> Unit) -> Unit,
    onRestoreBackupJson: (String, (Boolean) -> Unit) -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val safExporter = LocalSafDocumentExporter.current
    val safBusy = safExporter?.busyKind?.collectAsState()?.value
    val safOutcome = safExporter?.lastOutcome?.collectAsState()?.value
    val scope = rememberCoroutineScope()
    val self = snapshot.selfInfo

    var exporting by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<PendingHistoryImport?>(null) }

    LaunchedEffect(safOutcome?.seq) {
        val outcome = safOutcome ?: return@LaunchedEffect
        if (outcome.kind == SafExportKind.HISTORY) {
            safExporter?.consumeOutcome(outcome.seq)
            onShowToast(OmmeshI18n.t(outcome.toastKey))
        }
    }

    val openHistoryContract = remember { ActivityResultContracts.OpenDocument() }
    val openLauncher = rememberLauncherForActivityResult(openHistoryContract) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val inspected = withContext(Dispatchers.IO) {
                runCatching {
                    val temp = File.createTempFile("ommesh_import_", ".bin", context.cacheDir)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        temp.outputStream().use { out -> input.copyTo(out) }
                    } ?: return@runCatching null
                    val head = ByteArray(16)
                    val readLen = temp.inputStream().use { it.read(head) }
                    val magic = if (readLen >= 15) String(head, 0, 15, Charsets.US_ASCII) else ""
                    if (magic == "SQLite format 3") {
                        PendingHistoryImport.MeshcoreSqlite(temp, uri.lastPathSegment ?: "meshcore.db")
                    } else {
                        val text = temp.readText(Charsets.UTF_8)
                        temp.delete()
                        inspectOmmeshHistoryJson(text, snapshot)
                    }
                }.getOrNull()
            }
            if (inspected == null) {
                onShowToast(OmmeshI18n.t("radio.history.notHistory"))
            } else {
                pendingImport = inspected
            }
        }
    }

    val totalMsgs = remember(snapshot.messages) { snapshot.messages.values.sumOf { it.size } }
    val activeChats = remember(snapshot.messages) { snapshot.messages.values.count { it.isNotEmpty() } }
    val totalContacts = snapshot.contacts.size + snapshot.removedContacts.size
    val summary = listOf(
        i18n("radio.history.messages", count = totalMsgs),
        i18n("radio.history.chats", count = activeChats),
        i18n("radio.history.contacts", count = totalContacts)
    ).joinToString(", ")

    OmmeshGroup(
        title = self?.name?.takeIf { it.isNotBlank() },
        note = i18n("radio.history.note")
    ) {
        Box(modifier = Modifier.settingFlashTarget("history.save")) {
            OmmeshActionRow(
                label = i18n("radio.history.save"),
                hint = summary,
                busy = exporting || safBusy == SafExportKind.HISTORY,
                disabled = exporting || safBusy != null,
                onClick = {
                    val radioName = self?.name ?: "radio"
                    exporting = true
                    val finish: (String?) -> Unit = { json ->
                        if (json.isNullOrBlank()) {
                            exporting = false
                            onShowToast(OmmeshI18n.t("radio.history.androidSaveFailed"))
                        } else {
                            ExportDocumentIoScope.launch {
                                val token = PendingExportStore.stageToDisk(appContext.cacheDir, json)
                                withContext(Dispatchers.Main) {
                                    exporting = false
                                    if (token == null) {
                                        onShowToast(OmmeshI18n.t("radio.history.androidSaveFailed"))
                                    } else {
                                        val launched = safExporter?.launch(
                                            safeExportFileName("ommesh-history", radioName),
                                            PendingSafExport(SafExportKind.HISTORY, token)
                                        ) == true
                                        if (!launched) {
                                            ExportDocumentIoScope.launch {
                                                PendingExportStore.discardDisk(appContext.cacheDir, token)
                                            }
                                            onShowToast(OmmeshI18n.t("radio.history.androidSaveFailed"))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (controller != null) controller.exportHistoryJson(finish)
                    else onExportHistoryJson(finish)
                }
            )
        }
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("history.bringIn")) {
            OmmeshActionRow(
                label = i18n("radio.history.bringIn"),
                hint = i18n("radio.history.bringInHint"),
                busy = importing,
                disabled = importing,
                onClick = { openLauncher.launch(arrayOf("*/*")) }
            )
        }
    }

    pendingImport?.let { imp ->
        OmmeshConfirmDialog(
            title = i18n("radio.history.title"),
            confirmLabel = i18n("radio.history.confirm"),
            confirmVariant = OmmeshButtonVariant.PRIMARY,
            onDismiss = {
                if (imp is PendingHistoryImport.MeshcoreSqlite) imp.tempFile.delete()
                pendingImport = null
            },
            onConfirm = {
                pendingImport = null
                importing = true
                when (imp) {
                    is PendingHistoryImport.OmmeshJson -> {
                        onRestoreBackupJson(imp.json) { ok ->
                            importing = false
                            onShowToast(
                                if (ok) OmmeshI18n.t("radio.history.done", count = imp.messagesCount)
                                else OmmeshI18n.t("radio.history.notHistory")
                            )
                        }
                    }
                    is PendingHistoryImport.MeshcoreSqlite -> {
                        if (controller != null) {
                            controller.importMeshcoreSqliteDb(imp.tempFile.absolutePath) { res ->
                                importing = false
                                imp.tempFile.delete()
                                if (res.ok) {
                                    val parts = buildList {
                                        add(OmmeshI18n.t("radio.history.done", count = res.messagesAdded))
                                        if (res.contactsAdded > 0) {
                                            add(OmmeshI18n.t("radio.history.toRemoved", count = res.contactsAdded))
                                        }
                                    }.joinToString(" ")
                                    onShowToast(parts)
                                } else {
                                    onShowToast(res.error ?: OmmeshI18n.t("radio.history.notHistory"))
                                }
                            }
                        } else {
                            importing = false
                            imp.tempFile.delete()
                            onShowToast(OmmeshI18n.t("radio.history.notHistory"))
                        }
                    }
                }
            },
            bodyContent = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (imp) {
                        is PendingHistoryImport.OmmeshJson -> {
                            val source = i18n("radio.history.fromOmmesh")
                            val period = if (imp.fromSec != null && imp.toSec != null) {
                                listOf(formatDayLabel(imp.fromSec), formatDayLabel(imp.toSec))
                                    .distinct()
                                    .joinToString(" – ")
                            } else null
                            Text(
                                text = if (period != null) "$source · $period" else source,
                                color = c.textMuted,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                            val countsLine = buildList {
                                add(i18n("radio.history.messages", count = imp.messagesCount))
                                add(i18n("radio.history.chats", count = imp.chatsCount))
                                add(i18n("radio.history.contacts", count = imp.contactsCount))
                                if (imp.heardCount > 0) {
                                    add(i18n("radio.history.heard", count = imp.heardCount))
                                }
                            }.joinToString(" · ")
                            Text(
                                text = countsLine,
                                color = c.text,
                                fontSize = 13.5.sp,
                                lineHeight = 19.sp
                            )
                            Text(
                                text = i18n("radio.history.body"),
                                color = c.textMuted,
                                fontSize = 13.5.sp,
                                lineHeight = 19.sp
                            )
                            val leftItems = buildList {
                                for ((chName, count) in imp.leftChannels) {
                                    add(i18n("radio.history.leftChannel", "name" to chName, count = count))
                                }
                                if (imp.leftConsole > 0) {
                                    add(i18n("radio.history.leftConsole", count = imp.leftConsole))
                                }
                            }
                            if (leftItems.isNotEmpty()) {
                                Text(
                                    text = "${i18n("radio.history.leftOut")} ${leftItems.joinToString("; ")}.",
                                    color = c.textFaint,
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp
                                )
                            }
                        }
                        is PendingHistoryImport.MeshcoreSqlite -> {
                            Text(
                                text = "${i18n("radio.history.fromMeshcoreApp")} · ${imp.fileName}",
                                color = c.text,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 19.sp
                            )
                            Text(
                                text = i18n("radio.history.body"),
                                color = c.textMuted,
                                fontSize = 13.5.sp,
                                lineHeight = 19.sp
                            )
                        }
                    }
                }
            }
        )
    }
}

// =========================================================================
// 4. APPEARANCE & BACKGROUND SUBPAGES
// =========================================================================

@Composable
internal fun AppearanceSubPage(
    themeId: String,
    appSettings: AppSettings,
    onSelectTheme: (String) -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onOpenBackground: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val prefs by AppSettingsStore.prefs.collectAsState()
    val holidayState by NewYearController.state.collectAsState()
    val showHoliday = NewYearSchedule.isHolidaySeason() || holidayState.forceSnow
    val config = LocalConfiguration.current
    val density = LocalDensity.current

    // Group 1: Language & Units (matches Web LanguageGroup & HEAD Appearance)
    val langPref by OmmeshI18n.preferenceFlow.collectAsState()
    val sysLangName = OmmeshI18n.languageName(OmmeshI18n.systemLanguage())
    val languageOptions = remember(sysLangName, lang) {
        listOf(
            OmmeshSelectOption(
                value = OmmeshI18n.PREF_SYSTEM,
                label = OmmeshI18n.t("common.systemLanguage", "language" to sysLangName, lang = lang)
            ),
            OmmeshSelectOption("ru", OmmeshI18n.languageName("ru")),
            OmmeshSelectOption("en", OmmeshI18n.languageName("en"))
        )
    }
    val pressureOptions = remember(lang) {
        listOf(
            OmmeshSelectOption(OmmeshAppPrefs.UNIT_PRESSURE_HPA, OmmeshI18n.t("node.unit.hectopascal", lang = lang)),
            OmmeshSelectOption(OmmeshAppPrefs.UNIT_PRESSURE_MMHG, OmmeshI18n.t("node.unit.mmHg", lang = lang))
        )
    }
    val tempOptions = remember(lang) {
        listOf(
            OmmeshSelectOption(OmmeshAppPrefs.UNIT_TEMP_C, OmmeshI18n.t("node.unit.celsius", lang = lang)),
            OmmeshSelectOption(OmmeshAppPrefs.UNIT_TEMP_F, OmmeshI18n.t("node.unit.fahrenheit", lang = lang))
        )
    }
    OmmeshGroup {
        Box(modifier = Modifier.settingFlashTarget("appearance.language")) {
            OmmeshSelectRow(
                label = i18n("common.language"),
                value = langPref,
                options = languageOptions,
                onSelect = { AppSettingsStore.setLanguage(it) }
            )
        }
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("appearance.pressure")) {
            OmmeshSelectRow(
                label = i18n("radio.appearance.pressure"),
                value = prefs.unitPressure,
                options = pressureOptions,
                onSelect = { AppSettingsStore.setUnits(pressure = it) }
            )
        }
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("appearance.temperature")) {
            OmmeshSelectRow(
                label = i18n("radio.appearance.temperature"),
                value = prefs.unitTemp,
                options = tempOptions,
                onSelect = { AppSettingsStore.setUnits(temp = it) }
            )
        }
    }

    // Group 2: Theme — Follow system + 3x4 bubble-preview swatches + Background link
    val sortedThemes = remember(lang) {
        val locale = if (lang == "ru") Locale.forLanguageTag("ru") else Locale.US
        AllOmmeshThemes.sortedBy { t ->
            val label = t.localizedName(lang)
            val first = label.firstOrNull()?.code ?: 0
            val group = if (lang == "ru" && first in 0x0400..0x04FF) "0_" else "1_"
            group + label.lowercase(locale)
        }
    }
    OmmeshGroup(title = i18n("radio.appearance.theme")) {
        Column(modifier = Modifier.fillMaxWidth().settingFlashTarget("appearance.theme")) {
            OmmeshSwitchRow(
                label = i18n("common.followSystem"),
                hint = i18n("radio.appearance.themeHint"),
                checked = prefs.followSystemTheme,
                onCheckedChange = { follow ->
                    AppSettingsStore.setFollowSystemTheme(follow)
                    onUpdateSettings(appSettings.copy(followSystemTheme = follow))
                }
            )
            OmmeshRowDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (prefs.followSystemTheme) 0.5f else 1f)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val outerRingShape = c.shape(12.dp)
                val swatchShape = c.shape(10.dp)
                val bubbleShape = c.shape(5.dp)
                sortedThemes.chunked(3).forEach { rowThemes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowThemes.forEach { t ->
                            val selected = !prefs.followSystemTheme && prefs.themeId == t.id
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        AppSettingsStore.setFollowSystemTheme(false)
                                        AppSettingsStore.setTheme(t.id)
                                        onUpdateSettings(appSettings.copy(followSystemTheme = false))
                                        onSelectTheme(t.id)
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (selected) {
                                                Modifier
                                                    .border(2.dp, c.accent, outerRingShape)
                                                    .padding(4.dp)
                                            } else {
                                                Modifier.padding(4.dp)
                                            }
                                        )
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .clip(swatchShape)
                                            .background(t.bg)
                                            .border(1.dp, t.border, swatchShape)
                                            .padding(horizontal = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(0.62f)
                                                .height(9.dp)
                                                .clip(bubbleShape)
                                                .background(t.bubbleIn)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.End)
                                                .fillMaxWidth(0.62f)
                                                .height(9.dp)
                                                .clip(bubbleShape)
                                                .background(t.bubbleOut)
                                        )
                                    }
                                }
                                Text(
                                    text = t.localizedName(lang),
                                    color = c.text,
                                    fontSize = 12.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                        repeat(3 - rowThemes.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("background")) {
            OmmeshLinkRow(
                label = i18n("radio.titles.background"),
                value = backgroundTitle(prefs.chatBackground, lang),
                onClick = onOpenBackground
            )
        }
    }

    // Group 3: Text size slider (7 Web steps) + Follow system + live chat sample + Large emoji
    val textSteps = OmmeshAppPrefs.TEXT_SCALE_STEPS
    val clampedSystemScale = config.fontScale.coerceIn(0.90f, 2.00f)
    val phonePct = "${(clampedSystemScale * 100f).roundToInt()}%"
    val activeScale = if (prefs.followSystemTextSize) clampedSystemScale else prefs.textScale()
    val nearestStepIdx = remember(activeScale, prefs.followSystemTextSize, prefs.textScaleIdx) {
        if (!prefs.followSystemTextSize) {
            prefs.textScaleIdx.coerceIn(0, textSteps.lastIndex)
        } else {
            textSteps.indices.minByOrNull { kotlin.math.abs(textSteps[it] - activeScale) } ?: 1
        }
    }
    val pctText = "${(activeScale * 100f).roundToInt()}%"
    // Fixed visual sizes for 'A' end-caps regardless of user text scale (Web row-parts.css:75-81),
    // keeping Olive LCD's `font-size-adjust` multiplier so Handjet's 'A' stays proportional.
    val lookMult = if (c.look == ThemeLook.LCD) LCD_FONT_SIZE_ADJUST else 1f
    val fixedSmallASp = with(density) { (12f * lookMult).dp.toSp() }
    val fixedLargeASp = with(density) { (20f * lookMult).dp.toSp() }

    OmmeshGroup(
        title = i18n("radio.appearance.textSize"),
        note = i18n("radio.appearance.pinchHint")
    ) {
        Column(modifier = Modifier.fillMaxWidth().settingFlashTarget("appearance.textSize")) {
            OmmeshSwitchRow(
                label = i18n("common.followSystem"),
                hint = i18n("radio.appearance.phoneTextSize", "percent" to phonePct),
                checked = prefs.followSystemTextSize,
                onCheckedChange = { follow ->
                    AppSettingsStore.setFollowSystemTextSize(follow)
                }
            )
            OmmeshRowDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("A", color = c.textMuted, fontSize = fixedSmallASp)
                Slider(
                    value = nearestStepIdx.toFloat(),
                    onValueChange = { v ->
                        val idx = v.roundToInt().coerceIn(0, textSteps.lastIndex)
                        if (prefs.followSystemTextSize) {
                            AppSettingsStore.setFollowSystemTextSize(false)
                        }
                        AppSettingsStore.setTextScaleIdx(idx)
                        onUpdateSettings(appSettings.copy(textScaleIdx = idx))
                    },
                    valueRange = 0f..textSteps.lastIndex.toFloat(),
                    steps = (textSteps.size - 2).coerceAtLeast(0),
                    colors = SliderDefaults.colors(
                        thumbColor = c.accent,
                        activeTrackColor = c.accent,
                        inactiveTrackColor = c.borderStrong
                    ),
                    modifier = Modifier.weight(1f)
                )
                Text("A", color = c.textMuted, fontSize = fixedLargeASp)
                Text(
                    text = pctText,
                    color = c.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.widthIn(min = 42.dp),
                    textAlign = TextAlign.End
                )
            }

            // Live chat sample preview (`.text-sample`) with active ChatBackdropCanvas
            val sampleShape = c.shape(12.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .clip(sampleShape)
                    .background(c.bg)
            ) {
                if (prefs.chatBackground != "none") {
                    ChatBackdropCanvas(
                        background = prefs.chatBackground,
                        isDark = c.isDark,
                        strength = prefs.bgStrength,
                        scale = prefs.bgScale,
                        modifier = Modifier.matchParentSize()
                    )
                }
                SampleChatMessages(
                    includeEmoji = true,
                    largeEmoji = prefs.largeEmoji,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                )
            }
        }
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("appearance.largeEmoji")) {
            OmmeshSwitchRow(
                label = i18n("radio.appearance.largeEmoji"),
                hint = i18n("radio.appearance.largeEmojiHint"),
                checked = prefs.largeEmoji,
                onCheckedChange = { on ->
                    AppSettingsStore.setLargeEmoji(on)
                    onUpdateSettings(appSettings.copy(largeEmoji = on))
                }
            )
        }
    }

    if (showHoliday) {
        OmmeshGroup(title = i18n("radio.appearance.holiday")) {
            Box(modifier = Modifier.settingFlashTarget("appearance.holidaySnow")) {
                OmmeshSwitchRow(
                    label = i18n("radio.appearance.holidaySnow"),
                    hint = i18n("radio.appearance.holidaySnowHint"),
                    checked = prefs.holidaySnow,
                    onCheckedChange = { on ->
                        AppSettingsStore.setHolidaySnow(on)
                    }
                )
            }
        }
    }
}

@Composable
private fun SampleChatMessages(
    includeEmoji: Boolean,
    largeEmoji: Boolean,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val msgBubbleShape = c.shape(8.dp)
    val isLcd = c.look == ThemeLook.LCD
    val isClassic = c.look == ThemeLook.CLASSIC
    val senderColor = if (isLcd) c.bubbleText else senderNameColor("Ridge", darkBubble = c.bubbleIsDark)
    val msgSp = 14.sp
    val metaSp = 11.sp

    fun Modifier.bubbleFrame(outgoing: Boolean): Modifier = when {
        isLcd -> this.border(2.dp, c.borderStrong, msgBubbleShape)
        isClassic -> this.border(1.dp, if (outgoing) c.text else c.border, msgBubbleShape)
        else -> this
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Incoming sample message
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OmmeshAvatar(name = "Ridge", size = 28.dp)
            Column(
                modifier = Modifier
                    .clip(msgBubbleShape)
                    .background(c.bubbleIn)
                    .bubbleFrame(outgoing = false)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Ridge",
                    color = senderColor,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (isLcd) TextDecoration.Underline else TextDecoration.None
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = i18n("radio.appearance.sampleIn"),
                        color = c.bubbleText,
                        fontSize = msgSp,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text("18:04", color = c.bubbleTextFaint, fontSize = metaSp)
                }
            }
        }

        // Outgoing sample message
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Row(
                modifier = Modifier
                    .clip(msgBubbleShape)
                    .background(c.bubbleOut)
                    .bubbleFrame(outgoing = true)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = i18n("radio.appearance.sampleOut"),
                    color = c.bubbleText,
                    fontSize = msgSp,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text("18:05", color = c.bubbleTextFaint, fontSize = metaSp)
            }
        }

        // Emoji sample (jumbo vs bubble)
        if (includeEmoji) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OmmeshAvatar(name = "Ridge", size = 28.dp)
                if (largeEmoji) {
                    Column {
                        Text(
                            text = "Ridge",
                            color = if (isLcd) c.text else senderNameColor("Ridge", darkBubble = c.isDark),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            textDecoration = if (isLcd) TextDecoration.Underline else TextDecoration.None
                        )
                        Text("👍", fontSize = 38.sp)
                        Text("18:05", color = c.textFaint, fontSize = metaSp)
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .clip(msgBubbleShape)
                            .background(c.bubbleIn)
                            .bubbleFrame(outgoing = false)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Ridge",
                            color = senderColor,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            textDecoration = if (isLcd) TextDecoration.Underline else TextDecoration.None
                        )
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("👍", fontSize = msgSp)
                            Text("18:05", color = c.bubbleTextFaint, fontSize = metaSp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BackgroundSubPage(
    onToggleChatBackdrop: (Boolean) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val prefs by AppSettingsStore.prefs.collectAsState()
    val variant = if (c.isDark) "dark" else "light"
    val selectedBg = prefs.chatBackground
    val slidersVisible = selectedBg != "none" || prefs.chatBackgroundOverrides.values.any { it != "none" }

    // Live chat preview card (`.bg-sample`) with 12dp inset & real ChatBackdropCanvas + full bubbles
    OmmeshGroup {
        val sampleShape = c.shape(12.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .clip(sampleShape)
                .background(c.bg)
        ) {
            if (selectedBg != "none") {
                ChatBackdropCanvas(
                    background = selectedBg,
                    isDark = c.isDark,
                    strength = prefs.bgStrength,
                    scale = prefs.bgScale,
                    modifier = Modifier.matchParentSize()
                )
            }
            SampleChatMessages(
                includeEmoji = false,
                largeEmoji = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 16.dp)
            )
        }
    }

    // 3-column grid of all 9 Web backgrounds (136dp tall portrait tiles matching themes.css:60)
    OmmeshGroup(note = i18n("radio.background.chatNote")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val rows = OmmeshAppPrefs.CHAT_BACKGROUNDS.chunked(3)
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { bgId ->
                        BackgroundTile(
                            bgId = bgId,
                            variant = variant,
                            selected = selectedBg == bgId,
                            label = backgroundTitle(bgId, lang),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                AppSettingsStore.setChatBackground(bgId)
                                onToggleChatBackdrop(bgId != "none")
                            }
                        )
                    }
                    repeat(3 - rowItems.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    // Strength (0..100%) and Scale (80..160%) sliders (stay accessible when per-chat overrides exist)
    if (slidersVisible) {
        OmmeshGroup {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .settingFlashTarget("background.strength")
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = i18n("radio.background.strength"),
                    color = c.textMuted,
                    fontSize = 13.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OmmeshIcon(OmmeshIcons.Picture, tint = c.textMuted, size = 14.dp)
                    Slider(
                        value = prefs.bgStrength.toFloat(),
                        onValueChange = { AppSettingsStore.setBgStrength((it / 5f).roundToInt() * 5) },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = c.accent,
                            activeTrackColor = c.accent,
                            inactiveTrackColor = c.borderStrong
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    OmmeshIcon(OmmeshIcons.Picture, tint = c.textMuted, size = 20.dp)
                    Text(
                        text = "${prefs.bgStrength}%",
                        color = c.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End
                    )
                }
            }
            OmmeshRowDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .settingFlashTarget("background.scale")
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = i18n("radio.background.scale"),
                    color = c.textMuted,
                    fontSize = 13.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OmmeshIcon(OmmeshIcons.Picture, tint = c.textMuted, size = 14.dp)
                    Slider(
                        value = prefs.bgScale.toFloat(),
                        onValueChange = { AppSettingsStore.setBgScale((it / 5f).roundToInt() * 5) },
                        valueRange = 80f..160f,
                        colors = SliderDefaults.colors(
                            thumbColor = c.accent,
                            activeTrackColor = c.accent,
                            inactiveTrackColor = c.borderStrong
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    OmmeshIcon(OmmeshIcons.Picture, tint = c.textMuted, size = 20.dp)
                    Text(
                        text = "${prefs.bgScale}%",
                        color = c.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End
                    )
                }
            }
        }
    }
}

@Composable
private fun BackgroundTile(
    bgId: String,
    variant: String,
    selected: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val ringShape = c.shape(12.dp)
    val swatchShape = c.shape(10.dp)
    val targetTilePx = remember(density) { (200f * density).roundToInt().coerceAtLeast(128) }

    val tileBmp by produceState<Bitmap?>(initialValue = null, bgId, variant, targetTilePx) {
        value = if (bgId == "none") null else withContext(Dispatchers.IO) {
            runCatching {
                val raw = context.assets.open("backgrounds/$bgId-$variant.webp").use {
                    BitmapFactory.decodeStream(it)
                } ?: return@runCatching null
                if (raw.width > 0 && raw.width != targetTilePx) {
                    val h = (raw.height.toFloat() * targetTilePx / raw.width).roundToInt().coerceAtLeast(64)
                    val scaled = Bitmap.createScaledBitmap(raw, targetTilePx, h, true)
                    if (scaled !== raw) raw.recycle()
                    scaled
                } else {
                    raw
                }
            }.getOrNull()
        }
    }

    val tilePaint = remember(tileBmp) {
        tileBmp?.let { bmp ->
            android.graphics.Paint().apply {
                isFilterBitmap = true
                alpha = 255
                shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
        }
    }

    Column(
        modifier = modifier.clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (selected) {
                        Modifier
                            .border(2.dp, c.accent, ringShape)
                            .padding(4.dp)
                    } else {
                        Modifier.padding(4.dp)
                    }
                )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(136.dp)
                    .clip(swatchShape)
                    .background(c.bg)
                    .border(1.dp, c.border, swatchShape)
            ) {
                if (tilePaint != null) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawIntoCanvas { canvas ->
                            canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, tilePaint)
                        }
                    }
                }
            }
        }
        Text(
            text = label,
            color = c.text,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

// =========================================================================
// 5. CONNECTION SUBPAGE (Auto-connect, PIN, Wi-Fi, BLE Relay Share, Shared Settings)
// =========================================================================

@Composable
internal fun ConnectionSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    transportLabel: String?,
    onOpenPin: () -> Unit,
    onOpenWifi: () -> Unit,
    onResync: () -> Unit,
    onDisconnect: () -> Unit,
    onShowToast: (String) -> Unit,
    radioSlots: List<RadioSlotSummary> = emptyList(),
    onOpenRadioSwitcher: (() -> Unit)? = null,
    onAddAnotherRadio: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val prefs by AppSettingsStore.prefs.collectAsState()
    val online = snapshot.status == SessionStatus.READY
    val dev = snapshot.deviceInfo
    val fw = dev?.firmwareVerCode ?: 0
    val hasWifi = snapshot.wifiState != null ||
        (snapshot.mcrs?.hasFeature(McepFeatures.WIFI, 1) ?: (fw >= 14))
    val isBleLink = transportLabel?.startsWith("BLE", ignoreCase = true) == true ||
        transportLabel?.contains("Bluetooth", ignoreCase = true) == true

    val linkState by (controller?.linkState?.collectAsState() ?: remember { mutableStateOf(null) })
    val relayStatus by (controller?.relayShareStatus?.collectAsState() ?: remember { mutableStateOf(RelayShareStatus.OFF) })
    val relayError by (controller?.relayShareError?.collectAsState() ?: remember { mutableStateOf<String?>(null) })
    val relayOwnerSlotId by BleRelayServer.shared.ownerSlotIdFlow.collectAsState()
    val relayOwnerName by BleRelayServer.shared.ownerRadioName.collectAsState()
    val sharedByOtherSlot = controller != null && relayOwnerSlotId != null && relayOwnerSlotId != controller.slotId && prefs.shareRadioEnabled
    val canAdvertise = remember(context) { BleRelayServer.isAdvertisingSupported(context) }
    val isThroughPhone = snapshot.peer == "computer"

    val btPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            controller?.setShareRadioEnabled(true)
        } else {
            onShowToast(OmmeshI18n.t("radio.connection.changeFailed", "error" to "Bluetooth"))
        }
    }

    // Group 1: Link status + Reconnect at launch (clean transportLabel matching Web RadioPages.tsx:1453)
    val connectedVal = when {
        online -> transportLabel?.takeIf { it.isNotBlank() } ?: i18n("radio.connection.yes")
        linkState?.reconnecting == true -> i18n("radio.connection.reconnecting")
        else -> i18n("radio.connection.no")
    }
    OmmeshGroup {
        OmmeshInfoRow(
            label = i18n("radio.connection.connected"),
            value = connectedVal
        )
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("connection.autoConnect")) {
            OmmeshSwitchRow(
                label = i18n("radio.connection.reconnectAtLaunch"),
                checked = prefs.autoConnect,
                onCheckedChange = { on ->
                    AppSettingsStore.update { it.copy(autoConnect = on) }
                }
            )
        }
    }

    // Connected through another phone sharing its radio: Shared settings in its own group (Web RadioPages.tsx:1479)
    if (isThroughPhone) {
        OmmeshGroup {
            Box(modifier = Modifier.settingFlashTarget("connection.sharedSettings")) {
                OmmeshSwitchRow(
                    label = i18n("radio.connection.sharedSettings"),
                    hint = i18n("radio.connection.sharedSettingsHint"),
                    checked = prefs.sharedSettingsEnabled,
                    onCheckedChange = { on ->
                        if (controller != null) controller.setSharedSettingsEnabled(on)
                        else AppSettingsStore.update { it.copy(sharedSettingsEnabled = on) }
                    }
                )
            }
        }
    }

    // Group 2: On the radio (only when dev != null; mono IP on Wi-Fi + wifiAway when disconnected)
    if (dev != null) {
        val pinVal = dev.blePin?.let { p ->
            if (p == 0) i18n("radio.connection.blePinRandom")
            else i18n("radio.connection.blePinValue", "pin" to String.format(Locale.US, "%06d", p))
        }
        OmmeshGroup(title = i18n("radio.connection.onRadio")) {
            OmmeshLinkRow(
                icon = OmmeshIcons.Bluetooth,
                label = i18n("radio.titles.pin"),
                value = pinVal,
                onClick = onOpenPin
            )
            if (hasWifi) {
                OmmeshRowDivider()
                val wifi = snapshot.wifiState
                val wifiIp = if (wifi != null && wifi.enabled && wifi.connected && !wifi.ip.isNullOrBlank()) {
                    wifi.ip
                } else null
                val wifiText = when {
                    wifi == null -> null
                    !wifi.enabled -> i18n("radio.connection.wifiOff")
                    wifiIp != null -> null
                    else -> i18n("radio.connection.wifiAway")
                }
                OmmeshLinkRow(
                    icon = OmmeshIcons.Wifi,
                    label = i18n("radio.titles.wifi"),
                    value = wifiText,
                    trailing = if (wifiIp != null) {
                        {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = wifiIp,
                                    color = c.textMuted,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
                            }
                        }
                    } else null,
                    onClick = onOpenWifi
                )
            }
        }
    }

    // Multi-radio management row
    if (onOpenRadioSwitcher != null || onAddAnotherRadio != null) {
        val canAddMore = radioSlots.size < RadioSessionManager.MAX_RADIOS
        OmmeshGroup {
            if (radioSlots.size >= 2 && onOpenRadioSwitcher != null) {
                OmmeshLinkRow(
                    icon = OmmeshIcons.Radio,
                    label = i18n("connect.multi.title"),
                    value = radioSlots.size.toString(),
                    onClick = onOpenRadioSwitcher
                )
                if (canAddMore && onAddAnotherRadio != null) {
                    OmmeshRowDivider()
                }
            }
            if (canAddMore && onAddAnotherRadio != null) {
                OmmeshActionRow(
                    icon = OmmeshIcons.Plus,
                    label = i18n("connect.multi.addAnother"),
                    hint = i18n("connect.multi.addHint"),
                    onClick = onAddAnotherRadio
                )
            }
        }
    }

    // Group 3: Share radio with a computer (direct BLE radio link only; Shared settings shown when Share is ON)
    if (canAdvertise && controller != null && isBleLink && !isThroughPhone) {
        val shareHint = when {
            sharedByOtherSlot -> i18n(
                "radio.connection.sharedByOther",
                "name" to (relayOwnerName?.takeIf { it.isNotBlank() } ?: i18n("connect.rail.theRadio"))
            )
            !relayError.isNullOrBlank() -> relayError
            !prefs.shareRadioEnabled -> null
            relayStatus == RelayShareStatus.CONNECTED -> i18n("radio.connection.computerConnected")
            relayStatus == RelayShareStatus.WAITING -> i18n("radio.connection.waiting")
            else -> null
        }
        OmmeshGroup(note = i18n("radio.connection.shareNote")) {
            Box(modifier = Modifier.settingFlashTarget("connection.share")) {
                OmmeshSwitchRow(
                    label = i18n("radio.connection.share"),
                    hint = shareHint,
                    checked = !sharedByOtherSlot && prefs.shareRadioEnabled,
                    disabled = !online || sharedByOtherSlot,
                    onCheckedChange = { want ->
                        if (!want) {
                            controller.setShareRadioEnabled(false)
                        } else if (BleRelayServer.hasServerPermissions(context)) {
                            controller.setShareRadioEnabled(true)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            btPermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.BLUETOOTH_ADVERTISE,
                                    Manifest.permission.BLUETOOTH_CONNECT
                                )
                            )
                        } else {
                            controller.setShareRadioEnabled(true)
                        }
                    }
                )
            }
            if (prefs.shareRadioEnabled) {
                OmmeshRowDivider()
                Box(modifier = Modifier.settingFlashTarget("connection.sharedSettings")) {
                    OmmeshSwitchRow(
                        label = i18n("radio.connection.sharedSettings"),
                        hint = i18n("radio.connection.sharedSettingsHint"),
                        checked = prefs.sharedSettingsEnabled,
                        onCheckedChange = { on ->
                            controller.setSharedSettingsEnabled(on)
                        }
                    )
                }
            }
        }
    }

    // Group 4: Resync in its own group (no false disconnectNote, no double toast)
    if (online) {
        OmmeshGroup {
            OmmeshActionRow(
                label = i18n("radio.home.resync"),
                disabled = !online,
                onClick = onResync
            )
        }
    }

    // Group 5: Disconnect (non-danger iconless ActionRow under disconnectNote, matching Web RadioPages.tsx:1528-1530)
    OmmeshGroup(note = i18n("radio.connection.disconnectNote")) {
        Box(modifier = Modifier.settingFlashTarget("connection.disconnect")) {
            OmmeshActionRow(
                label = i18n("radio.connection.disconnect"),
                onClick = onDisconnect
            )
        }
    }
}

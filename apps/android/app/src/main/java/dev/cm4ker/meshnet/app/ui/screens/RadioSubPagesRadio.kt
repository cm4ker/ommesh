package dev.cm4ker.meshnet.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.cm4ker.meshnet.app.location.FollowPhoneManager
import dev.cm4ker.meshnet.app.location.LocateProblem
import dev.cm4ker.meshnet.app.location.PhoneLocationStore
import dev.cm4ker.meshnet.app.location.PlaceFormat
import dev.cm4ker.meshnet.app.location.geoBearingDeg
import dev.cm4ker.meshnet.app.location.geoDistanceMeters
import dev.cm4ker.meshnet.app.location.hasValidCoords
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.DomainHelpers
import dev.cm4ker.meshnet.app.model.LppReadingRecord
import dev.cm4ker.meshnet.app.model.McepFeatures
import dev.cm4ker.meshnet.app.model.OwnStats
import dev.cm4ker.meshnet.app.model.RemovedContactRecord
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.KeepReason
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.ReconnectPolicy
import dev.cm4ker.meshnet.app.session.TidyRuleManager
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.NodeReadingsMath
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshChoiceRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshConfirmDialog
import dev.cm4ker.meshnet.app.ui.components.OmmeshField
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshInfoRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshPasswordInput
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshSearchField
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectOption
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.OmmeshSparkline
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitchRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshTextInput
import dev.cm4ker.meshnet.app.ui.components.RegionSheet
import dev.cm4ker.meshnet.app.ui.components.RegionTarget
import dev.cm4ker.meshnet.app.ui.components.SensorUnitMath
import dev.cm4ker.meshnet.app.ui.components.copyToClipboard
import dev.cm4ker.meshnet.app.ui.components.formatAgo
import dev.cm4ker.meshnet.app.ui.components.formatAgoPhrase
import dev.cm4ker.meshnet.app.ui.components.formatNumberRu
import dev.cm4ker.meshnet.app.ui.components.nodeKindRu
import dev.cm4ker.meshnet.app.ui.components.rememberBatteryChemistry
import dev.cm4ker.meshnet.app.ui.components.rememberChosenBatteryType
import dev.cm4ker.meshnet.app.ui.components.readChosenBatteryType
import dev.cm4ker.meshnet.app.ui.components.sharePlainText
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.components.writeBatteryType
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicSunken
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

// =========================================================================
// 1. NAME SUBPAGE
// =========================================================================

@Composable
internal fun NameSubPage(
    snapshot: SessionSnapshot,
    onSetNodeName: (String) -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY

    if (self == null) {
        OfflineNoteBox()
        return
    }

    var name by remember(self.name) { mutableStateOf(self.name) }
    val trimmed = name.trim()
    val bytes = trimmed.toByteArray(Charsets.UTF_8).size
    val emptyErr = trimmed.isEmpty()
    val tooLongErr = bytes > 31
    val dirty = trimmed != self.name
    val canSave = online && dirty && !emptyErr && !tooLongErr
    val errText = when {
        emptyErr -> i18n("radio.name.nameEmpty")
        tooLongErr -> i18n("chats.newChat.nameTooLong", "max" to 31)
        else -> null
    }

    OmmeshGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .settingFlashTarget("name.field")
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OmmeshField(
                label = i18n("radio.name.name"),
                hint = if (errText == null) i18n("radio.name.nameHint") else null
            ) {
                OmmeshTextInput(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = i18n("radio.name.name"),
                    enabled = online,
                    isError = errText != null,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (errText != null || bytes > 24 || dirty) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = errText.orEmpty(),
                        color = c.danger,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "$bytes/31",
                        color = if (tooLongErr) c.danger else c.textFaint,
                        fontSize = 12.sp,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    )
                }
            }
            OmmeshButton(
                onClick = {
                    onSetNodeName(trimmed)
                    onShowToast(OmmeshI18n.t("common.savedToRadio"))
                },
                variant = OmmeshButtonVariant.PRIMARY,
                size = OmmeshButtonSize.DEFAULT,
                enabled = canSave,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = i18n("common.save"))
            }
        }
        if (self.publicKey.isNotEmpty()) {
            OmmeshRowDivider()
            OmmeshLinkRow(
                label = i18n("radio.advanced.publicKey"),
                showChevron = false,
                onClick = {
                    copyToClipboard(context, OmmeshI18n.t("radio.advanced.publicKey"), self.publicKey)
                    onShowToast(OmmeshI18n.t("common.copied"))
                },
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "${self.publicKey.take(16)}…",
                            color = c.textMuted,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1
                        )
                        OmmeshIcon(OmmeshIcons.Copy, tint = c.textFaint, size = 14.dp)
                    }
                }
            )
        }
    }
}

// =========================================================================
// 2. FREQUENCY & POWER SUBPAGE
// =========================================================================

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun FrequencySubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onSetRadioParams: (Int, Int, Int, Int, Boolean?) -> Unit,
    onSetTxPower: (Int) -> Unit,
    onSetPathHashMode: (Int) -> Unit,
    onSetDefaultFloodScope: (String?) -> Unit,
    onStartRegionSurvey: () -> Unit,
    onClearRegionSurvey: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val self = snapshot.selfInfo
    val dev = snapshot.deviceInfo
    val online = snapshot.status == SessionStatus.READY

    LaunchedEffect(online, controller) {
        if (online && snapshot.allowedRepeatFreqs == null) {
            controller?.getAllowedRepeatFreq()
        }
    }

    if (self == null) {
        OfflineNoteBox()
        return
    }

    var submitted by remember(self.publicKey, online) { mutableStateOf<RadioApplyRequest?>(null) }
    val presets = DomainHelpers.radioPresets
    val bandwidths = DomainHelpers.loraBandwidthsHz
    val maxTx = self.maxTxPower.coerceAtLeast(1)

    var freqMhzText by remember(self.frequencyKhz) {
        mutableStateOf(String.format(Locale.US, "%.3f", self.frequencyKhz / 1000.0))
    }
    var bwHz by remember(self.bandwidthHz) { mutableIntStateOf(self.bandwidthHz.toInt()) }
    var sf by remember(self.spreadingFactor) { mutableIntStateOf(self.spreadingFactor) }
    var cr by remember(self.codingRate) { mutableIntStateOf(self.codingRate) }
    var txText by remember(self.txPower) { mutableStateOf(self.txPower.toString()) }
    var repeatOn by remember(dev?.repeatEnabled) { mutableStateOf(dev?.repeatEnabled == true) }
    var hashMode by remember(dev?.pathHashMode) { mutableIntStateOf(dev?.pathHashMode ?: 0) }
    var pickerSheet by remember { mutableStateOf<String?>(null) }
    var confirmApply by remember(self.publicKey, online) { mutableStateOf(false) }
    var regionSheetOpen by remember { mutableStateOf(false) }

    val parsedFreqKhz = remember(freqMhzText) {
        freqMhzText.trim().replace(',', '.').toDoubleOrNull()?.let { (it * 1000.0).roundToInt() }
    }
    val parsedTx = remember(txText) { txText.trim().toIntOrNull() }
    val freqValid = parsedFreqKhz != null && parsedFreqKhz in 150_000..2_500_000
    val txValid = parsedTx != null && parsedTx in -9..maxTx
    val valid = freqValid && txValid
    val repeatSupported = dev?.repeatEnabled != null
    val repeatBandOk = parsedFreqKhz == null || repeatAllowed(parsedFreqKhz, snapshot.allowedRepeatFreqs)
    val effectiveRepeat = if (repeatSupported && repeatBandOk) repeatOn else false

    val freqBwSfCrChanged = parsedFreqKhz != self.frequencyKhz.toInt() ||
        bwHz != self.bandwidthHz.toInt() ||
        sf != self.spreadingFactor ||
        cr != self.codingRate
    val repeatChanged = repeatSupported && effectiveRepeat != (dev?.repeatEnabled == true)
    val hashChanged = dev?.pathHashMode != null && hashMode != dev.pathHashMode
    val txChanged = parsedTx != null && parsedTx != self.txPower
    val dirty = freqBwSfCrChanged || repeatChanged || hashChanged || txChanged

    // Group 1: Presets (pill chips with name + MHz, exact match with HEAD & Web)
    OmmeshGroup(title = i18n("radio.frequency.preset")) {
        val pillShape = c.shape(999.dp)
        val selectedBorder = lerp(c.borderStrong, c.accent, 0.55f)
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .settingFlashTarget("frequency.preset")
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (p in presets) {
                val selected = parsedFreqKhz?.toLong() == p.frequencyKhz &&
                    bwHz.toLong() == p.bandwidthHz &&
                    sf == p.spreadingFactor &&
                    cr == p.codingRate
                val label = if (lang == "ru") p.nameRu else p.nameEn
                Row(
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(pillShape)
                        .background(if (selected) c.accentSubtle else c.bg)
                        .border(1.dp, if (selected) selectedBorder else c.borderStrong, pillShape)
                        .clickable(enabled = online) {
                            freqMhzText = String.format(Locale.US, "%.3f", p.frequencyKhz / 1000.0)
                            bwHz = p.bandwidthHz.toInt()
                            sf = p.spreadingFactor
                            cr = p.codingRate
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = label,
                        color = if (selected) c.accent else c.text,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                    Text(
                        text = String.format(Locale.US, "%.3f", p.frequencyKhz / 1000.0),
                        color = c.textMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }

    // Group 2: Values (matched 34dp height mono inputs + bottom-sheet pickers)
    OmmeshGroup(title = i18n("radio.frequency.values")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .settingFlashTarget("frequency.freq"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(i18n("radio.frequency.frequency"), color = c.textMuted, fontSize = 12.sp, lineHeight = 16.sp)
                    OmmeshTextInput(
                        value = freqMhzText,
                        onValueChange = { freqMhzText = it },
                        placeholder = "869.525",
                        enabled = online,
                        mono = true,
                        isError = !freqValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 34.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .settingFlashTarget("frequency.bw"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(i18n("radio.frequency.bandwidth"), color = c.textMuted, fontSize = 12.sp, lineHeight = 16.sp)
                    FrequencySelectField(
                        value = formatTrimmedDouble(bwHz / 1000.0),
                        enabled = online,
                        onClick = { pickerSheet = "bw" }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .settingFlashTarget("frequency.sf"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(i18n("radio.frequency.spreadingFactor"), color = c.textMuted, fontSize = 12.sp, lineHeight = 16.sp)
                    FrequencySelectField(
                        value = "SF$sf",
                        enabled = online,
                        onClick = { pickerSheet = "sf" }
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .settingFlashTarget("frequency.cr"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(i18n("radio.frequency.codingRate"), color = c.textMuted, fontSize = 12.sp, lineHeight = 16.sp)
                    FrequencySelectField(
                        value = "4/$cr",
                        enabled = online,
                        onClick = { pickerSheet = "cr" }
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .settingFlashTarget("frequency.tx"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = i18n("radio.frequency.txPower", "max" to maxTx),
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                OmmeshTextInput(
                    value = txText,
                    onValueChange = { txText = it },
                    placeholder = "$maxTx",
                    enabled = online,
                    mono = true,
                    isError = !txValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 34.dp)
                )
            }
        }
    }

    // Group 3: Network — Repeat + Route hash (staged for Apply) + Region
    val pathHashSupported = dev?.pathHashMode != null
    val regionSupport = DomainHelpers.regionSupport(dev)
    if (repeatSupported || pathHashSupported || regionSupport.radio) {
        OmmeshGroup(title = i18n("radio.frequency.network")) {
            var first = true
            if (repeatSupported) {
                first = false
                val repeatHint = if (!repeatBandOk && !snapshot.allowedRepeatFreqs.isNullOrEmpty()) {
                    i18n("radio.frequency.repeatOnly", "list" to repeatFreqsText(snapshot.allowedRepeatFreqs))
                } else null
                Box(modifier = Modifier.settingFlashTarget("frequency.repeat")) {
                    OmmeshSwitchRow(
                        label = i18n("radio.frequency.repeat"),
                        hint = repeatHint,
                        checked = effectiveRepeat,
                        disabled = !online || !repeatBandOk,
                        onCheckedChange = { want -> repeatOn = want }
                    )
                }
            }

            if (pathHashSupported) {
                if (!first) OmmeshRowDivider()
                first = false
                val hashOptions = remember(lang) {
                    listOf(0 to 64, 1 to 32, 2 to 21).map { (mode, hops) ->
                        val bytesCount = mode + 1
                        OmmeshSelectOption(
                            value = mode,
                            label = "${OmmeshI18n.t("radio.frequency.hashBytes", count = bytesCount, lang = lang)} · ${OmmeshI18n.t("radio.frequency.hashHops", count = hops, lang = lang)}"
                        )
                    }
                }
                Box(modifier = Modifier.settingFlashTarget("frequency.hash")) {
                    OmmeshSelectRow(
                        label = i18n("radio.frequency.hash"),
                        value = hashMode,
                        options = hashOptions,
                        disabled = !online,
                        onSelect = { mode -> hashMode = mode }
                    )
                }
            }

            if (regionSupport.radio) {
                if (!first) OmmeshRowDivider()
                val regionVal = snapshot.floodRegion?.takeIf { it.isNotBlank() }?.let { "#$it" }
                    ?: i18n("radio.region.none")
                Box(modifier = Modifier.settingFlashTarget("frequency.region")) {
                    OmmeshLinkRow(
                        label = i18n("radio.region.title"),
                        value = regionVal,
                        disabled = !online,
                        onClick = { regionSheetOpen = true }
                    )
                }
            }
        }
    }

    submitted?.let { request ->
        val message = when (request.outcome(snapshot)) {
            RadioReadback.UNVERIFIED -> i18n("radio.frequency.unverified")
            RadioReadback.MATCH -> i18n("radio.frequency.verified")
            RadioReadback.DIFFERENT -> {
                // Editors are drafts. Show the reported values separately when they differ.
                val reported = mutableListOf<String>()
                if (snapshot.radioSelfReads > request.previousSelfReads) {
                    if (request.modem != null) {
                        reported += i18n(
                            "radio.frequency.reportedModem",
                            "freq" to String.format(Locale.US, "%.3f", self.frequencyKhz / 1000.0),
                            "bw" to String.format(Locale.US, "%.3f", self.bandwidthHz / 1000.0).trimEnd('0').trimEnd('.'),
                            "sf" to self.spreadingFactor, "cr" to self.codingRate
                        )
                    }
                    if (request.tx != null) reported += i18n("radio.restore.dbm", "tx" to self.txPower)
                }
                if (snapshot.radioDeviceReads > request.previousDeviceReads) {
                    if (request.repeat != null && dev?.repeatEnabled != null) {
                        reported += i18n("radio.frequency.repeat") + ": " + i18n(if (dev.repeatEnabled) "common.on" else "common.off")
                    }
                    if (request.hash != null && dev?.pathHashMode != null) {
                        reported += i18n("radio.frequency.hash") + ": " + i18n("radio.frequency.hashBytes", count = dev.pathHashMode + 1)
                    }
                }
                i18n("radio.frequency.different", "values" to reported.joinToString(" · "))
            }
        }
        Text(message, color = c.textMuted, modifier = Modifier.padding(horizontal = 12.dp))
    }

    // Page actions: Revert + Apply (exact match with HEAD & Web `.page-actions`)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (dirty) {
            OmmeshButton(
                onClick = {
                    submitted = null
                    freqMhzText = String.format(Locale.US, "%.3f", self.frequencyKhz / 1000.0)
                    bwHz = self.bandwidthHz.toInt()
                    sf = self.spreadingFactor
                    cr = self.codingRate
                    txText = self.txPower.toString()
                    repeatOn = dev?.repeatEnabled == true
                    hashMode = dev?.pathHashMode ?: 0
                },
                variant = OmmeshButtonVariant.DEFAULT,
                size = OmmeshButtonSize.DEFAULT
            ) {
                Text(i18n("radio.frequency.revert"))
            }
        }
        OmmeshButton(
            onClick = { confirmApply = true },
            enabled = dirty && valid && online,
            variant = OmmeshButtonVariant.PRIMARY,
            size = OmmeshButtonSize.LG
        ) {
            Text(i18n("radio.frequency.apply"))
        }
    }

    // Picker bottom sheet for BW / SF / CR
    val activePicker = pickerSheet
    if (activePicker != null) {
        ModalBottomSheet(
            onDismissRequest = { pickerSheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            contentColor = c.text,
            shape = c.sheetShape(),
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 20.dp)
            ) {
                OmmeshSheetGrab()
                val sheetTitle = when (activePicker) {
                    "bw" -> i18n("radio.frequency.bandwidth")
                    "sf" -> i18n("radio.frequency.spreadingFactor")
                    else -> i18n("radio.frequency.codingRate")
                }
                Text(
                    text = sheetTitle,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    when (activePicker) {
                        "bw" -> bandwidths.forEachIndexed { idx, bw ->
                            val bwInt = bw.toInt()
                            if (idx > 0) OmmeshRowDivider()
                            OmmeshChoiceRow(
                                label = formatTrimmedDouble(bw / 1000.0),
                                checked = bwHz == bwInt,
                                onSelect = { bwHz = bwInt; pickerSheet = null }
                            )
                        }
                        "sf" -> (5..12).forEachIndexed { idx, v ->
                            if (idx > 0) OmmeshRowDivider()
                            OmmeshChoiceRow(
                                label = "SF$v",
                                checked = sf == v,
                                onSelect = { sf = v; pickerSheet = null }
                            )
                        }
                        else -> (5..8).forEachIndexed { idx, v ->
                            if (idx > 0) OmmeshRowDivider()
                            OmmeshChoiceRow(
                                label = "4/$v",
                                checked = cr == v,
                                onSelect = { cr = v; pickerSheet = null }
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmApply && online && dirty && valid && parsedFreqKhz != null) {
        val confirmNotes = buildList {
            if (freqBwSfCrChanged) add(i18n("radio.frequency.confirmBody"))
            if (repeatChanged) {
                add(i18n(if (effectiveRepeat) "radio.frequency.repeatOn" else "radio.frequency.repeatOff"))
            }
            if (hashChanged) {
                add(
                    if (hashMode > 0) {
                        i18n(
                            "radio.frequency.hashLonger",
                            "size" to i18n("radio.frequency.hashBytes", count = hashMode + 1)
                        )
                    } else {
                        i18n("radio.frequency.hashShorter")
                    }
                )
            }
            if (isEmpty()) add(i18n("radio.frequency.confirmBody"))
        }
        OmmeshConfirmDialog(
            title = i18n("radio.frequency.confirmTitle"),
            confirmLabel = i18n("radio.frequency.apply"),
            onConfirm = {
                confirmApply = false
                val changeModem = freqBwSfCrChanged || repeatChanged
                submitted = RadioApplyRequest(
                    modem = if (changeModem) ModemParams(parsedFreqKhz, bwHz, sf, cr) else null,
                    tx = parsedTx.takeIf { txChanged },
                    repeat = effectiveRepeat.takeIf { changeModem && repeatSupported },
                    hash = hashMode.takeIf { hashChanged },
                    previousSelfReads = snapshot.radioSelfReads,
                    previousDeviceReads = snapshot.radioDeviceReads
                )
                if (changeModem) {
                    onSetRadioParams(
                        parsedFreqKhz,
                        bwHz,
                        sf,
                        cr,
                        if (repeatSupported) effectiveRepeat else null
                    )
                }
                if (txChanged) onSetTxPower(parsedTx)
                if (hashChanged) onSetPathHashMode(hashMode)
            },
            onDismiss = { confirmApply = false },
            bodyContent = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    confirmNotes.forEach { line ->
                        Text(
                            text = line,
                            color = c.textMuted,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp
                        )
                    }
                }
            }
        )
    }

    if (regionSheetOpen) {
        RegionSheet(
            snapshot = snapshot,
            target = RegionTarget.Radio,
            onSetRadioRegion = { next ->
                onSetDefaultFloodScope(next)
                regionSheetOpen = false
            },
            onSetChannelRegion = { _, _ -> },
            onAskRegions = onStartRegionSurvey,
            onClearSurvey = onClearRegionSurvey,
            onSavedToRadio = { onShowToast(OmmeshI18n.t("common.savedToRadio")) },
            onDismiss = { regionSheetOpen = false }
        )
    }
}

@Composable
private fun FrequencySelectField(
    value: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val shape = c.shape(4.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .alpha(if (enabled) 1f else 0.6f)
            .clip(shape)
            .background(if (isClassic) c.elevated else c.bg)
            .let { m -> if (isClassic) m.ommeshClassicSunken(c) else m.border(1.dp, c.borderStrong, shape) }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = value,
            color = if (enabled) c.text else c.textFaint,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        OmmeshIcon(OmmeshIcons.ChevronDown, tint = c.textMuted, size = 14.dp)
    }
}

// =========================================================================
// 3. OWN READINGS & SENSORS SUBPAGE (All 27 Cayenne LPP types + Sparklines)
// =========================================================================

private data class OwnTileUi(
    val id: String,
    val label: String,
    val badge: String? = null,
    val value: String,
    val unit: String? = null,
    val sub: String? = null,
    val subWarning: Boolean = false,
    val stale: Boolean = false,
    val subActionLabel: String? = null,
    val onSubAction: (() -> Unit)? = null,
    val low: Boolean = false,
    val wide: Boolean = false,
    val sparkValues: List<Double>? = null,
    val sparkTimes: List<Long>? = null,
    val sparkUnit: String = "",
    val sparkDigits: Int = 2,
    val sparkDay: Boolean = false,
    val clearLineKey: String? = null,
    val onClick: (() -> Unit)? = null
)

internal data class OwnNoiseFreshness(
    val timestamp: String?,
    val noNewReading: Boolean,
    val sub: String
)

internal fun formatOwnReadingStamp(
    atMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    lang: String = OmmeshI18n.currentLang,
    timeZone: TimeZone = TimeZone.getDefault()
): String? {
    if (atMs <= 0L) return null
    val calAt = Calendar.getInstance(timeZone).apply { timeInMillis = atMs }
    val calNow = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
    val sameDay = calAt.get(Calendar.YEAR) == calNow.get(Calendar.YEAR) &&
        calAt.get(Calendar.DAY_OF_YEAR) == calNow.get(Calendar.DAY_OF_YEAR)
    val loc = if (lang == OmmeshI18n.LANG_RU) Locale.forLanguageTag("ru") else Locale.US
    val pattern = if (sameDay) "HH:mm:ss" else "d MMM, HH:mm"
    return SimpleDateFormat(pattern, loc).apply { this.timeZone = timeZone }.format(Date(atMs))
}

internal fun resolveOwnNoiseFreshness(
    stats: OwnStats,
    nowMs: Long = System.currentTimeMillis(),
    lang: String = OmmeshI18n.currentLang,
    timeZone: TimeZone = TimeZone.getDefault()
): OwnNoiseFreshness {
    val stamp = formatOwnReadingStamp(stats.radioAtMs, nowMs = nowMs, lang = lang, timeZone = timeZone)
    val noNewReading = stats.radioFailedAtMs > 0L && stats.radioFailedAtMs >= stats.radioAtMs
    val sub = if (noNewReading) {
        OmmeshI18n.t("node.readings.noNewReading", lang = lang)
    } else {
        OmmeshI18n.t("node.readings.quieter", lang = lang)
    }
    return OwnNoiseFreshness(
        timestamp = stamp,
        noNewReading = noNewReading,
        sub = sub
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OwnReadingsSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onRefreshOwnReadings: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onShowToast: (String, String?, (() -> Unit)?) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val unitTemp = appPrefs.unitTemp
    val unitPressure = appPrefs.unitPressure
    val prefs = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY

    // Auto-refresh every 30s while open, matching Web NodeReadings.tsx#OwnReadings
    LaunchedEffect(online) {
        if (!online) return@LaunchedEffect
        onRefreshOwnReadings()
        while (true) {
            delay(30_000L)
            onRefreshOwnReadings()
        }
    }

    // Keep relative timestamps and day rollovers moving while the screen stays open.
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    if (self == null) {
        OfflineNoteBox()
        return
    }

    val selfKey = self.publicKey.lowercase(Locale.ROOT)
    val chosenBattery = rememberChosenBatteryType(prefs, selfKey)
    val batteryType = rememberBatteryChemistry(prefs, selfKey)
    var showBatterySheet by remember { mutableStateOf(false) }
    var clearLineTarget by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }

    val followMap by FollowPhoneManager.statusByRadio.collectAsState()
    val hasGps = followMap[self.publicKey]?.gps == true || snapshot.customVars["gps"] == "1"
    val phoneState by PhoneLocationStore.state.collectAsState()
    val phoneFix = phoneState.fix

    // Own telemetry & reading histories are keyed under "self" in Rust core & Web
    val ownTel = snapshot.telemetry["self"]
        ?: snapshot.telemetry[selfKey]
        ?: snapshot.telemetry[self.publicKey]
    val readings = ownTel?.readings.orEmpty()
    val battHistory = snapshot.batteryHistory["self"]
        ?: snapshot.batteryHistory[selfKey]
        ?: snapshot.batteryHistory[self.publicKey]
        ?: emptyList()
    val readingHistory = snapshot.readingHistory["self"]
        ?: snapshot.readingHistory[selfKey]
        ?: snapshot.readingHistory[self.publicKey]
        ?: emptyMap()
    val lineOwnerKey = if (
        snapshot.telemetry.containsKey("self") ||
        snapshot.batteryHistory.containsKey("self") ||
        snapshot.readingHistory.containsKey("self") ||
        (!snapshot.batteryHistory.containsKey(selfKey) && !snapshot.readingHistory.containsKey(selfKey))
    ) "self" else selfKey

    val latestMv = snapshot.battery?.batteryMv?.takeIf { it > 0 }
        ?: NodeReadingsMath.selfVoltsMv(readings)
    val steadyMv = latestMv?.let { NodeReadingsMath.steadyMv(battHistory, it) }
    val stats = snapshot.ownStats
    val latestAtMs = maxOf(
        ownTel?.atMs ?: 0L,
        stats.atMs,
        stats.radioAtMs,
        battHistory.lastOrNull()?.atMs ?: 0L
    )
    val effectiveNowMs = maxOf(nowMs, latestAtMs, stats.radioAtMs)

    // Top summary 2-col tiles: Battery, Noise, On air %, Uptime (matching Web NodeReadings.tsx:354-366)
    val topTiles = remember(steadyMv, battHistory, batteryType, chosenBattery, stats, effectiveNowMs, lang) {
        val list = ArrayList<OwnTileUi>()
        if (steadyMv != null && steadyMv > 0) {
            val weekText = NodeReadingsMath.batteryWeekRange(battHistory)?.let { rng ->
                OmmeshI18n.t("node.readings.week", "range" to rng, lang = lang)
            }
            val sparkVals = battHistory.takeIf { it.size >= 2 }?.map { it.mv / 1000.0 }
            val sparkTimes = battHistory.takeIf { it.size >= 2 }?.map { it.atMs }
            if (batteryType == "none") {
                list.add(
                    OwnTileUi(
                        id = "readings.battery",
                        label = OmmeshI18n.t("radio.readings.voltage", lang = lang),
                        value = formatNumberRu(steadyMv / 1000.0, 2),
                        unit = OmmeshI18n.t("node.unit.volt", lang = lang),
                        sub = listOfNotNull(NodeReadingsMath.batteryTypeLabel("none", lang), weekText).joinToString(" · "),
                        low = false,
                        wide = false,
                        sparkValues = sparkVals,
                        sparkTimes = sparkTimes,
                        sparkUnit = OmmeshI18n.t("node.unit.volt", lang = lang),
                        sparkDigits = 2,
                        sparkDay = false,
                        clearLineKey = if (battHistory.size > 1) "battery" else null,
                        onClick = { showBatterySheet = true }
                    )
                )
            } else {
                val pct = DomainHelpers.batteryPercent(batteryType, steadyMv) ?: 0
                val low = NodeReadingsMath.lowCharge(steadyMv, batteryType)
                val kind = NodeReadingsMath.batteryTypeLabel(chosenBattery ?: batteryType, lang)
                list.add(
                    OwnTileUi(
                        id = "readings.battery",
                        label = OmmeshI18n.t("node.readings.battery", lang = lang),
                        value = "$pct",
                        unit = OmmeshI18n.t("node.unit.percent", lang = lang),
                        sub = listOfNotNull(NodeReadingsMath.voltsText(steadyMv), kind, weekText).joinToString(" · "),
                        low = low,
                        wide = false,
                        sparkValues = sparkVals,
                        sparkTimes = sparkTimes,
                        sparkUnit = OmmeshI18n.t("node.unit.volt", lang = lang),
                        sparkDigits = 2,
                        sparkDay = false,
                        clearLineKey = if (battHistory.size > 1) "battery" else null,
                        onClick = { showBatterySheet = true }
                    )
                )
            }
        }
        stats.noiseFloor?.let { nf ->
            val noiseFreshness = resolveOwnNoiseFreshness(stats, nowMs = effectiveNowMs, lang = lang)
            list.add(
                OwnTileUi(
                    id = "readings.noise",
                    label = OmmeshI18n.t("node.readings.noise", lang = lang),
                    badge = noiseFreshness.timestamp,
                    value = nf.toString(),
                    unit = OmmeshI18n.t("node.unit.dbm", lang = lang),
                    sub = noiseFreshness.sub,
                    subWarning = noiseFreshness.noNewReading,
                    stale = noiseFreshness.noNewReading
                )
            )
        }
        if (stats.txAirSecs != null && stats.uptimeSecs != null) {
            val pctVal = if (stats.uptimeSecs > 0L) {
                formatNumberRu((stats.txAirSecs.toDouble() / stats.uptimeSecs.toDouble()) * 100.0, 1)
            } else "—"
            val subText = if (stats.rxAirSecs != null) {
                OmmeshI18n.t(
                    "node.status.txRx",
                    "tx" to NodeReadingsMath.durationRu(stats.txAirSecs),
                    "rx" to NodeReadingsMath.durationRu(stats.rxAirSecs),
                    lang = lang
                )
            } else {
                OmmeshI18n.t(
                    "node.status.tx",
                    "time" to NodeReadingsMath.durationRu(stats.txAirSecs),
                    lang = lang
                )
            }
            list.add(
                OwnTileUi(
                    id = "readings.air",
                    label = OmmeshI18n.t("node.readings.onAir", lang = lang),
                    value = pctVal,
                    unit = OmmeshI18n.t("node.unit.percent", lang = lang),
                    sub = subText
                )
            )
        }
        stats.uptimeSecs?.let { up ->
            list.add(
                OwnTileUi(
                    id = "readings.uptime",
                    label = OmmeshI18n.t("node.readings.uptime", lang = lang),
                    value = NodeReadingsMath.durationRu(up)
                )
            )
        }
        list
    }

    // Channel subsections (skipBattery = true: exclude channel 1 voltage)
    val channelSets = remember(readings) {
        readings
            .filterNot { it.channel == NodeReadingsMath.SELF_CHANNEL && it.type == "voltage" }
            .groupBy { it.channel }
            .toSortedMap()
            .entries
            .map { (ch, list) -> ch to list }
    }

    val groupTitle = if (latestAtMs > 0L) {
        i18n("node.readings.titleAgo", "time" to formatAgo(latestAtMs / 1000L, effectiveNowMs))
    } else {
        i18n("node.readings.title")
    }
    val readNote = i18n("radio.sensors.read", "time" to formatAgoPhrase(latestAtMs.takeIf { it > 0L }, effectiveNowMs))

    // Group 1: Single primary Readings group (top tiles + channel subsections + Refresh action row)
    OmmeshGroup(title = groupTitle, note = readNote) {
        if (topTiles.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
            ) {
                OwnTilesGrid(tiles = topTiles)
            }
        }
        if (channelSets.isNotEmpty()) {
            if (topTiles.isNotEmpty()) OmmeshRowDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .settingFlashTarget("readings.sensors")
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                channelSets.forEach { (ch, chList) ->
                    val sectionTitle = NodeReadingsMath.setTitleRu(ch, chList)
                    val tiles = remember(ch, chList, unitTemp, unitPressure, readingHistory, phoneFix, lang) {
                        buildChannelOwnTiles(
                            channel = ch,
                            channelReadings = chList,
                            unitTemp = unitTemp,
                            unitPressure = unitPressure,
                            readingHistory = readingHistory,
                            phoneLat = phoneFix?.lat,
                            phoneLon = phoneFix?.lon,
                            lang = lang,
                            onCopyGps = { text ->
                                copyToClipboard(context, OmmeshI18n.t("radio.readings.place"), text)
                                onShowToast(OmmeshI18n.t("common.copied"), null, null)
                            },
                            onOpenLine = { lineKey, lineTitle ->
                                clearLineTarget = Triple(lineKey, lineTitle, true)
                            }
                        )
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 4.dp),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = sectionTitle,
                                color = c.text,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = i18n("radio.readings.channel", "channel" to ch),
                                color = c.textFaint,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                        OwnTilesGrid(tiles = tiles)
                    }
                }
            }
        }
        if (topTiles.isEmpty() && channelSets.isEmpty()) {
            OmmeshInfoRow(label = i18n("radio.readings.none"), value = "—")
        }
        OmmeshRowDivider()
        OmmeshActionRow(
            label = i18n("node.readings.refresh"),
            disabled = !online,
            onClick = onRefreshOwnReadings
        )
    }

    // Group 2: Who may ask -> Privacy (matching Web NodeReadings.tsx:377-388, no Shield icon)
    val baseMode = self.telemetryModeBase
    val effLoc = minOf(self.telemetryModeLocation, baseMode)
    val effEnv = minOf(self.telemetryModeEnvironment, baseMode)
    val whoValue = if (hasGps) {
        i18n(
            "radio.sensors.whoValue",
            "battery" to telemLabel(baseMode, lang).lowercase(OmmeshI18n.currentLocale),
            "location" to telemLabel(effLoc, lang).lowercase(OmmeshI18n.currentLocale),
            "sensors" to telemLabel(effEnv, lang).lowercase(OmmeshI18n.currentLocale)
        )
    } else {
        i18n(
            "radio.sensors.whoValueNoGps",
            "battery" to telemLabel(baseMode, lang).lowercase(OmmeshI18n.currentLocale),
            "sensors" to telemLabel(effEnv, lang).lowercase(OmmeshI18n.currentLocale)
        )
    }
    OmmeshGroup {
        OmmeshLinkRow(
            label = i18n("radio.sensors.who"),
            hint = whoValue,
            onClick = onOpenPrivacy
        )
    }

    // Battery type & clear history sheet
    if (showBatterySheet && latestMv != null && steadyMv != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val nowText = NodeReadingsMath.voltsText(latestMv)
        val meanText = NodeReadingsMath.voltsText(steadyMv)
        ModalBottomSheet(
            onDismissRequest = { showBatterySheet = false },
            sheetState = sheetState,
            containerColor = c.elevated,
            contentColor = c.text,
            shape = c.sheetShape(),
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 20.dp)
            ) {
                OmmeshSheetGrab()
                Text(
                    text = i18n("node.readings.typeTitle", "name" to self.name.ifBlank { self.publicKey.take(8) }),
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(
                    note = i18n("node.readings.typeNote"),
                    onSheet = true
                ) {
                    OmmeshInfoRow(
                        label = i18n("node.readings.typeNow"),
                        value = nowText,
                        hint = if (meanText != nowText) i18n("node.readings.typeMean", "volts" to meanText) else null
                    )
                    val types = remember(lang) { NodeReadingsMath.batteryTypes(lang) }
                    types.forEach { opt ->
                        OmmeshRowDivider()
                        val preview = if (opt.id != "none") {
                            DomainHelpers.batteryPercent(opt.id, steadyMv)?.let { "$it ${i18n("node.unit.percent")}" }
                        } else null
                        OmmeshChoiceRow(
                            label = opt.label,
                            hint = opt.hint,
                            value = preview,
                            checked = chosenBattery == opt.id,
                            onSelect = {
                                writeBatteryType(prefs, selfKey, opt.id)
                                showBatterySheet = false
                            }
                        )
                    }
                }
                if (battHistory.size > 1 && controller != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    OmmeshGroup(onSheet = true) {
                        OmmeshActionRow(
                            label = i18n("node.readings.clearLine"),
                            hint = i18n("node.readings.clearLineWeek", count = battHistory.size),
                            icon = OmmeshIcons.Trash,
                            onClick = {
                                showBatterySheet = false
                                val toastText = NodeReadingsMath.clearedLineToastRu("battery", batteryType)
                                controller.restartReadingLine(lineOwnerKey, "battery") { backup ->
                                    onShowToast(
                                        toastText,
                                        if (backup != null) OmmeshI18n.t("common.undo") else null,
                                        if (backup != null) ({ controller.restoreNodeReadings(backup) }) else null
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    // Clear voltage/current day sparkline sheet
    clearLineTarget?.let { (lineKey, lineTitle, isDay) ->
        val count = readingHistory[lineKey]?.size ?: 0
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { clearLineTarget = null },
            sheetState = sheetState,
            containerColor = c.elevated,
            contentColor = c.text,
            shape = c.sheetShape(),
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp)
            ) {
                OmmeshSheetGrab()
                Text(
                    text = i18n("node.readings.lineTitle", "what" to lineTitle, "name" to self.name),
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    OmmeshActionRow(
                        label = i18n("node.readings.clearLine"),
                        hint = i18n(if (isDay) "node.readings.clearLineDay" else "node.readings.clearLineWeek", count = count),
                        icon = OmmeshIcons.Trash,
                        onClick = {
                            clearLineTarget = null
                            if (controller != null) {
                                val toastText = NodeReadingsMath.clearedLineToastRu(lineKey, batteryType)
                                controller.restartReadingLine(lineOwnerKey, lineKey) { backup ->
                                    onShowToast(
                                        toastText,
                                        if (backup != null) OmmeshI18n.t("common.undo") else null,
                                        if (backup != null) ({ controller.restoreNodeReadings(backup) }) else null
                                    )
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun OwnTilesGrid(tiles: List<OwnTileUi>) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        var i = 0
        while (i < tiles.size) {
            val first = tiles[i]
            if (first.wide) {
                OwnTileCell(tile = first, modifier = Modifier.fillMaxWidth())
                i += 1
            } else {
                val second = tiles.getOrNull(i + 1)?.takeUnless { it.wide }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OwnTileCell(
                        tile = first,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    if (second != null) {
                        OwnTileCell(
                            tile = second,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                        i += 2
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                        i += 1
                    }
                }
            }
        }
    }
}

@Composable
private fun OwnTileCell(tile: OwnTileUi, modifier: Modifier = Modifier) {
    val c = LocalOmmeshColors.current
    val groupBg = if (c.look == ThemeLook.CLASSIC) c.elevated else c.panel
    val tileBg = lerp(groupBg, c.text, 0.05f)
    val tileShape = c.shape(8.dp)
    val valueColor = when {
        tile.low -> c.warning
        tile.stale -> c.textMuted
        else -> c.text
    }
    val unitColor = when {
        tile.low -> c.warning
        tile.stale -> c.textFaint
        else -> c.textMuted
    }

    Column(
        modifier = modifier
            .clip(tileShape)
            .background(tileBg)
            .settingFlashTarget(tile.id)
            .let { m -> if (tile.onClick != null) m.clickable(onClick = tile.onClick) else m }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (!tile.badge.isNullOrBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = tile.label,
                    color = c.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = tile.badge,
                    color = c.textFaint,
                    fontSize = 11.sp,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
            }
        } else {
            Text(
                text = tile.label,
                color = c.textMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (tile.low) {
                OmmeshIcon(
                    imageVector = OmmeshIcons.Alert,
                    tint = c.warning,
                    size = 15.dp,
                    modifier = Modifier.padding(bottom = 3.dp)
                )
            }
            Text(
                text = tile.value,
                color = valueColor,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!tile.unit.isNullOrBlank()) {
                Text(
                    text = tile.unit,
                    color = unitColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }
        }
        if (tile.sparkValues != null && tile.sparkTimes != null && tile.sparkValues.size >= 2) {
            OmmeshSparkline(
                values = tile.sparkValues,
                times = tile.sparkTimes,
                unit = tile.sparkUnit,
                digits = tile.sparkDigits,
                day = tile.sparkDay,
                dotBgColor = tileBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
            )
        }
        if (!tile.sub.isNullOrBlank() || tile.subActionLabel != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!tile.sub.isNullOrBlank()) {
                    Text(
                        text = tile.sub,
                        color = if (tile.subWarning) c.warning else c.textFaint,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                if (tile.subActionLabel != null && tile.onSubAction != null) {
                    Text(
                        text = tile.subActionLabel,
                        color = c.accent,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier
                            .clip(c.shape(4.dp))
                            .clickable(onClick = tile.onSubAction)
                    )
                }
            }
        }
    }
}

private fun buildChannelOwnTiles(
    channel: Int,
    channelReadings: List<LppReadingRecord>,
    unitTemp: String,
    unitPressure: String,
    readingHistory: Map<String, List<dev.cm4ker.meshnet.app.model.ReadingSampleRecord>>,
    phoneLat: Double?,
    phoneLon: Double?,
    lang: String,
    onCopyGps: (String) -> Unit,
    onOpenLine: (lineKey: String, title: String) -> Unit
): List<OwnTileUi> {
    val out = ArrayList<OwnTileUi>()
    val isSelfCh = channel == NodeReadingsMath.SELF_CHANNEL
    val volts = channelReadings.firstOrNull { it.type == "voltage" }
    val amps = channelReadings.firstOrNull { it.type == "current" }
    val isSupply = !isSelfCh && volts?.value != null && amps?.value != null
    if (isSupply) {
        val rawPower = channelReadings.firstOrNull { it.type == "power" }?.value ?: 0.0
        val watts = NodeReadingsMath.powerWatts(channel, rawPower, channelReadings)
        val isMw = abs(watts) < 1.0
        out.add(
            OwnTileUi(
                id = "readings.supply_$channel",
                label = OmmeshI18n.t("radio.readings.power", lang = lang),
                value = if (isMw) (watts * 1000.0).roundToInt().toString() else formatNumberRu(watts, 2),
                unit = OmmeshI18n.t(if (isMw) "node.unit.milliwatt" else "node.unit.watt", lang = lang),
                sub = "${NodeReadingsMath.voltsDoubleText(volts!!.value!!)} × ${NodeReadingsMath.ampsText(amps!!.value!!)}",
                wide = true
            )
        )
    }
    channelReadings.forEachIndexed { idx, r ->
        if (isSupply && r.type == "power") return@forEachIndexed
        val isFirstOfType = channelReadings.indexOfFirst { it.type == r.type } == idx
        out.add(
            buildLppOwnTile(
                reading = r,
                channelReadings = channelReadings,
                isSelfCh = isSelfCh,
                isFirstOfType = isFirstOfType,
                unitTemp = unitTemp,
                unitPressure = unitPressure,
                readingHistory = readingHistory,
                phoneLat = phoneLat,
                phoneLon = phoneLon,
                lang = lang,
                onCopyGps = onCopyGps,
                onOpenLine = onOpenLine
            )
        )
    }
    return out
}

/**
 * Formats ALL 27 Cayenne LPP sensor types matching `apps/web/src/components/Readings.tsx:14-42`!
 */
private fun buildLppOwnTile(
    reading: LppReadingRecord,
    channelReadings: List<LppReadingRecord>,
    isSelfCh: Boolean,
    isFirstOfType: Boolean,
    unitTemp: String,
    unitPressure: String,
    readingHistory: Map<String, List<dev.cm4ker.meshnet.app.model.ReadingSampleRecord>>,
    phoneLat: Double?,
    phoneLon: Double?,
    lang: String,
    onCopyGps: (String) -> Unit,
    onOpenLine: (lineKey: String, title: String) -> Unit
): OwnTileUi {
    val v = reading.value
    val dayKey = "${reading.channel}:${reading.type}"
    val sinceMs = System.currentTimeMillis() - NodeReadingsMath.DAY_MS
    val dayHistory = if (isFirstOfType && (reading.type == "voltage" || reading.type == "current")) {
        readingHistory[dayKey].orEmpty().filter { it.atMs > sinceMs }
    } else emptyList()
    val hasDaySpark = dayHistory.size >= 2

    return when (reading.type) {
        "temperature" -> {
            val converted = v?.let { SensorUnitMath.temperatureIn(it, unitTemp) }
            val unit = OmmeshI18n.t(SensorUnitMath.temperatureUnitKey(unitTemp), lang = lang)
            OwnTileUi(
                id = if (isSelfCh) "readings.board" else "readings.temp_${reading.channel}",
                label = if (isSelfCh) OmmeshI18n.t("radio.readings.board", lang = lang)
                else OmmeshI18n.t("radio.readings.temperature", lang = lang),
                value = converted?.let { formatNumberRu(it, 1, 0) } ?: "—",
                unit = unit,
                sub = if (isSelfCh) OmmeshI18n.t("radio.readings.boardHint", lang = lang) else null
            )
        }
        "humidity" -> OwnTileUi(
            id = "readings.hum_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.humidity", lang = lang),
            value = v?.let { formatNumberRu(it, 1, 0) } ?: "—",
            unit = OmmeshI18n.t("node.unit.percent", lang = lang)
        )
        "barometer" -> {
            val converted = v?.let { SensorUnitMath.pressureIn(it, unitPressure) }
            val unit = OmmeshI18n.t(SensorUnitMath.pressureUnitKey(unitPressure), lang = lang)
            OwnTileUi(
                id = "readings.baro_${reading.channel}",
                label = OmmeshI18n.t("radio.readings.barometer", lang = lang),
                value = converted?.let { formatNumberRu(it, if (unitPressure == OmmeshAppPrefs.UNIT_PRESSURE_MMHG) 0 else 1) } ?: "—",
                unit = unit
            )
        }
        "voltage" -> {
            val title = OmmeshI18n.t("radio.readings.voltage", lang = lang)
            OwnTileUi(
                id = "readings.volt_${reading.channel}",
                label = title,
                value = v?.let { formatNumberRu(it, 2) } ?: "—",
                unit = OmmeshI18n.t("node.unit.volt", lang = lang),
                wide = false,
                sparkValues = if (hasDaySpark) dayHistory.map { it.value } else null,
                sparkTimes = if (hasDaySpark) dayHistory.map { it.atMs } else null,
                sparkUnit = OmmeshI18n.t("node.unit.volt", lang = lang),
                sparkDigits = 2,
                sparkDay = true,
                clearLineKey = if (hasDaySpark) dayKey else null,
                onClick = if (hasDaySpark) ({ onOpenLine(dayKey, title) }) else null
            )
        }
        "current" -> {
            val title = OmmeshI18n.t("radio.readings.current", lang = lang)
            val isMa = v != null && abs(v) < 1.0
            val sparkMilli = hasDaySpark && dayHistory.all { abs(it.value) < 1.0 }
            OwnTileUi(
                id = "readings.curr_${reading.channel}",
                label = title,
                value = when {
                    v == null -> "—"
                    isMa -> (v * 1000.0).roundToInt().toString()
                    else -> formatNumberRu(v, 2)
                },
                unit = OmmeshI18n.t(if (isMa) "node.unit.milliampere" else "node.unit.ampere", lang = lang),
                wide = false,
                sparkValues = if (hasDaySpark) dayHistory.map { if (sparkMilli) (it.value * 1000.0).roundToInt().toDouble() else it.value } else null,
                sparkTimes = if (hasDaySpark) dayHistory.map { it.atMs } else null,
                sparkUnit = OmmeshI18n.t(if (sparkMilli) "node.unit.milliampere" else "node.unit.ampere", lang = lang),
                sparkDigits = if (sparkMilli) 0 else 2,
                sparkDay = true,
                clearLineKey = if (hasDaySpark) dayKey else null,
                onClick = if (hasDaySpark) ({ onOpenLine(dayKey, title) }) else null
            )
        }
        "power" -> {
            val watts = v?.let { NodeReadingsMath.powerWatts(reading.channel, it, channelReadings) }
            val isMw = watts != null && abs(watts) < 1.0
            OwnTileUi(
                id = "readings.pow_${reading.channel}",
                label = OmmeshI18n.t("radio.readings.power", lang = lang),
                value = when {
                    watts == null -> "—"
                    isMw -> (watts * 1000.0).roundToInt().toString()
                    else -> formatNumberRu(watts, 2)
                },
                unit = OmmeshI18n.t(if (isMw) "node.unit.milliwatt" else "node.unit.watt", lang = lang)
            )
        }
        "energy" -> OwnTileUi(
            id = "readings.energy_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.energy", lang = lang),
            value = v?.let { OmmeshI18n.t("radio.readings.kwh", "value" to formatNumberRu(it, 3), lang = lang) } ?: "—"
        )
        "luminosity" -> OwnTileUi(
            id = "readings.lux_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.luminosity", lang = lang),
            value = v?.roundToInt()?.toString() ?: "—",
            unit = OmmeshI18n.t("node.unit.lux", lang = lang)
        )
        "altitude" -> OwnTileUi(
            id = "readings.alt_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.altitude", lang = lang),
            value = v?.let { OmmeshI18n.t("common.meters", "value" to it.roundToInt(), lang = lang) } ?: "—"
        )
        "distance" -> OwnTileUi(
            id = "readings.dist_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.distance", lang = lang),
            value = v?.let { OmmeshI18n.t("common.meters", "value" to formatNumberRu(it, 3), lang = lang) } ?: "—"
        )
        "frequency" -> OwnTileUi(
            id = "readings.freq_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.frequency", lang = lang),
            value = v?.let { OmmeshI18n.t("radio.readings.hz", "value" to formatNumberRu(it, 1), lang = lang) } ?: "—"
        )
        "percentage" -> OwnTileUi(
            id = "readings.pct_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.percentage", lang = lang),
            value = v?.roundToInt()?.toString() ?: "—",
            unit = OmmeshI18n.t("node.unit.percent", lang = lang)
        )
        "concentration" -> OwnTileUi(
            id = "readings.conc_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.concentration", lang = lang),
            value = v?.roundToInt()?.toString() ?: "—",
            unit = "ppm"
        )
        "direction" -> OwnTileUi(
            id = "readings.dir_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.direction", lang = lang),
            value = v?.let { "${it.roundToInt()}° ${ReconnectPolicy.compassLocalized(it, lang)}" } ?: "—"
        )
        "presence" -> OwnTileUi(
            id = "readings.pres_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.presence", lang = lang),
            value = OmmeshI18n.t(if ((v ?: 0.0) != 0.0) "common.yes" else "common.no", lang = lang)
        )
        "switch", "digitalIn", "digitalOut" -> OwnTileUi(
            id = "readings.${reading.type}_${reading.channel}",
            label = NodeReadingsMath.lppLabelRu(reading.type),
            value = OmmeshI18n.t(if ((v ?: 0.0) != 0.0) "common.on" else "common.off", lang = lang)
        )
        "analogIn", "analogOut", "genericSensor" -> OwnTileUi(
            id = "readings.${reading.type}_${reading.channel}",
            label = NodeReadingsMath.lppLabelRu(reading.type),
            value = v?.let { formatNumberRu(it, 2) } ?: "—"
        )
        "accelerometer" -> OwnTileUi(
            id = "readings.acc_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.accelerometer", lang = lang),
            value = "${formatNumberRu(reading.x ?: 0.0, 2)}, ${formatNumberRu(reading.y ?: 0.0, 2)}, ${formatNumberRu(reading.z ?: 0.0, 2)}",
            unit = "g",
            wide = true
        )
        "gyrometer" -> OwnTileUi(
            id = "readings.gyro_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.gyrometer", lang = lang),
            value = "${formatNumberRu(reading.x ?: 0.0, 1)}, ${formatNumberRu(reading.y ?: 0.0, 1)}, ${formatNumberRu(reading.z ?: 0.0, 1)}",
            unit = "°/s",
            wide = true
        )
        "colour" -> OwnTileUi(
            id = "readings.col_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.colour", lang = lang),
            value = reading.colourHex ?: "—"
        )
        "unixTime" -> OwnTileUi(
            id = "readings.unix_${reading.channel}",
            label = OmmeshI18n.t("radio.readings.unixTime", lang = lang),
            value = v?.let { formatDateTimeShort(it.toLong() * 1000L, lang) } ?: "—",
            wide = true
        )
        "gps" -> {
            val lat = reading.lat
            val lon = reading.lon
            val valid = lat != null && lon != null && hasValidCoords(lat, lon)
            val coordStr = if (valid) String.format(Locale.US, "%.6f, %.6f", lat, lon) else null
            val displayCoords = if (valid) "${formatNumberRu(lat!!, 4)}, ${formatNumberRu(lon!!, 4)}" else null
            val subParts = ArrayList<String>()
            reading.alt?.let { alt ->
                subParts.add(OmmeshI18n.t("radio.readings.height", "value" to alt.roundToInt(), lang = lang))
            }
            if (valid && phoneLat != null && phoneLon != null && hasValidCoords(phoneLat, phoneLon)) {
                val distKm = geoDistanceMeters(phoneLat, phoneLon, lat!!, lon!!) / 1000.0
                if (distKm > 0.05) {
                    val brg = geoBearingDeg(phoneLat, phoneLon, lat, lon)
                    subParts.add(
                        "${ReconnectPolicy.formatDistanceLocalized(distKm, lang)} ${ReconnectPolicy.compassLocalized(brg, lang)}"
                    )
                }
            }
            OwnTileUi(
                id = "readings.gps_${reading.channel}",
                label = OmmeshI18n.t("radio.readings.place", lang = lang),
                value = displayCoords ?: OmmeshI18n.t("radio.readings.noFix", lang = lang),
                sub = subParts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                subActionLabel = if (coordStr != null) OmmeshI18n.t("radio.readings.copy", lang = lang) else null,
                onSubAction = if (coordStr != null) ({ onCopyGps(coordStr) }) else null,
                wide = true
            )
        }
        else -> OwnTileUi(
            id = "readings.unk_${reading.channel}_${reading.type}",
            label = NodeReadingsMath.lppLabelRu(reading.type),
            value = v?.let { formatNumberRu(it, 2) } ?: OmmeshI18n.t("radio.readings.unknownType", "code" to reading.type, lang = lang)
        )
    }
}

private fun telemLabel(mode: Int, lang: String): String = when (mode) {
    MeshProtocolConsts.TELEM_ALLOW_ALL -> OmmeshI18n.t("radio.telemetry.anyone", lang = lang)
    MeshProtocolConsts.TELEM_ALLOW_FLAGS -> OmmeshI18n.t("radio.telemetry.trusted", lang = lang)
    else -> OmmeshI18n.t("radio.telemetry.nobody", lang = lang)
}

// =========================================================================
// 4. CONTACTS & REMOVED SUBPAGES + CLEAN-UP SHEET
// =========================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContactsSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onRemoveContact: (String) -> Unit,
    onOpenRemoved: () -> Unit,
    onShowToast: (String, String?, (() -> Unit)?) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY

    LaunchedEffect(online, controller) {
        if (online && snapshot.autoAddConfig == null) {
            controller?.getAutoAddConfig()
        }
    }

    if (self == null) {
        OfflineNoteBox()
        return
    }

    val autoCfg = snapshot.autoAddConfig
    val manualBit = (self.manualAddContacts and 1) != 0
    val cfgBits = autoCfg?.config ?: 0
    val kindBits = cfgBits and MeshProtocolConsts.AUTO_ADD_KIND_BITS
    val overwrite = (cfgBits and MeshProtocolConsts.AUTO_ADD_OVERWRITE_OLDEST) != 0
    val maxHops = autoCfg?.maxHops ?: 0

    // Firmware semantics matching ContactsPages.tsx:53-56:
    // manual==0 -> "every"; manual==1 && kindBits!=0 -> "kinds"; manual==1 && kindBits==0 -> "manual"
    val keepMode = when {
        !manualBit -> "every"
        autoCfg != null && kindBits != 0 -> "kinds"
        else -> "manual"
    }

    var starDialogContacts by remember { mutableStateOf<List<ContactRecord>?>(null) }
    var cleanUpOpen by remember { mutableStateOf(false) }

    fun writeManual(newManual: Boolean) {
        val nextManual = (self.manualAddContacts and 1.inv()) or (if (newManual) 1 else 0)
        controller?.setOtherParams(
            manualAdd = nextManual,
            telemBase = self.telemetryModeBase,
            telemLoc = self.telemetryModeLocation,
            telemEnv = self.telemetryModeEnvironment,
            advertLoc = self.advertLocPolicy,
            multiAcks = self.multiAcks
        )
    }

    fun writeAutoCfg(newCfg: Int, newHops: Int = maxHops) {
        controller?.setAutoAddConfig(newCfg, newHops)
    }

    // Group 1: New nodes (compact SelectRows matching Web ContactsPages.tsx:105-148)
    OmmeshGroup(
        title = i18n("contacts.newNodes.title"),
        note = if (autoCfg == null) i18n("contacts.newNodes.oldFirmware") else i18n("contacts.newNodes.note")
    ) {
        val keepOptions = remember(autoCfg != null, lang) {
            buildList {
                add(OmmeshSelectOption("every", OmmeshI18n.t("contacts.newNodes.every", lang = lang)))
                if (autoCfg != null) {
                    add(OmmeshSelectOption("kinds", OmmeshI18n.t("contacts.newNodes.kinds", lang = lang)))
                }
                add(OmmeshSelectOption("manual", OmmeshI18n.t("contacts.newNodes.manual", lang = lang)))
            }
        }
        Box(modifier = Modifier.settingFlashTarget("contacts.keep")) {
            OmmeshSelectRow(
                label = i18n("contacts.newNodes.keep"),
                value = keepMode,
                options = keepOptions,
                disabled = !online || controller == null,
                onSelect = { next ->
                    writeManual(next != "every")
                    if (autoCfg != null && next == "kinds" && kindBits == 0) {
                        writeAutoCfg(cfgBits or MeshProtocolConsts.AUTO_ADD_CHAT or MeshProtocolConsts.AUTO_ADD_ROOM)
                    } else if (autoCfg != null && next == "manual" && kindBits != 0) {
                        writeAutoCfg(cfgBits and MeshProtocolConsts.AUTO_ADD_KIND_BITS.inv())
                    }
                    onShowToast(OmmeshI18n.t("common.savedToRadio"), null, null)
                }
            )
        }

        // Per-kind toggles when "Only these kinds" is active
        if (autoCfg != null && keepMode == "kinds") {
            OmmeshRowDivider()
            Column(modifier = Modifier.settingFlashTarget("contacts.kinds")) {
                listOf(
                    MeshProtocolConsts.AUTO_ADD_CHAT to "contacts.kind.people",
                    MeshProtocolConsts.AUTO_ADD_REPEATER to "contacts.kind.repeaters",
                    MeshProtocolConsts.AUTO_ADD_ROOM to "contacts.kind.rooms",
                    MeshProtocolConsts.AUTO_ADD_SENSOR to "contacts.kind.sensors"
                ).forEachIndexed { idx, (bit, key) ->
                    if (idx > 0) OmmeshRowDivider()
                    val on = (cfgBits and bit) != 0
                    OmmeshSwitchRow(
                        label = i18n(key),
                        checked = on,
                        disabled = !online || controller == null,
                        onCheckedChange = { checked ->
                            val nextBits = if (checked) cfgBits or bit else cfgBits and bit.inv()
                            writeAutoCfg(nextBits)
                            onShowToast(OmmeshI18n.t("common.savedToRadio"), null, null)
                        }
                    )
                }
            }
        }

        // Max hops
        if (autoCfg != null && keepMode != "manual") {
            OmmeshRowDivider()
            val hopOptions = remember(maxHops, lang) {
                val base = listOf(0, 1, 2, 3, 4, 6)
                val choices = if (maxHops in base) base else base + maxHops
                choices.map { hops ->
                    val lbl = when (hops) {
                        0 -> OmmeshI18n.t("contacts.hops.any", lang = lang)
                        1 -> OmmeshI18n.t("contacts.hops.direct", lang = lang)
                        else -> OmmeshI18n.t("contacts.hops.upTo", count = hops - 1, lang = lang)
                    }
                    OmmeshSelectOption(hops, lbl)
                }
            }
            Box(modifier = Modifier.settingFlashTarget("contacts.howFar")) {
                OmmeshSelectRow(
                    label = i18n("contacts.newNodes.howFar"),
                    value = maxHops,
                    options = hopOptions,
                    disabled = !online || controller == null,
                    onSelect = { hops ->
                        writeAutoCfg(cfgBits, hops)
                        onShowToast(OmmeshI18n.t("common.savedToRadio"), null, null)
                    }
                )
            }
        }

        // When memory is full (compact SelectRow)
        if (autoCfg != null) {
            OmmeshRowDivider()
            val fullOptions = remember(lang) {
                listOf(
                    OmmeshSelectOption("drop", OmmeshI18n.t("contacts.newNodes.drop", lang = lang)),
                    OmmeshSelectOption("replace", OmmeshI18n.t("contacts.newNodes.replace", lang = lang))
                )
            }
            Box(modifier = Modifier.settingFlashTarget("contacts.whenFull")) {
                OmmeshSelectRow(
                    label = i18n("contacts.newNodes.whenFull"),
                    value = if (overwrite) "replace" else "drop",
                    options = fullOptions,
                    disabled = !online || controller == null,
                    onSelect = { choice ->
                        val wantReplace = choice == "replace"
                        if (wantReplace != overwrite) {
                            val nextBits = if (wantReplace) {
                                cfgBits or MeshProtocolConsts.AUTO_ADD_OVERWRITE_OLDEST
                            } else {
                                cfgBits and MeshProtocolConsts.AUTO_ADD_OVERWRITE_OLDEST.inv()
                            }
                            writeAutoCfg(nextBits)
                            onShowToast(OmmeshI18n.t("common.savedToRadio"), null, null)
                            if (wantReplace) {
                                val savedPwds = TidyRuleManager.readSavedPasswordKeys(prefs, snapshot.contacts)
                                val chats = TidyRuleManager.chatKeys(snapshot)
                                val vulnerable = snapshot.contacts.filter { ct ->
                                    !TidyRuleManager.isFavouriteContact(ct) &&
                                        (ct.publicKey.lowercase(Locale.ROOT) in chats ||
                                            TidyRuleManager.isYours(snapshot, savedPwds, ct))
                                }
                                if (vulnerable.isNotEmpty()) {
                                    starDialogContacts = vulnerable
                                }
                            }
                        }
                    }
                )
            }
        }
    }

    // Group 2: Tidy-up (auto-tidy rule + Removed archive link, matching Web ContactsPages.tsx:150-158)
    val currentTidyDays = appPrefs.tidyRuleDays(self.publicKey)
    val tidyOptions = remember(lang) {
        buildList {
            add(OmmeshSelectOption<Int?>(null, OmmeshI18n.t("common.off", lang = lang)))
            TidyRuleManager.TIDY_DAY_OPTIONS.forEach { d ->
                add(OmmeshSelectOption<Int?>(d, OmmeshI18n.t("contacts.days", count = d, lang = lang)))
            }
        }
    }
    val removedCount = snapshot.removedContacts.size
    OmmeshGroup(
        title = i18n("contacts.tidy.title"),
        note = i18n("contacts.tidy.note")
    ) {
        Box(modifier = Modifier.settingFlashTarget("contacts.tidy")) {
            OmmeshSelectRow(
                label = i18n("contacts.tidy.removeAfter"),
                value = currentTidyDays,
                options = tidyOptions,
                onSelect = { d -> AppSettingsStore.setTidyRuleDays(self.publicKey, d) }
            )
        }
        OmmeshRowDivider()
        OmmeshLinkRow(
            label = i18n("contacts.removed"),
            value = removedCount.takeIf { it > 0 }?.toString(),
            onClick = onOpenRemoved
        )
    }

    // Group 3: Memory & Clean up
    val mem = TidyRuleManager.memoryUse(snapshot)
    val used = mem?.used ?: snapshot.contacts.size
    val max = mem?.max ?: (snapshot.deviceInfo?.maxContacts ?: 0)
    val isFull = max > 0 && used >= max
    val ratio = if (max > 0) (used.toFloat() / max.toFloat()).coerceIn(0f, 1f) else 0f

    OmmeshGroup(title = i18n("contacts.memory.title")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (max > 0) i18n("contacts.memory.used", "used" to used, "max" to max)
                    else used.toString(),
                    color = c.text,
                    fontSize = 14.sp
                )
                if (isFull) {
                    Text(
                        text = i18n("contacts.memory.full"),
                        color = c.danger,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            if (max > 0) {
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(c.shape(3.dp)),
                    color = when {
                        isFull -> c.danger
                        ratio >= 0.9f -> c.warning
                        else -> c.accent
                    },
                    trackColor = c.chrome,
                    gapSize = 0.dp,
                    drawStopIndicator = {}
                )
            }
        }
        OmmeshRowDivider()
        Box(modifier = Modifier.settingFlashTarget("contacts.cleanUp")) {
            OmmeshActionRow(
                label = i18n("contacts.memory.cleanUp"),
                disabled = !online || snapshot.contacts.isEmpty(),
                onClick = { cleanUpOpen = true }
            )
        }
    }

    // Star existing chats/yours dialog when enabling Overwrite Oldest
    starDialogContacts?.let { list ->
        OmmeshConfirmDialog(
            title = i18n("contacts.star.title", count = list.size),
            body = if (list.size == 1) {
                i18n("contacts.star.bodyOne", "name" to list.first().name.ifBlank { list.first().publicKey.take(8) })
            } else {
                i18n("contacts.star.bodyMany")
            },
            confirmLabel = i18n("contacts.star.confirm"),
            onConfirm = {
                list.forEach { ct -> controller?.setContactFavourite(ct.publicKey, true) }
                onShowToast(OmmeshI18n.t("contacts.star.done", "count" to list.size), null, null)
                starDialogContacts = null
            },
            onDismiss = { starDialogContacts = null }
        )
    }

    if (cleanUpOpen) {
        CleanUpSheet(
            snapshot = snapshot,
            controller = controller,
            onRemoveContact = onRemoveContact,
            onShowToast = onShowToast,
            onDismiss = { cleanUpOpen = false }
        )
    }
}

private fun cleanUpByKindText(list: List<ContactRecord>, lang: String): String {
    val specs = listOf(
        1 to "contacts.count.people",
        2 to "contacts.count.repeaters",
        3 to "contacts.count.rooms",
        4 to "contacts.count.sensors"
    )
    return specs.mapNotNull { (type, key) ->
        val n = list.count { it.type == type }
        if (n > 0) OmmeshI18n.t(key, count = n, lang = lang) else null
    }.joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CleanUpSheet(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onRemoveContact: (String) -> Unit,
    onShowToast: (String, String?, (() -> Unit)?) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val prefs = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    val savedPwds = remember(prefs, snapshot.contacts) { TidyRuleManager.readSavedPasswordKeys(prefs, snapshot.contacts) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val online = snapshot.status == SessionStatus.READY

    val initialDays = remember(snapshot.selfInfo?.publicKey) {
        snapshot.selfInfo?.publicKey?.let { appPrefs.tidyRuleDays(it) } ?: 30
    }
    var days by remember { mutableIntStateOf(initialDays) }
    var reviewOpen by remember { mutableStateOf(false) }

    // Freeze plan per `days` change so rows never jump under finger
    val plan = remember(days, snapshot.selfInfo?.publicKey) {
        TidyRuleManager.computePlan(snapshot, savedPwds, days)
    }
    var pickedKeys by remember(plan) {
        mutableStateOf(plan.remove.map { it.publicKey }.toSet())
    }
    val pickedChats = remember(pickedKeys, plan) {
        plan.kept.filter { it.reason == KeepReason.CHAT && it.contact.publicKey in pickedKeys }
    }
    val togglePick: (String) -> Unit = { key ->
        pickedKeys = if (key in pickedKeys) pickedKeys - key else pickedKeys + key
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.elevated,
        contentColor = c.text,
        shape = c.sheetShape(),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                OmmeshSheetGrab()
                Text(
                    text = if (pickedKeys.isNotEmpty()) {
                        i18n("contacts.cleanUp.removeNodes", count = pickedKeys.size)
                    } else {
                        i18n("contacts.cleanUp.title")
                    },
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp)
                )

                val summaryText = when {
                    days == 0 -> if (plan.remove.isNotEmpty() || plan.kept.isNotEmpty()) {
                        i18n("contacts.cleanUp.allKept")
                    } else {
                        i18n("contacts.cleanUp.noneKept")
                    }
                    plan.remove.isNotEmpty() || plan.kept.isNotEmpty() ->
                        i18n("contacts.cleanUp.notHeardOver", count = days)
                    else -> i18n("contacts.cleanUp.allHeard", count = days)
                }
                Text(
                    text = summaryText,
                    color = c.textFaint,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                val byKind = remember(plan.remove, lang) { cleanUpByKindText(plan.remove, lang) }
                if (byKind.isNotEmpty()) {
                    Text(
                        text = byKind,
                        color = c.textMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp)
                    )
                }
            }

            // Combined group: Not heard for + Review
            val cleanDayOptions = remember(lang) {
                TidyRuleManager.TIDY_DAY_OPTIONS.map { opt ->
                    OmmeshSelectOption(opt, OmmeshI18n.t("contacts.days", count = opt, lang = lang))
                } + OmmeshSelectOption(0, OmmeshI18n.t("contacts.cleanUp.everyone", lang = lang))
            }
            OmmeshGroup(onSheet = true) {
                OmmeshSelectRow(
                    label = i18n("contacts.cleanUp.notHeardFor"),
                    value = days,
                    options = cleanDayOptions,
                    onSelect = { days = it }
                )
                if (plan.remove.isNotEmpty() || plan.kept.isNotEmpty()) {
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        label = i18n(if (reviewOpen) "contacts.cleanUp.hide" else "contacts.cleanUp.review"),
                        value = (plan.remove.size + plan.kept.size).toString(),
                        onClick = { reviewOpen = !reviewOpen }
                    )
                }
            }

            if (reviewOpen) {
                if (plan.remove.isNotEmpty()) {
                    val removeTitle = if (days == 0) {
                        i18n("contacts.cleanUp.allNodes")
                    } else {
                        i18n("contacts.cleanUp.notHeardDays", count = days)
                    }
                    CleanUpPickList(
                        title = removeTitle,
                        rows = plan.remove.map { it to null },
                        picked = pickedKeys,
                        lang = lang,
                        onToggle = togglePick
                    )
                }
                if (plan.kept.isNotEmpty()) {
                    CleanUpPickList(
                        title = i18n("contacts.cleanUp.kept"),
                        rows = plan.kept.map { it.contact to it.reason },
                        picked = pickedKeys,
                        lang = lang,
                        onToggle = togglePick
                    )
                }
            }

            if (plan.kept.isNotEmpty()) {
                val whyText = plan.kept.map { it.reason }.distinct().joinToString(", ") { r ->
                    when (r) {
                        KeepReason.FAVOURITE -> OmmeshI18n.t("contacts.keepWhy.favourite", lang = lang)
                        KeepReason.YOURS -> OmmeshI18n.t("contacts.keepWhy.yours", lang = lang)
                        KeepReason.CHAT -> OmmeshI18n.t("contacts.keepWhy.chat", lang = lang)
                    }
                }
                val keptCountStr = i18n("contacts.cleanUp.keptCount", "count" to plan.kept.size)
                val fullKept = i18n("contacts.cleanUp.keptWhy", "kept" to keptCountStr, "why" to whyText)
                val styledKept = remember(fullKept, keptCountStr, c.success, c.textFaint) {
                    val at = fullKept.indexOf(keptCountStr)
                    buildAnnotatedString {
                        if (at >= 0) {
                            if (at > 0) withStyle(SpanStyle(color = c.textFaint)) { append(fullKept.substring(0, at)) }
                            withStyle(SpanStyle(color = c.success, fontWeight = FontWeight.SemiBold)) {
                                append(keptCountStr)
                            }
                            val end = at + keptCountStr.length
                            if (end < fullKept.length) {
                                withStyle(SpanStyle(color = c.textFaint)) { append(fullKept.substring(end)) }
                            }
                        } else {
                            withStyle(SpanStyle(color = c.textFaint)) { append(fullKept) }
                        }
                    }
                }
                Text(
                    text = styledKept,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            if (pickedChats.isNotEmpty()) {
                val warn = if (pickedChats.size == 1) {
                    val ct = pickedChats.first().contact
                    i18n("contacts.cleanUp.chatWarnOne", "name" to ct.name.ifBlank { ct.publicKey.take(8) })
                } else {
                    i18n("contacts.cleanUp.chatWarnMany")
                }
                Text(
                    text = warn,
                    color = c.danger,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            // Single full-width DANGER LG CTA (matching Web CleanUp.tsx:110-114)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                OmmeshButton(
                    onClick = {
                        val orderedKeys = (plan.remove + plan.kept.map { it.contact })
                            .map { it.publicKey }
                            .filter { it in pickedKeys }
                        orderedKeys.forEach { key ->
                            if (controller != null) controller.removeContact(key) else onRemoveContact(key)
                        }
                        onDismiss()
                        onShowToast(
                            OmmeshI18n.t("contacts.cleanUp.removed", count = orderedKeys.size),
                            if (controller != null) OmmeshI18n.t("common.undo") else null,
                            if (controller != null) ({
                                orderedKeys.forEach { k -> controller.restoreContact(k) }
                                onShowToast(OmmeshI18n.t("contacts.cleanUp.putBack", count = orderedKeys.size), null, null)
                            }) else null
                        )
                    },
                    variant = OmmeshButtonVariant.DANGER,
                    size = OmmeshButtonSize.LG,
                    enabled = pickedKeys.isNotEmpty() && online,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (pickedKeys.isEmpty()) i18n("contacts.cleanUp.nothing")
                        else i18n("contacts.cleanUp.removeCount", "count" to pickedKeys.size)
                    )
                }
            }
        }
    }
}

@Composable
private fun CleanUpPickList(
    title: String,
    rows: List<Pair<ContactRecord, KeepReason?>>,
    picked: Set<String>,
    lang: String,
    onToggle: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val boxShape = c.shape(4.dp)
    OmmeshGroup(title = title, onSheet = true) {
        rows.forEachIndexed { idx, (ct, reason) ->
            if (idx > 0) OmmeshRowDivider()
            val checked = ct.publicKey in picked
            val name = ct.name.ifBlank { ct.publicKey.take(10) }
            val heardMs = TidyRuleManager.lastWordMs(ct)
            val ago = if (heardMs > 0L) formatAgo(heardMs / 1000L) else i18n("common.never")
            val kindText = nodeKindRu(ct.type)
            val subText = if (reason != null) "$kindText · ${reason.label(lang)}" else kindText
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable { onToggle(ct.publicKey) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(boxShape)
                        .background(if (checked) c.accent else c.bg)
                        .border(
                            width = if (checked) 0.dp else 1.5.dp,
                            color = if (checked) c.accent else c.borderStrong,
                            shape = boxShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (checked) {
                        OmmeshIcon(OmmeshIcons.Check, tint = c.accentContrast, size = 12.dp)
                    }
                }
                OmmeshAvatar(name = name, size = 32.dp, nodeType = ct.type)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = name,
                            color = c.text,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = ago,
                            color = c.textMuted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = subText,
                        color = c.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun RemovedSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val online = snapshot.status == SessionStatus.READY
    var query by remember { mutableStateOf("") }
    var confirmForget by remember { mutableStateOf(false) }

    val allRemoved = remember(snapshot.removedContacts) {
        snapshot.removedContacts.values.sortedByDescending { it.atMs }
    }
    if (allRemoved.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = i18n("contacts.removedPage.empty"),
                color = c.textMuted,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    val foldedQ = remember(query) { foldSearchText(query) }
    val shown = remember(allRemoved, foldedQ) {
        if (foldedQ.isEmpty()) allRemoved
        else allRemoved.filter {
            foldSearchText(it.contact.name).contains(foldedQ) ||
                it.contact.publicKey.lowercase(Locale.ROOT).contains(foldedQ)
        }
    }
    val chatKeys = remember(snapshot.messages) { TidyRuleManager.chatKeys(snapshot) }
    val forgettable = remember(shown, chatKeys) {
        shown.filterNot { it.contact.publicKey.lowercase(Locale.ROOT) in chatKeys }
    }
    val keptBecauseChat = shown.size - forgettable.size

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OmmeshSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = i18n("contacts.removedPage.find"),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (foldedQ.isEmpty()) i18n("contacts.removedPage.total", count = allRemoved.size)
                else i18n("contacts.removedPage.found", "shown" to shown.size, "count" to allRemoved.size),
                color = c.textMuted,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f)
            )
            val forgetLabel = when {
                foldedQ.isEmpty() -> i18n("contacts.removedPage.forgetAll")
                forgettable.isNotEmpty() -> i18n("contacts.removedPage.forgetSome", "count" to forgettable.size)
                else -> i18n("contacts.removedPage.forget")
            }
            RadioTextButton(
                text = forgetLabel,
                variant = OmmeshButtonVariant.DANGER,
                size = OmmeshButtonSize.SM,
                icon = OmmeshIcons.Trash,
                enabled = forgettable.isNotEmpty() && controller != null,
                onClick = { confirmForget = true }
            )
        }
    }

    if (shown.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = i18n("contacts.removedPage.noMatch"),
                color = c.textMuted,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
        }
    } else {
        val weekAgo = System.currentTimeMillis() - 7L * 24L * 3600L * 1000L
        val thisWeek = shown.filter { it.atMs >= weekAgo }
        val earlier = shown.filter { it.atMs < weekAgo }

        if (thisWeek.isNotEmpty()) {
            OmmeshGroup(title = i18n("contacts.removedPage.thisWeek")) {
                RemovedRowsList(thisWeek, online, controller, onShowToast)
            }
        }
        if (earlier.isNotEmpty()) {
            OmmeshGroup(title = i18n("contacts.removedPage.earlier")) {
                RemovedRowsList(earlier, online, controller, onShowToast)
            }
        }
    }

    Text(
        text = i18n("contacts.removedPage.note"),
        color = c.textFaint,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        modifier = Modifier.padding(horizontal = 24.dp)
    )

    if (confirmForget) {
        OmmeshConfirmDialog(
            title = i18n("contacts.removedPage.forgetTitle", count = forgettable.size),
            confirmLabel = i18n("contacts.removedPage.forget"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                confirmForget = false
                forgettable.forEach { rec -> controller?.forgetRemoved(rec.contact.publicKey) }
                onShowToast(OmmeshI18n.t("contacts.removedPage.forgotten", count = forgettable.size))
            },
            onDismiss = { confirmForget = false },
            bodyContent = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = i18n("contacts.removedPage.forgetBody"),
                        color = c.textMuted,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp
                    )
                    if (keptBecauseChat > 0) {
                        Text(
                            text = i18n("contacts.removedPage.forgetKeeps", count = keptBecauseChat),
                            color = c.textFaint,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                    }
                }
            }
        )
    }
}

@Composable
private fun RemovedRowsList(
    records: List<RemovedContactRecord>,
    online: Boolean,
    controller: OmmeshController?,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    records.forEachIndexed { idx, rec ->
        if (idx > 0) OmmeshRowDivider()
        val byLabel = when (rec.by) {
            "tidy" -> i18n("contacts.by.tidy")
            "radio" -> i18n("contacts.by.radio")
            else -> i18n("contacts.by.you")
        }
        val kind = nodeKindRu(rec.contact.type)
        val ago = formatAgo(rec.atMs / 1000L)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OmmeshAvatar(name = rec.contact.name, size = 32.dp, nodeType = rec.contact.type)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = rec.contact.name.ifBlank { rec.contact.publicKey.take(10) },
                    color = c.text,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$kind · $byLabel · $ago",
                    color = c.textFaint,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            RadioTextButton(
                text = i18n("contacts.removedPage.putBack"),
                size = OmmeshButtonSize.SM,
                enabled = online && controller != null,
                onClick = {
                    controller?.restoreContact(rec.contact.publicKey)
                    onShowToast(
                        OmmeshI18n.t(
                            "contacts.removedPage.back",
                            "name" to rec.contact.name.ifBlank { rec.contact.publicKey.take(8) }
                        )
                    )
                }
            )
        }
    }
}

// =========================================================================
// 5. PRIVACY, TRUSTED & REMOTE SUBPAGES
// =========================================================================

@Composable
internal fun PrivacySubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onSetPosition: (Double, Double) -> Unit,
    onOpenTrusted: () -> Unit,
    onOpenRemote: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val followMap by FollowPhoneManager.statusByRadio.collectAsState()
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY
    val fw = snapshot.deviceInfo?.firmwareVerCode ?: 0

    LaunchedEffect(online, controller) {
        if (online) controller?.refreshCustomVars()
    }

    if (self == null) {
        OfflineNoteBox()
        return
    }

    val followStatus = followMap[self.publicKey] ?: FollowPhoneManager.statusOf(self.publicKey)
    val mcrsAllowsGps = snapshot.mcrs == null || snapshot.mcrs.hasFeature(McepFeatures.GPS)
    val radioGpsVarOn = snapshot.customVars["gps"] == "1"
    val radioHasGps = FollowPhoneManager.radioGpsActive(snapshot.customVars, snapshot.mcrs) ||
        (followStatus.gps == true && mcrsAllowsGps)
    val showRadioGpsToggle = radioHasGps ||
        radioGpsVarOn ||
        (snapshot.mcrs?.hasFeature(McepFeatures.GPS) == true) ||
        (snapshot.mcrs == null && snapshot.customVars.containsKey("gps"))
    val following = appPrefs.followPhone(self.publicKey) && !radioHasGps

    var latText by remember(self.lat, self.lon) {
        mutableStateOf(if (hasValidCoords(self.lat, self.lon)) String.format(Locale.US, "%.6f", self.lat) else "")
    }
    var lonText by remember(self.lat, self.lon) {
        mutableStateOf(if (hasValidCoords(self.lat, self.lon)) String.format(Locale.US, "%.6f", self.lon) else "")
    }
    var locating by remember { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            FollowPhoneManager.setEnabled(self.publicKey, true)
        } else {
            onShowToast(OmmeshI18n.t("radio.locate.denied"))
        }
    }

    fun hasLocPerm(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun writeOther(
        telemBase: Int = self.telemetryModeBase,
        telemLoc: Int = self.telemetryModeLocation,
        telemEnv: Int = self.telemetryModeEnvironment,
        advertLoc: Int = self.advertLocPolicy
    ) {
        controller?.setOtherParams(
            manualAdd = self.manualAddContacts,
            telemBase = telemBase,
            telemLoc = telemLoc,
            telemEnv = telemEnv,
            advertLoc = advertLoc,
            multiAcks = self.multiAcks
        )
    }

    // Group 1: Position + Follow phone + Use device (full-width ActionRow) + Share in adverts
    val followHint = when {
        radioHasGps -> i18n("radio.position.followGps")
        following && followStatus.roughM != null ->
            i18n("radio.position.followRough", "accuracy" to followStatus.roughM)
        following && followStatus.wrote != null ->
            i18n(
                "radio.position.followWrote",
                "time" to formatAgoPhrase(followStatus.wrote.atMs),
                "accuracy" to followStatus.wrote.accuracyM
            )
        following -> i18n("radio.position.followWaiting")
        else -> i18n("radio.position.followHint")
    }

    OmmeshGroup(
        title = i18n("radio.privacy.location"),
        note = i18n("radio.privacy.nameNote")
    ) {
        if (showRadioGpsToggle) {
            OmmeshSwitchRow(
                label = i18n("radio.position.radioGps"),
                hint = i18n("radio.position.radioGpsHint"),
                checked = radioGpsVarOn,
                disabled = !online || controller == null,
                onCheckedChange = { on ->
                    controller?.setCustomVar("gps", if (on) "1" else "0")
                }
            )
            OmmeshRowDivider()
        }
        Box(modifier = Modifier.settingFlashTarget("privacy.follow")) {
            OmmeshSwitchRow(
                label = i18n("radio.position.follow"),
                hint = followHint,
                checked = following,
                disabled = !online || locating || radioHasGps,
                onCheckedChange = { want ->
                    if (!want) {
                        FollowPhoneManager.setEnabled(self.publicKey, false)
                    } else if (hasLocPerm()) {
                        FollowPhoneManager.setEnabled(self.publicKey, true)
                    } else {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                }
            )
        }
        OmmeshRowDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val parsedLat = latText.trim().replace(',', '.').toDoubleOrNull()
            val parsedLon = lonText.trim().replace(',', '.').toDoubleOrNull()
            val latErr = latText.isNotBlank() && (parsedLat == null || parsedLat !in -90.0..90.0)
            val lonErr = lonText.isNotBlank() && (parsedLon == null || parsedLon !in -180.0..180.0)
            val coordsValid = parsedLat != null && parsedLon != null && !latErr && !lonErr
            val coordsDirty = coordsValid && (
                abs(parsedLat!! - self.lat) > 1e-6 || abs(parsedLon!! - self.lon) > 1e-6
            )

            Box(modifier = Modifier.settingFlashTarget("privacy.lat")) {
                OmmeshField(
                    label = i18n("radio.position.latitude"),
                    hint = if (following || latErr) null else i18n("radio.position.latitudeHint")
                ) {
                    OmmeshTextInput(
                        value = latText,
                        onValueChange = { raw ->
                            val pt = PlaceFormat.pointFromText(raw)
                            if (pt != null) {
                                latText = String.format(Locale.US, "%.6f", pt.lat)
                                lonText = String.format(Locale.US, "%.6f", pt.lon)
                            } else {
                                latText = raw
                            }
                        },
                        placeholder = "55.75580",
                        enabled = online && !following,
                        isError = latErr,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            if (latErr) {
                Text(
                    text = i18n("radio.check.latitude", "min" to -90, "max" to 90),
                    color = c.danger,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
            Box(modifier = Modifier.settingFlashTarget("privacy.lon")) {
                OmmeshField(
                    label = i18n("radio.position.longitude"),
                    hint = if (following || lonErr) null else i18n("radio.position.mapHint")
                ) {
                    OmmeshTextInput(
                        value = lonText,
                        onValueChange = { raw ->
                            val pt = PlaceFormat.pointFromText(raw)
                            if (pt != null) {
                                latText = String.format(Locale.US, "%.6f", pt.lat)
                                lonText = String.format(Locale.US, "%.6f", pt.lon)
                            } else {
                                lonText = raw
                            }
                        },
                        placeholder = "37.61730",
                        enabled = online && !following,
                        isError = lonErr,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            if (lonErr) {
                Text(
                    text = i18n("radio.check.longitude", "min" to -180, "max" to 180),
                    color = c.danger,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }

            if (!following) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OmmeshButton(
                        onClick = {
                            if (parsedLat != null && parsedLon != null) {
                                onSetPosition(parsedLat, parsedLon)
                                onShowToast(OmmeshI18n.t("common.savedToRadio"))
                            }
                        },
                        variant = OmmeshButtonVariant.PRIMARY,
                        size = OmmeshButtonSize.DEFAULT,
                        enabled = online && coordsValid && coordsDirty,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = i18n("common.save"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OmmeshButton(
                        onClick = {
                            latText = ""
                            lonText = ""
                            onSetPosition(0.0, 0.0)
                            onShowToast(OmmeshI18n.t("common.savedToRadio"))
                        },
                        variant = OmmeshButtonVariant.DEFAULT,
                        size = OmmeshButtonSize.DEFAULT,
                        enabled = online && hasValidCoords(self.lat, self.lon),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "${i18n("common.clear")} (0, 0)",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        if (!following) {
            OmmeshRowDivider()
            Box(modifier = Modifier.settingFlashTarget("privacy.useDevice")) {
                OmmeshActionRow(
                    label = i18n("radio.position.useDevice"),
                    hint = if (radioHasGps) i18n("radio.position.useDeviceGps") else null,
                    busy = locating,
                    disabled = !online,
                    onClick = {
                        if (!hasLocPerm()) {
                            permLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                            return@OmmeshActionRow
                        }
                        locating = true
                        scope.launch {
                            val res = PhoneLocationStore.locateOnce(context)
                            locating = false
                            val fix = res.getOrNull()
                            if (fix != null) {
                                latText = String.format(Locale.US, "%.6f", fix.lat)
                                lonText = String.format(Locale.US, "%.6f", fix.lon)
                                onSetPosition(fix.lat, fix.lon)
                                onShowToast(OmmeshI18n.t("radio.position.taken"))
                            } else {
                                val key = when (PhoneLocationStore.state.value.problem) {
                                    LocateProblem.DENIED -> "radio.locate.denied"
                                    LocateProblem.OFF -> "radio.locate.off"
                                    LocateProblem.TIMEOUT -> "radio.locate.timeout"
                                    else -> "radio.position.none"
                                }
                                onShowToast(OmmeshI18n.t(key))
                            }
                        }
                    }
                )
            }
        }
        OmmeshRowDivider()
        val shareLoc = self.advertLocPolicy != MeshProtocolConsts.ADVERT_LOC_NONE
        Box(modifier = Modifier.settingFlashTarget("privacy.share")) {
            OmmeshSwitchRow(
                label = i18n("radio.privacy.share"),
                hint = i18n(if (shareLoc && following) "radio.privacy.shareFollowHint" else "radio.privacy.shareHint"),
                checked = shareLoc,
                disabled = !online || controller == null,
                onCheckedChange = { on ->
                    writeOther(advertLoc = if (on) MeshProtocolConsts.ADVERT_LOC_SHARE else MeshProtocolConsts.ADVERT_LOC_NONE)
                }
            )
        }
    }

    // Group 2: On-request telemetry ACLs (hide location/sensors when base == DENY; cap options <= base)
    val base = self.telemetryModeBase
    val effLoc = minOf(self.telemetryModeLocation, base)
    val effEnv = minOf(self.telemetryModeEnvironment, base)
    val showTrusted = base == MeshProtocolConsts.TELEM_ALLOW_FLAGS ||
        (radioHasGps && effLoc == MeshProtocolConsts.TELEM_ALLOW_FLAGS) ||
        effEnv == MeshProtocolConsts.TELEM_ALLOW_FLAGS

    OmmeshGroup(
        title = i18n("radio.privacy.onRequest"),
        note = if (base == MeshProtocolConsts.TELEM_DENY) i18n("radio.privacy.closed") else null
    ) {
        TelemAclRow(
            flashId = "privacy.readings",
            label = i18n("radio.privacy.readings"),
            hint = i18n("radio.privacy.readingsHint"),
            current = base,
            maxMode = MeshProtocolConsts.TELEM_ALLOW_ALL,
            enabled = online && controller != null,
            onSelect = { mode ->
                val nextLoc = minOf(self.telemetryModeLocation, mode)
                val nextEnv = minOf(self.telemetryModeEnvironment, mode)
                writeOther(telemBase = mode, telemLoc = nextLoc, telemEnv = nextEnv)
            }
        )
        if (base != MeshProtocolConsts.TELEM_DENY && radioHasGps) {
            OmmeshRowDivider()
            TelemAclRow(
                flashId = "privacy.location",
                label = i18n("radio.privacy.location"),
                hint = null,
                current = effLoc,
                maxMode = base,
                enabled = online && controller != null,
                onSelect = { mode -> writeOther(telemLoc = mode) }
            )
        }
        if (base != MeshProtocolConsts.TELEM_DENY) {
            OmmeshRowDivider()
            TelemAclRow(
                flashId = "privacy.sensors",
                label = i18n("radio.privacy.sensors"),
                hint = null,
                current = effEnv,
                maxMode = base,
                enabled = online && controller != null,
                onSelect = { mode -> writeOther(telemEnv = mode) }
            )
        }
        if (showTrusted) {
            OmmeshRowDivider()
            val trustedCount = snapshot.contacts.count { isContactTrusted(it.flags) }
            OmmeshLinkRow(
                label = i18n("radio.titles.trusted"),
                value = trustedCount.toString(),
                onClick = onOpenTrusted
            )
        }
    }

    // Group 3: Remote console control over the air (fw >= 14)
    if (fw >= 14) {
        val remoteAllowed = remember(snapshot.contacts) {
            snapshot.contacts.filter { canRemoteControl(it.flags) }
        }
        val remoteValue = when (remoteAllowed.size) {
            0 -> i18n("radio.remote.nobody")
            1 -> remoteAllowed.first().let { it.name.ifBlank { it.publicKey.take(10) } }
            else -> i18n("radio.remote.count", count = remoteAllowed.size)
        }
        OmmeshGroup(title = i18n("radio.privacy.remoteGroup")) {
            OmmeshLinkRow(
                label = i18n("radio.titles.remote"),
                value = remoteValue,
                onClick = onOpenRemote
            )
        }
    }
}

@Composable
private fun TelemAclRow(
    flashId: String,
    label: String,
    hint: String?,
    current: Int,
    maxMode: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit
) {
    val lang = LocalOmmeshLang.current
    val options = remember(lang, maxMode) {
        listOf(
            OmmeshSelectOption(MeshProtocolConsts.TELEM_DENY, OmmeshI18n.t("radio.telemetry.nobody", lang = lang)),
            OmmeshSelectOption(MeshProtocolConsts.TELEM_ALLOW_FLAGS, OmmeshI18n.t("radio.telemetry.trusted", lang = lang)),
            OmmeshSelectOption(MeshProtocolConsts.TELEM_ALLOW_ALL, OmmeshI18n.t("radio.telemetry.anyone", lang = lang))
        ).filter { it.value <= maxMode }
    }
    Box(modifier = Modifier.settingFlashTarget(flashId)) {
        OmmeshSelectRow(
            label = label,
            hint = hint,
            value = current,
            options = options,
            disabled = !enabled,
            onSelect = onSelect
        )
    }
}

@Composable
internal fun TrustedSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?
) {
    val c = LocalOmmeshColors.current
    val online = snapshot.status == SessionStatus.READY
    var query by remember { mutableStateOf("") }

    // Freeze initial sort order on page open so rows never jump under finger on toggle
    val initialTrustedKeys = remember(Unit) {
        snapshot.contacts.filter { isContactTrusted(it.flags) }.map { it.publicKey }.toSet()
    }
    val people = remember(snapshot.contacts, initialTrustedKeys) {
        snapshot.contacts
            .filter { it.type == 1 || isContactTrusted(it.flags) }
            .sortedWith(
                compareByDescending<ContactRecord> { it.publicKey in initialTrustedKeys }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
    }
    if (people.isEmpty()) {
        Text(
            text = i18n("radio.trusted.nobodyYet"),
            color = c.textFaint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
        return
    }

    val folded = remember(query) { foldSearchText(query) }
    val shown = remember(people, folded) {
        if (folded.isEmpty()) people
        else people.filter { foldSearchText(it.name).contains(folded) }
    }

    Box(modifier = Modifier.padding(horizontal = 12.dp)) {
        OmmeshSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = i18n("radio.trusted.find"),
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (shown.isEmpty()) {
        Text(
            text = i18n("radio.trusted.nobodyNamed"),
            color = c.textFaint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
    } else {
        OmmeshGroup(note = i18n("radio.trusted.note")) {
            shown.forEachIndexed { idx, ct ->
                if (idx > 0) OmmeshRowDivider()
                val trusted = isContactTrusted(ct.flags)
                OmmeshSwitchRow(
                    leading = { OmmeshAvatar(name = ct.name, size = 28.dp, nodeType = ct.type) },
                    label = ct.name.ifBlank { ct.publicKey.take(10) },
                    checked = trusted,
                    disabled = !online || controller == null,
                    onCheckedChange = { controller?.setTrusted(ct.publicKey, it) }
                )
            }
        }
    }
}

@Composable
internal fun RemoteSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?
) {
    val c = LocalOmmeshColors.current
    val online = snapshot.status == SessionStatus.READY
    val radioName = snapshot.selfInfo?.name?.ifBlank { snapshot.selfInfo.publicKey.take(8) }
        ?: i18n("connect.rail.theRadio")
    var query by remember { mutableStateOf("") }
    var askContact by remember { mutableStateOf<ContactRecord?>(null) }

    // Freeze initial sort order on page open so rows never jump under finger on toggle
    val initialRemoteKeys = remember(Unit) {
        snapshot.contacts.filter { canRemoteControl(it.flags) }.map { it.publicKey }.toSet()
    }
    val people = remember(snapshot.contacts, initialRemoteKeys) {
        snapshot.contacts
            .filter { it.type == 1 || canRemoteControl(it.flags) }
            .sortedWith(
                compareByDescending<ContactRecord> { it.publicKey in initialRemoteKeys }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
    }
    val folded = remember(query) { foldSearchText(query) }
    val shown = remember(people, folded) {
        if (folded.isEmpty()) people
        else people.filter { foldSearchText(it.name).contains(folded) }
    }

    // Borderless `.memory-strip.warn` with AlertIcon(16dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(c.shape(10.dp))
            .background(c.warningSubtle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 16.dp)
        Text(
            text = i18n("radio.remote.warn"),
            color = c.text,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f)
        )
    }

    if (people.isEmpty()) {
        Text(
            text = i18n("radio.remote.nobodyYet"),
            color = c.textFaint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
    } else {
        Box(modifier = Modifier.padding(horizontal = 12.dp)) {
            OmmeshSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = i18n("radio.remote.find"),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (shown.isEmpty()) {
            Text(
                text = i18n("radio.trusted.nobodyNamed"),
                color = c.textFaint,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
        } else {
            OmmeshGroup {
                shown.forEachIndexed { idx, ct ->
                    if (idx > 0) OmmeshRowDivider()
                    val allowed = canRemoteControl(ct.flags)
                    OmmeshSwitchRow(
                        leading = { OmmeshAvatar(name = ct.name, size = 28.dp, nodeType = ct.type) },
                        label = ct.name.ifBlank { ct.publicKey.take(10) },
                        checked = allowed,
                        disabled = !online || controller == null,
                        onCheckedChange = { want ->
                            if (want) askContact = ct else controller?.setRemoteControl(ct.publicKey, false)
                        }
                    )
                }
            }
        }
    }

    askContact?.let { ct ->
        val name = ct.name.ifBlank { ct.publicKey.take(8) }
        OmmeshConfirmDialog(
            title = i18n("radio.remote.askTitle", "name" to name),
            body = i18n("radio.remote.askBody", "name" to name, "radio" to radioName),
            confirmLabel = i18n("radio.remote.give"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                controller?.setRemoteControl(ct.publicKey, true)
                askContact = null
            },
            onDismiss = { askContact = null }
        )
    }
}

// =========================================================================
// 6. ADVANCED, PIN, WIFI & KEY SUBPAGES
// =========================================================================

@Composable
internal fun AdvancedSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onOpenConsole: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenKey: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenPin: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenWifi: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val self = snapshot.selfInfo
    val dev = snapshot.deviceInfo
    val online = snapshot.status == SessionStatus.READY
    val fw = dev?.firmwareVerCode ?: 0
    val hasConsole = fw >= 14 || snapshot.customVars["smartui_cli"] == "1"

    if (hasConsole) {
        OmmeshGroup(title = i18n("radio.advanced.manage")) {
            OmmeshLinkRow(
                label = i18n("radio.titles.console"),
                hint = i18n("radio.advanced.consoleHint"),
                disabled = !online,
                onClick = onOpenConsole
            )
        }
    }

    if (dev != null || self != null) {
        OmmeshGroup(title = i18n("radio.advanced.device")) {
            var first = true
            if (dev != null) {
                first = false
                Box(modifier = Modifier.settingFlashTarget("advanced.firmware")) {
                    val fwText = i18n(
                        "radio.advanced.firmwareValue",
                        "version" to dev.firmwareVersion.ifBlank { "—" },
                        "date" to dev.buildDate.ifBlank { "—" },
                        "protocol" to dev.firmwareVerCode
                    ).replace(" · ", " ·\u00A0")
                    OmmeshInfoRow(
                        label = i18n("radio.advanced.firmware"),
                        value = fwText
                    )
                }
                snapshot.mcrs?.let { m ->
                    OmmeshRowDivider()
                    val product = m.productVersion.ifBlank { "ommesh-fw" }
                    val mcrsVal = (if (m.version >= 4) {
                        if (m.counter > 0L) {
                            i18n(
                                "radio.advanced.mcepBuild",
                                "product" to product,
                                "counter" to m.counter,
                                "version" to m.version,
                                "features" to m.features.size
                            )
                        } else {
                            i18n(
                                "radio.advanced.mcepLocal",
                                "product" to product,
                                "version" to m.version,
                                "features" to m.features.size
                            )
                        }
                    } else if (m.counter > 0L) {
                        i18n(
                            "radio.advanced.mcrsBuild",
                            "product" to product,
                            "counter" to m.counter,
                            "version" to m.version
                        )
                    } else {
                        i18n(
                            "radio.advanced.mcrsLocal",
                            "product" to product,
                            "version" to m.version
                        )
                    }).replace(" · ", " ·\u00A0")
                    OmmeshInfoRow(label = i18n("radio.advanced.mcrs"), value = mcrsVal)
                }
                if (dev.manufacturer.isNotBlank()) {
                    OmmeshRowDivider()
                    Box(modifier = Modifier.settingFlashTarget("advanced.board")) {
                        OmmeshInfoRow(label = i18n("radio.advanced.board"), value = dev.manufacturer)
                    }
                }
                OmmeshRowDivider()
                Box(modifier = Modifier.settingFlashTarget("advanced.capacity")) {
                    OmmeshInfoRow(
                        label = i18n("radio.advanced.capacity"),
                        value = i18n(
                            "radio.advanced.capacityValue",
                            "contacts" to i18n("radio.advanced.contacts", count = dev.maxContacts),
                            "channels" to i18n("radio.advanced.channels", count = dev.maxChannels)
                        ).replace(" · ", " ·\u00A0")
                    )
                }
            }
            if (self != null && self.publicKey.isNotEmpty()) {
                if (!first) OmmeshRowDivider()
                Box(modifier = Modifier.settingFlashTarget("advanced.publicKey")) {
                    OmmeshLinkRow(
                        label = i18n("radio.advanced.publicKey"),
                        showChevron = false,
                        onClick = {
                            copyToClipboard(context, OmmeshI18n.t("radio.advanced.publicKey"), self.publicKey)
                            onShowToast(OmmeshI18n.t("common.copied"))
                        },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${self.publicKey.take(16)}…",
                                    color = c.textMuted,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1
                                )
                                OmmeshIcon(OmmeshIcons.Copy, tint = c.textFaint, size = 14.dp)
                            }
                        }
                    )
                }
                OmmeshRowDivider()
                OmmeshLinkRow(
                    label = "${i18n("common.share")} · ${i18n("mesh.profile.contact")}",
                    hint = "meshcore://contact?public_key=…",
                    showChevron = false,
                    onClick = {
                        val uri = "meshcore://contact?public_key=${self.publicKey}&name=${android.net.Uri.encode(self.name)}"
                        sharePlainText(context, uri, OmmeshI18n.t("common.share"))
                    },
                    trailing = {
                        OmmeshIcon(OmmeshIcons.Share, tint = c.textFaint, size = 14.dp)
                    }
                )
            }
        }
    }

    // Clock & timezone sync (no leading icon, matching Web RadioPages.tsx:796)
    OmmeshGroup(title = i18n("radio.advanced.clock")) {
        Box(modifier = Modifier.settingFlashTarget("advanced.clock")) {
            OmmeshActionRow(
                label = i18n("radio.advanced.setClock"),
                disabled = !online || controller == null,
                onClick = {
                    controller?.syncOwnClock()
                    controller?.syncTimeZone()
                    onShowToast(OmmeshI18n.t("radio.advanced.clockSyncRequested"))
                }
            )
        }
    }
}

@Composable
internal fun PinSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onSetDevicePin: (Int) -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val dev = snapshot.deviceInfo
    val online = snapshot.status == SessionStatus.READY

    if (dev == null) {
        OfflineNoteBox()
        return
    }

    val currentPin = dev.blePin ?: 0
    var mode by remember(currentPin) { mutableStateOf(if (currentPin == 0) "random" else "own") }
    var digits by remember(currentPin) {
        mutableStateOf(if (currentPin == 0) "" else String.format(Locale.US, "%06d", currentPin))
    }
    var askConfirm by remember { mutableStateOf(false) }

    val faultKey = if (mode == "own") pinFaultKey(digits) else null
    val desiredPin = if (mode == "random") 0 else digits.toIntOrNull()
    val valid = mode == "random" || isValidOwnPin(digits)
    val dirty = desiredPin != null && desiredPin != currentPin

    OmmeshGroup(
        title = i18n("radio.pin.group"),
        note = i18n("radio.pin.note")
    ) {
        OmmeshChoiceRow(
            label = i18n("radio.pin.random"),
            hint = i18n("radio.pin.randomHint"),
            checked = mode == "random",
            disabled = !online,
            onSelect = { mode = "random" }
        )
        OmmeshRowDivider()
        OmmeshChoiceRow(
            label = i18n("radio.pin.own"),
            hint = i18n("radio.pin.ownHint"),
            checked = mode == "own",
            disabled = !online,
            onSelect = { mode = "own" }
        )
        if (mode == "own") {
            OmmeshRowDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val pinShape = c.shape(4.dp)
                val isError = faultKey != null
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .alpha(if (online) 1f else 0.6f)
                        .clip(pinShape)
                        .background(if (isClassic) c.elevated else c.bg)
                        .let { m ->
                            if (isClassic) {
                                m.ommeshClassicSunken(c).let {
                                    if (isError) it.border(1.dp, c.danger, pinShape) else it
                                }
                            } else {
                                m.border(1.dp, if (isError) c.danger else c.borderStrong, pinShape)
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (digits.isEmpty()) {
                        Text(
                            text = "······",
                            color = c.textFaint,
                            fontSize = 20.sp,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 6.sp,
                            maxLines = 1
                        )
                    }
                    BasicTextField(
                        value = digits,
                        onValueChange = { raw -> digits = raw.filter { it in '0'..'9' }.take(6) },
                        enabled = online,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = c.text,
                            fontSize = 20.sp,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 6.sp
                        ),
                        cursorBrush = SolidColor(if (isError) c.danger else c.accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (faultKey != null) {
                    Text(
                        text = i18n(faultKey),
                        color = c.danger,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }
    }

    // `.page-actions` outside group (always visible, disabled until valid & changed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.End
    ) {
        OmmeshButton(
            onClick = { askConfirm = true },
            variant = OmmeshButtonVariant.PRIMARY,
            size = OmmeshButtonSize.LG,
            enabled = online && dirty && valid
        ) {
            Text(text = i18n("radio.pin.apply"))
        }
    }

    if (askConfirm && desiredPin != null) {
        OmmeshConfirmDialog(
            title = i18n("radio.pin.askTitle"),
            body = if (desiredPin == 0) {
                i18n("radio.pin.askRandom")
            } else {
                i18n("radio.pin.askOwn", "pin" to String.format(Locale.US, "%06d", desiredPin))
            },
            confirmLabel = i18n("radio.pin.reboot"),
            onConfirm = {
                askConfirm = false
                if (controller != null) controller.setDevicePinAndReboot(desiredPin)
                else onSetDevicePin(desiredPin)
                onShowToast(OmmeshI18n.t("radio.pin.rebooting"))
            },
            onDismiss = { askConfirm = false }
        )
    }
}

@Composable
internal fun WifiSubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onRebootRadio: () -> Unit,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val online = snapshot.status == SessionStatus.READY
    val fw = snapshot.deviceInfo?.firmwareVerCode ?: 0
    val wifi = snapshot.wifiState
    val radioKey = snapshot.selfInfo?.publicKey
    val pending = wifi?.pending == true
    val canReboot = pending && online && controller != null && radioKey != null
    var confirmReboot by remember(controller, radioKey, online, pending) { mutableStateOf(false) }

    LaunchedEffect(online, controller) {
        if (online && fw >= 14) {
            controller?.readWifi()
        }
    }

    if (!online && wifi == null) {
        OfflineNoteBox()
        return
    }
    if (fw < 14 && wifi == null) {
        Text(
            text = i18n("radio.wifi.none"),
            color = c.textFaint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
        return
    }

    var editDialogOpen by remember { mutableStateOf(false) }
    var ssidDraft by remember { mutableStateOf("") }
    var pwdDraft by remember { mutableStateOf("") }
    var pwdLoadedFromRadio by remember { mutableStateOf(false) }

    LaunchedEffect(wifi?.password, editDialogOpen) {
        if (editDialogOpen && !pwdLoadedFromRadio && wifi?.password != null) {
            pwdDraft = wifi.password
            pwdLoadedFromRadio = true
        }
    }

    fun openNetworkDialog() {
        ssidDraft = wifi?.ssid.orEmpty()
        pwdDraft = wifi?.password.orEmpty()
        pwdLoadedFromRadio = wifi?.password != null
        editDialogOpen = true
        controller?.readWifiPassword()
    }

    // Show the notice and reboot action only while Wi-Fi changes are pending.
    if (pending) {
        OmmeshGroup {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.warningSubtle)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 16.dp)
                Text(
                    text = i18n("radio.wifi.pending"),
                    color = c.text,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    // Group 1: Wi-Fi power switch + conditional reboot action
    OmmeshGroup {
        OmmeshSwitchRow(
            label = i18n("radio.wifi.switch"),
            checked = wifi?.enabled == true,
            disabled = !online || controller == null,
            onCheckedChange = { on -> controller?.setWifiEnabled(on) }
        )
        if (pending) {
            OmmeshRowDivider()
            OmmeshActionRow(
                label = i18n("radio.wifi.reboot"),
                disabled = !canReboot,
                onClick = { confirmReboot = true }
            )
        }
    }

    if (confirmReboot && canReboot) {
        OmmeshConfirmDialog(
            title = i18n("radio.power.rebootTitle"),
            body = i18n("radio.power.rebootBody"),
            confirmLabel = i18n("radio.power.rebootConfirm"),
            confirmVariant = OmmeshButtonVariant.PRIMARY,
            onDismiss = { confirmReboot = false },
            onConfirm = {
                confirmReboot = false
                val current = controller?.snapshot?.value
                if (current != null && current.status == SessionStatus.READY &&
                    current.selfInfo?.publicKey == radioKey && current.wifiState?.pending == true
                ) {
                    onRebootRadio()
                    onShowToast(OmmeshI18n.t("radio.wifi.rebooting"))
                }
            }
        )
    }

    // Group 2: Network + Password rows (matching Web WifiPage.tsx:54-57)
    val hasSsid = !wifi?.ssid.isNullOrBlank()
    OmmeshGroup(title = i18n("radio.wifi.network")) {
        OmmeshLinkRow(
            label = i18n("radio.wifi.network"),
            value = wifi?.ssid?.takeIf { it.isNotBlank() } ?: i18n("radio.wifi.notSet"),
            disabled = !online || controller == null,
            onClick = ::openNetworkDialog
        )
        OmmeshRowDivider()
        OmmeshLinkRow(
            label = i18n("radio.wifi.password"),
            value = if (hasSsid) "••••••••" else i18n("radio.wifi.notSet"),
            disabled = !online || controller == null,
            onClick = ::openNetworkDialog
        )
    }

    // Group 3: Now (State with 8dp c.success dot + mono IP with trailing CopyIcon)
    if (wifi != null && wifi.enabled) {
        OmmeshGroup(title = i18n("radio.wifi.now")) {
            OmmeshInfoRow(
                label = i18n("radio.wifi.state"),
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (wifi.connected) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(c.shape(999.dp))
                                    .background(c.success)
                            )
                        }
                        Text(
                            text = i18n(if (wifi.connected) "radio.wifi.connected" else "radio.wifi.disconnected"),
                            color = c.textMuted,
                            fontSize = 14.sp
                        )
                    }
                }
            )
            if (!wifi.ip.isNullOrBlank()) {
                OmmeshRowDivider()
                OmmeshLinkRow(
                    label = i18n("radio.wifi.address"),
                    showChevron = false,
                    onClick = {
                        copyToClipboard(context, OmmeshI18n.t("radio.wifi.address"), wifi.ip)
                        onShowToast(OmmeshI18n.t("common.copied"))
                    },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = wifi.ip,
                                color = c.textMuted,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1
                            )
                            OmmeshIcon(OmmeshIcons.Copy, tint = c.textFaint, size = 14.dp)
                        }
                    }
                )
            }
        }
    }

    if (editDialogOpen) {
        val ssidTrim = ssidDraft.trim()
        val ssidBytes = ssidTrim.toByteArray(Charsets.UTF_8).size
        val pwdBytes = pwdDraft.toByteArray(Charsets.UTF_8).size
        val ssidErr = when {
            ssidTrim.isEmpty() -> i18n("radio.wifi.ssidEmpty")
            ssidBytes > MeshProtocolConsts.WIFI_SSID_MAX -> i18n("radio.wifi.ssidLong", "max" to MeshProtocolConsts.WIFI_SSID_MAX)
            else -> null
        }
        val pwdErr = if (pwdBytes > MeshProtocolConsts.WIFI_PASSWORD_MAX) {
            i18n("radio.wifi.passwordLong", "max" to MeshProtocolConsts.WIFI_PASSWORD_MAX)
        } else null

        OmmeshConfirmDialog(
            title = i18n("radio.wifi.sheetTitle"),
            confirmLabel = i18n("common.save"),
            confirmEnabled = ssidErr == null && pwdErr == null,
            onConfirm = {
                controller?.setWifiNetwork(ssidTrim, pwdDraft)
                editDialogOpen = false
                onShowToast(OmmeshI18n.t("radio.wifi.saved"))
            },
            onDismiss = { editDialogOpen = false },
            bodyContent = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OmmeshField(label = i18n("radio.wifi.ssidLabel")) {
                        OmmeshTextInput(
                            value = ssidDraft,
                            onValueChange = { ssidDraft = it },
                            placeholder = i18n("radio.wifi.ssidLabel"),
                            isError = ssidErr != null,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (ssidErr != null) {
                        Text(text = ssidErr, color = c.danger, fontSize = 12.sp)
                    }
                    OmmeshField(label = i18n("radio.wifi.password")) {
                        OmmeshPasswordInput(
                            value = pwdDraft,
                            onValueChange = { pwdDraft = it },
                            placeholder = i18n("radio.wifi.password"),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (pwdErr != null) {
                        Text(text = pwdErr, color = c.danger, fontSize = 12.sp)
                    }
                }
            }
        )
    }
}

private fun shortKeyDisplay(keyHex: String): String =
    "${keyHex.take(16)}…"

private fun keyFaultMessage(fault: ParsedPrivateKey.Fault, fromFile: Boolean, lang: String): String = when (fault.code) {
    "empty", "notKey" -> OmmeshI18n.t("radio.key.notKey", lang = lang)
    "newer" -> OmmeshI18n.t("radio.key.newer", lang = lang)
    "notHex" -> OmmeshI18n.t(if (fromFile) "radio.key.notKey" else "radio.key.notHex", lang = lang)
    "length" -> if (fromFile) {
        OmmeshI18n.t("radio.key.notKey", lang = lang)
    } else if (fault.digits < MeshProtocolConsts.KEY_DIGITS) {
        OmmeshI18n.t("radio.key.short", count = MeshProtocolConsts.KEY_DIGITS - fault.digits, lang = lang)
    } else {
        OmmeshI18n.t("radio.key.long", "digits" to fault.digits, lang = lang)
    }
    "shape" -> OmmeshI18n.t("radio.key.shape", lang = lang)
    "prefix" -> OmmeshI18n.t("radio.key.prefix", lang = lang)
    else -> OmmeshI18n.t("radio.key.notKey", lang = lang)
}

@Composable
internal fun KeySubPage(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    onShowToast: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val self = snapshot.selfInfo
    val online = snapshot.status == SessionStatus.READY

    var rawText by remember { mutableStateOf("") }
    var fromFile by remember { mutableStateOf<ParsedPrivateKey.Found?>(null) }
    var askConfirm by remember { mutableStateOf<ParsedPrivateKey.Found?>(null) }

    val openKeyContract = remember { ActivityResultContracts.OpenDocument() }
    val openDocLauncher = rememberLauncherForActivityResult(
        openKeyContract
    ) { uri ->
        if (uri != null) {
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            if (content != null) {
                when (val parsed = readPrivateKeyText(content)) {
                    is ParsedPrivateKey.Found -> {
                        rawText = ""
                        fromFile = parsed
                    }
                    is ParsedPrivateKey.Fault -> {
                        onShowToast(keyFaultMessage(parsed, fromFile = true, lang = lang))
                    }
                }
            }
        }
    }

    val pasted = remember(rawText) { readPrivateKeyText(rawText) }
    val foundKey: ParsedPrivateKey.Found? = fromFile ?: (pasted as? ParsedPrivateKey.Found)
    val digitsLen = remember(rawText) { keyDigits(rawText).length }
    val faultMsg: String? = if (fromFile == null && pasted is ParsedPrivateKey.Fault && pasted.code != "empty") {
        keyFaultMessage(pasted, fromFile = false, lang = lang)
    } else null

    val sameKey = foundKey != null &&
        self != null &&
        foundKey.publicKeyHex != null &&
        foundKey.publicKeyHex.equals(self.publicKey, ignoreCase = true)

    val foundShownKey = foundKey?.let { shortKeyDisplay(it.publicKeyHex ?: it.privateKeyHex) }.orEmpty()
    val hasChatsOnDevice = remember(foundKey, appPrefs, self, snapshot.messages) {
        val pk = foundKey?.publicKeyHex?.lowercase(Locale.ROOT) ?: return@remember false
        appPrefs.lastBackupAt(pk) != null ||
            appPrefs.pinnedByRadio.keys.any { it.equals(pk, ignoreCase = true) } ||
            appPrefs.rememberedBle.any { it.radioKey.equals(pk, ignoreCase = true) } ||
            appPrefs.rememberedTcp.any { it.radioKey.equals(pk, ignoreCase = true) } ||
            (self != null && self.publicKey.equals(pk, ignoreCase = true) && snapshot.messages.isNotEmpty())
    }

    // Group 1: From file (separate group matching Web KeyPage.tsx:85-87)
    OmmeshGroup(title = i18n("radio.key.fromFile")) {
        OmmeshActionRow(
            label = i18n("radio.key.pick"),
            hint = fromFile?.let {
                i18n("radio.key.picked", "name" to (it.name ?: shortKeyDisplay(it.publicKeyHex ?: it.privateKeyHex)))
            } ?: i18n("radio.key.pickHint"),
            icon = OmmeshIcons.FileIcon,
            onClick = { openDocLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
        )
    }

    // Group 2: Paste hex key (multiline mono textarea + TextIcon Paste button + simultaneous hint & digits/128)
    OmmeshGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = i18n("radio.key.paste"),
                    color = c.textMuted,
                    fontSize = 12.sp
                )
                OmmeshButton(
                    onClick = {
                        val clip = clipboard.getText()?.text?.trim()
                        if (!clip.isNullOrBlank()) {
                            fromFile = null
                            rawText = clip
                        } else {
                            onShowToast(OmmeshI18n.t("radio.key.pasteFailed"))
                        }
                    },
                    variant = OmmeshButtonVariant.DEFAULT,
                    size = OmmeshButtonSize.SM
                ) {
                    OmmeshIcon(OmmeshIcons.TextIcon, tint = c.text, size = 15.dp)
                    Text(text = i18n("radio.key.pasteButton"))
                }
            }
            OmmeshTextInput(
                value = rawText,
                onValueChange = {
                    fromFile = null
                    rawText = it
                },
                placeholder = "00112233…",
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                mono = true,
                isError = faultMsg != null,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = faultMsg ?: i18n("radio.key.pasteHint"),
                    color = if (faultMsg != null) c.danger else c.textFaint,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f)
                )
                if (rawText.isNotEmpty()) {
                    Text(
                        text = "$digitsLen/${MeshProtocolConsts.KEY_DIGITS}",
                        color = if (faultMsg != null) c.danger else c.textFaint,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    )
                }
            }
        }
    }

    // Group 3: Dedicated "Whose key" preview group (matching Web KeyPage.tsx:136-156)
    if (foundKey != null) {
        OmmeshGroup {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                OmmeshIcon(
                    imageVector = OmmeshIcons.Check,
                    tint = if (sameKey) c.textMuted else c.success,
                    size = 18.dp,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = when {
                            sameKey -> i18n("radio.key.same")
                            foundKey.name != null -> i18n("radio.key.whoNamed", "name" to foundKey.name)
                            else -> i18n("radio.key.whoUnnamed", "key" to foundShownKey)
                        },
                        color = c.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 19.sp
                    )
                    if (!sameKey) {
                        val chatsText = i18n(if (hasChatsOnDevice) "radio.key.hasChats" else "radio.key.noChats")
                        val sub = remember(foundKey.name, foundShownKey, chatsText, c.textMuted) {
                            buildAnnotatedString {
                                if (foundKey.name != null) {
                                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = c.textMuted)) {
                                        append(foundShownKey)
                                    }
                                    withStyle(SpanStyle(color = c.textMuted)) {
                                        append(" · ")
                                    }
                                }
                                withStyle(SpanStyle(color = c.textMuted)) {
                                    append(chatsText)
                                }
                            }
                        }
                        Text(text = sub, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            }
        }
    }

    // `.page-actions`: Primary LG Apply button outside groups (matching Web KeyPage.tsx:157-161)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.End
    ) {
        OmmeshButton(
            onClick = { if (foundKey != null) askConfirm = foundKey },
            variant = OmmeshButtonVariant.PRIMARY,
            size = OmmeshButtonSize.LG,
            enabled = online && controller != null && foundKey != null && !sameKey
        ) {
            Text(text = i18n("radio.key.apply"))
        }
    }

    // Structured `.key-compare` confirm dialog (matching Web KeyPage.tsx:162-195)
    askConfirm?.let { found ->
        val foundShort = shortKeyDisplay(found.publicKeyHex ?: found.privateKeyHex)
        val selfSavedBefore = self?.let { readVerifiedFullBackupAt(context, it.publicKey) != null } ?: true
        OmmeshConfirmDialog(
            title = if (found.name != null) {
                i18n("radio.key.askTitleNamed", "name" to found.name)
            } else {
                i18n("radio.key.askTitle")
            },
            confirmLabel = i18n("radio.key.apply"),
            confirmVariant = OmmeshButtonVariant.PRIMARY,
            onConfirm = {
                askConfirm = null
                controller?.importPrivateKeyExt(found.privateKeyHex, found.name, reboot = true)
                rawText = ""
                fromFile = null
                onShowToast(OmmeshI18n.t("radio.key.rebooting"))
            },
            onDismiss = { askConfirm = null },
            bodyContent = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (found.savedMs != null) {
                        Text(
                            text = i18n("radio.key.askFile", "when" to formatAgoPhrase(found.savedMs)),
                            color = c.textMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp
                        )
                    }
                    // `.key-compare` structured card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(c.shape(6.dp))
                            .background(c.panel)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                text = i18n("radio.key.askKey"),
                                color = c.textMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.widthIn(min = 56.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = foundShort,
                                    color = c.text,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium
                                )
                                if (self != null && self.publicKey.isNotEmpty()) {
                                    Text(
                                        text = i18n("radio.key.askNow", "value" to shortKeyDisplay(self.publicKey)),
                                        color = c.textMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                        if (found.name != null && self != null && found.name != self.name) {
                            OmmeshRowDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = i18n("radio.key.askName"),
                                    color = c.textMuted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.widthIn(min = 56.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = found.name,
                                        color = c.text,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = i18n("radio.key.askNow", "value" to self.name),
                                        color = c.textMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = i18n(if (hasChatsOnDevice) "radio.key.askBodyChats" else "radio.key.askBody"),
                        color = c.text,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp
                    )
                    if (self != null && !selfSavedBefore) {
                        Text(
                            text = i18n("radio.key.askLoses", "name" to self.name),
                            color = c.textMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        )
                    }
                }
            }
        )
    }
}

// =========================================================================
// SHARED SMALL UI HELPERS FOR SETTINGS SUBPAGES
// =========================================================================

@Composable
internal fun OfflineNoteBox() {
    val c = LocalOmmeshColors.current
    OmmeshGroup {
        Text(
            text = i18n("radio.offline"),
            color = c.textMuted,
            fontSize = 14.sp,
            modifier = Modifier.padding(14.dp)
        )
    }
}

@Composable
internal fun SmallChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(6.dp)
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(if (selected) c.accent.copy(alpha = 0.16f) else c.bg)
            .border(1.dp, if (selected) c.accent else c.borderStrong, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) c.accent else c.text,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

internal fun formatTrimmedDouble(v: Double): String {
    val s = String.format(Locale.US, "%.2f", v)
    return s.trimEnd('0').trimEnd('.')
}

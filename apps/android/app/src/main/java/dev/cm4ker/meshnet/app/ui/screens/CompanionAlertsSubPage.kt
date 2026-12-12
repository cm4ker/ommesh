package dev.cm4ker.meshnet.app.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.R
import dev.cm4ker.meshnet.app.model.AlertFormDraft
import dev.cm4ker.meshnet.app.model.AlertProfile
import dev.cm4ker.meshnet.app.model.CompanionAlerts
import dev.cm4ker.meshnet.app.model.CompanionSettingsAction
import dev.cm4ker.meshnet.app.model.CompanionWiringGuide
import dev.cm4ker.meshnet.app.model.CompanionSettingEditor
import dev.cm4ker.meshnet.app.model.ReminderFormDraft
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.text.tr
import dev.cm4ker.meshnet.app.ui.components.*
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import java.util.Locale

private class CompanionBuzzerWiring(
    val mode: Int,
    val rememberMode: (Int) -> Unit
)

private fun buzzerWiringModes(outputs: Int): List<Int> = buildList {
    if (outputs and 2 != 0) add(1)
    if (outputs and 4 != 0) add(2)
}

@Composable
private fun t096WiringHint(t096: Boolean, mode: Int): String? {
    if (!t096) return null
    return when (mode) {
        1 -> tr(
            "Пассивный пьезоизлучатель между D31 (P3-3) и GND (P3-1).",
            "Connect a passive piezo between D31 (P3-3) and GND (P3-1)."
        )
        2 -> tr(
            "Пассивный пьезоизлучатель между D31 (P3-3) и D29 (P3-4). К GND не подключать.",
            "Connect a passive piezo between D31 (P3-3) and D29 (P3-4). Do not connect it to GND."
        )
        else -> null
    }
}

@Composable
private fun rememberCompanionBuzzerWiring(snapshot: SessionSnapshot): CompanionBuzzerWiring {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("companion_buzzer_wiring", Context.MODE_PRIVATE) }
    val radio = snapshot.selfInfo?.publicKey?.lowercase(Locale.ROOT).orEmpty()
    val key = radio.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    var mode by remember(prefs, key) { mutableIntStateOf(key?.let { prefs.getInt(it, 0) } ?: 0) }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
            if (key != null && changed == key) mode = store.getInt(key, 0)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return CompanionBuzzerWiring(mode) { next ->
        if (key != null && next in 1..2 && prefs.getInt(key, 0) != next) {
            mode = next
            prefs.edit().putInt(key, next).apply()
        }
    }
}

/** Top-of-page master switch card for the companion piezo buzzer (replaces header switch). */
@Composable
private fun CompanionBuzzerSwitchCard(
    live: CompanionAlerts,
    current: AlertProfile,
    modes: List<Int>,
    wiring: CompanionBuzzerWiring,
    request: ((Long, Int, ByteArray) -> Unit)?
) {
    if (!live.piezoSupported || modes.isEmpty()) return
    val enabled = current.tone != 0
    val restore = wiring.mode.takeIf { it in modes } ?: modes.singleOrNull()
    val available = request != null && live.phase != "busy" && live.phase != "unverified" &&
        live.reminderPhase != "busy" && (enabled || restore != null)
    val hint = when {
        !enabled && restore == null -> tr(
            "Сначала выберите схему подключения зуммера ниже.",
            "Choose the buzzer wiring option below first."
        )
        else -> tr(
            "Включает или глушит пищалку на радио без сброса схемы подключения.",
            "Enables or mutes the radio piezo without clearing the wiring choice."
        )
    }
    OmmeshGroup {
        OmmeshSwitchRow(
            label = tr("Звук (зуммер)", "Sound (buzzer)"),
            hint = hint,
            checked = enabled,
            disabled = !available,
            onCheckedChange = { on ->
                if (available && on != enabled) {
                    val tone = if (on) restore else 0
                    if (tone != null) {
                        if (enabled && current.tone in modes) wiring.rememberMode(current.tone)
                        request?.invoke(live.link, 1, current.copy(tone = tone).bytes())
                    }
                }
            }
        )
    }
}

@Composable
internal fun CompanionAlertsSubPage(snapshot: SessionSnapshot, controller: OmmeshController?) {
    CompanionAlertsContents(snapshot, remember(controller) { controller?.let { it::companionAlerts } })
}

@Composable
internal fun CompanionAlertsContents(snapshot: SessionSnapshot, request: ((Long, Int, ByteArray) -> Unit)?) {
    val live = snapshot.companionAlerts
    val link = live.link
    val uri = LocalUriHandler.current
    val online = snapshot.status == SessionStatus.READY && snapshot.selfInfo != null
    if (!online || link == 0L || live.discovery != "supported") {
        val message = when {
            !online || link == 0L -> tr("Подключите компаньон, чтобы прочитать его настройки.", "Connect a companion to read its settings.")
            live.discovery == "unsupported" -> tr("Для этой функции нужна совместимая ommesh-fw. Уведомления телефона работают отдельно.",
                "This feature needs compatible ommesh-fw. Phone notifications are separate.")
            live.discovery == "probing" -> tr("Проверяем возможности компаньона…", "Checking companion capabilities…")
            else -> tr("Возможности компаньона не подтверждены. Переподключите радио.", "Companion capabilities could not be verified. Reconnect the radio.")
        }
        OmmeshGroup {
            OmmeshLinkRow(label = message, showChevron = false)
            if (online && live.discovery == "unsupported") {
                OmmeshLinkRow(label = tr("Открыть выпуски автора", "View author's releases"),
                    onClick = { uri.openUri("https://github.com/cm4ker/ommesh-fw/releases") })
            }
        }
        return
    }

    // Only one initial GET per screen/connection. Never retry a failed write or preview automatically.
    val busy = live.phase == "busy" || live.reminderPhase == "busy"
    LaunchedEffect(request, link, live.piezoSupported, live.extLedSupported, live.reminderSupported) {
        if (!busy) request?.invoke(link, CompanionSettingsAction.REFRESH, byteArrayOf())
    }
    val current = live.profile
    if (current == null) {
        OmmeshGroup {
            OmmeshLinkRow(label = if (live.phase == "unverified") tr("Радио не подтвердило настройки.", "Radio settings not confirmed.")
                else tr("Чтение настроек…", "Reading settings…"), showChevron = false)
            OmmeshActionRow(label = tr("Обновить с радио", "Refresh from radio"), disabled = busy || request == null,
                onClick = { request?.invoke(link, CompanionSettingsAction.REFRESH, byteArrayOf()) })
        }
        return
    }
    val wiring = rememberCompanionBuzzerWiring(snapshot)
    val modes = buzzerWiringModes(live.outputs)
    LaunchedEffect(link, current.tone, modes) {
        if (current.tone in modes) wiring.rememberMode(current.tone)
    }
    key(link, live.piezoSupported, live.extLedSupported) {
        val wiredMode = current.tone.takeIf { it in modes }
            ?: wiring.mode.takeIf { it in modes } ?: modes.singleOrNull() ?: 0
        val reported = AlertFormDraft.from(current).copy(tone = wiredMode)
        var editor by remember { mutableStateOf(CompanionSettingEditor(link, reported)) }
        val state = editor.withReport(link, reported)
        if (state != editor) SideEffect { editor = state }
        val edit = state.draft
        val draft = edit.asProfile()?.let { profile ->
            profile.copy(tone = if (current.tone == 0) 0 else profile.tone)
        }
        val editing = request != null
        val sending = editing && !busy && live.phase != "unverified"
        val tiny = live.supportsTiny(snapshot.mcrs)
        val guide = CompanionWiringGuide.forLiveRadio(live, snapshot.mcrs)
        val displayedMode = if (current.tone == 0) wiredMode else edit.tone
        var wiringGuideOpen by remember { mutableStateOf(false) }
        if (guide != null && wiringGuideOpen) CompanionWiringSheet(
            guide = guide,
            alerts = live,
            onDismiss = { wiringGuideOpen = false }
        )
        fun update(change: AlertFormDraft.() -> AlertFormDraft) {
            val currentEditor = editor.withReport(link, reported)
            editor = currentEditor.copy(draft = currentEditor.draft.change())
        }
        val currentReminder = live.reminder.takeIf { live.reminderSupported }
        val reminderBaseline = currentReminder?.let { ReminderFormDraft.from(it.minutes) }
        var reminderEditor by remember { mutableStateOf<CompanionSettingEditor<ReminderFormDraft>?>(null) }
        val reminderState = reminderBaseline?.let {
            reminderEditor?.withReport(link, it) ?: CompanionSettingEditor(link, it)
        }
        if (reminderState != reminderEditor) SideEffect { reminderEditor = reminderState }
        val reminderDraft = reminderState?.draft
        val minutes = reminderDraft?.asMinutes()

        val wantsProfile = live.outputs != 0 && (draft != current || !live.durable)
        val wantsReminder = currentReminder != null && (minutes != currentReminder.minutes || !currentReminder.durable)
        val applyPayload = if (
            !busy && (live.outputs == 0 || draft != null) &&
            (!wantsProfile || live.phase != "unverified") &&
            (!wantsReminder || (minutes != null && live.reminderPhase != "unverified"))
        ) CompanionSettingsAction.encode(
            draft.takeIf { wantsProfile },
            minutes.takeIf { wantsReminder }
        ) else null

        CompanionBuzzerSwitchCard(live, current, modes, wiring, request)
        if (live.reminderSupported) CompanionReminderContents(live, reminderDraft, editing) { change ->
            reminderBaseline?.let { reportedReminder ->
                val latest = reminderEditor?.withReport(link, reportedReminder)
                    ?: CompanionSettingEditor(link, reportedReminder)
                reminderEditor = latest.copy(draft = latest.draft.change())
            }
        }
        OmmeshGroup(note = tr("Сигнал подаёт само радио при новом входящем сообщении. Настройки звука телефона не меняются.",
            "The radio signals a new incoming message. Phone notification settings are not changed.")) {
            if (live.ledOptions.size > 1) {
                val ledWiring = if (tiny) tr(
                    "D45 (P3-7) → светодиод с последовательным резистором → GND. Если вывод занят, не включайте внешний светодиод.",
                    "D45 (P3-7) → LED with a series resistor → GND. If the pin is in use, leave the external LED off."
                ) else tr(
                    "Используйте светодиод с последовательным резистором. Проверьте номер вывода по схеме платы.",
                    "Use an LED with a series resistor. Verify the pin on the board schematic."
                )
                val choices = live.ledOptions.map { mode ->
                    OmmeshSelectOption(mode, alertLedLabel(mode), hint = if (mode == 2) ledWiring else null)
                }
                OmmeshSelectRow(label = tr("Светодиод", "LED"), value = edit.led, options = choices,
                    hint = if (edit.led == 2) ledWiring else null, disabled = !editing, onSelect = { update { copy(led = it) } })
            }
            if (modes.isNotEmpty()) {
                val wiringLabels = modes.associateWith { mode ->
                    if (mode == 1) tr("Один выход", "Single-ended")
                    else tr("Два выхода в противофазе", "Differential pair")
                }
                OmmeshSelectRow(
                    label = tr("Подключение зуммера", "Buzzer wiring"),
                    value = wiringLabels[displayedMode] ?: tr("Выбрать", "Choose"),
                    options = wiringLabels.map { (mode, label) ->
                        OmmeshSelectOption(label, label, hint = t096WiringHint(tiny, mode))
                    },
                    hint = t096WiringHint(tiny, displayedMode)
                        ?: if (current.tone == 0 && wiredMode == 0)
                            tr("Выберите схему, затем включите звук выше.", "Choose the wiring, then enable sound above.")
                        else null,
                    disabled = !editing,
                    onSelect = { selected ->
                        val mode = wiringLabels.entries.first { it.value == selected }.key
                        if (current.tone == 0) {
                            // Safe: remember wiring without driving either GPIO while muted.
                            wiring.rememberMode(mode)
                        }
                        update { copy(tone = mode) }
                    }
                )
            }
            if (guide != null) OmmeshLinkRow(
                icon = OmmeshIcons.Help,
                label = tr("Как подключить", "How to wire"),
                hint = guide.boardName,
                onClick = { wiringGuideOpen = true }
            )
            OmmeshLinkRow(
                icon = OmmeshIcons.External,
                label = tr("Схема распайки (GitHub)", "Soldering diagram (GitHub)"),
                hint = guide?.boardName ?: tr("Все 10 плат ommesh-fw", "All 10 ommesh-fw boards"),
                onClick = { uri.openUri(guide?.guideUrl ?: CompanionWiringGuide.ALL_BOARDS_GUIDE_URL) }
            )
            if (live.outputs != 0) OmmeshSelectRow(label = tr("Рисунок сигнала", "Signal pattern"), value = edit.pattern, disabled = !editing,
                options = (0..2).map { OmmeshSelectOption(it, alertPatternLabel(it, tiny)) }, onSelect = { update { copy(pattern = it) } })
            if (live.outputs == 0) OmmeshLinkRow(label = tr("Нет доступных выходов.", "No outputs are available."), showChevron = false)
        }
        if (live.outputs and 6 != 0) OmmeshGroup(title = tr("Тихие часы", "Quiet hours"), note = tr("По времени компаньона. Расписание глушит звук, но не вспышку; если время неизвестно, звук останется выключенным.", "Uses the companion clock. Quiet hours mute sound, not light. With a schedule and no clock, sound stays muted.")) {
            OmmeshSwitchRow(label = tr("Отключать звук по расписанию", "Mute sound on schedule"), checked = edit.quiet, disabled = !editing, onCheckedChange = { update { copy(quiet = it) } })
            if (edit.quiet) {
                OutlinedTextField(edit.start, { update { copy(start = it) } }, singleLine = true, enabled = editing, label = { Text(tr("С (чч:мм)","From (HH:mm)")) })
                OutlinedTextField(edit.end, { update { copy(end = it) } }, singleLine = true, enabled = editing, label = { Text(tr("До (чч:мм)","Until (HH:mm)")) })
                if (draft == null) Text(tr("Укажите две разные отметки от 00:00 до 23:59.", "Enter two different times between 00:00 and 23:59."))
            }
        }
        OmmeshGroup {
            CompanionCommandRow(label = tr("Применить", "Apply"), available = editing && applyPayload != null,
                onClick = { applyPayload?.let { request?.invoke(link, CompanionSettingsAction.APPLY, it) } })
            CompanionCommandRow(label = tr("Проверить сигнал", "Preview signal"),
                hint = tr("Краткий сигнал сейчас, даже в тихие часы. Без сохранения.", "Play briefly now, even during quiet hours. Does not save."),
                available = sending && draft != null && (draft.led != 0 || draft.tone != 0),
                onClick = { draft?.let { request?.invoke(link, 2, it.bytes()) } })
            CompanionCommandRow(label = tr("Остановить текущий сигнал", "Silence current signal"),
                available = sending && live.outputs != 0, onClick = { request?.invoke(link, 3, byteArrayOf()) })
            CompanionCommandRow(label = tr("Обновить с радио", "Refresh from radio"), available = editing && !busy,
                onClick = { request?.invoke(link, CompanionSettingsAction.REFRESH, byteArrayOf()) })
            val profileFeedback = when (live.phase) {
                "busy" -> tr("Ожидаем ответ компаньона…", "Waiting for the companion…")
                "unverified" -> tr("Радио не подтвердило ответ. Обновите с радио; черновик не сброшен.",
                    "Response not verified. Refresh from the radio; your draft was kept.")
                "saved" -> tr("Сохранено и проверено чтением.", "Saved and verified by reading back.")
                "temporary" -> tr("Применено, но постоянное сохранение не подтверждено.",
                    "Applied; persistent storage was not confirmed.")
                "different" -> {
                    val tone = when (current.tone) {
                        1 -> tr("один выход", "single")
                        2 -> tr("противофаза", "differential")
                        else -> tr("без звука", "no sound")
                    }
                    val quiet = if (current.start == AlertProfile.NO_QUIET) tr("тихих часов нет", "no quiet hours")
                        else "${AlertProfile.time(current.start)}–${AlertProfile.time(current.end)}"
                    val actual = "${alertLedLabel(current.led)} · $tone · ${alertPatternLabel(current.pattern, tiny)} · $quiet"
                    tr("На радио другие настройки: $actual.", "The radio reports different settings: $actual.")
                }
                "tested" -> tr("Радио приняло команду проверки.", "The radio accepted the preview command.")
                "silenced" -> tr("Остановлен только текущий сигнал.", "Only the current signal was silenced.")
                else -> if (live.durable) tr("Настройки сохранены в памяти компаньона.", "Settings are stored on the companion.")
                    else tr("Постоянное сохранение не подтверждено.", "Persistent storage is unconfirmed.")
            }
            CompanionStatusLine(if (live.reminderSupported) {
                tr("Свет и звук: ", "Light and sound: ") + profileFeedback
            } else profileFeedback)
            if (live.reminderSupported) CompanionStatusLine(
                tr("Повтор: ", "Repeats: ") + companionReminderFeedback(live)
            )
        }
    }
}

@Composable
private fun CompanionReminderContents(
    live: CompanionAlerts,
    edit: ReminderFormDraft?,
    editing: Boolean,
    update: (ReminderFormDraft.() -> ReminderFormDraft) -> Unit
) {
    OmmeshGroup(
        title = tr("Повтор без Bluetooth", "Repeat without Bluetooth"),
        note = tr("Только звук, без повторных вспышек. Компаньон напоминает о новых сообщениях со звуковым сигналом, пока они не выгружены в Ommesh. Тихие часы действуют и на повтор.",
            "Sound only, without extra flashes. The companion reminds you about new messages that triggered sound until they are received by Ommesh. Quiet hours also apply."),
    ) {
        if (edit != null) {
            val minutes = edit.asMinutes()
            OmmeshSwitchRow(label = tr("Повторять сигнал", "Repeat the sound"), checked = edit.repeat,
                disabled = !editing, onCheckedChange = { update { copy(repeat = it) } })
            if (edit.repeat) {
                OutlinedTextField(
                    value = edit.interval,
                    onValueChange = { if (it.length <= 4 && it.all { c -> c in '0'..'9' }) {
                        update { copy(interval = it) }
                    } },
                    label = { Text(tr("Интервал, минут", "Interval, minutes")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = editing,
                    isError = minutes == null,
                    supportingText = { Text(tr("От 1 до 1440 минут", "1 to 1440 minutes")) },
                )
            }
        }
    }
}

@Composable
private fun companionReminderFeedback(live: CompanionAlerts): String {
    val current = live.reminder
    return when (live.reminderPhase) {
            "busy" -> tr("Проверяем настройку…", "Checking the setting…")
            "unverified" -> tr("Компаньон не подтвердил интервал.", "The companion did not confirm the interval.")
            "different" -> if (current?.minutes == 0) tr("Повтор на компаньоне выключен.", "Repeats are off on the companion.")
                else tr("Компаньон вернул другой интервал: ${current?.minutes} мин.",
                    "The companion returned a different interval: ${current?.minutes} min.")
            "saved" -> tr("Интервал сохранён и проверен чтением.", "The interval was saved and verified by reading back.")
            "temporary" -> tr("Интервал применён, но сохранение не подтверждено.", "The interval was applied, but storage is unconfirmed.")
            else -> if (current == null) tr("Читаем интервал…", "Reading the interval…")
                else if (!current.durable) tr("Постоянное сохранение не подтверждено.", "Persistent storage is unconfirmed.")
                else tr("Интервал сохранён в памяти компаньона.", "The interval is stored on the companion.")
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompanionWiringSheet(
    guide: CompanionWiringGuide,
    alerts: CompanionAlerts,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.elevated,
        contentColor = c.text,
        shape = c.sheetShape(),
        dragHandle = null
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 18.dp)
        ) {
            OmmeshSheetGrab()
            Text(guide.boardName, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            guide.revision?.let { Text(it, color = c.textMuted) }
            val modes = guide.availableModes(alerts)
            if (modes.isNotEmpty() || guide.hasExternalLed(alerts)) Text(
                tr("Сверьте маркировку и ревизию платы. Паяйте при отключённых USB и аккумуляторе.",
                    "Verify the board and revision. Disconnect USB and battery before soldering."),
                color = c.textMuted,
                modifier = Modifier.padding(vertical = 6.dp)
            )
            if (guide.usesApprovedArtwork(alerts)) {
                val diagram = painterResource(R.drawable.t096_alert_wiring_rev_b)
                Image(
                    painter = diagram,
                    contentDescription = tr(
                        "Вид сзади, USB-C сверху. P3-1 — верхний контакт P3.",
                        "Back view, USB-C at top. P3-1 is the top pad of P3."
                    ),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                        .aspectRatio(diagram.intrinsicSize.width / diagram.intrinsicSize.height)
                )
            }
            if (modes.isNotEmpty() || guide.hasExternalLed(alerts)) Column(
                Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    .border(1.dp, c.textMuted, RoundedCornerShape(8.dp)).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (1 in modes && 2 in modes) Text(
                    tr("Выберите один вариант подключения пьезо.", "Choose one piezo wiring option."),
                    fontSize = 13.sp
                )
                if (1 in modes) CompanionWiringCircuit(
                    tr("Один пин", "Single-ended"), requireNotNull(guide.piezoA),
                    requireNotNull(guide.ground).let { if (it.startsWith("GND")) it else "$it · GND" }
                )
                if (2 in modes) CompanionWiringCircuit(
                    tr("Мост · без GND", "Bridge · no GND"), requireNotNull(guide.piezoA), requireNotNull(guide.piezoB)
                )
                if (guide.hasExternalLed(alerts)) CompanionWiringCircuit(
                    tr("Внешний LED · 3,3 кОм", "External LED · 3.3 kΩ"), requireNotNull(guide.externalLed),
                    requireNotNull(guide.ground).let { if (it.startsWith("GND")) it else "$it · GND" }, led = true
                )
            }
            if (modes.isNotEmpty()) Text(
                tr("Только пассивный пьезоизлучатель. Активную пищалку и динамик к GPIO не подключайте.",
                    "Use a passive piezo only. Do not connect an active buzzer or speaker to GPIO."),
                color = c.textMuted, fontSize = 13.sp
            )
            if (guide.hasOnboardLed(alerts)) Text(
                tr("Встроенный LED: ${guide.onboardLed}. Пайка не нужна.",
                    "Onboard LED: ${guide.onboardLed}. No soldering required."),
                color = c.text, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp)
            )
            val boardNote = when (guide) {
                CompanionWiringGuide.HELTEC_T096 -> if (guide.hasExternalLed(alerts)) tr(
                    "D45 только если не распаяна SPI-флеш U8 и вывод свободен.",
                    "Use D45 only if U8 SPI flash is not fitted and the pin is free."
                ) else null
                CompanionWiringGuide.HELTEC_T114 -> if (guide.hasExternalLed(alerts)) tr(
                    "Для внешнего LED используйте D30, не D45: D45 может быть занят SPI-флеш.",
                    "Use D30 for the external LED, not D45: D45 may be used by SPI flash."
                ) else null
                CompanionWiringGuide.HELTEC_V4 -> if (guide.hasExternalLed(alerts)) tr(
                    "Не используйте J3-18 (GPIO7): на V4 он управляет питанием усилителя.",
                    "Do not use J3-18 (GPIO7): it controls amplifier power on the V4."
                ) else null
                CompanionWiringGuide.XIAO_C6 -> if (guide.hasExternalLed(alerts)) tr(
                    "Не включайте внешний LED, если на D4/D5 подключён I²C.",
                    "Do not enable the external LED if D4/D5 are in use for I²C."
                ) else null
                CompanionWiringGuide.PROMICRO -> tr(
                    "Сверьте GPIO на своей плате: расположение площадок у клонов различается.",
                    "Check the GPIO markings: pad locations differ across clones."
                )
                CompanionWiringGuide.T_ECHO -> tr(
                    "CN1: внутренний разъём 2×5. Проверьте нумерацию контактов.",
                    "CN1: internal 2×5 connector. Verify its pin numbering."
                )
                CompanionWiringGuide.MESH_POCKET -> tr(
                    "P1: внутренний сервисный ряд. Для штатного LED корпус вскрывать не нужно.",
                    "P1: internal service header. The onboard LED works without opening the case."
                )
                else -> null
            }
            boardNote?.let { Text(it, color = c.textMuted, fontSize = 13.sp) }
            val sheetUri = LocalUriHandler.current
            OmmeshGroup(modifier = Modifier.padding(top = 12.dp)) {
                OmmeshLinkRow(
                    icon = OmmeshIcons.External,
                    label = tr("Открыть схему распайки (GitHub)", "Open soldering diagram (GitHub)"),
                    hint = guide.boardName,
                    onClick = { sheetUri.openUri(guide.guideUrl) }
                )
            }
        }
    }
}

/** Connector boxes represent solder pads; this is a schematic, not a physical pinout drawing. */
@Composable
private fun CompanionWiringCircuit(label: String, from: String, to: String, led: Boolean = false) {
    val c = LocalOmmeshColors.current
    Column {
        Text(label, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            val pad = Modifier.weight(1f)
                .border(1.dp, c.textMuted, RoundedCornerShape(4.dp)).padding(4.dp)
            Text(from, pad, color = c.text, fontSize = 12.sp)
            Canvas(Modifier.width(75.dp).height(30.dp)) {
                val m = size.height / 2
                fun x(f: Float) = f * size.width
                val stroke = 1.4.dp.toPx()
                fun wire(a: Float, b: Float) = drawLine(c.text, Offset(x(a), m), Offset(x(b), m), stroke)
                drawCircle(c.text, stroke, Offset(0f, m))
                drawCircle(c.text, stroke, Offset(size.width, m))
                if (led) {
                    val h = 4.dp.toPx()
                    wire(0f, .09f); wire(.39f, .49f); wire(.75f, 1f)
                    drawRect(c.text, Offset(x(.09f), m - h),
                        androidx.compose.ui.geometry.Size(x(.30f), 2 * h), style = Stroke(stroke))
                    val diode = Path().apply {
                        moveTo(x(.49f), m - h); lineTo(x(.72f), m); lineTo(x(.49f), m + h); close()
                    }
                    drawPath(diode, c.text, style = Stroke(stroke))
                    drawLine(c.text, Offset(x(.75f), m-h), Offset(x(.75f), m+h), stroke)
                    for (shift in listOf(0f, .12f)) {
                        val head = Offset(x(.65f + shift), m - 11.dp.toPx())
                        drawLine(c.text, Offset(x(.56f + shift), m - 7.dp.toPx()), head, stroke)
                        drawLine(c.text, head, head + Offset(-3.dp.toPx(), 0f), stroke)
                        drawLine(c.text, head, head + Offset(0f, 3.dp.toPx()), stroke)
                    }
                } else {
                    val radius = 8.dp.toPx()
                    val center = Offset(size.width / 2, m)
                    drawLine(c.text, Offset(0f, m), center - Offset(radius, 0f), stroke)
                    drawLine(c.text, center + Offset(radius, 0f), Offset(size.width, m), stroke)
                    drawCircle(c.text, radius, center, style = Stroke(stroke))
                    drawCircle(c.text, 4.dp.toPx(), center, style = Stroke(stroke))
                }
            }
            Text(to, pad, color = c.text, fontSize = 12.sp)
        }
        Text(
            if (led) tr("Резистор → анод (+); катод (−) → GND.", "Resistor → anode (+); cathode (−) → GND.")
            else tr("Пассивный пьезодиск между указанными контактами.", "Passive piezo disc between the labelled pads."),
            color = c.textMuted, fontSize = 12.sp
        )
    }
}

/** Preserve the row's appearance while the command lane is in flight, but expose a
 * disabled action to accessibility and block taps until the radio answers. */
@Composable
private fun CompanionCommandRow(label: String, available: Boolean, hint: String? = null, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().clickable(enabled = available, onClick = onClick)) {
        OmmeshLinkRow(label = label, hint = hint, tone = OmmeshRowTone.ACCENT, showChevron = false)
    }
}

@Composable
private fun CompanionStatusLine(text: String) {
    // A reply (or an error) should not move the controls up and down under the user's finger.
    Text(
        text = text, color = LocalOmmeshColors.current.textMuted, fontSize = 12.sp, lineHeight = 16.sp,
        minLines = 3, maxLines = 3, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun alertLedLabel(mode: Int): String = when (mode) {
    0 -> tr("Выключен", "Off")
    1 -> tr("Встроенный", "Onboard")
    2 -> tr("Внешний LED D45", "External LED D45")
    else -> tr("Неизвестный выход", "Unknown output")
}

@Composable
private fun alertPatternLabel(pattern: Int, tiny: Boolean): String = when (pattern) {
    0 -> if (tiny) tr("Tiny (по умолчанию)", "Tiny (default)") else tr("Один импульс", "One pulse")
    1 -> tr("Два импульса", "Two pulses")
    2 -> tr("Три импульса", "Three pulses")
    else -> tr("Неизвестный рисунок", "Unknown pattern")
}

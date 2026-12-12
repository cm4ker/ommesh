package dev.cm4ker.meshnet.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.model.AlertProfile
import dev.cm4ker.meshnet.app.model.CompanionAlerts
import dev.cm4ker.meshnet.app.model.CompanionSettingsAction
import dev.cm4ker.meshnet.app.model.CompanionWiringGuide
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.text.tr
import dev.cm4ker.meshnet.app.ui.components.*
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import kotlinx.coroutines.delay

private fun buzzerWiringModes(outputs: Int): List<Int> = buildList {
    if (outputs and 2 != 0) add(1)
    if (outputs and 4 != 0) add(2)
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
            !online || link == 0L -> tr(
                "Подключите компаньон, чтобы прочитать его настройки.",
                "Connect a companion to read its settings."
            )
            live.discovery == "unsupported" -> tr(
                "Для этой функции нужна совместимая прошивка ommesh-fw. Уведомления телефона работают отдельно.",
                "This feature needs compatible ommesh-fw. Phone notifications are separate."
            )
            live.discovery == "probing" -> tr(
                "Проверяем возможности компаньона…",
                "Checking companion capabilities…"
            )
            else -> tr(
                "Возможности компаньона не подтверждены. Переподключите радио.",
                "Companion capabilities could not be verified. Reconnect the radio."
            )
        }
        OmmeshGroup {
            OmmeshLinkRow(label = message, showChevron = false)
            if (online && live.discovery == "unsupported") {
                OmmeshLinkRow(
                    icon = OmmeshIcons.External,
                    label = tr("Открыть выпуски ommesh-fw", "View ommesh-fw releases"),
                    onClick = { uri.openUri("https://github.com/cm4ker/ommesh-fw/releases") }
                )
            }
        }
        return
    }

    val busy = live.phase == "busy" || live.reminderPhase == "busy"
    LaunchedEffect(request, link, live.piezoSupported, live.extLedSupported, live.reminderSupported) {
        if (!busy) request?.invoke(link, CompanionSettingsAction.REFRESH, byteArrayOf())
    }

    val current = live.profile
    if (current == null) {
        OmmeshGroup {
            OmmeshLinkRow(
                label = if (live.phase == "unverified") {
                    tr("Радио не подтвердило настройки оповещений.", "Radio did not confirm alert settings.")
                } else {
                    tr("Чтение настроек с радио…", "Reading settings from the radio…")
                },
                showChevron = false
            )
        }
        return
    }

    val modes = if (live.piezoSupported) buzzerWiringModes(live.outputs) else emptyList()
    val tiny = live.supportsTiny(snapshot.mcrs)
    val guide = CompanionWiringGuide.forLiveRadio(live, snapshot.mcrs)
    val canSend = request != null && !busy
    val currentReminder = live.reminder.takeIf { live.reminderSupported }

    fun applyProfile(next: AlertProfile) {
        if (request == null || busy) return
        CompanionSettingsAction.encode(next, null)?.let {
            request(link, CompanionSettingsAction.APPLY, it)
        }
    }

    fun applyReminder(minutes: Int) {
        if (request == null || busy || !live.reminderSupported) return
        CompanionSettingsAction.encode(null, minutes)?.let {
            request(link, CompanionSettingsAction.APPLY, it)
        }
    }

    // Local text states for debounced auto-apply while typing.
    val quietEnabled = current.start != AlertProfile.NO_QUIET && current.end != AlertProfile.NO_QUIET
    var startText by remember(link) {
        mutableStateOf(if (quietEnabled) AlertProfile.time(current.start) else "22:00")
    }
    var endText by remember(link) {
        mutableStateOf(if (quietEnabled) AlertProfile.time(current.end) else "07:00")
    }
    LaunchedEffect(current.start, current.end) {
        if (current.start != AlertProfile.NO_QUIET && current.end != AlertProfile.NO_QUIET) {
            startText = AlertProfile.time(current.start)
            endText = AlertProfile.time(current.end)
        }
    }

    val parsedStart = AlertProfile.parseTime(startText)
    val parsedEnd = AlertProfile.parseTime(endText)
    val quietValid = !quietEnabled || (parsedStart != null && parsedEnd != null && parsedStart != parsedEnd)
    LaunchedEffect(quietEnabled, startText, endText, link) {
        if (!quietEnabled || request == null) return@LaunchedEffect
        val s = AlertProfile.parseTime(startText) ?: return@LaunchedEffect
        val e = AlertProfile.parseTime(endText) ?: return@LaunchedEffect
        if (s == e || (s == current.start && e == current.end)) return@LaunchedEffect
        delay(600)
        applyProfile(current.copy(start = s, end = e))
    }

    val repeatEnabled = (currentReminder?.minutes ?: 0) > 0
    var intervalText by remember(link) {
        mutableStateOf((currentReminder?.minutes?.takeIf { it > 0 } ?: 15).toString())
    }
    LaunchedEffect(currentReminder?.minutes) {
        val m = currentReminder?.minutes ?: 0
        if (m > 0) intervalText = m.toString()
    }
    val parsedInterval = intervalText.toIntOrNull()?.takeIf { it in 1..1440 }
    LaunchedEffect(repeatEnabled, intervalText, link) {
        if (!repeatEnabled || request == null || !live.reminderSupported) return@LaunchedEffect
        val mins = intervalText.toIntOrNull()?.takeIf { it in 1..1440 } ?: return@LaunchedEffect
        if (mins == currentReminder?.minutes) return@LaunchedEffect
        delay(600)
        applyReminder(mins)
    }

    // ---- Main alert outputs & soldering diagram link ----
    OmmeshGroup(
        note = tr(
            "Сигнал подаёт само радио при новом входящем сообщении. Настройки звука телефона не меняются.",
            "The radio signals a new incoming message. Phone notification settings are not changed."
        )
    ) {
        if (live.ledOptions.size > 1) {
            val ledHint = tr(
                "Используйте светодиод с последовательным резистором (220 Ом – 3,3 кОм). Проверьте номер вывода по схеме платы.",
                "Use an LED with a series resistor (220 Ω – 3.3 kΩ). Verify the pin on the board schematic."
            )
            val choices = live.ledOptions.map { mode ->
                OmmeshSelectOption(mode, alertLedLabel(mode), hint = if (mode == 2) ledHint else null)
            }
            OmmeshSelectRow(
                label = tr("Светодиод", "LED"),
                value = current.led,
                options = choices,
                hint = if (current.led == 2) ledHint else null,
                disabled = !canSend,
                onSelect = { mode ->
                    if (mode != current.led) applyProfile(current.copy(led = mode))
                }
            )
        }
        if (modes.isNotEmpty()) {
            val buzzerChoices = buildList {
                add(OmmeshSelectOption(0, tr("Выкл", "Off")))
                if (1 in modes) add(OmmeshSelectOption(1, tr("Один выход", "Single-ended")))
                if (2 in modes) add(OmmeshSelectOption(2, tr("Два выхода в противофазе", "Differential pair")))
            }
            OmmeshSelectRow(
                label = tr("Зуммер", "Buzzer"),
                value = current.tone,
                options = buzzerChoices,
                disabled = !canSend,
                onSelect = { mode ->
                    if (mode != current.tone) applyProfile(current.copy(tone = mode))
                }
            )
        }
        if (live.outputs != 0) {
            OmmeshSelectRow(
                label = tr("Рисунок сигнала", "Signal pattern"),
                value = current.pattern,
                disabled = !canSend,
                options = (0..2).map { OmmeshSelectOption(it, alertPatternLabel(it, tiny)) },
                onSelect = { pat ->
                    if (pat != current.pattern) applyProfile(current.copy(pattern = pat))
                }
            )
        } else {
            OmmeshLinkRow(
                label = tr("На этой плате нет доступных выходов оповещений.", "No alert outputs are available on this board."),
                showChevron = false
            )
        }
        OmmeshLinkRow(
            icon = OmmeshIcons.External,
            label = tr("Схема распайки (GitHub)", "Soldering diagram (GitHub)"),
            hint = guide?.boardName ?: tr("Все 10 плат ommesh-fw", "All 10 ommesh-fw boards"),
            onClick = { uri.openUri(guide?.guideUrl ?: CompanionWiringGuide.ALL_BOARDS_GUIDE_URL) }
        )
    }

    // ---- Repeat without Bluetooth ----
    if (live.reminderSupported && currentReminder != null) {
        OmmeshGroup(
            title = tr("Повтор без Bluetooth", "Repeat without Bluetooth"),
            note = tr(
                "Только звук, без повторных вспышек. Компаньон напоминает о новых сообщениях, пока они не выгружены в Ommesh. Тихие часы действуют и на повтор.",
                "Sound only, without extra flashes. The companion reminds you about new messages until they are received by Ommesh. Quiet hours also apply."
            )
        ) {
            OmmeshSwitchRow(
                label = tr("Повторять сигнал", "Repeat the sound"),
                checked = repeatEnabled,
                disabled = !canSend,
                onCheckedChange = { on ->
                    val mins = if (on) (parsedInterval ?: 15) else 0
                    if (on) intervalText = mins.toString()
                    applyReminder(mins)
                }
            )
            if (repeatEnabled) {
                OutlinedTextField(
                    value = intervalText,
                    onValueChange = { if (it.length <= 4 && it.all { c -> c in '0'..'9' }) intervalText = it },
                    label = { Text(tr("Интервал, минут", "Interval, minutes")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = request != null,
                    isError = parsedInterval == null,
                    supportingText = { Text(tr("От 1 до 1440 минут", "1 to 1440 minutes")) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }

    // ---- Quiet hours ----
    if (live.piezoSupported && live.outputs and 6 != 0) {
        OmmeshGroup(
            title = tr("Тихие часы", "Quiet hours"),
            note = tr(
                "По времени компаньона. Расписание глушит звук, но не вспышку; если время неизвестно, звук останется выключенным.",
                "Uses the companion clock. Quiet hours mute sound, not light. With a schedule and no clock, sound stays muted."
            )
        ) {
            OmmeshSwitchRow(
                label = tr("Отключать звук по расписанию", "Mute sound on schedule"),
                checked = quietEnabled,
                disabled = !canSend,
                onCheckedChange = { on ->
                    if (!on) {
                        applyProfile(current.copy(start = AlertProfile.NO_QUIET, end = AlertProfile.NO_QUIET))
                    } else {
                        val s = parsedStart?.takeIf { parsedEnd != null && it != parsedEnd } ?: (22 * 60)
                        val e = parsedEnd?.takeIf { parsedStart != null && it != parsedStart } ?: (7 * 60)
                        startText = AlertProfile.time(s)
                        endText = AlertProfile.time(e)
                        applyProfile(current.copy(start = s, end = e))
                    }
                }
            )
            if (quietEnabled) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it },
                    singleLine = true,
                    enabled = request != null,
                    label = { Text(tr("С (чч:мм)", "From (HH:mm)")) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                )
                OutlinedTextField(
                    value = endText,
                    onValueChange = { endText = it },
                    singleLine = true,
                    enabled = request != null,
                    label = { Text(tr("До (чч:мм)", "Until (HH:mm)")) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                )
                if (!quietValid) {
                    Text(
                        tr("Укажите две разные отметки от 00:00 до 23:59.", "Enter two different times between 00:00 and 23:59."),
                        color = LocalOmmeshColors.current.danger,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }

    // ---- Actions & live status ----
    OmmeshGroup {
        CompanionCommandRow(
            label = tr("Проверить сигнал", "Preview signal"),
            hint = tr("Краткий сигнал сейчас, даже в тихие часы. Без сохранения.", "Play briefly now, even during quiet hours. Does not save."),
            available = canSend && (current.led != 0 || current.tone != 0),
            onClick = { request?.invoke(link, 2, current.bytes()) }
        )
        CompanionCommandRow(
            label = tr("Остановить текущий сигнал", "Silence current signal"),
            available = canSend && live.outputs != 0,
            onClick = { request?.invoke(link, 3, byteArrayOf()) }
        )
        val statusText = when (live.phase) {
            "busy" -> tr("Применяем на радио…", "Applying to the radio…")
            "unverified" -> tr("Радио не подтвердило команду.", "Radio did not confirm the command.")
            "saved" -> tr("Сохранено и проверено чтением.", "Saved and verified by reading back.")
            "temporary" -> tr("Применено, но постоянное сохранение не подтверждено.", "Applied; persistent storage was not confirmed.")
            "tested" -> tr("Радио приняло команду проверки.", "The radio accepted the preview command.")
            "silenced" -> tr("Остановлен только текущий сигнал.", "Only the current signal was silenced.")
            else -> if (live.durable) {
                tr("Настройки сохранены в памяти компаньона.", "Settings are stored on the companion.")
            } else {
                tr("Постоянное сохранение не подтверждено.", "Persistent storage is unconfirmed.")
            }
        }
        CompanionStatusLine(statusText)
    }
}

@Composable
private fun CompanionCommandRow(label: String, available: Boolean, hint: String? = null, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().clickable(enabled = available, onClick = onClick)) {
        OmmeshLinkRow(label = label, hint = hint, tone = OmmeshRowTone.ACCENT, showChevron = false)
    }
}

@Composable
private fun CompanionStatusLine(text: String) {
    Text(
        text = text,
        color = LocalOmmeshColors.current.textMuted,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        minLines = 2,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun alertLedLabel(mode: Int): String = when (mode) {
    0 -> tr("Выкл", "Off")
    1 -> tr("Встроенный", "Onboard")
    2 -> tr("Внешний", "External")
    else -> tr("Неизвестный выход", "Unknown output")
}

@Composable
private fun alertPatternLabel(pattern: Int, tiny: Boolean): String = when (pattern) {
    0 -> if (tiny) tr("Короткий писк", "Tiny") else tr("Короткий", "Short")
    1 -> tr("Двойной", "Double")
    2 -> tr("Длинный", "Long")
    else -> tr("Неизвестный рисунок", "Unknown pattern")
}

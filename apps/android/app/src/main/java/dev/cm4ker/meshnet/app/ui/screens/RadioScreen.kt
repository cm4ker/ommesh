package dev.cm4ker.meshnet.app.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.BuildConfig
import dev.cm4ker.meshnet.app.attachments.AttachmentsEngine
import dev.cm4ker.meshnet.app.attachments.AttachmentsSettings
import dev.cm4ker.meshnet.app.location.FollowPhoneManager
import dev.cm4ker.meshnet.app.model.DomainHelpers
import dev.cm4ker.meshnet.app.model.LppReadingRecord
import dev.cm4ker.meshnet.app.model.ResyncProgress
import dev.cm4ker.meshnet.app.model.McepFeatures
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.model.isMcepFirmwareVersion
import dev.cm4ker.meshnet.app.radio.BleRelayServer
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.LogEntry
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.RadioSlotSummary
import dev.cm4ker.meshnet.app.session.TidyRuleManager
import dev.cm4ker.meshnet.app.session.UpdateChecker
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.LocalTopBannerPresent
import dev.cm4ker.meshnet.app.ui.components.NodeReadingsMath
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshRadioTag
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshScreenHead
import dev.cm4ker.meshnet.app.ui.components.OmmeshSearchField
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.OmmeshToastBanner
import dev.cm4ker.meshnet.app.ui.components.SensorUnitMath
import dev.cm4ker.meshnet.app.ui.components.formatNumberRu
import dev.cm4ker.meshnet.app.ui.components.rememberBatteryChemistry
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.OmmeshChromeScale
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.findOmmeshTheme
import dev.cm4ker.meshnet.app.ui.theme.localizedName
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicSunken
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Legacy settings bridge kept 100% backward-compatible with `MainActivity.kt` & `WorkspaceScreen.kt`.
 * Authoritative state lives in `AppSettingsStore`; every UI change updates both.
 */
data class AppSettings(
    val notificationsEnabled: Boolean = true,
    val notifySound: Boolean = true,
    val notifyVibrate: Boolean = true,
    val homoglyphsEnabled: Boolean = true,
    val linkPreviewsEnabled: Boolean = false,
    val followSystemTheme: Boolean = false,
    val textScaleIdx: Int = 1,
    val largeEmoji: Boolean = true
) {
    fun textScale(): Float =
        OmmeshAppPrefs.TEXT_SCALE_STEPS[textScaleIdx.coerceIn(0, OmmeshAppPrefs.TEXT_SCALE_STEPS.lastIndex)]
}

/**
 * Complete 37-page Settings catalog matching `RadioPage` in `apps/web/src/components/RadioPages.tsx`.
 */
enum class SettingsSubPage(val titleKey: String) {
    NAME("radio.titles.name"),
    FREQUENCY("radio.titles.frequency"),
    COMPANION_ALERTS("radio.titles.companionAlerts"),
    SPOOLER("radio.titles.spooler"),
    READINGS("radio.titles.readings"),
    PRIVACY("radio.titles.privacy"),
    TRUSTED("radio.titles.trusted"),
    REMOTE("radio.titles.remote"),
    CONTACTS("radio.titles.contacts"),
    REMOVED("radio.titles.removed"),
    ADVANCED("radio.titles.advanced"),
    CONSOLE("radio.titles.console"),
    KEY("radio.titles.key"),
    PIN("radio.titles.pin"),
    WIFI("radio.titles.wifi"),
    NOTIFICATIONS("radio.titles.notifications"),
    QUIET("radio.titles.quiet"),
    SOUND("radio.titles.sound"),
    SOUND_DIRECT("radio.notifications.direct"),
    SOUND_CHATS("radio.notifications.chats"),
    SOUND_NODES("radio.notifications.nodes"),
    SOUND_APPS("radio.notifications.apps"),
    MESSAGES("radio.titles.messages"),
    BLOCKED("radio.titles.blocked"),
    ATTACHMENTS("radio.titles.attachments"),
    ATTACHMENTS_SERVER("radio.titles.attachmentsServer"),
    HISTORY("radio.titles.history"),
    BACKUP("radio.titles.backup"),
    RESTORE("radio.titles.restore"),
    APPEARANCE("radio.titles.appearance"),
    BACKGROUND("radio.titles.background"),
    CONNECTION("radio.titles.connection"),
    AIR("radio.titles.air"),
    LOG("radio.titles.log"),
    POWER("radio.titles.power"),
    ABOUT("radio.titles.about"),
    PEOPLE("radio.titles.people"),
    NEWS("radio.titles.news"),
    REPORT("radio.titles.report");

    val title: String get() = OmmeshI18n.t(titleKey)
}

private data class SettingsToastState(
    val text: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

private val SettingsSubPageListSaver = listSaver<List<SettingsSubPage>, String>(
    save = { list -> list.map { it.name } },
    restore = { names -> names.mapNotNull { runCatching { SettingsSubPage.valueOf(it) }.getOrNull() } }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioScreen(
    snapshot: SessionSnapshot,
    transportLabel: String?,
    themeId: String,
    chatBackdropEnabled: Boolean,
    appSettings: AppSettings,
    logs: List<LogEntry> = emptyList(),
    logsFlow: StateFlow<List<LogEntry>>? = null,
    onSelectTheme: (String) -> Unit,
    onToggleChatBackdrop: (Boolean) -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onClearLogs: () -> Unit,
    onResetAppSettings: () -> Unit,
    onSendAdvert: (Boolean) -> Unit,
    onRefreshBattery: () -> Unit,
    onRefreshOwnReadings: () -> Unit = onRefreshBattery,
    onSetNodeName: (String) -> Unit = {},
    onSetRadioParams: (Int, Int, Int, Int, Boolean?) -> Unit = { _, _, _, _, _ -> },
    onSetTxPower: (Int) -> Unit = {},
    onSetPathHashMode: (Int) -> Unit = {},
    onSetDefaultFloodScope: (String?) -> Unit = {},
    onStartRegionSurvey: () -> Unit = {},
    onClearRegionSurvey: () -> Unit = {},
    onSetRoutingDefaults: (Int?, Boolean) -> Unit = { _, _ -> },
    onSetPosition: (Double, Double) -> Unit = { _, _ -> },
    onSetDevicePin: (Int) -> Unit = {},
    onResync: () -> Unit = {},
    onRemoveContact: (String) -> Unit = {},
    onRunOwnCli: (String) -> Unit = {},
    onClearConsole: (String) -> Unit = {},
    onRebootRadio: () -> Unit = {},
    onExportHistoryJson: ((String?) -> Unit) -> Unit = { it(null) },
    onRestoreBackupJson: (String, (Boolean) -> Unit) -> Unit = { _, cb -> cb(false) },
    onDisconnect: () -> Unit,
    paritySubPage: SettingsSubPage? = null,
    paritySeq: Int = 0,
    controller: OmmeshController? = null,
    onOpenSection: ((String) -> Unit)? = null,
    radioSlots: List<RadioSlotSummary> = emptyList(),
    onOpenRadioSwitcher: (() -> Unit)? = null,
    onQuickSwitchRadio: (() -> Unit)? = null,
    onAddAnotherRadio: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val sp = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    val prefs by AppSettingsStore.prefs.collectAsState()
    val attachSettings by AttachmentsEngine.settings.collectAsState()
    val followMap by FollowPhoneManager.statusByRadio.collectAsState()

    LaunchedEffect(context) {
        AttachmentsEngine.load(context)
    }

    var subPage by rememberSaveable { mutableStateOf<SettingsSubPage?>(null) }
    var navHistory by rememberSaveable(stateSaver = SettingsSubPageListSaver) {
        mutableStateOf<List<SettingsSubPage>>(emptyList())
    }
    var handledParitySeq by rememberSaveable { mutableIntStateOf(0) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var advertSheetOpen by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<SettingsToastState?>(null) }
    val flashState = remember { SettingFlashState() }

    LaunchedEffect(paritySeq) {
        if (paritySeq > handledParitySeq) {
            handledParitySeq = paritySeq
            navHistory = emptyList()
            subPage = paritySubPage
        }
    }

    // Track 8-step resync completion to show a summary toast
    var wasResyncing by remember { mutableStateOf(false) }
    LaunchedEffect(snapshot.resyncProgress) {
        val rp = snapshot.resyncProgress
        if (rp?.running == true) {
            wasResyncing = true
        } else if (wasResyncing && rp != null) {
            wasResyncing = false
            val msg = when {
                !rp.error.isNullOrBlank() ->
                    OmmeshI18n.t("radio.resync.stoppedAt", "step" to resyncStepLabel(rp.step, lang))
                rp.newContacts > 0 || rp.newMessages > 0 -> listOfNotNull(
                    rp.newContacts.takeIf { it > 0 }?.let { OmmeshI18n.t("radio.resync.newContacts", count = it) },
                    rp.newMessages.takeIf { it > 0 }?.let { OmmeshI18n.t("radio.resync.messages", count = it) }
                ).joinToString(" · ")
                else -> OmmeshI18n.t("radio.resync.nothingNew")
            }
            toast = SettingsToastState(msg)
        }
    }

    fun showToast(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        toast = SettingsToastState(text, actionLabel, onAction)
    }

    fun openPage(target: SettingsSubPage, flashId: String? = null) {
        val current = subPage
        if (current != null && current != target) {
            navHistory = navHistory + current
        }
        subPage = target
        flashState.trigger(flashId)
    }

    fun goBack() {
        val open = subPage
        if (open != null) {
            if (navHistory.isNotEmpty()) {
                subPage = navHistory.last()
                navHistory = navHistory.dropLast(1)
            } else {
                subPage = RADIO_PARENTS[open]
            }
        } else if (searching) {
            searching = false
            searchQuery = ""
        }
    }

    val open = subPage
    if (open != null || searching) {
        BackHandler(onBack = ::goBack)
    }

    // Full-screen Console subpage uses NodeConsoleScreen directly
    if (open == SettingsSubPage.CONSOLE) {
        val selfKey = snapshot.selfInfo?.publicKey?.lowercase(Locale.ROOT).orEmpty()
        val fwVer = snapshot.deviceInfo?.firmwareVersion.orEmpty()
        NodeConsoleScreen(
            contact = null,
            selfName = snapshot.selfInfo?.name.orEmpty(),
            entries = if (selfKey.isNotEmpty()) snapshot.consoles[selfKey].orEmpty() else emptyList(),
            online = snapshot.status == SessionStatus.READY,
            isRs = snapshot.mcrs != null || isMcepFirmwareVersion(fwVer) || fwVer.contains("-rust", ignoreCase = true),
            mcrs = snapshot.mcrs,
            onSendCommand = onRunOwnCli,
            onClearHistory = { if (selfKey.isNotEmpty()) onClearConsole(selfKey) },
            onBack = ::goBack
        )
        return
    }

    CompositionLocalProvider(LocalSettingFlash provides flashState) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.bg)
        ) {
            if (open != null) {
                Column(modifier = Modifier.fillMaxSize()) {
                    OmmeshScreenHead(
                        title = open.title,
                        onBack = ::goBack
                    )
                    key(open) {
                        val subPadding = when (open) {
                            SettingsSubPage.AIR -> PaddingValues(12.dp)
                            SettingsSubPage.LOG -> PaddingValues(12.dp)
                            else -> PaddingValues(top = 16.dp, bottom = 28.dp)
                        }
                        val subGap = when (open) {
                            SettingsSubPage.AIR -> 8.dp
                            else -> 16.dp
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(subPadding),
                            verticalArrangement = Arrangement.spacedBy(subGap)
                        ) {
                        when (open) {
                            SettingsSubPage.NAME -> NameSubPage(
                                snapshot = snapshot,
                                onSetNodeName = onSetNodeName,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.COMPANION_ALERTS -> CompanionAlertsSubPage(snapshot, controller)
                            SettingsSubPage.SPOOLER -> SpoolerSubPage(snapshot, controller)
                            SettingsSubPage.FREQUENCY -> FrequencySubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onSetRadioParams = onSetRadioParams,
                                onSetTxPower = onSetTxPower,
                                onSetPathHashMode = onSetPathHashMode,
                                onSetDefaultFloodScope = onSetDefaultFloodScope,
                                onStartRegionSurvey = onStartRegionSurvey,
                                onClearRegionSurvey = onClearRegionSurvey,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.READINGS -> OwnReadingsSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onRefreshOwnReadings = onRefreshOwnReadings,
                                onOpenPrivacy = { openPage(SettingsSubPage.PRIVACY) },
                                onShowToast = ::showToast
                            )
                            SettingsSubPage.CONTACTS -> ContactsSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onRemoveContact = onRemoveContact,
                                onOpenRemoved = { openPage(SettingsSubPage.REMOVED) },
                                onShowToast = ::showToast
                            )
                            SettingsSubPage.REMOVED -> RemovedSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.PRIVACY -> PrivacySubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onSetPosition = onSetPosition,
                                onOpenTrusted = { openPage(SettingsSubPage.TRUSTED) },
                                onOpenRemote = { openPage(SettingsSubPage.REMOTE) },
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.TRUSTED -> TrustedSubPage(
                                snapshot = snapshot,
                                controller = controller
                            )
                            SettingsSubPage.REMOTE -> RemoteSubPage(
                                snapshot = snapshot,
                                controller = controller
                            )
                            SettingsSubPage.ADVANCED -> AdvancedSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onOpenConsole = { openPage(SettingsSubPage.CONSOLE) },
                                onOpenKey = { openPage(SettingsSubPage.KEY) },
                                onOpenPin = { openPage(SettingsSubPage.PIN) },
                                onOpenWifi = { openPage(SettingsSubPage.WIFI) },
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.PIN -> PinSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onSetDevicePin = onSetDevicePin,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.WIFI -> WifiSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onRebootRadio = onRebootRadio,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.KEY -> KeySubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.NOTIFICATIONS -> NotificationsSubPage(
                                snapshot = snapshot,
                                appSettings = appSettings,
                                onUpdateSettings = onUpdateSettings,
                                onOpenQuiet = { openPage(SettingsSubPage.QUIET) },
                                onOpenSound = { openPage(SettingsSubPage.SOUND) },
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.QUIET -> QuietSubPage(snapshot = snapshot)
                            SettingsSubPage.SOUND -> SoundSubPage(
                                snapshot = snapshot,
                                onOpenKind = { kindPage -> openPage(kindPage) }
                            )
                            SettingsSubPage.SOUND_DIRECT -> KindSoundSubPage("direct", appSettings, onUpdateSettings)
                            SettingsSubPage.SOUND_CHATS -> KindSoundSubPage("chats", appSettings, onUpdateSettings)
                            SettingsSubPage.SOUND_NODES -> KindSoundSubPage("nodes", appSettings, onUpdateSettings)
                            SettingsSubPage.SOUND_APPS -> KindSoundSubPage("apps", appSettings, onUpdateSettings)
                            SettingsSubPage.MESSAGES -> MessagesSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                appSettings = appSettings,
                                onUpdateSettings = onUpdateSettings,
                                onSetRoutingDefaults = onSetRoutingDefaults,
                                onOpenBlocked = { openPage(SettingsSubPage.BLOCKED) }
                            )
                            SettingsSubPage.BLOCKED -> BlockedSubPage(
                                snapshot = snapshot,
                                onShowToast = ::showToast
                            )
                            SettingsSubPage.ATTACHMENTS -> AttachmentsSubPage(
                                onOpenServer = { openPage(SettingsSubPage.ATTACHMENTS_SERVER) }
                            )
                            SettingsSubPage.ATTACHMENTS_SERVER -> AttachmentsServerSubPage()
                            SettingsSubPage.BACKUP -> BackupSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onExportHistoryJson = onExportHistoryJson,
                                onOpenRestore = { openPage(SettingsSubPage.RESTORE) },
                                onOpenKey = { openPage(SettingsSubPage.KEY) },
                                onOpenHistory = { openPage(SettingsSubPage.HISTORY) },
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.RESTORE -> RestoreSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onOpenKey = { openPage(SettingsSubPage.KEY) },
                                onDoneNavigateBack = ::goBack,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.HISTORY -> HistorySubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onExportHistoryJson = onExportHistoryJson,
                                onRestoreBackupJson = onRestoreBackupJson,
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.APPEARANCE -> AppearanceSubPage(
                                themeId = themeId,
                                appSettings = appSettings,
                                onSelectTheme = onSelectTheme,
                                onUpdateSettings = onUpdateSettings,
                                onOpenBackground = { openPage(SettingsSubPage.BACKGROUND) }
                            )
                            SettingsSubPage.BACKGROUND -> BackgroundSubPage(
                                onToggleChatBackdrop = onToggleChatBackdrop
                            )
                            SettingsSubPage.CONNECTION -> ConnectionSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                transportLabel = transportLabel,
                                onOpenPin = { openPage(SettingsSubPage.PIN) },
                                onOpenWifi = { openPage(SettingsSubPage.WIFI) },
                                onResync = onResync,
                                onDisconnect = onDisconnect,
                                onShowToast = { showToast(it) },
                                radioSlots = radioSlots,
                                onOpenRadioSwitcher = onOpenRadioSwitcher,
                                onAddAnotherRadio = onAddAnotherRadio
                            )
                            SettingsSubPage.AIR -> AirSubPage(
                                snapshot = snapshot,
                                onRefreshOwnReadings = onRefreshOwnReadings
                            )
                            SettingsSubPage.LOG -> {
                                val effectiveLogs = logsFlow?.collectAsState()?.value ?: logs
                                LogSubPage(
                                    snapshot = snapshot,
                                    controller = controller,
                                    transportLabel = transportLabel,
                                    logs = effectiveLogs,
                                    onClearLogs = onClearLogs,
                                    onOpenReport = { openPage(SettingsSubPage.REPORT) },
                                    onShowToast = { showToast(it) }
                                )
                            }
                            SettingsSubPage.POWER -> PowerSubPage(
                                snapshot = snapshot,
                                controller = controller,
                                onRebootRadio = onRebootRadio,
                                onClearLogs = onClearLogs,
                                onResetAppSettings = onResetAppSettings,
                                onDisconnect = onDisconnect,
                                onOpenBackup = { openPage(SettingsSubPage.BACKUP) },
                                onShowToast = { showToast(it) }
                            )
                            SettingsSubPage.ABOUT -> AboutSubPage(
                                onOpenPeople = { openPage(SettingsSubPage.PEOPLE) },
                                onOpenNews = { openPage(SettingsSubPage.NEWS) },
                                onOpenReport = { openPage(SettingsSubPage.REPORT) }
                            )
                            SettingsSubPage.PEOPLE -> PeopleSubPage()
                            SettingsSubPage.NEWS -> NewsSubPage(
                                onOpenSubPage = { p -> openPage(p) },
                                onOpenSection = onOpenSection
                            )
                            SettingsSubPage.REPORT -> {
                                val effectiveLogs = logsFlow?.collectAsState()?.value ?: logs
                                ReportSubPage(
                                    snapshot = snapshot,
                                    transportLabel = transportLabel,
                                    logs = effectiveLogs,
                                    onShowToast = { showToast(it) }
                                )
                            }
                            SettingsSubPage.CONSOLE -> Unit
                        }
                        }
                    }
                }
            } else {
                // ---- RADIO HOME ----
                RadioHomeView(
                    snapshot = snapshot,
                    controller = controller,
                    transportLabel = transportLabel,
                    themeId = themeId,
                    prefs = prefs,
                    attachSettings = attachSettings,
                    logsCount = logs.size,
                    logsFlow = logsFlow,
                    searching = searching,
                    searchQuery = searchQuery,
                    onStartSearch = { searching = true },
                    onSearchQueryChange = { searchQuery = it },
                    onCloseSearch = {
                        searching = false
                        searchQuery = ""
                    },
                    onResync = onResync,
                    onDisconnect = onDisconnect,
                    onOpenAdvertSheet = { advertSheetOpen = true },
                    onOpenPage = { page, flashId ->
                        searching = false
                        searchQuery = ""
                        navHistory = emptyList()
                        subPage = page
                        flashState.trigger(flashId)
                    },
                    radioSlots = radioSlots,
                    onOpenRadioSwitcher = onOpenRadioSwitcher,
                    onQuickSwitchRadio = onQuickSwitchRadio,
                    onAddAnotherRadio = onAddAnotherRadio
                )
            }

            // Floating Toast Banner (with optional Undo action)
            toast?.let { t ->
                OmmeshToastBanner(
                    text = t.text,
                    actionLabel = t.actionLabel,
                    onAction = t.onAction,
                    onDismiss = { toast = null },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = 12.dp, bottom = 16.dp)
                )
            }
        }
    }

    // Advertise modal bottom sheet
    if (advertSheetOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { advertSheetOpen = false },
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = i18n("radio.home.advertiseTitle"),
                        color = c.text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    OmmeshIconButton(onClick = { advertSheetOpen = false }) {
                        OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                    }
                }
                OmmeshGroup(onSheet = true) {
                    OmmeshActionRow(
                        label = i18n("radio.home.nearby"),
                        hint = i18n("radio.home.nearbyHint"),
                        icon = OmmeshIcons.Radio,
                        air = true,
                        onClick = {
                            advertSheetOpen = false
                            onSendAdvert(false)
                            showToast(OmmeshI18n.t("radio.home.nearbySent"))
                        }
                    )
                    OmmeshRowDivider()
                    OmmeshActionRow(
                        label = i18n("radio.home.flood"),
                        hint = i18n("radio.home.floodHint"),
                        icon = OmmeshIcons.Waves,
                        air = true,
                        onClick = {
                            advertSheetOpen = false
                            onSendAdvert(true)
                            showToast(OmmeshI18n.t("radio.home.floodSent"))
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun RadioHomeView(
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    transportLabel: String?,
    themeId: String,
    prefs: OmmeshAppPrefs,
    attachSettings: AttachmentsSettings,
    logsCount: Int,
    logsFlow: StateFlow<List<LogEntry>>? = null,
    searching: Boolean,
    searchQuery: String,
    onStartSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onResync: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenAdvertSheet: () -> Unit,
    onOpenPage: (SettingsSubPage, String?) -> Unit,
    radioSlots: List<RadioSlotSummary> = emptyList(),
    onOpenRadioSwitcher: (() -> Unit)? = null,
    onQuickSwitchRadio: (() -> Unit)? = null,
    onAddAnotherRadio: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val topBannerPresent = LocalTopBannerPresent.current
    val context = LocalContext.current
    val sp = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    val followMap by FollowPhoneManager.statusByRadio.collectAsState()
    val linkState by (controller?.linkState?.collectAsState() ?: remember { mutableStateOf(null) })
    val contactsFullFlag by (controller?.contactsFull?.collectAsState() ?: remember { mutableStateOf(false) })

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val self = snapshot.selfInfo
    val dev = snapshot.deviceInfo
    val online = snapshot.status == SessionStatus.READY
    val fw = dev?.firmwareVerCode ?: 0
    val hasConsole = fw >= 14 || snapshot.customVars["smartui_cli"] == "1"
    val selfKey = self?.publicKey?.lowercase(Locale.ROOT).orEmpty()
    val hasGps = (self != null && followMap[self.publicKey]?.gps == true) || snapshot.customVars["gps"] == "1"
    val canShareRadio = remember(context) { BleRelayServer.isAdvertisingSupported(context) }
    val looksForBuilds = remember(context) { UpdateChecker.looksForBuilds(context) }

    // Steady battery voltage & readings summary — keyed under "self" in Rust core & Web
    val battType = rememberBatteryChemistry(sp, selfKey)
    val ownTel = snapshot.telemetry["self"]
        ?: snapshot.telemetry[selfKey]
        ?: self?.let { snapshot.telemetry[it.publicKey] }
    val battHistory = snapshot.batteryHistory["self"]
        ?: snapshot.batteryHistory[selfKey]
        ?: self?.let { snapshot.batteryHistory[it.publicKey] }
        ?: emptyList()
    val latestMv = snapshot.battery?.batteryMv?.takeIf { it > 0 }
        ?: NodeReadingsMath.selfVoltsMv(ownTel?.readings)
    val steadyMv = latestMv?.let { NodeReadingsMath.steadyMv(battHistory, it) }
    val battPct = steadyMv?.let { mv ->
        if (battType == "none") null else DomainHelpers.batteryPercent(battType, mv)
    }
    val lowBattery = steadyMv != null && NodeReadingsMath.lowCharge(steadyMv, battType)

    val readingsSummary = remember(steadyMv, battPct, battType, ownTel, prefs.unitTemp, lang) {
        val parts = ArrayList<String>()
        if (steadyMv != null) {
            if (battType == "none" || battPct == null) {
                parts.add(NodeReadingsMath.voltsText(steadyMv))
            } else {
                parts.add("$battPct%")
            }
        }
        ownTel?.readings?.let { readings ->
            homeReadingsSummary(readings, prefs.unitTemp, lang)?.let { parts.add(it) }
        }
        parts.joinToString(" · ").ifEmpty { null }
    }

    val resync = snapshot.resyncProgress
    val resyncStepText = if (resync?.running == true) {
        val total = resync.total.coerceAtLeast(1)
        val idx = (resync.done + 1).coerceIn(1, total)
        i18n(
            "radio.home.resyncStep",
            "step" to resyncStepLabel(resync.step, lang),
            "index" to idx,
            "total" to total
        )
    } else null

    Column(modifier = Modifier.fillMaxSize()) {
        // Exact `.list-head` / `.settings-find-head` from RadioHome.tsx & HEAD:373-433
        val headerStatusMod = if (topBannerPresent) Modifier else Modifier.statusBarsPadding()
        if (searching) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(headerStatusMod)
                    .heightIn(min = 52.dp)
                    .padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OmmeshSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = i18n("radio.search.open"),
                    modifier = Modifier.weight(1f)
                )
                OmmeshButton(
                    onClick = onCloseSearch,
                    variant = OmmeshButtonVariant.GHOST,
                    size = OmmeshButtonSize.DEFAULT
                ) {
                    Text(
                        text = i18n("common.cancel"),
                        color = c.accent,
                        fontSize = 14.sp,
                        maxLines = 1
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(headerStatusMod)
                    .heightIn(min = 52.dp)
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OmmeshChromeScale {
                    Text(
                        text = i18n("radio.home.title"),
                        color = c.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (radioSlots.size >= 2 && self != null && onOpenRadioSwitcher != null) {
                    val bgUnread = remember(radioSlots) {
                        radioSlots.filter { !it.isActive }.sumOf { it.unread }
                    }
                    OmmeshRadioTag(
                        name = self.name.ifBlank { i18n("connect.rail.theRadio") },
                        batteryPercent = null,
                        online = online,
                        onClick = onOpenRadioSwitcher,
                        multiCount = radioSlots.size,
                        backgroundUnread = bgUnread,
                        reconnecting = linkState?.reconnecting == true,
                        onLongClick = onQuickSwitchRadio
                    )
                }
                if (hasConsole) {
                    OmmeshIconButton(
                        enabled = online,
                        onClick = { onOpenPage(SettingsSubPage.CONSOLE, null) }
                    ) {
                        OmmeshIcon(OmmeshIcons.Terminal, tint = c.textMuted, size = 18.dp)
                    }
                }
                OmmeshIconButton(
                    enabled = online && resync?.running != true,
                    onClick = onResync
                ) {
                    OmmeshIcon(OmmeshIcons.Refresh, tint = c.textMuted, size = 17.dp)
                }
                OmmeshIconButton(onClick = onStartSearch) {
                    OmmeshIcon(OmmeshIcons.Search, tint = c.textMuted, size = 18.dp)
                }
            }
        }

        // Sleek 2dp hairline resync bar (step text lives in hero card subtitle)
        AnimatedVisibility(visible = resync?.running == true) {
            if (resync != null) {
                ResyncProgressBar(progress = resync)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (searching && searchQuery.isNotBlank()) {
                val ctx = remember(snapshot, prefs, hasGps, canShareRadio, looksForBuilds) {
                    SettingSearchContext.from(snapshot, prefs, hasGps, canShareRadio, looksForBuilds)
                }
                val hits = remember(searchQuery, ctx, lang) {
                    findSettings(searchQuery, ctx, lang)
                }
                SettingsSearchResults(
                    query = searchQuery,
                    hits = hits,
                    onPick = { hit -> onOpenPage(hit.entry.page, hit.entry.targetId) },
                    snapshot = snapshot
                )
                return@Column
            }

            // Two-row `.radio-card` hero matching HEAD:475-588 & RadioHome.tsx:166-210
            RadioHeroCard(
                displayName = self?.name?.ifBlank { self.publicKey.take(10) } ?: i18n("connect.rail.theRadio"),
                avatarSeed = self?.name?.ifBlank { "Radio" } ?: "Radio",
                hasSelf = self != null,
                online = online,
                reconnecting = linkState?.reconnecting == true,
                transportLabel = transportLabel,
                resyncStepText = resyncStepText,
                steadyMv = steadyMv,
                battType = battType,
                batteryPct = battPct,
                lowBattery = lowBattery,
                onClickName = { onOpenPage(SettingsSubPage.NAME, null) },
                onClickBattery = { onOpenPage(SettingsSubPage.READINGS, null) },
                onAdvertise = onOpenAdvertSheet,
                onDisconnect = onDisconnect
            )

            // Blank radio banner
            BlankRadioStrip(
                snapshot = snapshot,
                onOpenRestore = { onOpenPage(SettingsSubPage.RESTORE, null) }
            )

            // ---- THIS RADIO ----
            val presetPowerValue = self?.let { s ->
                val pName = DomainHelpers.presetLabel(
                    s.frequencyKhz,
                    s.bandwidthHz,
                    s.spreadingFactor,
                    s.codingRate
                )
                i18n("radio.home.presetPower", "preset" to pName, "tx" to s.txPower)
            }
            val mem = TidyRuleManager.memoryUse(snapshot)
            val isFull = contactsFullFlag || (mem != null && mem.max > 0 && mem.used >= mem.max)
            val contactsValue = when {
                isFull -> i18n("radio.home.full")
                mem != null && mem.max > 0 -> i18n("radio.home.used", "used" to mem.used, "max" to mem.max)
                snapshot.contacts.isNotEmpty() -> snapshot.contacts.size.toString()
                else -> null
            }
            val privacyValue = if (self != null) {
                i18n(if (placeOpen(self, hasGps)) "radio.privacy.placeShown" else "radio.privacy.placeHidden")
            } else null

            OmmeshGroup(title = i18n("radio.home.thisRadio")) {
                OmmeshLinkRow(
                    icon = OmmeshIcons.Person,
                    label = i18n("radio.titles.name"),
                    value = self?.name?.takeIf { it.isNotBlank() },
                    onClick = { onOpenPage(SettingsSubPage.NAME, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Radio,
                    label = i18n("radio.titles.frequency"),
                    value = presetPowerValue,
                    onClick = { onOpenPage(SettingsSubPage.FREQUENCY, null) }
                )
                OmmeshRowDivider()
                val hasAlerts = snapshot.mcrs?.hasFeature(McepFeatures.ALERTS, 1) == true ||
                    snapshot.companionAlerts.discovery == "supported"
                if (hasAlerts) {
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Bell,
                        label = i18n("radio.titles.companionAlerts"),
                        onClick = { onOpenPage(SettingsSubPage.COMPANION_ALERTS, null) }
                    )
                    OmmeshRowDivider()
                }
                if (snapshot.mcrs?.hasFeature(McepFeatures.SPOOLER_CLIENT, 1) == true) {
                    val mainSpKey = readMainSpoolerKey(context, self?.publicKey)
                    val mainSpName = mainSpKey?.let { mk ->
                        snapshot.contacts.firstOrNull { it.publicKey.equals(mk, ignoreCase = true) }?.name
                    }
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Spooler,
                        label = i18n("radio.titles.spooler"),
                        value = mainSpName?.takeIf { it.isNotBlank() } ?: i18n("radio.spooler.notSelected"),
                        onClick = { onOpenPage(SettingsSubPage.SPOOLER, null) }
                    )
                    OmmeshRowDivider()
                }
                OmmeshLinkRow(
                    icon = OmmeshIcons.Gauge,
                    label = i18n("radio.titles.readings"),
                    value = readingsSummary,
                    onClick = { onOpenPage(SettingsSubPage.READINGS, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Users,
                    label = i18n("radio.titles.contacts"),
                    value = contactsValue,
                    onClick = { onOpenPage(SettingsSubPage.CONTACTS, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Shield,
                    label = i18n("radio.titles.privacy"),
                    value = privacyValue,
                    onClick = { onOpenPage(SettingsSubPage.PRIVACY, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Sliders,
                    label = i18n("radio.titles.advanced"),
                    value = null,
                    onClick = { onOpenPage(SettingsSubPage.ADVANCED, null) }
                )
            }

            // ---- THIS APP ----
            val lastBackupMs = self?.let { prefs.lastBackupAt(it.publicKey) }
            val appearanceValue = if (prefs.followSystemTheme) {
                i18n("radio.home.themeSystem")
            } else {
                findOmmeshTheme(prefs.themeId.ifBlank { themeId }).localizedName(lang)
            }
            val attachmentsValue = if (!attachSettings.enabled) {
                i18n("radio.attachments.off")
            } else {
                AttachmentsEngine.hostOf(attachSettings).ifBlank { i18n("radio.attachments.on") }
            }
            val connectionKind = remember(transportLabel) {
                when {
                    transportLabel.isNullOrBlank() -> null
                    transportLabel.contains("BLE", ignoreCase = true) ||
                        transportLabel.contains("Bluetooth", ignoreCase = true) -> "ble"
                    transportLabel.contains("TCP", ignoreCase = true) ||
                        transportLabel.contains("Wi-Fi", ignoreCase = true) ||
                        transportLabel.contains("WiFi", ignoreCase = true) -> "tcp"
                    transportLabel.contains("USB", ignoreCase = true) ||
                        transportLabel.contains("Serial", ignoreCase = true) -> "usb"
                    transportLabel.contains("Demo", ignoreCase = true) ||
                        transportLabel.contains("Демо", ignoreCase = true) -> "demo"
                    else -> null
                }
            }
            val connectionIcon = when (connectionKind) {
                "ble" -> OmmeshIcons.Bluetooth
                "tcp" -> OmmeshIcons.Wifi
                "usb" -> OmmeshIcons.Usb
                else -> OmmeshIcons.Radio
            }
            val connectionValue = when (connectionKind) {
                "ble" -> i18n("connect.transport.bluetooth")
                "tcp" -> i18n("connect.transport.wifi")
                "usb" -> i18n("connect.transport.usb")
                "demo" -> i18n("connect.transport.demo")
                else -> transportLabel
            }

            OmmeshGroup(title = i18n("radio.home.thisApp")) {
                OmmeshLinkRow(
                    icon = OmmeshIcons.Bell,
                    label = i18n("radio.titles.notifications"),
                    value = notificationsSummaryText(prefs, nowMs, lang),
                    onClick = { onOpenPage(SettingsSubPage.NOTIFICATIONS, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.TextIcon,
                    label = i18n("radio.titles.messages"),
                    value = if (prefs.lookalikesExact) i18n("radio.home.lookalikes") else null,
                    onClick = { onOpenPage(SettingsSubPage.MESSAGES, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Attach,
                    label = i18n("radio.titles.attachments"),
                    value = attachmentsValue,
                    onClick = { onOpenPage(SettingsSubPage.ATTACHMENTS, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.FileIcon,
                    label = i18n("radio.titles.backup"),
                    value = lastBackupMs?.let { formatDateShort(it, lang) },
                    onClick = { onOpenPage(SettingsSubPage.BACKUP, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Palette,
                    label = i18n("radio.titles.appearance"),
                    value = appearanceValue,
                    onClick = { onOpenPage(SettingsSubPage.APPEARANCE, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = connectionIcon,
                    label = i18n("radio.titles.connection"),
                    value = connectionValue,
                    onClick = { onOpenPage(SettingsSubPage.CONNECTION, null) }
                )
                if (onOpenRadioSwitcher != null || onAddAnotherRadio != null) {
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Radio,
                        label = if (radioSlots.size >= 2) i18n("connect.multi.title") else i18n("connect.multi.addAnother"),
                        value = if (radioSlots.size >= 2) radioSlots.size.toString() else null,
                        onClick = {
                            if (radioSlots.size >= 2 && onOpenRadioSwitcher != null) {
                                onOpenRadioSwitcher()
                            } else {
                                onAddAnotherRadio?.invoke()
                            }
                        }
                    )
                }
            }

            // ---- DIAGNOSTICS, POWER & ABOUT ----
            OmmeshGroup {
                OmmeshLinkRow(
                    icon = OmmeshIcons.Waves,
                    label = i18n("radio.titles.air"),
                    value = i18n("radio.home.listen"),
                    onClick = { onOpenPage(SettingsSubPage.AIR, null) }
                )
                OmmeshRowDivider()
                val effectiveLogsCount = logsFlow?.collectAsState()?.value?.size ?: logsCount
                OmmeshLinkRow(
                    icon = OmmeshIcons.Log,
                    label = i18n("radio.titles.log"),
                    value = i18n("radio.home.events", count = effectiveLogsCount),
                    onClick = { onOpenPage(SettingsSubPage.LOG, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Power,
                    label = i18n("radio.titles.power"),
                    danger = true,
                    onClick = { onOpenPage(SettingsSubPage.POWER, null) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Info,
                    label = i18n("radio.titles.about"),
                    value = BuildConfig.VERSION_NAME,
                    onClick = { onOpenPage(SettingsSubPage.ABOUT, null) }
                )
            }
        }
    }
}

private fun homeReadingsSummary(
    readings: List<LppReadingRecord>,
    unitTemp: String,
    lang: String
): String? {
    if (readings.isEmpty()) return null
    val byCh = readings.groupBy { it.channel }
    val outside = byCh.keys.filter { it != NodeReadingsMath.SELF_CHANNEL }.sorted()
    val bits = ArrayList<String>()
    for (ch in outside) {
        val list = byCh[ch].orEmpty()
        val volts = list.firstOrNull { it.type == "voltage" }?.value
        val amps = list.firstOrNull { it.type == "current" }?.value
        val temp = list.firstOrNull { it.type == "temperature" }?.value
        if (volts != null && amps != null) {
            val watts = NodeReadingsMath.powerWatts(ch, 0.0, list)
            val isMw = abs(watts) < 1.0
            val pVal = if (isMw) (watts * 1000.0).roundToInt().toString() else formatNumberRu(watts, 2)
            val pUnit = OmmeshI18n.t(if (isMw) "node.unit.milliwatt" else "node.unit.watt", lang = lang)
            bits.add("$pVal $pUnit")
        } else if (temp != null) {
            val converted = SensorUnitMath.temperatureIn(temp, unitTemp)
            val unit = OmmeshI18n.t(SensorUnitMath.temperatureUnitKey(unitTemp), lang = lang)
            bits.add("${formatNumberRu(converted, 1, 0)} $unit")
        }
    }
    if (bits.isEmpty()) {
        val boardTemp = byCh[NodeReadingsMath.SELF_CHANNEL]?.firstOrNull { it.type == "temperature" }?.value
        if (boardTemp != null) {
            val converted = SensorUnitMath.temperatureIn(boardTemp, unitTemp)
            val unit = OmmeshI18n.t(SensorUnitMath.temperatureUnitKey(unitTemp), lang = lang)
            bits.add("${formatNumberRu(converted, 1, 0)} $unit")
        }
    }
    return bits.take(2).joinToString(" · ").ifEmpty { null }
}

@Composable
private fun RadioHeroCard(
    displayName: String,
    avatarSeed: String,
    hasSelf: Boolean,
    online: Boolean,
    reconnecting: Boolean,
    transportLabel: String?,
    resyncStepText: String?,
    steadyMv: Int?,
    battType: String,
    batteryPct: Int?,
    lowBattery: Boolean,
    onClickName: () -> Unit,
    onClickBattery: () -> Unit,
    onAdvertise: () -> Unit,
    onDisconnect: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val shape = c.shape(12.dp)
    val subtitleText = when {
        !online && reconnecting -> i18n("radio.home.offlineReconnecting")
        !online -> i18n("radio.home.offline")
        !resyncStepText.isNullOrBlank() -> resyncStepText
        !transportLabel.isNullOrBlank() -> transportLabel
        else -> i18n("radio.home.online")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(shape)
            .background(if (isClassic) c.elevated else c.panel)
            .let { m -> if (isClassic) m.ommeshClassicSunken(c) else m.border(1.dp, c.border, shape) }
    ) {
        // Row 1: `.radio-card-head`
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(c.shape(8.dp))
                    .clickable(enabled = hasSelf, onClick = onClickName),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OmmeshAvatar(
                    name = avatarSeed,
                    size = 44.dp,
                    overrideIcon = OmmeshIcons.Radio
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = displayName,
                        color = c.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitleText,
                        color = if (online) c.textMuted else c.danger,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier
                    .clip(c.shape(6.dp))
                    .clickable(enabled = hasSelf, onClick = onClickBattery)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                when {
                    steadyMv == null -> {
                        Text(
                            text = "—",
                            color = c.textMuted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    battType == "none" || batteryPct == null -> {
                        Text(
                            text = NodeReadingsMath.voltsText(steadyMv),
                            color = c.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    else -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            if (lowBattery) {
                                OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 13.dp)
                            }
                            Text(
                                text = "$batteryPct%",
                                color = if (lowBattery) c.warning else c.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                        Text(
                            text = NodeReadingsMath.voltsText(steadyMv),
                            color = c.textFaint,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Row 2: `.radio-card-actions`
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OmmeshButton(
                onClick = onAdvertise,
                variant = OmmeshButtonVariant.PRIMARY,
                size = OmmeshButtonSize.LG,
                enabled = online,
                modifier = Modifier.weight(1f)
            ) {
                OmmeshIcon(OmmeshIcons.Air, tint = c.accentContrast, size = 16.dp)
                Text(
                    text = i18n("radio.home.advertise"),
                    color = c.accentContrast,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OmmeshButton(
                onClick = onDisconnect,
                variant = OmmeshButtonVariant.DEFAULT,
                size = OmmeshButtonSize.LG,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = i18n("radio.connection.disconnect"),
                    color = c.text,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ResyncProgressBar(progress: ResyncProgress) {
    val c = LocalOmmeshColors.current
    val total = progress.total.coerceAtLeast(1)
    val done = progress.done.coerceIn(0, total)
    val frac = ((done.toFloat() + 0.5f) / total.toFloat()).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { frac },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .height(2.dp)
            .clip(c.shape(1.dp)),
        color = c.accent,
        trackColor = c.border,
        gapSize = 0.dp,
        drawStopIndicator = {}
    )
}

private fun resyncStepLabel(step: String, lang: String): String {
    val key = when (step.trim().lowercase(Locale.ROOT)) {
        "device" -> "radio.steps.device"
        "self" -> "radio.steps.self"
        "clock" -> "radio.steps.clock"
        "contacts" -> "radio.steps.contacts"
        "channels" -> "radio.steps.channels"
        "autoadd", "auto_add" -> "radio.steps.autoAdd"
        "messages" -> "radio.steps.messages"
        "battery" -> "radio.steps.battery"
        else -> "radio.steps.self"
    }
    return OmmeshI18n.t(key, lang = lang)
}

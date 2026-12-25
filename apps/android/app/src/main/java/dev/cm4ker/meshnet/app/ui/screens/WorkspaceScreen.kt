package dev.cm4ker.meshnet.app.ui.screens

import dev.cm4ker.meshnet.app.service.RadioChatRequest
import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.RoundedCorner
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.BuildConfig
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.location.SurveyStore
import dev.cm4ker.meshnet.app.location.SurveyToolState
import dev.cm4ker.meshnet.app.location.SurveyView
import dev.cm4ker.meshnet.app.miniapps.MiniAppsStore
import dev.cm4ker.meshnet.app.model.ChunkedMessageList
import dev.cm4ker.meshnet.app.model.LinkReconnectState
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.PeerDataDelivery
import dev.cm4ker.meshnet.app.model.PeerDataPacket
import dev.cm4ker.meshnet.app.model.PeerDataRouteStatus
import dev.cm4ker.meshnet.app.model.PeerDataSendOptions
import dev.cm4ker.meshnet.app.model.PeerDataSendOutcome
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.model.isMcepFirmwareVersion
import dev.cm4ker.meshnet.app.routing.RoutingEngine
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.DraftsStore
import dev.cm4ker.meshnet.app.session.UpdateChecker
import dev.cm4ker.meshnet.app.session.LogEntry
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.RadioSessionManager
import dev.cm4ker.meshnet.app.session.RadioSlotSummary
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.LocalTopBannerPresent
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshBadge
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshChatTabIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshReactionBadge
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.OmmeshSpinner
import dev.cm4ker.meshnet.app.ui.components.RadioSwitcherSheet
import dev.cm4ker.meshnet.app.ui.components.SurveyStrip
import dev.cm4ker.meshnet.app.ui.components.channelAccessOf
import dev.cm4ker.meshnet.app.ui.components.initials
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.OmmeshChromeScale
import dev.cm4ker.meshnet.app.ui.theme.avatarBgColor
import dev.cm4ker.meshnet.app.ui.theme.avatarFgColor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.util.Locale

private const val PREF_BLANK_RADIO_DISMISSED = "blank_radio_dismissed"

enum class WorkspaceTab(val titleKey: String) {
    CHATS("connect.tabs.chats"),
    MESH("connect.tabs.mesh"),
    APPS("connect.tabs.apps"),
    SETTINGS("connect.tabs.settings");

    val title: String get() = OmmeshI18n.t(titleKey)
}

enum class NodeSubPageKind {
    NEIGHBOURS,
    SETTINGS,
    ACCESS,
    CONSOLE,
    HISTORY,
    SENSOR_PUSH
}

data class ParityRoute(
    val seq: Int,
    val tab: WorkspaceTab,
    val conversation: String? = null,
    val settingsSubPage: SettingsSubPage? = null,
    val consoleNodeKey: String? = null,
    val profileNodeKey: String? = null,
    val nodeSubPage: NodeSubPageKind? = null
)

/** Screen state remembered when opening a map routing tool so Back returns to the node or chat it came from. */
internal data class ToolReturnTarget(
    val tab: WorkspaceTab,
    val conversation: String? = null,
    val channelInfoIdx: Int? = null,
    val profileKey: String? = null
)

private val ToolReturnTargetSaver = listSaver<ToolReturnTarget?, Any?>(
    save = { target ->
        if (target == null) emptyList()
        else listOf(target.tab.name, target.conversation, target.channelInfoIdx, target.profileKey)
    },
    restore = { list ->
        if (list.size < 4) null
        else ToolReturnTarget(
            tab = WorkspaceTab.valueOf(list[0] as String),
            conversation = list[1] as String?,
            channelInfoIdx = list[2] as Int?,
            profileKey = list[3] as String?
        )
    }
)

/** Per-tab navigation overlay state preserved when switching between bottom tabs (`nav.ts` stacks parity). */
private data class TabNavState(
    val activeConversation: String? = null,
    val jumpMessageId: String? = null,
    val findSender: String? = null,
    val openChannelInfoIdx: Int? = null,
    val openProfileKey: String? = null,
    val openConsoleKey: String? = null,
    val openNodeSubPage: NodeSubPageKind? = null,
    val openMiniAppId: String? = null,
    val openMiniAppActivityId: String? = null
)

private val TabNavStatesSaver = listSaver<MutableMap<WorkspaceTab, TabNavState>, Any?>(
    save = { map ->
        buildList {
            for ((k, v) in map) {
                add(k.name)
                add(v.activeConversation)
                add(v.jumpMessageId)
                add(v.findSender)
                add(v.openChannelInfoIdx)
                add(v.openProfileKey)
                add(v.openConsoleKey)
                add(v.openNodeSubPage?.name)
                add(v.openMiniAppId)
                add(v.openMiniAppActivityId)
            }
        }
    },
    restore = { list ->
        val out = mutableMapOf<WorkspaceTab, TabNavState>()
        var i = 0
        while (i + 9 < list.size) {
            val tabKey = runCatching { WorkspaceTab.valueOf(list[i] as String) }.getOrNull()
            if (tabKey != null) {
                val subPageName = list[i + 7] as? String
                out[tabKey] = TabNavState(
                    activeConversation = list[i + 1] as? String,
                    jumpMessageId = list[i + 2] as? String,
                    findSender = list[i + 3] as? String,
                    openChannelInfoIdx = list[i + 4] as? Int,
                    openProfileKey = list[i + 5] as? String,
                    openConsoleKey = list[i + 6] as? String,
                    openNodeSubPage = subPageName?.let { runCatching { NodeSubPageKind.valueOf(it) }.getOrNull() },
                    openMiniAppId = list[i + 8] as? String,
                    openMiniAppActivityId = list[i + 9] as? String
                )
            }
            i += 10
        }
        out
    }
)

private fun mapRadioPageSlug(slug: String): SettingsSubPage? = when (slug.trim().lowercase(Locale.ROOT)) {
    "name" -> SettingsSubPage.NAME
    "frequency" -> SettingsSubPage.FREQUENCY
    "readings" -> SettingsSubPage.READINGS
    "privacy" -> SettingsSubPage.PRIVACY
    "trusted" -> SettingsSubPage.TRUSTED
    "remote" -> SettingsSubPage.REMOTE
    "contacts" -> SettingsSubPage.CONTACTS
    "removed" -> SettingsSubPage.REMOVED
    "advanced" -> SettingsSubPage.ADVANCED
    "console" -> SettingsSubPage.CONSOLE
    "key" -> SettingsSubPage.KEY
    "pin" -> SettingsSubPage.PIN
    "wifi" -> SettingsSubPage.WIFI
    "notifications" -> SettingsSubPage.NOTIFICATIONS
    "quiet" -> SettingsSubPage.QUIET
    "sound" -> SettingsSubPage.SOUND
    "messages" -> SettingsSubPage.MESSAGES
    "blocked" -> SettingsSubPage.BLOCKED
    "attachments" -> SettingsSubPage.ATTACHMENTS
    "attachments-server", "attachmentsserver" -> SettingsSubPage.ATTACHMENTS_SERVER
    "history" -> SettingsSubPage.HISTORY
    "backup" -> SettingsSubPage.BACKUP
    "restore" -> SettingsSubPage.RESTORE
    "appearance" -> SettingsSubPage.APPEARANCE
    "background" -> SettingsSubPage.BACKGROUND
    "connection" -> SettingsSubPage.CONNECTION
    "air" -> SettingsSubPage.AIR
    "log" -> SettingsSubPage.LOG
    "power" -> SettingsSubPage.POWER
    "about" -> SettingsSubPage.ABOUT
    "people" -> SettingsSubPage.PEOPLE
    "news" -> SettingsSubPage.NEWS
    "report" -> SettingsSubPage.REPORT
    else -> null
}

private fun computeNextUnreadChat(
    snapshot: SessionSnapshot,
    currentConvId: String,
    pinnedIds: Set<String>,
    mutedIds: Set<String>,
    lang: String
): Triple<String, String, Int>? {
    val candidates = snapshot.unread.entries.filter { (id, count) ->
        count > 0 && id != currentConvId
    }
    if (candidates.isEmpty()) return null
    val best = candidates.sortedWith(
        compareByDescending<Map.Entry<String, Int>> { it.key !in mutedIds }
            .thenByDescending { it.key in pinnedIds }
            .thenByDescending { entry ->
                snapshot.messages[entry.key]?.lastOrNull()?.let { maxOf(it.receivedAt, it.timestamp * 1000L) } ?: 0L
            }
    ).firstOrNull() ?: return null

    val convId = best.key
    val title = when {
        convId.startsWith("ch:") -> {
            val idx = convId.removePrefix("ch:").toIntOrNull() ?: 0
            val ch = snapshot.channels.find { it.index == idx }
            ch?.name?.ifBlank { null }
                ?: OmmeshI18n.t("chats.conversation.channel", "index" to idx, lang = lang)
        }
        convId.startsWith("c:") -> {
            val key = convId.removePrefix("c:")
            val contact = snapshot.contacts.find { it.publicKey.equals(key, ignoreCase = true) }
                ?: snapshot.removedContacts[key.lowercase(Locale.ROOT)]?.contact
            contact?.name?.ifBlank { null } ?: key.take(10)
        }
        convId.startsWith("p:") -> {
            val prefix = convId.removePrefix("p:")
            snapshot.messages[convId]?.lastOrNull { !it.senderName.isNullOrBlank() }?.senderName
                ?: OmmeshI18n.t("chats.conversation.unknown", "prefix" to prefix.take(12), lang = lang)
        }
        else -> convId
    }
    return Triple(convId, title, best.value)
}

@Composable
fun WorkspaceScreen(
    snapshot: SessionSnapshot,
    controller: OmmeshController? = null,
    messagesFlowProvider: ((String) -> StateFlow<ChunkedMessageList>)? = null,
    routingEngine: RoutingEngine? = null,
    openRunningSurveyRequest: Int = 0,
    transportLabel: String?,
    themeId: String,
    chatBackdropEnabled: Boolean,
    appSettings: AppSettings,
    logs: List<LogEntry> = emptyList(),
    logsFlow: StateFlow<List<LogEntry>>? = null,
    pinnedIds: Set<String>,
    mutedIds: Set<String>,
    onTogglePin: (String) -> Unit,
    onToggleMute: (String) -> Unit,
    onSelectTheme: (String) -> Unit,
    onToggleChatBackdrop: (Boolean) -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onClearLogs: () -> Unit,
    onResetAppSettings: () -> Unit,
    onFocusConversation: (String?) -> Unit,
    onSendDirect: (String, String) -> Unit,
    onSendChannel: (Int, String) -> Unit,
    onSendReaction: (String, String, String) -> Unit = { _, _, _ -> },
    onClearUnreadReactions: (String) -> Unit = {},
    onDeleteMessage: (String, String) -> Unit = { _, _ -> },
    onRetryMessage: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onSendAdvert: (Boolean) -> Unit,
    onRefreshBattery: () -> Unit,
    onRefreshOwnReadings: () -> Unit = onRefreshBattery,
    onSetNodeName: (String) -> Unit = {},
    onSetRadioParams: (Int, Int, Int, Int, Boolean?) -> Unit = { _, _, _, _, _ -> },
    onSetTxPower: (Int) -> Unit = {},
    onSetPathHashMode: (Int) -> Unit = {},
    onSetDefaultFloodScope: (String?) -> Unit = {},
    onSetChannelRegion: (Int, String?) -> Unit = { _, _ -> },
    onStartRegionSurvey: () -> Unit = {},
    onClearRegionSurvey: () -> Unit = {},
    onSetPosition: (Double, Double) -> Unit = { _, _ -> },
    onSetDevicePin: (Int) -> Unit = {},
    onResync: () -> Unit = {},
    onAddContactByKey: (String, String, Int) -> Unit = { _, _, _ -> },
    onAddHeardContact: (String, Int) -> Unit = { _, _ -> },
    onSetContactFavourite: (String, Boolean) -> Unit = { _, _ -> },
    onRenameContact: (String, String) -> Unit = { _, _ -> },
    onShareContactOverRadio: (String) -> Unit = {},
    onResetContactPath: (String) -> Unit = {},
    onRemoveContact: (String) -> Unit = {},
    onSetChannel: (Int, String, String?) -> Unit = { _, _, _ -> },
    onDeleteConversation: (String) -> Unit = {},
    onSendLogin: (String, String) -> Unit = { _, _ -> },
    onRelearnReturnPath: (String, String) -> Unit = { _, _ -> },
    onPlaceContact: (String, Double, Double) -> Unit = { _, _, _ -> },
    onRequestNeighboursOrdered: (String, Int, Int, Int) -> Unit = { _, _, _, _ -> },
    onRequestAccessList: (String) -> Unit = {},
    onRequestOwnerInfo: (String) -> Unit = {},
    onRequestNodeMcrs: (String) -> Unit = {},
    onResetNodeClock: (String) -> Unit = {},
    onForgetNode: (String) -> Unit = {},
    onRestartReadingLine: (String, String, (String?) -> Unit) -> Unit = { _, _, cb -> cb(null) },
    onClearNodeReadings: (String, (String?) -> Unit) -> Unit = { _, cb -> cb(null) },
    onRestoreNodeReadings: (String) -> Unit = {},
    onLogout: (String) -> Unit = {},
    onSendTelemetryReq: (String?) -> Unit = {},
    onSendStatusReq: (String) -> Unit = {},
    onSendNodeDiscover: (Int) -> Unit = {},
    onStopNodeDiscover: () -> Unit = {},
    onSendCli: (String, String) -> Unit = { _, _ -> },
    onRunOwnCli: (String) -> Unit = {},
    onClearConsole: (String) -> Unit = {},
    onRebootRadio: () -> Unit = {},
    onExportHistoryJson: ((String?) -> Unit) -> Unit = { it(null) },
    onRestoreBackupJson: (String, (Boolean) -> Unit) -> Unit = { _, cb -> cb(false) },
    peerDataPackets: Flow<PeerDataPacket> = emptyFlow(),
    peerDataDeliveries: Flow<PeerDataDelivery> = emptyFlow(),
    onSendPeerData: (String, Int, ByteArray, PeerDataSendOptions, (Result<PeerDataSendOutcome>) -> Unit) -> Unit = { _, _, _, _, cb ->
        cb(Result.failure(IllegalStateException("peerData unavailable")))
    },
    onCancelPeerData: (String, Int, String?) -> Unit = { _, _, _ -> },
    onPeerDataRouteStatus: (String) -> PeerDataRouteStatus? = { null },
    onDisconnect: () -> Unit,
    parityRoute: ParityRoute? = null,
    openConversationRequest: RadioChatRequest? = null,
    onChatRequestConsumed: (RadioChatRequest) -> Unit = {},
    incomingShare: Pair<Int, String>? = null,
    onConsumeIncomingShare: () -> Unit = {},
    linkState: LinkReconnectState = LinkReconnectState(),
    onAllowBleConnection: () -> Unit = {},
    permissionActionKey: String = "connect.permission.allowBluetooth",
    availableUpdate: UpdateReleaseInfo? = null,
    unseenNews: String? = null,
    onDismissNews: () -> Unit = {},
    onDismissUpdate: () -> Unit = {},
    deepLinkProfile: Pair<Int, String>? = null,
    deepLinkMiniApp: Triple<Int, String, String?>? = null,
    radioSlots: List<RadioSlotSummary> = emptyList(),
    activeSlotId: String = "slot-1",
    onSelectRadioSlot: (String) -> Unit = {},
    onQuickSwitchRadio: () -> Unit = {},
    onDisconnectRadioSlot: (String) -> Unit = {},
    onStartAddRadio: () -> Unit = {}
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val wsContext = LocalContext.current
    val sp = remember(wsContext) { wsContext.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }

    remember(wsContext) {
        AppSettingsStore.currentOrLoad(wsContext)
        DraftsStore.init(wsContext)
        MiniAppsStore.ensureLoaded(wsContext)
    }

    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val miniAppState by MiniAppsStore.state.collectAsState()
    val radioKey = snapshot.selfInfo?.publicKey.orEmpty()
    val effectiveRadioKey = radioKey.ifBlank { "local" }

    LaunchedEffect(effectiveRadioKey) {
        DraftsStore.setActiveRadio(effectiveRadioKey)
        if (radioKey.isNotEmpty()) {
            MiniAppsStore.setActiveRadioKey(wsContext, radioKey)
        }
    }

    val isAppForeground = controller?.isAppForeground?.collectAsState()?.value ?: true
    val drafts by DraftsStore.activeDrafts.collectAsState()
    val effectivePinnedIds = remember(appPrefs.pinnedByRadio, radioKey, pinnedIds) {
        if (radioKey.isNotEmpty()) appPrefs.pinnedChats(radioKey) else pinnedIds
    }
    val appsBadgeCount = miniAppState.totalActivitiesCount + miniAppState.availableUpdatesCount
    val hasUnreadReactions = remember(snapshot.unreadReactionCounts, snapshot.unreadReactions) {
        snapshot.unreadReactionCounts.values.sum() > 0 || snapshot.unreadReactions.isNotEmpty()
    }

    var dismissedBlankRadios by remember(sp) {
        mutableStateOf(sp.getStringSet(PREF_BLANK_RADIO_DISMISSED, emptySet())?.toSet().orEmpty())
    }
    val showBlankRadioStrip = remember(
        snapshot.status,
        radioKey,
        dismissedBlankRadios,
        snapshot.contacts.size,
        snapshot.channels.size,
        snapshot.messages
    ) {
        snapshot.status == SessionStatus.READY &&
            radioKey.isNotEmpty() &&
            radioKey !in dismissedBlankRadios &&
            snapshot.contacts.isEmpty() &&
            snapshot.channels.size <= 1 &&
            snapshot.messages.values.none { list -> list.any { it.direction == MessageDirection.OUT } }
    }

    var tab by rememberSaveable { mutableStateOf(WorkspaceTab.CHATS) }
    var activeConversation by rememberSaveable { mutableStateOf<String?>(null) }
    var jumpMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var findSender by rememberSaveable { mutableStateOf<String?>(null) }
    var convReloadSeq by remember { mutableIntStateOf(0) }
    var openChannelInfoIdx by rememberSaveable { mutableStateOf<Int?>(null) }
    var openProfileKey by rememberSaveable { mutableStateOf<String?>(null) }
    var openConsoleKey by rememberSaveable { mutableStateOf<String?>(null) }
    var openNodeSubPage by rememberSaveable { mutableStateOf<NodeSubPageKind?>(null) }
    var openMiniAppId by rememberSaveable { mutableStateOf<String?>(null) }
    var openMiniAppActivityId by rememberSaveable { mutableStateOf<String?>(null) }
    val savedTabStates = rememberSaveable(saver = TabNavStatesSaver) {
        mutableMapOf<WorkspaceTab, TabNavState>()
    }
    val tabSaveableStateHolder = rememberSaveableStateHolder()
    var internalSubPageReq by remember { mutableStateOf<Pair<Int, SettingsSubPage?>?>(null) }
    var mapFocusTarget by remember { mutableStateOf<Pair<Int, LatLon>?>(null) }
    var surveyTool by remember { mutableStateOf<SurveyToolState?>(null) }
    var toolReturnTarget by rememberSaveable(stateSaver = ToolReturnTargetSaver) { mutableStateOf(null) }
    val routingState = routingEngine?.state?.collectAsState()?.value
    val activeRoutingTool = routingState?.activeTool
    var prevActiveRoutingTool by remember { mutableStateOf(activeRoutingTool) }
    var suppressNextAutoReturn by remember { mutableStateOf(false) }
    var radioSwitcherOpen by remember { mutableStateOf(false) }
    var lastMountedSlotId by rememberSaveable { mutableStateOf(activeSlotId) }
    val perSlotNav = remember { mutableMapOf<String, Pair<WorkspaceTab, TabNavState>>() }
    val backgroundUnread = remember(radioSlots) {
        radioSlots.filter { !it.isActive }.sumOf { it.unread }
    }
    val liveOtherRadio = remember(radioSlots) {
        radioSlots.firstOrNull { !it.isActive && it.online }
    }

    fun snapshotCurrentTabNav() = TabNavState(
        activeConversation = activeConversation,
        jumpMessageId = jumpMessageId,
        findSender = findSender,
        openChannelInfoIdx = openChannelInfoIdx,
        openProfileKey = openProfileKey,
        openConsoleKey = openConsoleKey,
        openNodeSubPage = openNodeSubPage,
        openMiniAppId = openMiniAppId,
        openMiniAppActivityId = openMiniAppActivityId
    )

    fun applyTabNav(state: TabNavState) {
        activeConversation = state.activeConversation
        jumpMessageId = state.jumpMessageId
        findSender = state.findSender
        openChannelInfoIdx = state.openChannelInfoIdx
        openProfileKey = state.openProfileKey
        openConsoleKey = state.openConsoleKey
        openNodeSubPage = state.openNodeSubPage
        openMiniAppId = state.openMiniAppId
        openMiniAppActivityId = state.openMiniAppActivityId
    }

    // Isolate navigation overlays per connected radio so switching slots never leaks
    // another radio's open chat, profile, or console onto the new radio's workspace.
    LaunchedEffect(activeSlotId) {
        if (activeSlotId != lastMountedSlotId) {
            perSlotNav[lastMountedSlotId] = tab to snapshotCurrentTabNav()
            savedTabStates.clear()
            val restored = perSlotNav[activeSlotId]
            if (restored != null) {
                tab = restored.first
                applyTabNav(restored.second)
            } else {
                tab = WorkspaceTab.CHATS
                applyTabNav(TabNavState())
            }
            toolReturnTarget = null
            lastMountedSlotId = activeSlotId
        }
    }

    fun openSettingsSubPage(page: SettingsSubPage) {
        if (tab != WorkspaceTab.SETTINGS) {
            savedTabStates[tab] = snapshotCurrentTabNav()
        }
        applyTabNav(TabNavState())
        tab = WorkspaceTab.SETTINGS
        val nextSeq = (internalSubPageReq?.first ?: 0) + 1
        internalSubPageReq = nextSeq to page
    }

    fun handleOpenSection(target: String) {
        val clean = target.trim().lowercase(Locale.ROOT)
        val destTab = when {
            clean == "chats" -> WorkspaceTab.CHATS
            clean == "mesh" -> WorkspaceTab.MESH
            clean == "apps" -> WorkspaceTab.APPS
            clean.startsWith("radio/") -> WorkspaceTab.SETTINGS
            else -> return
        }
        if (tab != destTab) {
            savedTabStates[tab] = snapshotCurrentTabNav()
        }
        applyTabNav(TabNavState())
        savedTabStates.remove(destTab)
        tab = destTab
        if (clean.startsWith("radio/")) {
            val mapped = mapRadioPageSlug(clean.removePrefix("radio/"))
            if (mapped != null) {
                val nextSeq = (internalSubPageReq?.first ?: 0) + 1
                internalSubPageReq = nextSeq to mapped
            }
        }
    }

    fun effectiveTogglePin(convId: String) {
        if (radioKey.isNotEmpty()) {
            val chName = if (convId.startsWith("ch:")) {
                val idx = convId.removePrefix("ch:").toIntOrNull()
                snapshot.channels.find { it.index == idx }?.name
            } else null
            AppSettingsStore.togglePinChat(radioKey, convId, channelName = chName)
        } else {
            onTogglePin(convId)
        }
    }

    fun captureToolReturnTarget(
        fromTab: WorkspaceTab = tab,
        conversation: String? = activeConversation,
        channelInfoIdx: Int? = openChannelInfoIdx,
        profileKey: String? = openProfileKey
    ) {
        toolReturnTarget = ToolReturnTarget(
            tab = fromTab,
            conversation = conversation,
            channelInfoIdx = channelInfoIdx,
            profileKey = profileKey
        )
    }

    fun clearToolReturnTarget() {
        toolReturnTarget = null
        suppressNextAutoReturn = false
    }

    fun restoreToolReturnTarget() {
        val target = toolReturnTarget ?: return
        toolReturnTarget = null
        suppressNextAutoReturn = false
        tab = target.tab
        activeConversation = target.conversation
        openChannelInfoIdx = target.channelInfoIdx
        openProfileKey = target.profileKey
    }

    fun launchRootRoutingTool(
        profileKey: String? = openProfileKey,
        openTool: (RoutingEngine) -> Unit
    ) {
        val engine = routingEngine ?: return
        captureToolReturnTarget(profileKey = profileKey)
        if (engine.state.value.activeTool != null) {
            suppressNextAutoReturn = true
            engine.closeAllTools()
        } else {
            suppressNextAutoReturn = false
        }
        if (tab != WorkspaceTab.MESH) {
            savedTabStates[tab] = snapshotCurrentTabNav()
        }
        applyTabNav(TabNavState())
        tab = WorkspaceTab.MESH
        openTool(engine)
    }

    fun stepBackRoutingTool() {
        val engine = routingEngine ?: return
        val staysInTool = engine.state.value.stepBackStaysInTool()
        engine.closeTool()
        if (!staysInTool) {
            restoreToolReturnTarget()
        }
    }

    fun closeAllRoutingToolsAndReturn() {
        routingEngine?.closeAllTools()
        restoreToolReturnTarget()
    }

    fun dismissRoutingTools() {
        clearToolReturnTarget()
        routingEngine?.closeAllTools()
    }

    LaunchedEffect(activeRoutingTool) {
        val wasOpen = prevActiveRoutingTool != null
        prevActiveRoutingTool = activeRoutingTool
        if (wasOpen && activeRoutingTool == null && toolReturnTarget != null && !suppressNextAutoReturn) {
            restoreToolReturnTarget()
        }
        if (activeRoutingTool != null) {
            suppressNextAutoReturn = false
        }
    }

    val surveyState by SurveyStore.state.collectAsState()
    val runningSurvey = remember(surveyState.run?.id, surveyState.list) {
        surveyState.run?.let { r -> surveyState.list.firstOrNull { it.id == r.id } }
    }

    // Keep screen awake while a coverage survey is running (matches WakeLock in survey.ts).
    DisposableEffect(wsContext, runningSurvey != null) {
        val window = (wsContext as? Activity)?.window
        if (runningSurvey != null) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (runningSurvey != null) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    fun openRunningSurveyNow() {
        val run = surveyState.run ?: return
        if (tab != WorkspaceTab.MESH) {
            savedTabStates[tab] = snapshotCurrentTabNav()
        }
        applyTabNav(TabNavState())
        dismissRoutingTools()
        tab = WorkspaceTab.MESH
        surveyTool = SurveyToolState(view = SurveyView.RUN, id = run.id)
    }

    LaunchedEffect(openRunningSurveyRequest) {
        if (openRunningSurveyRequest > 0 && surveyState.run != null) {
            openRunningSurveyNow()
        }
    }

    LaunchedEffect(parityRoute?.seq) {
        if (parityRoute != null) {
            tab = parityRoute.tab
            activeConversation = parityRoute.conversation
            jumpMessageId = null
            findSender = null
            openProfileKey = parityRoute.profileNodeKey
            openConsoleKey = parityRoute.consoleNodeKey
            openNodeSubPage = when {
                parityRoute.nodeSubPage != null -> parityRoute.nodeSubPage
                parityRoute.consoleNodeKey != null -> NodeSubPageKind.CONSOLE
                else -> null
            }
            openMiniAppId = null
            openMiniAppActivityId = null
        }
    }

    LaunchedEffect(openConversationRequest?.seq, radioKey) {
        val request = openConversationRequest ?: return@LaunchedEffect
        when (request.route(radioKey)) {
            RadioChatRequest.Route.WAIT -> return@LaunchedEffect
            RadioChatRequest.Route.WRONG_RADIO -> android.widget.Toast.makeText(wsContext, OmmeshI18n.tr(
                "Подключите радио, на которое пришло сообщение, и откройте чат.",
                "Connect the radio that received this message, then open its chat."
            ), android.widget.Toast.LENGTH_LONG).show()
            RadioChatRequest.Route.OPEN -> {
            val conv = request.conversation
            if (tab != WorkspaceTab.CHATS) {
                savedTabStates[tab] = snapshotCurrentTabNav()
            }
            applyTabNav(TabNavState(activeConversation = conv))
            tab = WorkspaceTab.CHATS
            convReloadSeq += 1
            }
        }
        onChatRequestConsumed(request)
    }

    LaunchedEffect(deepLinkProfile?.first) {
        val key = deepLinkProfile?.second
        if (!key.isNullOrBlank()) {
            openConsoleKey = null
            openNodeSubPage = null
            openChannelInfoIdx = null
            openMiniAppId = null
            openMiniAppActivityId = null
            openProfileKey = key
        }
    }

    LaunchedEffect(deepLinkMiniApp?.first) {
        val req = deepLinkMiniApp ?: return@LaunchedEffect
        val rawId = req.second
        val actId = req.third
        MiniAppsStore.ensureLoaded(wsContext)
        val installed = MiniAppsStore.state.value.installed[rawId]
            ?: rawId.toIntOrNull()?.let { MiniAppsStore.findInstalledByAppId(it) }
        if (tab != WorkspaceTab.APPS) {
            savedTabStates[tab] = snapshotCurrentTabNav()
        }
        applyTabNav(TabNavState())
        tab = WorkspaceTab.APPS
        if (installed != null) {
            MiniAppsStore.setPendingOpenActivity(installed.id, actId)
            openMiniAppActivityId = actId
            openMiniAppId = installed.id
        } else {
            openMiniAppActivityId = null
            openMiniAppId = null
        }
    }

    val showingSurveyRun = tab == WorkspaceTab.MESH &&
        openChannelInfoIdx == null &&
        openMiniAppId == null &&
        openProfileKey == null &&
        openConsoleKey == null &&
        activeConversation == null &&
        surveyTool?.view == SurveyView.RUN &&
        surveyTool?.point == null
    val showSurveyStrip = runningSurvey != null && !showingSurveyRun
    val showOfflineBanner = linkState.dropped && snapshot.status != SessionStatus.READY

    fun selectTab(nextTab: WorkspaceTab) {
        if (nextTab == tab) {
            // Second tap on the active tab returns to its root (`goSection(section, reset = true)` in nav.ts).
            applyTabNav(TabNavState())
            savedTabStates.remove(tab)
            if (tab == WorkspaceTab.SETTINGS) {
                val nextSeq = (internalSubPageReq?.first ?: 0) + 1
                internalSubPageReq = nextSeq to null
            }
            return
        }
        savedTabStates[tab] = snapshotCurrentTabNav()
        tab = nextTab
        applyTabNav(savedTabStates[nextTab] ?: TabNavState())
    }

    // ---- Shared screen slots reused across Portrait, Sideways Landscape, and Wide 2-Pane ----

    val renderNodeSubPage: @Composable (consoleKey: String, hasBottomBar: Boolean) -> Unit = { consoleKey, hasBottomBar ->
        val pageContact = snapshot.contacts.find { it.publicKey.equals(consoleKey, ignoreCase = true) }
            ?: snapshot.removedContacts[consoleKey.lowercase(Locale.ROOT)]?.contact
        if (pageContact != null) {
            BackHandler {
                openConsoleKey = null
                openNodeSubPage = null
            }
            when (openNodeSubPage ?: NodeSubPageKind.CONSOLE) {
                NodeSubPageKind.NEIGHBOURS -> NodeNeighboursScreen(
                    contact = pageContact,
                    snapshot = snapshot,
                    onRequestNeighbours = { cnt, off, ord ->
                        onRequestNeighboursOrdered(pageContact.publicKey, cnt, off, ord)
                    },
                    onSendCli = { cmd -> onSendCli(pageContact.publicKey, cmd) },
                    onOpenOnMap = {
                        val pk = pageContact.publicKey
                        openConsoleKey = null
                        openNodeSubPage = null
                        launchRootRoutingTool(profileKey = pk) { it.openNeighbours(pk) }
                    },
                    onOpenProfile = { targetKey ->
                        openConsoleKey = null
                        openNodeSubPage = null
                        openProfileKey = targetKey
                    },
                    onBack = {
                        openConsoleKey = null
                        openNodeSubPage = null
                    }
                )
                NodeSubPageKind.SETTINGS -> NodeSettingsScreen(
                    contact = pageContact,
                    snapshot = snapshot,
                    onSendCli = { cmd -> onSendCli(pageContact.publicKey, cmd) },
                    onPlaceContact = { lat, lon ->
                        onPlaceContact(pageContact.publicKey, lat, lon)
                    },
                    onBack = {
                        openConsoleKey = null
                        openNodeSubPage = null
                    }
                )
                NodeSubPageKind.ACCESS -> NodeAccessScreen(
                    contact = pageContact,
                    snapshot = snapshot,
                    onRequestAccessList = { onRequestAccessList(pageContact.publicKey) },
                    onSendCli = { cmd -> onSendCli(pageContact.publicKey, cmd) },
                    onBack = {
                        openConsoleKey = null
                        openNodeSubPage = null
                    }
                )
                NodeSubPageKind.HISTORY -> NodeHistoryScreen(
                    contact = pageContact,
                    snapshot = snapshot,
                    onRequestSensorSeries = { windowSecs ->
                        controller?.requestSensorSeries(pageContact.publicKey, windowSecs)
                    },
                    onBack = {
                        openConsoleKey = null
                        openNodeSubPage = null
                    }
                )
                NodeSubPageKind.SENSOR_PUSH -> NodeSensorPushScreen(
                    contact = pageContact,
                    snapshot = snapshot,
                    onWatchSensor = { thresholdsJson ->
                        controller?.watchSensor(pageContact.publicKey, thresholdsJson)
                    },
                    onUnwatchSensor = {
                        controller?.unwatchSensor(pageContact.publicKey)
                    },
                    onRequestTelemetry = {
                        onSendTelemetryReq(pageContact.publicKey)
                    },
                    onOpenConsole = {
                        openNodeSubPage = NodeSubPageKind.CONSOLE
                    },
                    onBack = {
                        openConsoleKey = null
                        openNodeSubPage = null
                    }
                )
                NodeSubPageKind.CONSOLE -> {
                    val lowerKey = pageContact.publicKey.lowercase(Locale.ROOT)
                    val consoleEntries = snapshot.consoles[lowerKey].orEmpty()
                    val ownerFw = snapshot.ownerInfo[lowerKey]?.firmware
                    val nodeMcrsRec = snapshot.nodeMcrs[lowerKey]
                    val autoProbedMcrsKeys = remember { mutableSetOf<String>() }
                    NodeConsoleScreen(
                        contact = pageContact,
                        entries = consoleEntries,
                        online = snapshot.status == SessionStatus.READY,
                        isRs = inferRemoteIsRs(consoleEntries, ownerFw, nodeMcrsRec != null),
                        mcrs = nodeMcrsRec?.toMcrsInfo(),
                        hasBottomBar = hasBottomBar,
                        onSendCommand = { cmd -> onSendCli(pageContact.publicKey, cmd) },
                        onClearHistory = { onClearConsole(pageContact.publicKey) },
                        onBack = {
                            openConsoleKey = null
                            openNodeSubPage = null
                        },
                        remoteActive = snapshot.remoteActive,
                        contacts = snapshot.contacts,
                        login = snapshot.logins[lowerKey],
                        onSendLogin = { pwd -> onSendLogin(pageContact.publicKey, pwd) },
                        onRelearnReturnPath = { pwd -> onRelearnReturnPath(pageContact.publicKey, pwd) },
                        onAutoProbeMcrs = {
                            if (nodeMcrsRec == null &&
                                (ownerFw == null || isMcepFirmwareVersion(ownerFw)) &&
                                autoProbedMcrsKeys.add(lowerKey)
                            ) {
                                onRequestNodeMcrs(pageContact.publicKey)
                            }
                        }
                    )
                }
            }
        } else {
            LaunchedEffect(consoleKey) {
                openConsoleKey = null
                openNodeSubPage = null
            }
        }
    }

    val renderProfileDetail: @Composable (profileKey: String) -> Unit = { profileKey ->
        val contact = snapshot.contacts.find { it.publicKey.equals(profileKey, ignoreCase = true) }
            ?: snapshot.removedContacts[profileKey.lowercase(Locale.ROOT)]?.contact
        if (contact != null) {
            BackHandler { openProfileKey = null }
            NodeProfileScreen(
                contact = contact,
                selfInfo = snapshot.selfInfo,
                snapshot = snapshot,
                routingEngine = routingEngine,
                login = snapshot.logins[contact.publicKey.lowercase(Locale.ROOT)],
                online = snapshot.status == SessionStatus.READY,
                muted = contact.conversationId in mutedIds,
                onToggleMute = { onToggleMute(contact.conversationId) },
                onOpenChat = {
                    val conv = contact.conversationId
                    openChannelInfoIdx = null
                    openProfileKey = null
                    jumpMessageId = null
                    findSender = null
                    tab = WorkspaceTab.CHATS
                    activeConversation = conv
                },
                onShowOnMap = {
                    dismissRoutingTools()
                    openChannelInfoIdx = null
                    activeConversation = null
                    jumpMessageId = null
                    findSender = null
                    tab = WorkspaceTab.MESH
                },
                onOpenRoute = routingEngine?.let {
                    {
                        val pk = contact.publicKey
                        launchRootRoutingTool(profileKey = pk) { it.openRoute(pk) }
                    }
                },
                onOpenSpan = routingEngine?.let {
                    {
                        val pk = contact.publicKey
                        launchRootRoutingTool(profileKey = pk) { it.openSpan(pk) }
                    }
                },
                onOpenNeighbours = {
                    openConsoleKey = contact.publicKey
                    openNodeSubPage = NodeSubPageKind.NEIGHBOURS
                },
                onOpenSettings = {
                    openConsoleKey = contact.publicKey
                    openNodeSubPage = NodeSubPageKind.SETTINGS
                },
                onOpenAccess = {
                    openConsoleKey = contact.publicKey
                    openNodeSubPage = NodeSubPageKind.ACCESS
                },
                onOpenHistory = {
                    openConsoleKey = contact.publicKey
                    openNodeSubPage = NodeSubPageKind.HISTORY
                },
                onOpenSensorPush = {
                    openConsoleKey = contact.publicKey
                    openNodeSubPage = NodeSubPageKind.SENSOR_PUSH
                },
                onRequestSensorSeries = { windowSecs ->
                    controller?.requestSensorSeries(contact.publicKey, windowSecs)
                },
                onWatchSensor = { thresholdsJson ->
                    controller?.watchSensor(contact.publicKey, thresholdsJson)
                },
                onUnwatchSensor = {
                    controller?.unwatchSensor(contact.publicKey)
                },
                onRestoreContact = {
                    controller?.restoreContact(contact.publicKey)
                },
                onSendLogin = { pwd -> onSendLogin(contact.publicKey, pwd) },
                onRelearnReturnPath = { pwd -> onRelearnReturnPath(contact.publicKey, pwd) },
                onLogout = { onLogout(contact.publicKey) },
                onSendTelemetryReq = { onSendTelemetryReq(contact.publicKey) },
                onSendStatusReq = { onSendStatusReq(contact.publicKey) },
                onRequestOwnerInfo = { onRequestOwnerInfo(contact.publicKey) },
                onRequestNodeMcrs = { onRequestNodeMcrs(contact.publicKey) },
                onResetNodeClock = { onResetNodeClock(contact.publicKey) },
                onForgetNode = { onForgetNode(contact.publicKey) },
                onRestartReadingLine = { line, cb ->
                    onRestartReadingLine(contact.publicKey, line, cb)
                },
                onClearNodeReadings = { cb ->
                    onClearNodeReadings(contact.publicKey, cb)
                },
                onRestoreNodeReadings = onRestoreNodeReadings,
                onSetFavourite = { fav -> onSetContactFavourite(contact.publicKey, fav) },
                onRenameContact = { name -> onRenameContact(contact.publicKey, name) },
                onShareContactOverRadio = { onShareContactOverRadio(contact.publicKey) },
                onSendCli = { cmd -> onSendCli(contact.publicKey, cmd) },
                onRunOwnCli = controller?.let { c -> { cmd -> c.runOwnCli(cmd) } },
                onStartMcspSync = controller?.let { c -> { pk, mode, age -> c.startMcspSync(pk, mode, age) } },
                onOpenConsole = {
                    openConsoleKey = contact.publicKey
                    openNodeSubPage = NodeSubPageKind.CONSOLE
                },
                onResetPath = { onResetContactPath(contact.publicKey) },
                onRemoveContact = {
                    onRemoveContact(contact.publicKey)
                    openProfileKey = null
                    if (activeConversation == contact.conversationId) {
                        activeConversation = null
                        jumpMessageId = null
                        findSender = null
                    }
                },
                onBack = { openProfileKey = null }
            )
        } else {
            LaunchedEffect(profileKey) {
                openProfileKey = null
            }
        }
    }

    val renderChannelInfoDetail: @Composable (chInfoIdx: Int) -> Unit = { chInfoIdx ->
        val ch = snapshot.channels.find { it.index == chInfoIdx }
        if (ch != null) {
            BackHandler { openChannelInfoIdx = null }
            ChannelInfoScreen(
                channel = ch,
                snapshot = snapshot,
                messages = snapshot.messages[ch.conversationId].orEmpty(),
                contacts = snapshot.contacts,
                selfName = snapshot.selfInfo?.name,
                muted = ch.conversationId in mutedIds,
                onToggleMute = { onToggleMute(ch.conversationId) },
                onSetChannelRegion = onSetChannelRegion,
                onStartRegionSurvey = onStartRegionSurvey,
                onClearRegionSurvey = onClearRegionSurvey,
                onRenameChannel = { idx, newName, secret -> onSetChannel(idx, newName, secret) },
                onRemoveChannel = { idx, dropMessages ->
                    onSetChannel(idx, "", "00000000000000000000000000000000")
                    val convId = "ch:$idx"
                    if (dropMessages) {
                        onDeleteConversation(convId)
                    }
                    if (convId in effectivePinnedIds) {
                        effectiveTogglePin(convId)
                    }
                    openChannelInfoIdx = null
                    activeConversation = null
                    jumpMessageId = null
                    findSender = null
                },
                onOpenContactProfile = { key ->
                    openProfileKey = key
                },
                onOpenDirectChat = { key ->
                    openChannelInfoIdx = null
                    jumpMessageId = null
                    findSender = null
                    activeConversation = "c:$key"
                },
                onMentionInChannel = { name ->
                    val conv = ch.conversationId
                    val tag = "@[$name] "
                    val cur = DraftsStore.get(effectiveRadioKey, conv)
                    if (!cur.startsWith(tag)) {
                        DraftsStore.set(effectiveRadioKey, conv, tag + cur)
                    }
                    openChannelInfoIdx = null
                    jumpMessageId = null
                    findSender = null
                    activeConversation = conv
                    convReloadSeq += 1
                },
                onBack = { openChannelInfoIdx = null },
                onFilterSender = { name, mine ->
                    val selfName = snapshot.selfInfo?.name?.takeIf { it.isNotBlank() }
                    findSender = if (mine) (selfName ?: name) else name
                    jumpMessageId = null
                    openChannelInfoIdx = null
                    activeConversation = ch.conversationId
                },
                onDeleteConversation = {
                    onDeleteConversation(ch.conversationId)
                    openChannelInfoIdx = null
                    if (activeConversation == ch.conversationId) {
                        activeConversation = null
                        jumpMessageId = null
                        findSender = null
                    }
                }
            )
        } else {
            LaunchedEffect(chInfoIdx) {
                openChannelInfoIdx = null
            }
        }
    }

    val renderMiniAppDetail: @Composable (miniAppId: String) -> Unit = { miniAppId ->
        val pkg = miniAppState.installed[miniAppId]
        if (pkg != null) {
            BackHandler {
                openMiniAppId = null
                openMiniAppActivityId = null
            }
            MiniAppHostScreen(
                pkg = pkg,
                snapshot = snapshot,
                textScale = appPrefs.textScale(),
                peerDataPackets = peerDataPackets,
                peerDataDeliveries = peerDataDeliveries,
                onSendPeerData = onSendPeerData,
                onCancelPeerData = onCancelPeerData,
                onPeerDataRouteStatus = onPeerDataRouteStatus,
                onUninstall = {
                    MiniAppsStore.uninstall(wsContext, pkg.id)
                    openMiniAppId = null
                    openMiniAppActivityId = null
                },
                onBack = {
                    openMiniAppId = null
                    openMiniAppActivityId = null
                },
                radioKey = radioKey,
                initialActivityId = openMiniAppActivityId
            )
        } else {
            LaunchedEffect(miniAppId) {
                openMiniAppId = null
                openMiniAppActivityId = null
            }
        }
    }

    val renderConversationDetail: @Composable (openConv: String) -> Unit = { openConv ->
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        BackHandler {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            activeConversation = null
            jumpMessageId = null
            findSender = null
        }
        val convMessagesFlow = remember(openConv, messagesFlowProvider) {
            messagesFlowProvider?.invoke(openConv)
        }
        val nextUnreadChat = remember(
            snapshot.unread,
            snapshot.channels,
            snapshot.contacts,
            snapshot.removedContacts,
            snapshot.messages,
            openConv,
            effectivePinnedIds,
            mutedIds,
            lang
        ) {
            computeNextUnreadChat(snapshot, openConv, effectivePinnedIds, mutedIds, lang)
        }
        key(openConv, convReloadSeq, jumpMessageId) {
            ConversationScreen(
                conversationId = openConv,
            snapshot = snapshot,
            messagesFlow = convMessagesFlow,
            isAppForeground = isAppForeground,
            backdropEnabled = chatBackdropEnabled,
            largeEmoji = appSettings.largeEmoji,
            homoglyphsEnabled = appSettings.homoglyphsEnabled,
            linkPreviewsEnabled = appSettings.linkPreviewsEnabled,
            initialDraft = drafts[openConv].orEmpty(),
            onDraftChange = { next ->
                DraftsStore.set(effectiveRadioKey, openConv, next)
            },
            onOpenChannelInfo = { idx -> openChannelInfoIdx = idx },
            onOpenContactProfile = { key -> openProfileKey = key },
            onOpenContactRoute = routingEngine?.let {
                { key ->
                    launchRootRoutingTool(profileKey = null) { it.openRoute(key) }
                }
            },
            onOpenAttachmentsSettings = {
                openSettingsSubPage(SettingsSubPage.ATTACHMENTS)
            },
            onShowOnMeshMap = { lat, lon ->
                val nextSeq = (mapFocusTarget?.first ?: 0) + 1
                mapFocusTarget = nextSeq to LatLon(lat, lon)
                dismissRoutingTools()
                activeConversation = null
                jumpMessageId = null
                findSender = null
                openProfileKey = null
                tab = WorkspaceTab.MESH
            },
            onSendAdvert = onSendAdvert,
            onSendReaction = { msgId, emoji -> onSendReaction(openConv, msgId, emoji) },
            onClearUnreadReactions = { onClearUnreadReactions(openConv) },
            onDeleteMessage = { msgId -> onDeleteMessage(openConv, msgId) },
            onRetryMessage = { msgId, flood -> onRetryMessage(openConv, msgId, flood) },
            onBack = {
                activeConversation = null
                jumpMessageId = null
                findSender = null
            },
            onSend = { text ->
                when {
                    openConv.startsWith("ch:") -> {
                        val idx = openConv.removePrefix("ch:").toIntOrNull() ?: 0
                        onSendChannel(idx, text)
                    }
                    openConv.startsWith("c:") -> {
                        onSendDirect(openConv.removePrefix("c:"), text)
                    }
                    openConv.startsWith("p:") -> {
                        onSendDirect(openConv.removePrefix("p:"), text)
                    }
                }
            },
            initialJumpMessageId = jumpMessageId,
            initialFindSender = findSender,
            onSendOptions = { text, flood, original ->
                when {
                    openConv.startsWith("ch:") -> {
                        val idx = openConv.removePrefix("ch:").toIntOrNull() ?: 0
                        if (controller != null) {
                            controller.sendChannelOptions(idx, text, original)
                        } else {
                            onSendChannel(idx, text)
                        }
                    }
                    openConv.startsWith("c:") -> {
                        val key = openConv.removePrefix("c:")
                        if (controller != null) {
                            controller.sendDirectOptions(key, text, flood, original)
                        } else {
                            onSendDirect(key, text)
                        }
                    }
                    openConv.startsWith("p:") -> {
                        val key = openConv.removePrefix("p:")
                        if (controller != null) {
                            controller.sendDirectOptions(key, text, flood, original)
                        } else {
                            onSendDirect(key, text)
                        }
                    }
                }
            },
            onDiscardQueued = { msgId -> controller?.discardQueuedMessage(openConv, msgId) },
            onCancelRetry = { msgId -> controller?.cancelMessageRetry(openConv, msgId) },
            onSetViewing = { conv, atBottom ->
                if (controller != null) {
                    controller.setViewing(conv, atBottom)
                } else {
                    onFocusConversation(conv)
                }
            },
            onMarkReadUpTo = { msgId -> controller?.markReadUpTo(openConv, msgId) },
            onMarkReactionsRead = { msgIds -> controller?.markReactionsRead(openConv, msgIds) },
            onRetryReaction = { msgId, emoji -> controller?.retryReaction(openConv, msgId, emoji) },
            onRestoreRemovedContact = { pubKey -> controller?.restoreContact(pubKey) },
            onAddContactFromBanner = { prefixHex ->
                val known = snapshot.contacts.firstOrNull {
                    it.publicKey.startsWith(prefixHex, ignoreCase = true)
                }
                if (known != null) {
                    onAddHeardContact(known.publicKey, known.type)
                } else {
                    val discovered = snapshot.discoveredNodes.firstOrNull {
                        it.keyHex.startsWith(prefixHex, ignoreCase = true)
                    }
                    if (discovered != null) {
                        onAddHeardContact(discovered.keyHex, discovered.nodeType)
                    } else {
                        onAddHeardContact(prefixHex, 1)
                    }
                }
            },
            onDeleteConversation = {
                onDeleteConversation(openConv)
                activeConversation = null
                jumpMessageId = null
                findSender = null
            },
            onOpenNextUnread = { nextId ->
                jumpMessageId = null
                findSender = null
                activeConversation = nextId
            },
            nextUnreadChat = nextUnreadChat,
            onBlockSenderGlobal = { blockId ->
                AppSettingsStore.blockSender(blockId, blockId.substringAfter(':'))
            },
            onRequestTelemetry = { onSendTelemetryReq(null) }
        )
        }
    }

    val renderChatsRoot: @Composable () -> Unit = {
        ChatsScreen(
            snapshot = snapshot,
            pinnedIds = effectivePinnedIds,
            mutedIds = mutedIds,
            drafts = drafts,
            onTogglePin = { effectiveTogglePin(it) },
            onToggleMute = onToggleMute,
            onMarkRead = { convId ->
                if (controller != null) {
                    controller.markRead(convId)
                } else {
                    onFocusConversation(convId)
                    onFocusConversation(null)
                }
            },
            onDeleteConversation = onDeleteConversation,
            onRemoveChannel = { idx, dropMessages ->
                onSetChannel(idx, "", "00000000000000000000000000000000")
                val convId = "ch:$idx"
                if (dropMessages) {
                    onDeleteConversation(convId)
                }
                if (activeConversation == convId) {
                    activeConversation = null
                    jumpMessageId = null
                    findSender = null
                }
            },
            onCreateChannel = onSetChannel,
            onAddContactByKey = onAddContactByKey,
            onOpenConversation = { convId ->
                openConsoleKey = null
                openNodeSubPage = null
                openChannelInfoIdx = null
                openProfileKey = null
                jumpMessageId = null
                findSender = null
                activeConversation = convId
            },
            onOpenProfile = { openProfileKey = it },
            onOpenChannelInfo = { openChannelInfoIdx = it },
            onOpenSettings = { selectTab(WorkspaceTab.SETTINGS) },
            onOpenConversationAtMessage = { convId, msgId ->
                openConsoleKey = null
                openNodeSubPage = null
                openChannelInfoIdx = null
                openProfileKey = null
                jumpMessageId = msgId
                findSender = null
                activeConversation = convId
            },
            onOpenQuietSettings = { openSettingsSubPage(SettingsSubPage.QUIET) },
            onOpenNews = {
                onDismissNews()
                openSettingsSubPage(SettingsSubPage.NEWS)
            },
            onOpenUpdate = {
                val hasNews = availableUpdate?.hasNews == true || availableUpdate?.news != null
                if (hasNews) {
                    openSettingsSubPage(SettingsSubPage.NEWS)
                } else if (UpdateChecker.looksForBuilds(wsContext)) {
                    openExternalUrl(wsContext, UpdateChecker.newestApkUrl(BuildConfig.VERSION_NAME))
                }
            },
            onOpenRestore = { openSettingsSubPage(SettingsSubPage.RESTORE) },
            onOpenNodeProfile = { key -> openProfileKey = key },
            onAddContactByKeyFull = { key, name, kind, lat, lon ->
                onAddContactByKey(key, name, kind)
                if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) {
                    onPlaceContact(key, lat, lon)
                }
            },
            availableUpdate = availableUpdate,
            unseenNews = unseenNews,
            onDismissNews = onDismissNews,
            onDismissUpdate = onDismissUpdate,
            blockedSenders = appPrefs.globalBlockedSenders,
            showBlankRadioStrip = showBlankRadioStrip,
            onDismissBlankRadio = {
                if (radioKey.isNotEmpty()) {
                    val next = dismissedBlankRadios + radioKey
                    dismissedBlankRadios = next
                    sp.edit().putStringSet(PREF_BLANK_RADIO_DISMISSED, next).apply()
                }
            },
            radioMultiCount = radioSlots.size.coerceAtLeast(1),
            backgroundUnread = backgroundUnread,
            reconnecting = linkState.reconnecting,
            onRadioTagClick = {
                if (radioSlots.size >= 2) radioSwitcherOpen = true
                else selectTab(WorkspaceTab.SETTINGS)
            },
            onRadioTagLongClick = {
                if (radioSlots.size >= 2) onQuickSwitchRadio()
                else radioSwitcherOpen = true
            },
            onRunOwnCli = controller?.let { c -> { cmd -> c.runOwnCli(cmd) } },
            onStartMcspSync = controller?.let { c -> { pk, mode, age -> c.startMcspSync(pk, mode, age) } },
            onStopMcspSync = controller?.let { c -> { c.stopMcspSync() } },
            onDismissMcspSync = controller?.let { c -> { c.dismissMcspSync() } }
        )
    }

    val renderMeshRoot: @Composable (inlineProfileKey: String?) -> Unit = { inlineProfileKey ->
        NodesScreen(
            snapshot = snapshot,
            controller = controller,
            routingEngine = routingEngine,
            surveyTool = surveyTool,
            onSurveyToolChange = { surveyTool = it },
            selectedProfileKey = inlineProfileKey,
            onSelectProfile = { openProfileKey = it },
            onCaptureToolReturnProfile = { pk ->
                captureToolReturnTarget(
                    fromTab = WorkspaceTab.MESH,
                    conversation = null,
                    channelInfoIdx = null,
                    profileKey = pk
                )
            },
            onStepBackRoutingTool = { stepBackRoutingTool() },
            onCloseAllRoutingToolsAndReturn = { closeAllRoutingToolsAndReturn() },
            onDismissRoutingTools = { dismissRoutingTools() },
            focusTarget = mapFocusTarget,
            mutedIds = mutedIds,
            onToggleMute = onToggleMute,
            onSendLogin = onSendLogin,
            onRelearnReturnPath = onRelearnReturnPath,
            onLogout = onLogout,
            onSendTelemetryReq = onSendTelemetryReq,
            onSendStatusReq = onSendStatusReq,
            onRequestOwnerInfo = onRequestOwnerInfo,
            onRequestNodeMcrs = onRequestNodeMcrs,
            onResetNodeClock = onResetNodeClock,
            onForgetNode = onForgetNode,
            onRestartReadingLine = onRestartReadingLine,
            onClearNodeReadings = onClearNodeReadings,
            onRestoreNodeReadings = onRestoreNodeReadings,
            onSetContactFavourite = onSetContactFavourite,
            onRenameContact = onRenameContact,
            onShareContactOverRadio = onShareContactOverRadio,
            onSendNodeDiscover = onSendNodeDiscover,
            onStopNodeDiscover = onStopNodeDiscover,
            onAddHeardContact = onAddHeardContact,
            onSendCli = onSendCli,
            onOpenConsole = {
                openConsoleKey = it
                openNodeSubPage = NodeSubPageKind.CONSOLE
            },
            onOpenNodePage = { pk, kind ->
                openConsoleKey = pk
                openNodeSubPage = kind
            },
            onOpenConversation = { convId ->
                jumpMessageId = null
                findSender = null
                activeConversation = convId
            },
            onResetContactPath = onResetContactPath,
            onRemoveContact = onRemoveContact,
            onSetPosition = onSetPosition,
            onSendAdvert = onSendAdvert
        )
    }

    val renderAppsRoot: @Composable () -> Unit = {
        MiniAppsScreen(
            onOpenApp = { id ->
                openMiniAppActivityId = null
                openMiniAppId = id
            },
            snapshot = snapshot,
            onOpenAppActivity = { id, actId ->
                openMiniAppActivityId = actId
                openMiniAppId = id
            }
        )
    }

    val renderSettingsRoot: @Composable () -> Unit = {
        RadioScreen(
            snapshot = snapshot,
            transportLabel = transportLabel,
            themeId = themeId,
            chatBackdropEnabled = chatBackdropEnabled,
            appSettings = appSettings,
            logs = logs,
            logsFlow = logsFlow,
            onSelectTheme = onSelectTheme,
            onToggleChatBackdrop = onToggleChatBackdrop,
            onUpdateSettings = onUpdateSettings,
            onClearLogs = onClearLogs,
            onResetAppSettings = onResetAppSettings,
            onSendAdvert = onSendAdvert,
            onRefreshBattery = onRefreshBattery,
            onRefreshOwnReadings = onRefreshOwnReadings,
            onSetNodeName = onSetNodeName,
            onSetRadioParams = onSetRadioParams,
            onSetTxPower = onSetTxPower,
            onSetPathHashMode = onSetPathHashMode,
            onSetDefaultFloodScope = onSetDefaultFloodScope,
            onStartRegionSurvey = onStartRegionSurvey,
            onClearRegionSurvey = onClearRegionSurvey,
            onSetRoutingDefaults = { mins, nodesToo ->
                routingEngine?.setRoutingDefaults(mins, nodesToo)
            },
            onSetPosition = onSetPosition,
            onSetDevicePin = onSetDevicePin,
            onResync = onResync,
            onRemoveContact = onRemoveContact,
            onRunOwnCli = onRunOwnCli,
            onClearConsole = onClearConsole,
            onRebootRadio = onRebootRadio,
            onExportHistoryJson = onExportHistoryJson,
            onRestoreBackupJson = onRestoreBackupJson,
            onDisconnect = onDisconnect,
            paritySubPage = if (internalSubPageReq != null) internalSubPageReq?.second else parityRoute?.settingsSubPage,
            paritySeq = (parityRoute?.seq ?: 0) * 1000 + (internalSubPageReq?.first ?: 0),
            controller = controller,
            onOpenSection = ::handleOpenSection,
            radioSlots = radioSlots,
            onOpenRadioSwitcher = { radioSwitcherOpen = true },
            onQuickSwitchRadio = onQuickSwitchRadio,
            onAddAnotherRadio = onStartAddRadio
        )
    }

    val hasTopBanner = showOfflineBanner || showSurveyStrip

    val renderTopBanners: @Composable () -> Unit = {
        if (showOfflineBanner) {
            OfflineReconnectBanner(
                linkState = linkState,
                onTryNow = { if (linkState.needsBluetoothPermission) onAllowBleConnection() else controller?.reconnectNow() },
                permissionActionKey = permissionActionKey,
                onDisconnect = onDisconnect,
                switchLiveRadioName = liveOtherRadio?.name,
                onSwitchLiveRadio = liveOtherRadio?.let { other -> { onSelectRadioSlot(other.slotId) } }
            )
            HorizontalDivider(color = c.border, thickness = 1.dp)
        }
        if (showSurveyStrip) {
            CompositionLocalProvider(LocalTopBannerPresent provides showOfflineBanner) {
                SurveyStrip(
                    survey = runningSurvey!!,
                    onClick = { openRunningSurveyNow() }
                )
            }
            HorizontalDivider(color = c.border, thickness = 1.dp)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        val cfg = LocalConfiguration.current
        val widthDpInt = maxWidth.value.toInt()
        val heightDpInt = maxHeight.value.toInt()
        val isSideways = isPhoneSideways(widthDpInt, heightDpInt, cfg.smallestScreenWidthDp)
        val isWide = isWideWorkspace(widthDpInt, heightDpInt, cfg.smallestScreenWidthDp)

        val consoleKey = openConsoleKey
        val profileKey = openProfileKey
        val chInfoIdx = openChannelInfoIdx
        val miniAppId = openMiniAppId
        val activeConv = activeConversation

        val isNodePage = consoleKey != null
        val isFullProfile = !isNodePage && profileKey != null &&
            !(tab == WorkspaceTab.MESH && activeConv == null && chInfoIdx == null)
        val isChannelInfo = !isNodePage && !isFullProfile && chInfoIdx != null
        val isMiniApp = !isNodePage && !isFullProfile && !isChannelInfo && miniAppId != null
        val isConversation = !isNodePage && !isFullProfile && !isChannelInfo && !isMiniApp && activeConv != null
        val showBottomTabs = !isMiniApp && !isConversation

        if (isWide) {
            // ---- WIDE TABLET / FOLDABLE (>= 840dp): 68dp Nav Rail + 360dp Master + Detail ----
            Row(modifier = Modifier.fillMaxSize()) {
                WorkspaceNavRail(
                    width = 68.dp,
                    compact = false,
                    selectedTab = tab,
                    unreadCount = snapshot.totalUnread,
                    hasUnreadReactions = hasUnreadReactions,
                    appsBadgeCount = appsBadgeCount,
                    surveyRunningAway = runningSurvey != null && tab != WorkspaceTab.MESH,
                    offlineDot = snapshot.status != SessionStatus.READY,
                    onSelectTab = ::selectTab,
                    radioSlots = radioSlots,
                    onSelectRadioSlot = onSelectRadioSlot,
                    onStartAddRadio = onStartAddRadio
                )
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(1.dp)
                        .background(c.border)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    renderTopBanners()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        CompositionLocalProvider(LocalTopBannerPresent provides hasTopBanner) {
                            when (tab) {
                            WorkspaceTab.CHATS -> Row(modifier = Modifier.fillMaxSize()) {
                                Box(
                                    modifier = Modifier
                                        .width(360.dp)
                                        .fillMaxHeight()
                                ) {
                                    tabSaveableStateHolder.SaveableStateProvider("$activeSlotId:root:CHATS") {
                                        renderChatsRoot()
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .width(1.dp)
                                        .background(c.border)
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                ) {
                                    when {
                                        consoleKey != null -> renderNodeSubPage(consoleKey, false)
                                        profileKey != null -> renderProfileDetail(profileKey)
                                        chInfoIdx != null -> renderChannelInfoDetail(chInfoIdx)
                                        activeConv != null -> renderConversationDetail(activeConv)
                                        else -> WorkspaceEmptyPane(
                                            text = i18n("connect.empty.pickChat"),
                                            icon = {
                                                OmmeshChatTabIcon(
                                                    tint = c.textFaint,
                                                    apexColor = c.success,
                                                    active = false,
                                                    size = 36.dp
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                            WorkspaceTab.MESH -> {
                                val hasMeshDetail = consoleKey != null || profileKey != null ||
                                    chInfoIdx != null || activeConv != null
                                if (hasMeshDetail) {
                                    Row(modifier = Modifier.fillMaxSize()) {
                                        Box(
                                            modifier = Modifier
                                                .width(360.dp)
                                                .fillMaxHeight()
                                        ) {
                                            tabSaveableStateHolder.SaveableStateProvider("$activeSlotId:root:MESH") {
                                                renderMeshRoot(null)
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .width(1.dp)
                                                .background(c.border)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                        ) {
                                            when {
                                                consoleKey != null -> renderNodeSubPage(consoleKey, false)
                                                profileKey != null -> renderProfileDetail(profileKey)
                                                chInfoIdx != null -> renderChannelInfoDetail(chInfoIdx)
                                                activeConv != null -> renderConversationDetail(activeConv)
                                            }
                                        }
                                    }
                                } else {
                                    tabSaveableStateHolder.SaveableStateProvider("$activeSlotId:root:MESH") {
                                        renderMeshRoot(null)
                                    }
                                }
                            }
                            WorkspaceTab.APPS -> Row(modifier = Modifier.fillMaxSize()) {
                                Box(
                                    modifier = Modifier
                                        .width(360.dp)
                                        .fillMaxHeight()
                                ) {
                                    tabSaveableStateHolder.SaveableStateProvider("$activeSlotId:root:APPS") {
                                        renderAppsRoot()
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .width(1.dp)
                                        .background(c.border)
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                ) {
                                    if (miniAppId != null) {
                                        renderMiniAppDetail(miniAppId)
                                    } else {
                                        WorkspaceEmptyPane(
                                            text = i18n("apps.title"),
                                            icon = {
                                                OmmeshIcon(
                                                    imageVector = OmmeshIcons.Apps,
                                                    tint = c.textFaint,
                                                    size = 36.dp
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                            WorkspaceTab.SETTINGS -> {
                                val hasOverlayDetail = consoleKey != null || profileKey != null ||
                                    chInfoIdx != null || activeConv != null
                                if (hasOverlayDetail) {
                                    Row(modifier = Modifier.fillMaxSize()) {
                                        Box(
                                            modifier = Modifier
                                                .width(360.dp)
                                                .fillMaxHeight()
                                        ) {
                                            tabSaveableStateHolder.SaveableStateProvider("$activeSlotId:root:SETTINGS") {
                                                renderSettingsRoot()
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .width(1.dp)
                                                .background(c.border)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                        ) {
                                            when {
                                                consoleKey != null -> renderNodeSubPage(consoleKey, false)
                                                profileKey != null -> renderProfileDetail(profileKey)
                                                chInfoIdx != null -> renderChannelInfoDetail(chInfoIdx)
                                                activeConv != null -> renderConversationDetail(activeConv)
                                            }
                                        }
                                    }
                                } else {
                                    tabSaveableStateHolder.SaveableStateProvider("$activeSlotId:root:SETTINGS") {
                                        renderSettingsRoot()
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }
        } else {
            // ---- PHONE (PORTRAIT + SIDEWAYS): Single stable content slot so rotating never unmounts screens ----
            val sidewaysEndInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.End)
            Layout(
                modifier = Modifier
                    .fillMaxSize()
                    .let { m -> if (isSideways) m.windowInsetsPadding(sidewaysEndInsets) else m },
                content = {
                    Column(modifier = Modifier.fillMaxSize()) {
                        renderTopBanners()
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            CompositionLocalProvider(LocalTopBannerPresent provides hasTopBanner) {
                                when {
                                    consoleKey != null -> renderNodeSubPage(consoleKey, showBottomTabs && !isSideways)
                                    isFullProfile && profileKey != null -> renderProfileDetail(profileKey)
                                    chInfoIdx != null -> renderChannelInfoDetail(chInfoIdx)
                                    miniAppId != null -> renderMiniAppDetail(miniAppId)
                                    activeConv != null -> renderConversationDetail(activeConv)
                                    else -> tabSaveableStateHolder.SaveableStateProvider("$activeSlotId:root:${tab.name}") {
                                        when (tab) {
                                            WorkspaceTab.CHATS -> renderChatsRoot()
                                            WorkspaceTab.MESH -> renderMeshRoot(profileKey)
                                            WorkspaceTab.APPS -> renderAppsRoot()
                                            WorkspaceTab.SETTINGS -> renderSettingsRoot()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Box {
                        if (showBottomTabs) {
                            if (isSideways) {
                                Row(modifier = Modifier.fillMaxHeight()) {
                                    WorkspaceNavRail(
                                        width = 58.dp,
                                        compact = true,
                                        selectedTab = tab,
                                        unreadCount = snapshot.totalUnread,
                                        hasUnreadReactions = hasUnreadReactions,
                                        appsBadgeCount = appsBadgeCount,
                                        surveyRunningAway = runningSurvey != null && tab != WorkspaceTab.MESH,
                                        offlineDot = snapshot.status != SessionStatus.READY,
                                        onSelectTab = ::selectTab,
                                        radioSlots = radioSlots,
                                        onSelectRadioSlot = onSelectRadioSlot,
                                        onStartAddRadio = onStartAddRadio
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .width(1.dp)
                                            .background(c.border)
                                    )
                                }
                            } else {
                                // Exact Ommesh `.tabbar` (workspace.css: --chrome bg, 1px --border top, 52px border-box total)
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    val (cornerBottomPad, cornerHorizPad) = rememberBottomCornerClearance()
                                    HorizontalDivider(color = c.border, thickness = 1.dp)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(c.chrome)
                                            .navigationBarsPadding()
                                            .padding(start = cornerHorizPad, end = cornerHorizPad, bottom = cornerBottomPad)
                                            .height(51.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TabBarItem(
                                            label = i18n(WorkspaceTab.CHATS.titleKey),
                                            selected = tab == WorkspaceTab.CHATS,
                                            badgeCount = snapshot.totalUnread,
                                            showReactionBadge = snapshot.totalUnread == 0 && hasUnreadReactions,
                                            showErrorDot = false,
                                            onClick = { selectTab(WorkspaceTab.CHATS) },
                                            modifier = Modifier.weight(1f)
                                        ) { tint, selected ->
                                            OmmeshChatTabIcon(
                                                tint = tint,
                                                apexColor = c.success,
                                                active = selected,
                                                size = 22.dp
                                            )
                                        }
                                        TabBarItem(
                                            label = i18n(WorkspaceTab.MESH.titleKey),
                                            selected = tab == WorkspaceTab.MESH,
                                            badgeCount = 0,
                                            showErrorDot = runningSurvey != null && tab != WorkspaceTab.MESH,
                                            pulsingDot = runningSurvey != null && tab != WorkspaceTab.MESH,
                                            onClick = { selectTab(WorkspaceTab.MESH) },
                                            modifier = Modifier.weight(1f)
                                        ) { tint, _ ->
                                            OmmeshIcon(OmmeshIcons.Nodes, tint = tint, size = 22.dp)
                                        }
                                        TabBarItem(
                                            label = i18n(WorkspaceTab.APPS.titleKey),
                                            selected = tab == WorkspaceTab.APPS,
                                            badgeCount = appsBadgeCount,
                                            showErrorDot = false,
                                            onClick = { selectTab(WorkspaceTab.APPS) },
                                            modifier = Modifier.weight(1f)
                                        ) { tint, _ ->
                                            OmmeshIcon(OmmeshIcons.Apps, tint = tint, size = 22.dp)
                                        }
                                        TabBarItem(
                                            label = i18n(WorkspaceTab.SETTINGS.titleKey),
                                            selected = tab == WorkspaceTab.SETTINGS,
                                            badgeCount = 0,
                                            showErrorDot = snapshot.status != SessionStatus.READY,
                                            onClick = { selectTab(WorkspaceTab.SETTINGS) },
                                            modifier = Modifier.weight(1f)
                                        ) { tint, _ ->
                                            OmmeshIcon(OmmeshIcons.Settings, tint = tint, size = 22.dp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            ) { measurables, constraints ->
                val w = constraints.maxWidth
                val h = constraints.maxHeight
                if (isSideways) {
                    val navPlaceable = measurables[1].measure(
                        Constraints(minWidth = 0, maxWidth = w, minHeight = h, maxHeight = h)
                    )
                    val contentW = (w - navPlaceable.width).coerceAtLeast(0)
                    val contentPlaceable = measurables[0].measure(Constraints.fixed(contentW, h))
                    layout(w, h) {
                        navPlaceable.placeRelative(0, 0)
                        contentPlaceable.placeRelative(navPlaceable.width, 0)
                    }
                } else {
                    val navPlaceable = measurables[1].measure(
                        Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = h)
                    )
                    val contentH = (h - navPlaceable.height).coerceAtLeast(0)
                    val contentPlaceable = measurables[0].measure(Constraints.fixed(w, contentH))
                    layout(w, h) {
                        contentPlaceable.placeRelative(0, 0)
                        navPlaceable.placeRelative(0, contentH)
                    }
                }
            }
        }
    }

    if (radioSwitcherOpen) {
        RadioSwitcherSheet(
            slots = radioSlots,
            onSelectSlot = onSelectRadioSlot,
            onDisconnectSlot = { slotId ->
                if (radioSlots.size <= 1) radioSwitcherOpen = false
                onDisconnectRadioSlot(slotId)
            },
            onAddRadio = onStartAddRadio,
            onDismiss = { radioSwitcherOpen = false }
        )
    }

    // Incoming Android ACTION_SEND text/coords target chat picker
    val shareReq = incomingShare
    if (shareReq != null) {
        ShareTargetSheet(
            sharedText = shareReq.second,
            snapshot = snapshot,
            onPickConversation = { convId ->
                val cur = DraftsStore.get(effectiveRadioKey, convId).trim()
                val next = if (cur.isEmpty()) shareReq.second else "$cur ${shareReq.second}"
                DraftsStore.set(effectiveRadioKey, convId, next)
                onConsumeIncomingShare()
                if (tab != WorkspaceTab.CHATS) {
                    savedTabStates[tab] = snapshotCurrentTabNav()
                }
                applyTabNav(TabNavState(activeConversation = convId))
                tab = WorkspaceTab.CHATS
                convReloadSeq += 1
            },
            onDismiss = onConsumeIncomingShare
        )
    }
}

@Composable
private fun OfflineReconnectBanner(
    linkState: LinkReconnectState,
    onTryNow: () -> Unit,
    permissionActionKey: String,
    onDisconnect: () -> Unit,
    switchLiveRadioName: String? = null,
    onSwitchLiveRadio: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val statusText = when {
        linkState.needsBluetoothPermission -> i18n("connect.error.blePermission")
        linkState.btOff -> i18n("connect.error.bluetoothOff")
        linkState.needsPairing -> linkState.lastError?.takeIf { it.isNotBlank() }?.let {
            i18n("connect.status.disconnectedWith", "error" to it)
        } ?: i18n("connect.pair.cardTitle")
        linkState.reconnecting -> if (linkState.attempt > 0) {
            i18n("connect.status.reconnectingAttempt", "attempt" to linkState.attempt)
        } else {
            i18n("connect.status.reconnecting")
        }
        else -> linkState.lastError?.takeIf { it.isNotBlank() }?.let {
            i18n("connect.status.disconnectedWith", "error" to it)
        } ?: i18n("connect.status.disconnected")
    }
    val retryEnabled = !linkState.reconnecting || linkState.btOff || linkState.nextRetryAtMs != null
    val retryLabel = if (linkState.needsBluetoothPermission) {
        i18n(permissionActionKey)
    } else if (!linkState.reconnecting && !linkState.btOff && !linkState.needsPairing) {
        i18n("connect.status.reconnect")
    } else {
        i18n("connect.status.tryNow")
    }

    val topBannerPresent = LocalTopBannerPresent.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.chrome)
            .let { m -> if (topBannerPresent) m else m.statusBarsPadding() }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when {
            linkState.reconnecting && !linkState.btOff -> OmmeshSpinner(size = 14.dp, color = c.accent)
            linkState.btOff -> OmmeshIcon(OmmeshIcons.Bluetooth, tint = c.warning, size = 15.dp)
            linkState.needsPairing || linkState.needsBluetoothPermission -> OmmeshIcon(OmmeshIcons.Lock, tint = c.warning, size = 15.dp)
            else -> OmmeshIcon(OmmeshIcons.Alert, tint = c.danger, size = 15.dp)
        }
        Text(
            text = statusText,
            color = c.text,
            fontSize = 12.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        OmmeshButton(
            onClick = onTryNow,
            size = OmmeshButtonSize.SM,
            enabled = retryEnabled
        ) {
            Text(
                text = retryLabel,
                color = c.text,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
        if (!switchLiveRadioName.isNullOrBlank() && onSwitchLiveRadio != null) {
            OmmeshButton(
                onClick = onSwitchLiveRadio,
                size = OmmeshButtonSize.SM
            ) {
                Text(
                    text = switchLiveRadioName,
                    color = c.accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        OmmeshButton(
            onClick = onDisconnect,
            variant = OmmeshButtonVariant.DANGER,
            size = OmmeshButtonSize.SM
        ) {
            Text(
                text = i18n("radio.connection.disconnect"),
                color = c.danger,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun WorkspaceNavRail(
    width: Dp,
    compact: Boolean,
    selectedTab: WorkspaceTab,
    unreadCount: Int,
    hasUnreadReactions: Boolean,
    appsBadgeCount: Int,
    surveyRunningAway: Boolean,
    offlineDot: Boolean,
    onSelectTab: (WorkspaceTab) -> Unit,
    radioSlots: List<RadioSlotSummary> = emptyList(),
    onSelectRadioSlot: (String) -> Unit = {},
    onStartAddRadio: () -> Unit = {}
) {
    val c = LocalOmmeshColors.current
    val iconSize = if (compact) 20.dp else 22.dp
    val railInsets = WindowInsets.navigationBars
        .union(WindowInsets.displayCutout)
        .union(WindowInsets.statusBars)
        .only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .background(c.chrome)
            .windowInsetsPadding(railInsets)
    ) {
    Column(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(
            4.dp,
            if (compact && radioSlots.size < 2) Alignment.CenterVertically else Alignment.Top
        )
    ) {
        if (radioSlots.size >= 2) {
            val avSize = if (compact) 34.dp else 40.dp
            val avShape = c.shape(if (compact) 10.dp else 12.dp)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
            ) {
                radioSlots.forEach { slot ->
                    val statusColor = when {
                        slot.online -> c.success
                        slot.reconnecting || slot.connecting -> c.warning
                        else -> c.danger
                    }
                    Box(modifier = Modifier.size(avSize)) {
                        Box(
                            modifier = Modifier
                                .size(avSize)
                                .then(
                                    if (slot.isActive) Modifier.border(2.dp, c.accent, avShape)
                                    else Modifier
                                )
                                .padding(if (slot.isActive) 2.dp else 0.dp)
                                .clip(avShape)
                                .background(avatarBgColor(slot.name))
                                .clickable { onSelectRadioSlot(slot.slotId) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = initials(slot.name),
                                color = avatarFgColor(slot.name),
                                fontSize = if (compact) 11.sp else 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(10.dp)
                                .clip(c.shape(999.dp))
                                .background(c.chrome)
                                .padding(1.5.dp)
                                .clip(c.shape(999.dp))
                                .background(statusColor)
                        )
                        if (!slot.isActive && slot.unread > 0) {
                            OmmeshBadge(
                                count = slot.unread,
                                compact = true,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 4.dp, y = (-4).dp)
                            )
                        }
                    }
                }
                if (radioSlots.size < RadioSessionManager.MAX_RADIOS) {
                    val addSize = if (compact) 30.dp else 34.dp
                    val addShape = c.shape(9.dp)
                    Box(
                        modifier = Modifier
                            .size(addSize)
                            .clip(addShape)
                            .border(1.dp, c.borderStrong, addShape)
                            .clickable(onClick = onStartAddRadio),
                        contentAlignment = Alignment.Center
                    ) {
                        OmmeshIcon(OmmeshIcons.Plus, tint = c.textMuted, size = 15.dp)
                    }
                }
            }
            HorizontalDivider(
                color = c.borderStrong,
                modifier = Modifier
                    .width(32.dp)
                    .padding(vertical = 4.dp)
            )
        }
        NavRailItem(
            label = i18n(WorkspaceTab.CHATS.titleKey),
            selected = selectedTab == WorkspaceTab.CHATS,
            compact = compact,
            badgeCount = unreadCount,
            showReactionBadge = unreadCount == 0 && hasUnreadReactions,
            showErrorDot = false,
            onClick = { onSelectTab(WorkspaceTab.CHATS) }
        ) { tint, selected ->
            OmmeshChatTabIcon(
                tint = tint,
                apexColor = c.success,
                active = selected,
                size = iconSize
            )
        }
        NavRailItem(
            label = i18n(WorkspaceTab.MESH.titleKey),
            selected = selectedTab == WorkspaceTab.MESH,
            compact = compact,
            badgeCount = 0,
            showErrorDot = surveyRunningAway,
            pulsingDot = surveyRunningAway,
            onClick = { onSelectTab(WorkspaceTab.MESH) }
        ) { tint, _ ->
            OmmeshIcon(OmmeshIcons.Nodes, tint = tint, size = iconSize)
        }
        NavRailItem(
            label = i18n(WorkspaceTab.APPS.titleKey),
            selected = selectedTab == WorkspaceTab.APPS,
            compact = compact,
            badgeCount = appsBadgeCount,
            showErrorDot = false,
            onClick = { onSelectTab(WorkspaceTab.APPS) }
        ) { tint, _ ->
            OmmeshIcon(OmmeshIcons.Apps, tint = tint, size = iconSize)
        }
        NavRailItem(
            label = i18n(WorkspaceTab.SETTINGS.titleKey),
            selected = selectedTab == WorkspaceTab.SETTINGS,
            compact = compact,
            badgeCount = 0,
            showErrorDot = offlineDot,
            onClick = { onSelectTab(WorkspaceTab.SETTINGS) }
        ) { tint, _ ->
            OmmeshIcon(OmmeshIcons.Settings, tint = tint, size = iconSize)
        }
    }
    }
}

@Composable
private fun NavRailItem(
    label: String,
    selected: Boolean,
    compact: Boolean,
    badgeCount: Int,
    showReactionBadge: Boolean = false,
    showErrorDot: Boolean,
    pulsingDot: Boolean = false,
    onClick: () -> Unit,
    icon: @Composable (tint: Color, selected: Boolean) -> Unit
) {
    val c = LocalOmmeshColors.current
    val tint = if (selected) c.accent else c.textMuted
    val itemShape = c.shape(8.dp)
    val dotAlpha = if (pulsingDot) {
        rememberInfiniteTransition(label = "railRecDot").animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "railRecDotAlpha"
        ).value
    } else 1f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(itemShape)
            .background(if (selected) c.selected else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = if (compact) 7.dp else 9.dp, horizontal = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                icon(tint, selected)
                if (badgeCount > 0) {
                    OmmeshBadge(
                        count = badgeCount,
                        compact = true,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 10.dp, y = (-4).dp)
                    )
                } else if (showReactionBadge) {
                    OmmeshReactionBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 8.dp, y = (-4).dp)
                    )
                } else if (showErrorDot) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 4.dp, y = (-2).dp)
                            .size(8.dp)
                            .alpha(dotAlpha)
                            .clip(c.shape(999.dp))
                            .background(c.danger)
                    )
                }
            }
            OmmeshChromeScale {
                Text(
                    text = label,
                    color = tint,
                    fontSize = if (compact) 10.sp else 11.sp,
                    lineHeight = if (compact) 12.sp else 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun WorkspaceEmptyPane(
    text: String,
    icon: @Composable () -> Unit
) {
    val c = LocalOmmeshColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            icon()
            Text(
                text = text,
                color = c.textMuted,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareTargetSheet(
    sharedText: String,
    snapshot: SessionSnapshot,
    onPickConversation: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val targets = remember(snapshot.channels, snapshot.contacts, lang) {
        buildList {
            snapshot.channels.forEach { ch ->
                val access = channelAccessOf(ch.index, ch.name)
                val fallback = OmmeshI18n.t("chats.conversation.channel", "index" to ch.index, lang = lang)
                add(Triple(ch.conversationId, ch.name.ifBlank { fallback }, Pair(0, access)))
            }
            snapshot.contacts.filter { it.type == 1 || it.type == 3 }.forEach { ct ->
                add(Triple(ct.conversationId, ct.name.ifBlank { ct.publicKey.take(10) }, Pair(ct.type, null)))
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.elevated,
        shape = c.sheetShape(),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 12.dp)
        ) {
            OmmeshSheetGrab()
            Text(
                text = i18n("chats.list.shareTo"),
                color = c.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            Text(
                text = sharedText,
                color = c.textMuted,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            HorizontalDivider(color = c.border, modifier = Modifier.padding(top = 6.dp))
            LazyColumn(
                modifier = Modifier.heightIn(max = 360.dp)
            ) {
                items(targets.size, key = { targets[it].first }) { idx ->
                    val (convId, label, meta) = targets[idx]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPickConversation(convId) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OmmeshAvatar(
                            name = label,
                            size = 36.dp,
                            nodeType = meta.first,
                            channel = meta.second
                        )
                        Text(
                            text = label,
                            color = c.text,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabBarItem(
    label: String,
    selected: Boolean,
    badgeCount: Int,
    showReactionBadge: Boolean = false,
    showErrorDot: Boolean,
    pulsingDot: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (tint: Color, selected: Boolean) -> Unit
) {
    val c = LocalOmmeshColors.current
    val tint = if (selected) c.accent else c.textMuted
    val dotAlpha = if (pulsingDot) {
        rememberInfiniteTransition(label = "tabRecDot").animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "tabRecDotAlpha"
        ).value
    } else 1f

    Box(
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                icon(tint, selected)
                if (badgeCount > 0) {
                    OmmeshBadge(
                        count = badgeCount,
                        compact = true,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 12.dp, y = (-4).dp)
                    )
                } else if (showReactionBadge) {
                    OmmeshReactionBadge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 10.dp, y = (-4).dp)
                    )
                } else if (showErrorDot) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 4.dp, y = (-2).dp)
                            .size(8.dp)
                            .alpha(dotAlpha)
                            .clip(c.shape(999.dp))
                            .background(c.danger)
                    )
                }
            }
            OmmeshChromeScale {
                Text(
                    text = label,
                    color = tint,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Computes extra `(bottom, horizontal)` safe clearance for physical rounded display corners.
 * On devices with a 3-button bar (`navBottom >= 24dp`), `navigationBarsPadding()` already clears
 * the curved glass corners. On gesture-nav devices with hidden guide bars (e.g. ColorOS/Realme
 * where both `navigationBars.bottom` and `RoundedCorner.radius` are reported as 0 despite large
 * curved OLED corners), keeps corner-edge labels clear of the bezel.
 */
@Composable
internal fun rememberBottomCornerClearance(): Pair<Dp, Dp> {
    val density = LocalDensity.current
    val view = LocalView.current
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    val navBottomDp = with(density) { navBottomPx.toDp() }
    if (navBottomDp >= 24.dp) return 0.dp to 0.dp
    val cornerRadiusPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val insets = view.rootWindowInsets
        val bl = insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0
        val br = insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0
        maxOf(bl, br)
    } else 0
    return if (cornerRadiusPx > 0) {
        val chordDp = ((cornerRadiusPx * 0.30f) / density.density).dp
        val extraBottom = (chordDp - navBottomDp).coerceAtLeast(8.dp)
        val extraHoriz = (chordDp * 0.85f).coerceIn(8.dp, 16.dp)
        extraBottom to extraHoriz
    } else {
        val extraBottom = (12.dp - navBottomDp).coerceAtLeast(0.dp)
        val extraHoriz = if (navBottomPx == 0) 10.dp else 4.dp
        extraBottom to extraHoriz
    }
}

/**
 * Returns how much of the workspace content pane above the bottom tab bar is covered by the soft keyboard.
 * On portrait phones the tab bar stays underneath the IME, so only the portion of the IME taller than the
 * tab bar overlaps the screen content. On sideways phones and tablets there is no bottom tab bar.
 */
@Composable
internal fun rememberWorkspaceImeOverlapDp(): Dp {
    val density = LocalDensity.current
    val hasBottomBar = workspaceHasBottomBar()
    val (cornerBottomPad, _) = rememberBottomCornerClearance()
    val navBarBottomDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    return if (hasBottomBar) {
        (imeBottomDp - (52.dp + navBarBottomDp + cornerBottomPad)).coerceAtLeast(0.dp)
    } else {
        imeBottomDp
    }
}

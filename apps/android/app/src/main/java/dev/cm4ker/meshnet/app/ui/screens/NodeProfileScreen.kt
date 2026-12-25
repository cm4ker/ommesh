package dev.cm4ker.meshnet.app.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.location.toLinkRadio
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.LoginRecord
import dev.cm4ker.meshnet.app.model.SelfInfo
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.isMcepFirmwareVersion
import dev.cm4ker.meshnet.app.routing.MeasuredLeg
import dev.cm4ker.meshnet.app.routing.RoutingEngine
import dev.cm4ker.meshnet.app.service.MessageNotifier
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.LosEnd
import dev.cm4ker.meshnet.app.ui.components.LosViewSheet
import dev.cm4ker.meshnet.app.ui.components.NodeReadingsSection
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAirMark
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshChatTabIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshChoiceRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshConfirmDialog
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshHeroName
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshInfoRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshPillTone
import dev.cm4ker.meshnet.app.ui.components.OmmeshQueuePill
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshScreenHead
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.OmmeshStatusPill
import dev.cm4ker.meshnet.app.ui.components.OmmeshTextInput
import dev.cm4ker.meshnet.app.ui.components.OmmeshToastBanner
import dev.cm4ker.meshnet.app.ui.components.RouteRow
import dev.cm4ker.meshnet.app.ui.components.bearingCompassRu
import dev.cm4ker.meshnet.app.ui.components.copyToClipboard
import dev.cm4ker.meshnet.app.ui.components.distanceKm
import dev.cm4ker.meshnet.app.ui.components.formatAgoPhrase
import dev.cm4ker.meshnet.app.ui.components.formatDistanceRu
import dev.cm4ker.meshnet.app.ui.components.formatFullDateRu
import dev.cm4ker.meshnet.app.ui.components.formatSpanRu
import dev.cm4ker.meshnet.app.ui.components.hasSavedNodePassword
import dev.cm4ker.meshnet.app.ui.components.hasValidPosition
import dev.cm4ker.meshnet.app.ui.components.nodeKindRu
import dev.cm4ker.meshnet.app.ui.components.openExternalMaps
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.components.writeSavedNodePassword
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private const val DRIFT_WORTH_FIXING_S = 30L

/**
 * A phone held sideways: shorter display side under 600dp (Android's tablet threshold) and landscape.
 * Modern tall 20:9 phones exceed 840dp in landscape yet stay sideways rather than switching to tablet wide mode
 * (matches `apps/web/src/lib/layout.ts`).
 */
internal fun isPhoneSideways(widthDp: Int, heightDp: Int, smallestScreenWidthDp: Int): Boolean =
    smallestScreenWidthDp < 600 && widthDp > heightDp && widthDp >= 560

/** Wide tablet or unfolded foldable layout (`>= 840dp` wide and not a phone held sideways). */
internal fun isWideWorkspace(widthDp: Int, heightDp: Int, smallestScreenWidthDp: Int): Boolean =
    !isPhoneSideways(widthDp, heightDp, smallestScreenWidthDp) && widthDp >= 840

/**
 * True when `WorkspaceScreen` hosts the portrait bottom tab bar (`WorkspaceTabBar`), which
 * already absorbs Android navigation-bar insets for screens mounted above it.
 */
@Composable
internal fun workspaceHasBottomBar(): Boolean {
    val cfg = LocalConfiguration.current
    val isSideways = isPhoneSideways(cfg.screenWidthDp, cfg.screenHeightDp, cfg.smallestScreenWidthDp)
    val isWide = isWideWorkspace(cfg.screenWidthDp, cfg.screenHeightDp, cfg.smallestScreenWidthDp)
    return !isWide && !isSideways
}

/** Exact port of `NodeClock` & `nodeClock` from `apps/web/src/lib/nodes.ts`. */
data class NodeClockState(
    val drift: Long,
    val atMs: Long,
    val from: String // "login" | "reply" | "reset"
)

fun computeNodeClock(login: LoginRecord?): NodeClockState? {
    if (login == null || !login.ok) return null
    val reading = login.clock
    if (reading != null) {
        return NodeClockState(
            drift = reading.drift,
            atMs = reading.atMs,
            from = if (reading.reset) "reset" else "reply"
        )
    }
    val serverTime = login.serverTime ?: return null
    val drift = (login.atMs / 1000.0).roundToLong() - serverTime
    return NodeClockState(drift = drift, atMs = login.atMs, from = "login")
}

/** Canonical Rust `heard_at` in ms (`meshcore_domain::tidy::contact_heard_at_ms`). */
fun computeHeardAtMs(contact: ContactRecord): Long? =
    contact.heardAtMs.takeIf { it > 0L }

private data class ProfileToastState(
    val text: String,
    val detail: String? = null,
    val isError: Boolean = false,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val seq: Long = System.nanoTime()
)

private enum class ManagedPage(
    val i18nKey: String,
    val icon: ImageVector,
    val adminOnly: Boolean
) {
    NEIGHBOURS("mesh.tab.neighbours", OmmeshIcons.Users, false),
    HISTORY("mesh.tab.history", OmmeshIcons.Chart, false),
    SETTINGS("mesh.tab.settings", OmmeshIcons.Sliders, true),
    ACCESS("mesh.tab.access", OmmeshIcons.Shield, true),
    CONSOLE("mesh.tab.console", OmmeshIcons.Terminal, true)
}

private fun managedPagesFor(type: Int): List<ManagedPage> = when (type) {
    2 -> listOf(ManagedPage.NEIGHBOURS, ManagedPage.SETTINGS, ManagedPage.ACCESS, ManagedPage.CONSOLE)
    3 -> listOf(ManagedPage.SETTINGS, ManagedPage.ACCESS, ManagedPage.CONSOLE)
    else -> listOf(ManagedPage.HISTORY, ManagedPage.SETTINGS, ManagedPage.ACCESS, ManagedPage.CONSOLE)
}

/**
 * 1-to-1 port of `apps/web/src/components/Profile.tsx` + `node/Clock.tsx` + `styles/profile.css`:
 * - Screen mode (`!sheetMode`): empty-title header with Back, `OmmeshQueuePill`, and Favourite Star;
 *   68dp centered hero with inline-copyable `OmmeshHeroName`.
 * - Sheet mode (`sheetMode`): `.hero.side` horizontal row with 44dp avatar, 17sp left-aligned
 *   `OmmeshHeroName`, lines, busy `OmmeshQueuePill`, and Star button on the right.
 * - Hero actions row (Написать / Войти|Админ|Вход выполнен / На карте / Ещё) with `signedMenu` sheet.
 * - Route group (`RouteRow` only — `Проверить отсюда до…` lives in `Ещё`).
 * - `NodeReadingsSection` (`Батарея и датчики` + `Статистика`, gated on `!isNode || managed || signedIn`).
 * - `Управление` group with `ClockRow` + Clock Sheet + locked/unlocked sub-page rows.
 * - `Подробности` group with 16-char copyable public key, 5-decimal coords, firmware, owner, MCRS, firmware level.
 * - Exact Web `Ещё` menu, dialogs, and toast host with Undo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeProfileScreen(
    contact: ContactRecord,
    selfInfo: SelfInfo?,
    snapshot: SessionSnapshot? = null,
    routingEngine: RoutingEngine? = null,
    login: LoginRecord? = null,
    online: Boolean = true,
    muted: Boolean,
    sheetMode: Boolean = false,
    mapBeside: Boolean = false,
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
    scrollModifier: Modifier = Modifier,
    onToggleMute: () -> Unit,
    onOpenChat: () -> Unit,
    onShowOnMap: (() -> Unit)? = null,
    onOpenRoute: (() -> Unit)? = null,
    onOpenSpan: (() -> Unit)? = null,
    onOpenNeighbours: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenAccess: (() -> Unit)? = null,
    onSendLogin: ((String) -> Unit)? = null,
    onRelearnReturnPath: ((String) -> Unit)? = null,
    onLogout: (() -> Unit)? = null,
    onSendTelemetryReq: (() -> Unit)? = null,
    onSendStatusReq: (() -> Unit)? = null,
    onRequestOwnerInfo: (() -> Unit)? = null,
    onRequestNodeMcrs: (() -> Unit)? = null,
    onResetNodeClock: (() -> Unit)? = null,
    onForgetNode: (() -> Unit)? = null,
    onRestartReadingLine: ((line: String, onCleared: (String?) -> Unit) -> Unit)? = null,
    onClearNodeReadings: ((onCleared: (String?) -> Unit) -> Unit)? = null,
    onRestoreNodeReadings: ((String) -> Unit)? = null,
    onSetFavourite: ((Boolean) -> Unit)? = null,
    onRenameContact: ((String) -> Unit)? = null,
    onShareContactOverRadio: (() -> Unit)? = null,
    onSendCli: ((String) -> Unit)? = null,
    onRunOwnCli: ((String) -> Unit)? = null,
    onStartMcspSync: ((String, String, Int) -> Unit)? = null,
    onOpenConsole: (() -> Unit)? = null,
    onResetPath: () -> Unit,
    onRemoveContact: () -> Unit,
    onBack: () -> Unit,
    onOpenHistory: (() -> Unit)? = null,
    onOpenSensorPush: (() -> Unit)? = null,
    onRequestSensorSeries: ((windowSecs: Int) -> Unit)? = null,
    onWatchSensor: ((thresholdsJson: String) -> Unit)? = null,
    onUnwatchSensor: (() -> Unit)? = null,
    onRestoreContact: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val hasBottomBar = workspaceHasBottomBar()
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }

    val key = contact.publicKey.lowercase()
    LaunchedEffect(key) {
        scrollState.scrollTo(0)
    }
    val displayName = contact.name.ifBlank { contact.publicKey.take(12) }
    val isNode = contact.type == 2 || contact.type == 3 || contact.type == 4
    val isConversation = contact.type == 1 || contact.type == 3
    val signedIn = login?.ok == true
    val admin = login?.isAdmin == true
    val isFav = (contact.flags and 1) != 0

    var savedPwdVersion by remember(key) { mutableLongStateOf(0L) }
    val hasSavedPwd = remember(key, savedPwdVersion) { hasSavedNodePassword(prefs, key) }
    val statusHistory = snapshot?.statusHistory?.get(key).orEmpty()
    val batteryHistory = snapshot?.batteryHistory?.get(key).orEmpty()
    val readingHistory = snapshot?.readingHistory?.get(key).orEmpty()
    val managed = login != null || (snapshot?.statusHistory?.containsKey(key) == true) || hasSavedPwd

    val placed = hasValidPosition(contact.lat, contact.lon)
    val selfHasPos = selfInfo != null && hasValidPosition(selfInfo.lat, selfInfo.lon)
    val whereLine = remember(placed, selfHasPos, selfInfo?.lat, selfInfo?.lon, contact.lat, contact.lon, lang) {
        when {
            placed && selfHasPos -> {
                val dist = formatDistanceRu(distanceKm(selfInfo!!.lat, selfInfo.lon, contact.lat, contact.lon))
                val dir = bearingCompassRu(selfInfo.lat, selfInfo.lon, contact.lat, contact.lon)
                OmmeshI18n.t("mesh.profile.whereOfYou", "distance" to dist, "direction" to dir, lang = lang)
            }
            placed -> ""
            else -> OmmeshI18n.t("mesh.profile.noPosition", lang = lang)
        }
    }
    val heardMs = remember(contact.lastAdvert, contact.lastMod, contact.lastHeardAt) { computeHeardAtMs(contact) }
    val isSpooler = dev.cm4ker.meshnet.app.model.SpoolerParsers.isNodeSpooler(snapshot, contact)
    val canCatchup = isSpooler && snapshot?.mcrs?.hasFeature(dev.cm4ker.meshnet.app.model.McepFeatures.SPOOLER_CLIENT, 1) == true && onRunOwnCli != null
    val kindLine = OmmeshI18n.t(
        "mesh.profile.kindHeard",
        "kind" to dev.cm4ker.meshnet.app.ui.components.nodeRoleLabel(snapshot, contact, lang),
        "time" to formatAgoPhrase(heardMs),
        lang = lang
    )

    val nodeStats = snapshot?.nodeStats?.get(key)
    val nodeStatsRaw = snapshot?.nodeStatsRaw?.get(key)
    val telemetry = snapshot?.telemetry?.get(key)
    val ownerInfo = snapshot?.ownerInfo?.get(key)
    val nodeMcrs = snapshot?.nodeMcrs?.get(key)
    val remoteActive = snapshot?.remoteActive
    val deviceFwCode = snapshot?.deviceInfo?.firmwareVerCode ?: 0
    val removedRecord = snapshot?.removedContacts?.get(key)
    val onRadio = snapshot == null || snapshot.contacts.any { it.publicKey.equals(key, ignoreCase = true) }
    val notOnRadio = removedRecord != null || !onRadio
    val sensorWatch = snapshot?.sensorWatches?.get(key)

    var confirmRemove by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var confirmReboot by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var signedMenuOpen by remember { mutableStateOf(false) }
    var signInOpen by remember { mutableStateOf(false) }
    var inlineHistoryOpen by remember(key) { mutableStateOf(false) }
    var inlineSensorPushOpen by remember(key) { mutableStateOf(false) }
    var customLosPair by remember { mutableStateOf<Triple<LosEnd, LosEnd, MeasuredLeg?>?>(null) }
    var toastState by remember { mutableStateOf<ProfileToastState?>(null) }

    fun showToast(
        text: String,
        detail: String? = null,
        isError: Boolean = false,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        toastState = ProfileToastState(
            text = text,
            detail = detail,
            isError = isError,
            actionLabel = actionLabel,
            onAction = onAction
        )
    }

    LaunchedEffect(toastState?.seq) {
        val current = toastState ?: return@LaunchedEffect
        val ms = if (current.actionLabel != null) 8_000L else if (current.isError) 5_000L else 2_800L
        delay(ms)
        if (toastState?.seq == current.seq) {
            toastState = null
        }
    }

    if (inlineHistoryOpen && snapshot != null) {
        BackHandler { inlineHistoryOpen = false }
        NodeHistoryScreen(
            contact = contact,
            snapshot = snapshot,
            onRequestSensorSeries = { secs -> onRequestSensorSeries?.invoke(secs) },
            onBack = { inlineHistoryOpen = false }
        )
        return
    }

    if (inlineSensorPushOpen && snapshot != null) {
        BackHandler { inlineSensorPushOpen = false }
        NodeSensorPushScreen(
            contact = contact,
            snapshot = snapshot,
            onWatchSensor = { json -> onWatchSensor?.invoke(json) },
            onUnwatchSensor = { onUnwatchSensor?.invoke() },
            onRequestTelemetry = onSendTelemetryReq,
            onOpenConsole = onOpenConsole,
            onBack = { inlineSensorPushOpen = false }
        )
        return
    }

    fun openMaps() = openExternalMaps(context, contact.lat, contact.lon, displayName)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!sheetMode) {
                OmmeshScreenHead(
                    title = "",
                    onBack = onBack,
                    actions = {
                        if (isNode) {
                            OmmeshQueuePill(
                                remoteActive = remoteActive,
                                nodeKey = key,
                                contacts = snapshot?.contacts.orEmpty()
                            )
                        }
                        OmmeshIconButton(
                            onClick = { onSetFavourite?.invoke(!isFav) },
                            enabled = onSetFavourite != null && online
                        ) {
                            OmmeshIcon(
                                if (isFav) OmmeshIcons.StarFilled else OmmeshIcons.Star,
                                tint = if (isFav) c.warning else c.textMuted,
                                size = 19.dp
                            )
                        }
                    }
                )
            }

            Column(
                modifier = scrollModifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .let { m -> if (!hasBottomBar) m.navigationBarsPadding() else m }
                    .padding(bottom = if (sheetMode) 24.dp else 28.dp)
            ) {
                // ---- Hero ----
                if (sheetMode) {
                    // Exact `.hero.side` (Profile.tsx:359-383 & profile.css:70-107)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 8.dp, top = 4.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OmmeshAvatar(name = displayName, size = 44.dp, nodeType = contact.type, spooler = isSpooler)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            OmmeshHeroName(
                                name = displayName,
                                centered = false,
                                onCopy = { copied ->
                                    copyToClipboard(context, "name", copied)
                                    showToast(OmmeshI18n.t("common.copied"), detail = copied)
                                }
                            )
                            Text(
                                text = kindLine,
                                color = c.textMuted,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                            if (whereLine.isNotEmpty()) {
                                Text(
                                    text = whereLine,
                                    color = c.textMuted,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                            }
                            if (isNode && remoteActive != null) {
                                OmmeshQueuePill(
                                    remoteActive = remoteActive,
                                    nodeKey = key,
                                    contacts = snapshot?.contacts.orEmpty(),
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                        }
                        OmmeshIconButton(
                            onClick = { onSetFavourite?.invoke(!isFav) },
                            enabled = onSetFavourite != null && online
                        ) {
                            OmmeshIcon(
                                if (isFav) OmmeshIcons.StarFilled else OmmeshIcons.Star,
                                tint = if (isFav) c.warning else c.textMuted,
                                size = 19.dp
                            )
                        }
                    }
                } else {
                    // Centered 68dp Hero (Profile.tsx & profile.css:3-17)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OmmeshAvatar(name = displayName, size = 68.dp, nodeType = contact.type, spooler = isSpooler)
                        Spacer(modifier = Modifier.height(4.dp))
                        OmmeshHeroName(
                            name = displayName,
                            centered = true,
                            onCopy = { copied ->
                                copyToClipboard(context, "name", copied)
                                showToast(OmmeshI18n.t("common.copied"), detail = copied)
                            }
                        )
                        Text(
                            text = kindLine,
                            color = c.textMuted,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center
                        )
                        if (whereLine.isNotEmpty()) {
                            Text(
                                text = whereLine,
                                color = c.textMuted,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // ---- Hero Actions (`.hero-actions`: flex-wrap + min-width: max-content) ----
                HeroActionsLayout(
                    spacing = 8.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 12.dp)
                ) {
                    if (isConversation) {
                        HeroActionTile(
                            label = i18n("mesh.message"),
                            primary = true,
                            onClick = onOpenChat,
                            iconContent = { tint ->
                                OmmeshChatTabIcon(tint = tint, apexColor = tint, active = false, size = 18.dp)
                            }
                        )
                    }
                    if (canCatchup) {
                        HeroActionTile(
                            icon = OmmeshIcons.Spooler,
                            label = i18n("mesh.profile.catchup"),
                            primary = true,
                            enabled = online,
                            onClick = {
                                if (snapshot?.mcrs?.supportsSpoolerDirect == true && onStartMcspSync != null) {
                                    onStartMcspSync(contact.publicKey, "auto", 0)
                                } else {
                                    onRunOwnCli?.invoke("catchup ${contact.publicKey.take(12)}")
                                    onRunOwnCli?.invoke("catchup status")
                                }
                                showToast(OmmeshI18n.t("mesh.profile.catchupStarted", "name" to displayName, lang = lang))
                            }
                        )
                    }
                    if (isNode && onSendLogin != null) {
                        if (signedIn) {
                            HeroActionTile(
                                icon = OmmeshIcons.Check,
                                label = if (admin) i18n("mesh.profile.admin") else i18n("mesh.profile.signedIn"),
                                primary = false,
                                enabled = true,
                                onClick = { signedMenuOpen = true }
                            )
                        } else {
                            HeroActionTile(
                                icon = OmmeshIcons.Lock,
                                label = i18n("mesh.profile.signIn"),
                                primary = !isConversation && !canCatchup,
                                enabled = online,
                                onClick = { signInOpen = true }
                            )
                        }
                    }
                    if (!mapBeside) {
                        HeroActionTile(
                            icon = OmmeshIcons.Map,
                            label = i18n("mesh.profile.onMap"),
                            primary = false,
                            enabled = placed,
                            onClick = { if (onShowOnMap != null) onShowOnMap() else openMaps() }
                        )
                    }
                    HeroActionTile(
                        icon = OmmeshIcons.More,
                        label = i18n("common.more"),
                        primary = false,
                        onClick = { moreMenuOpen = true }
                    )
                }

                // ---- NotOnRadio banner (`contacts.notOnRadio.*`) ----
                if (notOnRadio) {
                    Spacer(modifier = Modifier.height(14.dp))
                    val whyText = when {
                        removedRecord?.by == "radio" -> i18n("contacts.notOnRadio.radioDropped", "name" to displayName)
                        removedRecord != null && removedRecord.atMs > 0L -> {
                            val ageMs = System.currentTimeMillis() - removedRecord.atMs
                            if (ageMs < 7L * 86_400_000L) {
                                i18n("contacts.notOnRadio.takenOffAgo", "name" to displayName, "time" to formatAgoPhrase(removedRecord.atMs))
                            } else {
                                i18n("contacts.notOnRadio.takenOffOn", "name" to displayName, "date" to formatFullDateRu(removedRecord.atMs / 1000L))
                            }
                        }
                        else -> i18n("contacts.notOnRadio.notKept", "name" to displayName)
                    }
                    OmmeshGroup(
                        note = if (isConversation) i18n("contacts.notOnRadio.cannotReach", "name" to displayName) else null
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 15.dp)
                                Text(
                                    text = i18n("contacts.notOnRadio.title"),
                                    color = c.text,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Text(
                                text = whyText,
                                color = c.textMuted,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp
                            )
                        }
                        if (onRestoreContact != null) {
                            OmmeshRowDivider()
                            OmmeshActionRow(
                                label = if (removedRecord != null) i18n("contacts.notOnRadio.putBack") else i18n("contacts.notOnRadio.add"),
                                disabled = !online,
                                onClick = {
                                    onRestoreContact()
                                    showToast(OmmeshI18n.t("contacts.notOnRadio.added", "name" to displayName, lang = lang))
                                }
                            )
                        }
                    }
                }

                // ---- Route Group (RouteRow ONLY, exact Profile.tsx:231-233) ----
                if (!notOnRadio && routingEngine != null && snapshot != null && onOpenRoute != null) {
                    Spacer(modifier = Modifier.height(16.dp))
                    OmmeshGroup {
                        RouteRow(
                            contact = contact,
                            snapshot = snapshot,
                            routingEngine = routingEngine,
                            onOpenRoute = onOpenRoute,
                            onOpenLos = { a, b, measured ->
                                customLosPair = Triple(a, b, measured)
                            },
                            onToast = { showToast(it) }
                        )
                    }
                }

                // ---- Chat Notices & Background (Person & Room only, exact ChatNotices.tsx) ----
                if (isConversation) {
                    Spacer(modifier = Modifier.height(16.dp))
                    ChatNoticesGroup(
                        convId = contact.conversationId,
                        displayName = displayName,
                        kind = if (contact.type == 3) "room" else "direct",
                        radioKey = snapshot?.selfInfo?.publicKey,
                        mutedFallback = muted,
                        onSyncLegacyMute = { nextMuted ->
                            if (nextMuted != muted) onToggleMute()
                        }
                    )
                }

                // ---- NodeReadings (hidden on unmanaged signed-out nodes, exact Profile.tsx:237) ----
                if (!isNode || managed || signedIn) {
                    Spacer(modifier = Modifier.height(16.dp))
                    val historyOpener: (() -> Unit)? = if (onOpenHistory != null) {
                        onOpenHistory
                    } else if (snapshot != null && onRequestSensorSeries != null) {
                        { inlineHistoryOpen = true }
                    } else null
                    val pushOpener: (() -> Unit)? = if (onOpenSensorPush != null) {
                        onOpenSensorPush
                    } else if (snapshot != null && (onWatchSensor != null || onUnwatchSensor != null)) {
                        { inlineSensorPushOpen = true }
                    } else null
                    NodeReadingsSection(
                        contact = contact,
                        online = online && !notOnRadio,
                        selfInfo = selfInfo,
                        nodeStats = nodeStats,
                        nodeStatsRaw = nodeStatsRaw,
                        telemetry = telemetry,
                        statusHistory = statusHistory,
                        batteryHistory = batteryHistory,
                        readingHistory = readingHistory,
                        remoteActive = remoteActive,
                        onSheet = false,
                        onRequestTelemetry = { onSendTelemetryReq?.invoke() },
                        onRequestStatus = { onSendStatusReq?.invoke() },
                        onRestartLine = { line, toastText ->
                            onRestartReadingLine?.invoke(line) { backupJson ->
                                if (backupJson != null) {
                                    showToast(
                                        text = toastText,
                                        actionLabel = OmmeshI18n.t("common.undo"),
                                        onAction = {
                                            toastState = null
                                            onRestoreNodeReadings?.invoke(backupJson)
                                        }
                                    )
                                }
                            }
                        },
                        onShowOnMap = onShowOnMap,
                        signedIn = signedIn,
                        admin = admin,
                        deviceFwCode = deviceFwCode,
                        sensorWatch = sensorWatch,
                        onOpenHistory = historyOpener,
                        onOpenSensorPush = pushOpener,
                        onWatchSensor = onWatchSensor,
                        onUnwatchSensor = onUnwatchSensor,
                        onOpenConsole = onOpenConsole,
                        onShowErrorToast = { text, detail, actionLabel, onAction ->
                            showToast(text = text, detail = detail, isError = true, actionLabel = actionLabel, onAction = onAction)
                        }
                    )
                }

                // ---- Repeater · Spooler archive summary card ----
                if (contact.type == 2) {
                    Spacer(modifier = Modifier.height(16.dp))
                    SpoolerArchiveCard(
                        snapshot = snapshot,
                        contact = contact,
                        online = online && !notOnRadio,
                        signedIn = signedIn,
                        onSendCli = onSendCli,
                        onRunOwnCli = onRunOwnCli,
                        onStartMcspSync = onStartMcspSync,
                        onToast = { showToast(it) }
                    )
                }

                // ---- Manage Group (exact Profile.tsx:239-256 + Clock.tsx) ----
                if (isNode) {
                    Spacer(modifier = Modifier.height(16.dp))
                    val manageNote = when {
                        !signedIn -> i18n("mesh.profile.signInToSee")
                        !admin -> i18n("mesh.profile.needAdmin")
                        else -> null
                    }
                    val clockState = remember(login) { computeNodeClock(login) }
                    val pages = remember(contact.type) { managedPagesFor(contact.type) }

                    OmmeshGroup(title = i18n("mesh.profile.manage"), note = manageNote) {
                        var needDivider = false
                        if (clockState != null) {
                            NodeClockRow(
                                contact = contact,
                                clock = clockState,
                                admin = admin,
                                online = online && !notOnRadio,
                                snapshot = snapshot,
                                remoteActive = remoteActive,
                                onSendCli = onSendCli,
                                onResetClock = {
                                    if (onResetNodeClock != null) {
                                        onResetNodeClock()
                                    } else {
                                        onSendCli?.invoke("clkreboot")
                                    }
                                    showToast(
                                        text = OmmeshI18n.t("node.status.clockReset", "name" to displayName, lang = lang),
                                        detail = OmmeshI18n.t("node.status.clockResetDetail", lang = lang)
                                    )
                                },
                                onShowToast = { text, isErr -> showToast(text = text, isError = isErr) }
                            )
                            needDivider = true
                        }
                        for (page in pages) {
                            if (needDivider) OmmeshRowDivider()
                            needDivider = true
                            val locked = !signedIn || (page.adminOnly && !admin)
                            val pageClick: () -> Unit = when (page) {
                                ManagedPage.NEIGHBOURS -> ({ onOpenNeighbours?.invoke() })
                                ManagedPage.HISTORY -> ({
                                    if (onOpenHistory != null) onOpenHistory()
                                    else if (snapshot != null) inlineHistoryOpen = true
                                })
                                ManagedPage.SETTINGS -> ({ onOpenSettings?.invoke() })
                                ManagedPage.ACCESS -> ({ onOpenAccess?.invoke() })
                                ManagedPage.CONSOLE -> ({ onOpenConsole?.invoke() })
                            }
                            OmmeshLinkRow(
                                icon = page.icon,
                                label = i18n(page.i18nKey),
                                disabled = locked,
                                showChevron = !locked,
                                trailing = if (locked) {
                                    { OmmeshIcon(OmmeshIcons.Lock, tint = c.textFaint, size = 14.dp) }
                                } else null,
                                onClick = pageClick
                            )
                        }
                    }
                }

                // ---- Details Group (exact Profile.tsx:258-281) ----
                Spacer(modifier = Modifier.height(16.dp))
                OmmeshGroup(title = i18n("mesh.profile.details")) {
                    OmmeshLinkRow(
                        label = i18n("mesh.profile.publicKey"),
                        showChevron = false,
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${key.take(16)}…",
                                    color = c.textMuted,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1
                                )
                                OmmeshIcon(OmmeshIcons.Copy, tint = c.textFaint, size = 14.dp)
                            }
                        },
                        onClick = {
                            copyToClipboard(context, "pubkey", key)
                            showToast(OmmeshI18n.t("common.copied"))
                        }
                    )
                    if (placed) {
                        OmmeshRowDivider()
                        OmmeshInfoRow(
                            label = i18n("mesh.profile.position"),
                            value = String.format(Locale.US, "%.5f, %.5f", contact.lat, contact.lon),
                            mono = true
                        )
                    }
                    if (ownerInfo != null) {
                        OmmeshRowDivider()
                        OmmeshInfoRow(
                            label = i18n("mesh.profile.firmware"),
                            value = ownerInfo.firmware,
                            mono = true
                        )
                        OmmeshRowDivider()
                        OmmeshInfoRow(
                            label = i18n("mesh.profile.owner"),
                            value = ownerInfo.owner.ifBlank { i18n("mesh.profile.notSet") },
                            maxLines = 6
                        )
                    }
                    if (nodeMcrs != null) {
                        val product = nodeMcrs.productVersion.ifBlank { "ommesh-fw" }
                        val mcrsStr = if (nodeMcrs.version >= 4) {
                            if (nodeMcrs.counter > 0L) {
                                i18n(
                                    "radio.advanced.mcepBuild",
                                    "product" to product,
                                    "counter" to nodeMcrs.counter,
                                    "version" to nodeMcrs.version,
                                    "features" to nodeMcrs.features.size
                                )
                            } else {
                                i18n(
                                    "radio.advanced.mcepLocal",
                                    "product" to product,
                                    "version" to nodeMcrs.version,
                                    "features" to nodeMcrs.features.size
                                )
                            }
                        } else if (nodeMcrs.counter > 0L) {
                            i18n(
                                "radio.advanced.mcrsBuild",
                                "product" to product,
                                "counter" to nodeMcrs.counter,
                                "version" to nodeMcrs.version
                            )
                        } else {
                            i18n(
                                "radio.advanced.mcrsLocal",
                                "product" to product,
                                "version" to nodeMcrs.version
                            )
                        }
                        OmmeshRowDivider()
                        OmmeshInfoRow(
                            label = i18n("mesh.profile.mcrs"),
                            value = mcrsStr
                        )
                    }
                    if (login?.firmwareLevel != null) {
                        OmmeshRowDivider()
                        OmmeshInfoRow(
                            label = i18n("mesh.profile.firmwareLevel"),
                            value = login.firmwareLevel.toString()
                        )
                    }
                }
            }
        }

        // Floating toast host matching Web ToastHost
        OmmeshToastBanner(
            text = toastState?.text,
            detail = toastState?.detail,
            isError = toastState?.isError == true,
            actionLabel = toastState?.actionLabel,
            onAction = toastState?.onAction,
            onDismiss = { toastState = null },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .let { m -> if (!hasBottomBar) m.navigationBarsPadding() else m }
                .padding(horizontal = 16.dp, vertical = 14.dp)
        )
    }

    // ---- Signed-in Role Menu (`signedMenu`, exact Profile.tsx:163-170) ----
    if (signedMenuOpen) {
        val roleTitle = if (login?.role == null) {
            i18n("mesh.profile.signedInTitle", "name" to displayName)
        } else {
            i18n("mesh.profile.signedInAsTitle", "name" to displayName, "role" to aclRoleNameRu(login.role).lowercase())
        }
        ModalBottomSheet(
            onDismissRequest = { signedMenuOpen = false },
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
                    .padding(bottom = 20.dp)
            ) {
                OmmeshSheetGrab()
                Text(
                    text = roleTitle,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Lock,
                        label = if (admin) i18n("mesh.profile.signInAgain") else i18n("mesh.profile.signInAdmin"),
                        showChevron = false,
                        disabled = !online,
                        trailing = { OmmeshAirMark() },
                        onClick = {
                            signedMenuOpen = false
                            signInOpen = true
                        }
                    )
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Close,
                        label = i18n("mesh.profile.signOut"),
                        showChevron = false,
                        disabled = !online || onLogout == null,
                        trailing = { OmmeshAirMark() },
                        onClick = {
                            signedMenuOpen = false
                            onLogout?.invoke()
                            showToast(OmmeshI18n.t("mesh.profile.signedOut"))
                        }
                    )
                }
            }
        }
    }

    // ---- More Menu (exact order from Profile.tsx:124-160) ----
    if (moreMenuOpen) {
        val anyHistoryLine = batteryHistory.size > 1 ||
            statusHistory.size > 1 ||
            readingHistory.values.any { it.size > 1 }
        val showMcrsAsk = signedIn &&
            (contact.type == 2 || contact.type == 3) &&
            (ownerInfo == null || isMcepFirmwareVersion(ownerInfo.firmware)) &&
            onRequestNodeMcrs != null

        ModalBottomSheet(
            onDismissRequest = { moreMenuOpen = false },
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
                Text(
                    text = displayName,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )

                OmmeshGroup(onSheet = true) {
                    // 1. Rename
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Edit,
                        label = i18n("common.rename"),
                        showChevron = false,
                        disabled = !online || onRenameContact == null,
                        onClick = {
                            moreMenuOpen = false
                            renameOpen = true
                        }
                    )

                    // 2. Share on air
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Air,
                        label = i18n("mesh.profile.shareOnAir"),
                        showChevron = false,
                        disabled = !online || onShareContactOverRadio == null,
                        trailing = { OmmeshAirMark() },
                        onClick = {
                            moreMenuOpen = false
                            onShareContactOverRadio?.invoke()
                            showToast(OmmeshI18n.t("mesh.profile.shared", "name" to displayName))
                        }
                    )

                    // 3. Copy public key
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Copy,
                        label = i18n("mesh.profile.copyKey"),
                        showChevron = false,
                        onClick = {
                            moreMenuOpen = false
                            copyToClipboard(context, "pubkey", key)
                            showToast(OmmeshI18n.t("common.copied"))
                        }
                    )

                    // 4. Person's radio console (MeshCore v14+)
                    if (contact.type == 1 && deviceFwCode >= 14 && onOpenConsole != null) {
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Terminal,
                            label = i18n("mesh.profile.console"),
                            showChevron = false,
                            onClick = {
                                moreMenuOpen = false
                                onOpenConsole()
                            }
                        )
                    }

                    // 5. Span check (Repeater)
                    if (contact.type == 2 && onOpenSpan != null) {
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Nodes,
                            label = i18n("tools.route.checkFrom"),
                            hint = i18n("tools.route.checkFromHint"),
                            showChevron = false,
                            disabled = !online,
                            onClick = {
                                moreMenuOpen = false
                                onOpenSpan()
                            }
                        )
                    }

                    // 6. Ask meshcore-rs info
                    if (showMcrsAsk) {
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Air,
                            label = if (nodeMcrs != null) i18n("mesh.profile.askMcrsAgain") else i18n("mesh.profile.askMcrs"),
                            showChevron = false,
                            disabled = !online,
                            trailing = { OmmeshAirMark() },
                            onClick = {
                                moreMenuOpen = false
                                onRequestNodeMcrs?.invoke()
                            }
                        )
                    }

                    // 7. Admin air actions
                    if (admin && onSendCli != null) {
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Air,
                            label = i18n("mesh.profile.advertMesh"),
                            showChevron = false,
                            disabled = !online,
                            trailing = { OmmeshAirMark() },
                            onClick = {
                                moreMenuOpen = false
                                onSendCli("advert")
                                showToast(OmmeshI18n.t("mesh.profile.advertised", "name" to displayName))
                            }
                        )
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Air,
                            label = i18n("mesh.profile.advertNear"),
                            showChevron = false,
                            disabled = !online,
                            trailing = { OmmeshAirMark() },
                            onClick = {
                                moreMenuOpen = false
                                onSendCli("advert.zerohop")
                                showToast(OmmeshI18n.t("mesh.profile.advertisedNearby", "name" to displayName))
                            }
                        )
                        if (contact.type != 4) {
                            OmmeshRowDivider()
                            OmmeshLinkRow(
                                icon = OmmeshIcons.Air,
                                label = i18n("mesh.profile.clearStats"),
                                showChevron = false,
                                disabled = !online,
                                trailing = { OmmeshAirMark() },
                                onClick = {
                                    moreMenuOpen = false
                                    onSendCli("clear stats")
                                    showToast(OmmeshI18n.t("mesh.profile.statsCleared"))
                                }
                            )
                        }
                        if (contact.type == 2 && onRequestOwnerInfo != null) {
                            OmmeshRowDivider()
                            OmmeshLinkRow(
                                icon = OmmeshIcons.Air,
                                label = if (ownerInfo != null) i18n("mesh.profile.askOwnerAgain") else i18n("mesh.profile.askOwner"),
                                showChevron = false,
                                disabled = !online,
                                trailing = { OmmeshAirMark() },
                                onClick = {
                                    moreMenuOpen = false
                                    onRequestOwnerInfo()
                                }
                            )
                        }
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Power,
                            label = i18n("mesh.profile.rebootName", "name" to displayName),
                            danger = true,
                            showChevron = false,
                            disabled = !online,
                            onClick = {
                                moreMenuOpen = false
                                confirmReboot = true
                            }
                        )
                    }

                    // 8. Clear all local readings
                    if (anyHistoryLine && onClearNodeReadings != null) {
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Chart,
                            label = i18n("mesh.profile.clearReadings"),
                            hint = i18n("mesh.profile.clearReadingsHint"),
                            showChevron = false,
                            onClick = {
                                moreMenuOpen = false
                                onClearNodeReadings { backupJson ->
                                    if (backupJson != null) {
                                        showToast(
                                            text = OmmeshI18n.t("mesh.profile.readingsCleared"),
                                            actionLabel = OmmeshI18n.t("common.undo"),
                                            onAction = {
                                                toastState = null
                                                onRestoreNodeReadings?.invoke(backupJson)
                                            }
                                        )
                                    }
                                }
                            }
                        )
                    }

                    // 9. Forget this node
                    if (isNode && managed && onForgetNode != null) {
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Close,
                            label = i18n("mesh.profile.forgetNode"),
                            danger = true,
                            showChevron = false,
                            onClick = {
                                moreMenuOpen = false
                                confirmForget = true
                            }
                        )
                    }

                    // 10. Remove contact
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Trash,
                        label = i18n("mesh.profile.removeContact"),
                        danger = true,
                        showChevron = false,
                        disabled = !online && !notOnRadio,
                        onClick = {
                            moreMenuOpen = false
                            confirmRemove = true
                        }
                    )
                }
            }
        }
    }

    val activeCustomLos = customLosPair
    if (activeCustomLos != null && selfInfo != null) {
        LosViewSheet(
            from = activeCustomLos.first,
            to = activeCustomLos.second,
            radio = selfInfo.toLinkRadio(),
            heard = activeCustomLos.third,
            onDismiss = { customLosPair = null }
        )
    }

    // ---- Rename Prompt (exact Profile.tsx:284-295) ----
    if (renameOpen && onRenameContact != null) {
        var nextName by remember(contact.publicKey, contact.name) { mutableStateOf(contact.name) }
        OmmeshConfirmDialog(
            title = i18n("common.rename"),
            body = i18n("mesh.profile.renameLabel"),
            confirmLabel = i18n("common.save"),
            confirmVariant = OmmeshButtonVariant.PRIMARY,
            confirmEnabled = nextName.trim().isNotEmpty(),
            onConfirm = {
                val trimmed = nextName.trim()
                if (trimmed.isNotEmpty() && trimmed != contact.name) {
                    onRenameContact(trimmed)
                }
                renameOpen = false
            },
            onDismiss = { renameOpen = false },
            bodyContent = {
                OmmeshTextInput(
                    value = nextName,
                    onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= 31) nextName = it },
                    placeholder = i18n("mesh.settings.name"),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        )
    }

    // ---- Sign In Sheet ----
    if (signInOpen && onSendLogin != null) {
        NodeSignInSheet(
            contact = contact,
            login = login,
            online = online,
            remoteActive = remoteActive,
            onSendLogin = onSendLogin,
            onRelearnReturnPath = onRelearnReturnPath,
            onSignedIn = {
                savedPwdVersion++
                signInOpen = false
                showToast(OmmeshI18n.t("mesh.profile.signedInTo", "name" to displayName))
            },
            onDismiss = { signInOpen = false }
        )
    }

    // ---- Confirm Reboot ----
    if (confirmReboot) {
        OmmeshConfirmDialog(
            title = i18n("mesh.profile.rebootTitle", "name" to displayName),
            body = i18n("mesh.profile.rebootBody"),
            confirmLabel = i18n("mesh.profile.reboot"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                confirmReboot = false
                onSendCli?.invoke("reboot")
                showToast(OmmeshI18n.t("mesh.profile.rebootSent", "name" to displayName))
            },
            onDismiss = { confirmReboot = false }
        )
    }

    // ---- Confirm Forget Node ----
    if (confirmForget) {
        val bodyText = if (hasSavedPwd) {
            i18n("mesh.profile.forgetBodyPassword")
        } else {
            i18n("mesh.profile.forgetBody")
        }
        OmmeshConfirmDialog(
            title = i18n("mesh.profile.forgetTitle", "name" to displayName),
            body = bodyText,
            confirmLabel = i18n("mesh.profile.forget"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                confirmForget = false
                writeSavedNodePassword(prefs, key, null)
                savedPwdVersion++
                onLogout?.invoke()
                onForgetNode?.invoke()
                showToast(OmmeshI18n.t("mesh.profile.forgotten"))
            },
            onDismiss = { confirmForget = false }
        )
    }

    // ---- Confirm Remove Contact (exact Profile.tsx:296-307) ----
    if (confirmRemove) {
        OmmeshConfirmDialog(
            title = i18n("mesh.profile.removeTitle", "name" to displayName),
            body = i18n("mesh.profile.removeBody"),
            confirmLabel = i18n("mesh.profile.remove"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                confirmRemove = false
                onRemoveContact()
            },
            onDismiss = { confirmRemove = false }
        )
    }
}

/** Exact port of `ClockRow` + `ClockPill` + Clock Sheet from `apps/web/src/components/node/Clock.tsx`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NodeClockRow(
    contact: ContactRecord,
    clock: NodeClockState,
    admin: Boolean,
    online: Boolean,
    snapshot: SessionSnapshot?,
    remoteActive: dev.cm4ker.meshnet.app.model.RemoteJobRecord?,
    onSendCli: ((String) -> Unit)?,
    onResetClock: () -> Unit,
    onShowToast: (text: String, isError: Boolean) -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val scope = rememberCoroutineScope()
    val latestSnapshot by rememberUpdatedState(snapshot)
    val key = contact.publicKey.lowercase()
    val name = contact.name.ifBlank { contact.publicKey.take(12) }
    var sheetOpen by remember(key) { mutableStateOf(false) }
    var askReset by remember(key) { mutableStateOf(false) }
    var checkingLocal by remember(key) { mutableStateOf(false) }
    var syncingLocal by remember(key) { mutableStateOf(false) }
    var clockError by remember(key) { mutableStateOf<String?>(null) }

    val off = abs(clock.drift) > DRIFT_WORTH_FIXING_S
    val isChecking = checkingLocal || (remoteActive != null &&
        remoteActive.key.equals(key, ignoreCase = true) &&
        remoteActive.label.equals("clock", ignoreCase = true))
    val isSyncing = syncingLocal || (remoteActive != null &&
        remoteActive.key.equals(key, ignoreCase = true) &&
        remoteActive.label.equals("clock sync", ignoreCase = true))
    val busyAny = isChecking || isSyncing

    fun runClockCmd(sync: Boolean) {
        val send = onSendCli ?: return
        if (!online || busyAny) return
        clockError = null
        if (sync) syncingLocal = true else checkingLocal = true
        scope.launch {
            try {
                val snap = latestSnapshot
                if (snap == null) {
                    send(if (sync) "clock sync" else "clock")
                    return@launch
                }
                val outcome = awaitCliReply(
                    getSnapshot = { latestSnapshot ?: snap },
                    nodeKey = key,
                    command = if (sync) "clock sync" else "clock",
                    onSendCli = send
                )
                if (!outcome.ok) {
                    if (sync && NodeAdminHelpers.isClockAheadReply(outcome.reply)) {
                        if (abs(clock.drift) <= DRIFT_WORTH_FIXING_S) {
                            onShowToast(OmmeshI18n.t("node.status.clockRight", lang = lang), false)
                        } else {
                            val msg = OmmeshI18n.t("node.status.resetClockHint", lang = lang)
                            clockError = msg
                            onShowToast(msg, true)
                        }
                    } else {
                        val msg = when {
                            outcome.timedOut -> OmmeshI18n.t("common.error.noReply", "seconds" to 18L, lang = lang)
                            !outcome.error.isNullOrBlank() -> OmmeshI18n.t("node.nodeSaid", "reply" to outcome.error, lang = lang)
                            else -> OmmeshI18n.t("common.error.timedOut", lang = lang)
                        }
                        clockError = msg
                        onShowToast(msg, true)
                    }
                } else if (sync) {
                    onShowToast(OmmeshI18n.t("node.status.clockSet", lang = lang), false)
                }
            } finally {
                if (sync) syncingLocal = false else checkingLocal = false
            }
        }
    }

    val clockHint = remember(clock, lang) {
        val time = formatAgoPhrase(clock.atMs)
        when (clock.from) {
            "reset" -> OmmeshI18n.t("node.status.clockResetAgo", "time" to time, lang = lang)
            "reply" -> OmmeshI18n.t("node.status.clockChecked", "time" to time, lang = lang)
            else -> OmmeshI18n.t("node.clock.fromSignIn", "time" to time, lang = lang)
        }
    }

    @Composable
    fun ClockPillBadge(checking: Boolean) {
        if (checking) {
            OmmeshStatusPill(text = i18n("node.status.checking"), tone = OmmeshPillTone.DEFAULT, busy = true)
            return
        }
        val shows = formatFullDateRu((clock.atMs / 1000L) - clock.drift)
        val text = when {
            clock.from == "reset" -> i18n("node.status.resetTo", "date" to shows)
            abs(clock.drift) >= 86_400L -> i18n("node.status.shows", "date" to shows)
            !off && clock.from == "login" -> i18n("node.status.inSync")
            abs(clock.drift) <= 1L -> i18n("node.status.onTime")
            clock.drift > 0L -> i18n("node.status.behind", "span" to formatSpanRu(clock.drift))
            else -> i18n("node.status.ahead", "span" to formatSpanRu(clock.drift))
        }
        OmmeshStatusPill(
            text = text,
            tone = if (off) OmmeshPillTone.WARN else OmmeshPillTone.OK,
            icon = if (off) OmmeshIcons.Alert else OmmeshIcons.Check
        )
    }

    if (!admin) {
        OmmeshInfoRow(
            label = i18n("node.status.clock"),
            icon = OmmeshIcons.Clock,
            hint = clockHint,
            trailing = { ClockPillBadge(checking = false) }
        )
        return
    }

    OmmeshLinkRow(
        icon = OmmeshIcons.Clock,
        label = i18n("node.status.clock"),
        showChevron = false,
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ClockPillBadge(checking = isChecking)
                OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
            }
        },
        onClick = {
            clockError = null
            sheetOpen = true
        }
    )

    if (sheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { sheetOpen = false },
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
                    .padding(bottom = 20.dp)
            ) {
                OmmeshSheetGrab()
                Text(
                    text = i18n("node.clock.title", "name" to name),
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                if (!clockError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(c.shape(8.dp))
                            .background(c.dangerSubtle)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OmmeshIcon(OmmeshIcons.Alert, tint = c.danger, size = 15.dp)
                        Text(clockError!!, color = c.text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                OmmeshGroup(
                    note = i18n("node.clock.note"),
                    onSheet = true
                ) {
                    OmmeshInfoRow(
                        label = i18n("node.status.clock"),
                        hint = clockHint,
                        trailing = { ClockPillBadge(checking = isChecking) }
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                OmmeshGroup(onSheet = true) {
                    if (off) {
                        if (clock.drift < 0L) {
                            OmmeshActionRow(
                                label = i18n("node.status.resetClock"),
                                hint = i18n("node.status.resetClockHint"),
                                air = true,
                                danger = true,
                                disabled = !online || busyAny,
                                onClick = {
                                    sheetOpen = false
                                    askReset = true
                                }
                            )
                        } else {
                            OmmeshActionRow(
                                label = i18n("node.status.setClock"),
                                air = true,
                                busy = isSyncing,
                                disabled = !online || busyAny,
                                onClick = { runClockCmd(sync = true) }
                            )
                        }
                        OmmeshRowDivider()
                    }
                    OmmeshActionRow(
                        label = i18n("node.clock.check"),
                        air = true,
                        busy = isChecking,
                        disabled = !online || busyAny,
                        onClick = { runClockCmd(sync = false) }
                    )
                }
            }
        }
    }

    if (askReset) {
        val aheadSpan = formatSpanRu(clock.drift)
        OmmeshConfirmDialog(
            title = i18n("node.status.resetTitle", "name" to name),
            confirmLabel = i18n("node.status.resetConfirm"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                askReset = false
                onResetClock()
            },
            onDismiss = { askReset = false },
            bodyContent = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (clock.drift < 0L) {
                        Text(i18n("node.status.resetLead", "span" to aheadSpan), color = c.textMuted, fontSize = 13.5.sp, lineHeight = 19.sp)
                    }
                    Text(
                        i18n("node.status.resetBody"),
                        color = c.textMuted,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp
                    )
                    if (clock.drift < 0L) {
                        Text(
                            i18n("node.status.resetAdverts", "span" to aheadSpan),
                            color = c.textMuted,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp
                        )
                    }
                }
            }
        )
    }
}

/**
 * Exact `.hero-actions` flex-wrap layout (`profile.css:116-141`):
 * `display: flex; flex-wrap: wrap; gap: 8px;` with children having `flex: 1 1 0; min-width: max-content`.
 * Each button always gets at least its full natural single-line width (never truncating labels like
 * "Написать" or "Вход выполнен"), expands evenly to fill its row, and wraps cleanly to row 2 when
 * the combined intrinsic widths exceed available width.
 */
@Composable
private fun HeroActionsLayout(
    spacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = modifier
    ) { measurables, constraints ->
        if (measurables.isEmpty()) {
            return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        }
        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val gap = spacing.roundToPx()
        val naturalWidths = measurables.map { m ->
            m.maxIntrinsicWidth(constraints.maxHeight).coerceIn(0, maxW)
        }

        // Pack into rows greedily by natural width so nothing ever truncates.
        val rows = ArrayList<MutableList<Int>>()
        var curRow = ArrayList<Int>()
        var curSum = 0
        for (i in measurables.indices) {
            val w = naturalWidths[i]
            val needed = if (curRow.isEmpty()) w else curSum + gap + w
            if (curRow.isNotEmpty() && needed > maxW) {
                rows.add(curRow)
                curRow = ArrayList()
                curSum = 0
            }
            curRow.add(i)
            curSum = if (curRow.size == 1) w else curSum + gap + w
        }
        if (curRow.isNotEmpty()) rows.add(curRow)

        val rowPlaceables = ArrayList<List<androidx.compose.ui.layout.Placeable>>(rows.size)
        val rowHeights = IntArray(rows.size)

        rows.forEachIndexed { rIdx, indices ->
            val assigned = IntArray(indices.size)
            if (!constraints.hasBoundedWidth) {
                for (k in indices.indices) assigned[k] = naturalWidths[indices[k]]
            } else {
                val avail = (maxW - gap * (indices.size - 1)).coerceAtLeast(0)
                val locked = BooleanArray(indices.size)
                var remaining = avail
                var unlockedCount = indices.size

                // Distribute remaining width equally among unlocked tiles while respecting min-width: max-content
                while (unlockedCount > 0) {
                    val share = remaining / unlockedCount
                    var lockedAny = false
                    for (k in indices.indices) {
                        if (locked[k]) continue
                        val nat = naturalWidths[indices[k]]
                        if (nat > share) {
                            assigned[k] = nat.coerceAtMost(remaining)
                            remaining = (remaining - assigned[k]).coerceAtLeast(0)
                            locked[k] = true
                            unlockedCount--
                            lockedAny = true
                        }
                    }
                    if (!lockedAny) {
                        val base = remaining / unlockedCount
                        var extra = remaining % unlockedCount
                        for (k in indices.indices) {
                            if (!locked[k]) {
                                assigned[k] = base + if (extra > 0) { extra--; 1 } else 0
                            }
                        }
                        break
                    }
                }
            }

            val placeables = indices.mapIndexed { k, mIdx ->
                val w = assigned[k].coerceIn(0, maxW)
                measurables[mIdx].measure(
                    Constraints(
                        minWidth = w,
                        maxWidth = w,
                        minHeight = 0,
                        maxHeight = constraints.maxHeight
                    )
                )
            }
            rowPlaceables.add(placeables)
            rowHeights[rIdx] = placeables.maxOfOrNull { it.height } ?: 0
        }

        val totalHeight = rowHeights.sum() + gap * (rows.size - 1).coerceAtLeast(0)
        val layoutW = if (constraints.hasBoundedWidth) constraints.maxWidth else {
            rowPlaceables.maxOfOrNull { list ->
                list.sumOf { it.width } + gap * (list.size - 1).coerceAtLeast(0)
            } ?: 0
        }

        layout(
            width = layoutW.coerceIn(constraints.minWidth, constraints.maxWidth),
            height = totalHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        ) {
            var y = 0
            rowPlaceables.forEachIndexed { rIdx, placeables ->
                var x = 0
                val rh = rowHeights[rIdx]
                placeables.forEach { p ->
                    p.placeRelative(x, y + (rh - p.height) / 2)
                    x += p.width + gap
                }
                y += rh + gap
            }
        }
    }
}

/**
 * Exact `.hero-act` from `apps/web/src/styles/profile.css`: 44dp compact pill with
 * icon and label side-by-side (`gap = 6dp`, `radius = 10dp`, `--panel` + `--accent`).
 */
@Composable
private fun HeroActionTile(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    iconContent: (@Composable (Color) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(10.dp)
    val ink = if (primary) c.accentContrast else c.accent
    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(if (primary) c.accent else c.panel)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (iconContent != null) {
            iconContent(ink)
        } else if (icon != null) {
            OmmeshIcon(icon, tint = ink, size = 18.dp)
        }
        Text(
            text = label,
            color = ink,
            fontSize = 14.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}


/**
 * Shared 1-to-1 port of `apps/web/src/components/ChatNotices.tsx` + per-chat Background picker,
 * used on Person/Room profiles (`NodeProfileScreen`) and Channel / Keyless Channel info (`ChannelInfoScreen`).
 *
 * - Supports `"all"`, `"mentions"` (Rooms & Channels), `"off"`, and timed mute (`1h`, `8h`, `2d`).
 * - Shows dynamic global default (`chats.notices.default` / `chats.notices.soundDefault` / `chats.backgroundDefault`).
 * - Hides the Sound row whenever effective notifications for this chat are `"off"`.
 * - Plays live `MessageNotifier.previewSignal(context, effectiveSound)` on every sound tap.
 * - Supports all 9 Web chat backgrounds (`OmmeshAppPrefs.CHAT_BACKGROUNDS`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatNoticesGroup(
    convId: String,
    displayName: String,
    kind: String, // "direct" | "room" | "channel"
    radioKey: String? = null,
    mutedFallback: Boolean = false,
    onSyncLegacyMute: ((Boolean) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val appPrefs by AppSettingsStore.prefs.collectAsState()

    var noticesSheetOpen by remember(convId) { mutableStateOf(false) }
    var soundSheetOpen by remember(convId) { mutableStateOf(false) }
    var bgSheetOpen by remember(convId) { mutableStateOf(false) }

    val hasMentions = kind == "room" || kind == "channel"
    val globalLevel = if (kind == "direct") {
        if (appPrefs.directEnabled) OmmeshAppPrefs.LEVEL_ALL else OmmeshAppPrefs.LEVEL_OFF
    } else {
        appPrefs.channelsLevel
    }
    val globalSound = if (kind == "direct") appPrefs.soundDirect else appPrefs.soundChats
    val globalBg = appPrefs.chatBackground

    val nowMs = System.currentTimeMillis()
    val rawUntil = appPrefs.muteUntilFor(convId, radioKey)
    val timedActive = rawUntil > nowMs && rawUntil < Long.MAX_VALUE / 2
    val overrideLevel = appPrefs.chatNoticeLevelFor(convId, radioKey)
    val storedMuted = appPrefs.isChatMutedAt(convId, nowMs, radioKey) || (mutedFallback && overrideLevel == null)
    val effectiveLevel = when {
        timedActive -> OmmeshAppPrefs.LEVEL_OFF
        overrideLevel != null -> overrideLevel
        storedMuted -> OmmeshAppPrefs.LEVEL_OFF
        else -> globalLevel
    }
    val effectiveOff = effectiveLevel == OmmeshAppPrefs.LEVEL_OFF

    fun levelLabel(level: String): String = when (level) {
        OmmeshAppPrefs.LEVEL_ALL -> OmmeshI18n.t("chats.notices.all", lang = lang)
        OmmeshAppPrefs.LEVEL_MENTIONS -> OmmeshI18n.t("chats.notices.mentions", lang = lang)
        else -> OmmeshI18n.t("common.off", lang = lang)
    }

    fun signalLabel(sound: String): String {
        val norm = MessageNotifier.normalizeSound(sound)
        return OmmeshI18n.t("radio.signals.$norm", lang = lang)
    }

    fun signalHint(sound: String): String {
        val norm = MessageNotifier.normalizeSound(sound)
        return OmmeshI18n.t("radio.signals.${norm}Hint", lang = lang)
    }

    fun bgLabel(bg: String): String = OmmeshI18n.t("radio.background.$bg", lang = lang)

    val noticeValue = when {
        timedActive -> i18n("common.off")
        overrideLevel != null -> levelLabel(overrideLevel)
        storedMuted -> i18n("common.off")
        else -> i18n("chats.notices.default", "level" to levelLabel(globalLevel))
    }
    val noticeHint = when {
        timedActive -> {
            val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(rawUntil))
            i18n("chats.notices.until", "time" to hhmm)
        }
        overrideLevel == OmmeshAppPrefs.LEVEL_MENTIONS -> i18n("chats.notices.mentionsHint")
        else -> null
    }

    val overrideSound = appPrefs.chatSoundFor(convId, radioKey)
    val soundValue = if (overrideSound != null) {
        signalLabel(overrideSound)
    } else {
        i18n("chats.notices.soundDefault", "sound" to signalLabel(globalSound))
    }

    val overrideBg = appPrefs.chatBackgroundOverrideFor(convId, radioKey)
    val bgValue = if (overrideBg != null) {
        bgLabel(overrideBg)
    } else {
        i18n("chats.backgroundDefault", "background" to bgLabel(globalBg))
    }

    OmmeshGroup {
        OmmeshLinkRow(
            icon = if (effectiveOff) OmmeshIcons.BellOff else OmmeshIcons.Bell,
            label = i18n("chats.notices.label"),
            hint = noticeHint,
            value = noticeValue,
            showChevron = false,
            onClick = { noticesSheetOpen = true }
        )
        if (!effectiveOff) {
            OmmeshRowDivider()
            OmmeshLinkRow(
                icon = OmmeshIcons.Speaker,
                label = i18n("chats.notices.sound"),
                value = soundValue,
                showChevron = false,
                onClick = { soundSheetOpen = true }
            )
        }
        OmmeshRowDivider()
        OmmeshLinkRow(
            icon = OmmeshIcons.Picture,
            label = i18n("chats.background"),
            value = bgValue,
            showChevron = false,
            onClick = { bgSheetOpen = true }
        )
    }

    if (noticesSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { noticesSheetOpen = false },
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
                Text(
                    text = "${i18n("chats.notices.label")} · $displayName",
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    val isDefault = !timedActive && overrideLevel == null && !storedMuted
                    OmmeshChoiceRow(
                        label = i18n("chats.notices.default", "level" to levelLabel(globalLevel)),
                        checked = isDefault,
                        onSelect = {
                            AppSettingsStore.setPerChatNoticeLevel(convId, null, radioKey = radioKey)
                            AppSettingsStore.unmuteChat(convId, radioKey = radioKey)
                            onSyncLegacyMute?.invoke(false)
                            MessageNotifier.syncChannels(context)
                            noticesSheetOpen = false
                        }
                    )
                    OmmeshRowDivider()
                    OmmeshChoiceRow(
                        label = i18n("chats.notices.all"),
                        checked = !timedActive && overrideLevel == OmmeshAppPrefs.LEVEL_ALL,
                        onSelect = {
                            AppSettingsStore.setPerChatNoticeLevel(convId, OmmeshAppPrefs.LEVEL_ALL, radioKey = radioKey)
                            onSyncLegacyMute?.invoke(false)
                            MessageNotifier.syncChannels(context)
                            noticesSheetOpen = false
                        }
                    )
                    if (hasMentions) {
                        OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = i18n("chats.notices.mentions"),
                            hint = i18n("chats.notices.mentionsHint"),
                            checked = !timedActive && overrideLevel == OmmeshAppPrefs.LEVEL_MENTIONS,
                            onSelect = {
                                AppSettingsStore.setPerChatNoticeLevel(convId, OmmeshAppPrefs.LEVEL_MENTIONS, radioKey = radioKey)
                                onSyncLegacyMute?.invoke(false)
                                MessageNotifier.syncChannels(context)
                                noticesSheetOpen = false
                            }
                        )
                    }
                    OmmeshRowDivider()
                    OmmeshChoiceRow(
                        label = i18n("common.off"),
                        checked = !timedActive && (overrideLevel == OmmeshAppPrefs.LEVEL_OFF || (overrideLevel == null && storedMuted)),
                        onSelect = {
                            AppSettingsStore.setPerChatNoticeLevel(convId, OmmeshAppPrefs.LEVEL_OFF, radioKey = radioKey)
                            onSyncLegacyMute?.invoke(true)
                            MessageNotifier.syncChannels(context)
                            noticesSheetOpen = false
                        }
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                OmmeshGroup(title = i18n("chats.row.muteTitle"), onSheet = true) {
                    val muteOptions = listOf(
                        i18n("chats.row.muteHour") to OmmeshAppPrefs.HOUR_MS,
                        i18n("chats.row.muteHours") to 8L * OmmeshAppPrefs.HOUR_MS,
                        i18n("chats.row.muteDays") to 2L * OmmeshAppPrefs.DAY_MS
                    )
                    muteOptions.forEachIndexed { idx, (label, durMs) ->
                        if (idx > 0) OmmeshRowDivider()
                        OmmeshActionRow(
                            label = label,
                            onClick = {
                                val until = System.currentTimeMillis() + durMs
                                AppSettingsStore.setPerChatNoticeLevel(convId, OmmeshAppPrefs.LEVEL_OFF, untilMs = until, radioKey = radioKey)
                                AppSettingsStore.muteChat(convId, untilMs = until, radioKey = radioKey)
                                onSyncLegacyMute?.invoke(true)
                                MessageNotifier.syncChannels(context)
                                noticesSheetOpen = false
                            }
                        )
                    }
                }
            }
        }
    }

    if (soundSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { soundSheetOpen = false },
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
                Text(
                    text = "${i18n("chats.notices.sound")} · $displayName",
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    OmmeshChoiceRow(
                        label = i18n("chats.notices.soundDefault", "sound" to signalLabel(globalSound)),
                        checked = overrideSound == null,
                        onSelect = {
                            AppSettingsStore.setPerChatSound(convId, null, radioKey = radioKey)
                            MessageNotifier.syncChannels(context)
                            MessageNotifier.previewSignal(context, globalSound)
                            soundSheetOpen = false
                        }
                    )
                    for (sig in OmmeshAppPrefs.VALID_SIGNALS) {
                        OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = signalLabel(sig),
                            hint = signalHint(sig),
                            checked = overrideSound != null && MessageNotifier.normalizeSound(overrideSound) == sig,
                            onSelect = {
                                AppSettingsStore.setPerChatSound(convId, sig, radioKey = radioKey)
                                MessageNotifier.syncChannels(context)
                                MessageNotifier.previewSignal(context, sig)
                                soundSheetOpen = false
                            }
                        )
                    }
                }
            }
        }
    }

    if (bgSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { bgSheetOpen = false },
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
                Text(
                    text = "${i18n("chats.background")} · $displayName",
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    OmmeshChoiceRow(
                        label = i18n("chats.backgroundDefault", "background" to bgLabel(globalBg)),
                        checked = overrideBg == null,
                        onSelect = {
                            AppSettingsStore.setChatBackgroundOverride(convId, null, radioKey = radioKey)
                            bgSheetOpen = false
                        }
                    )
                    for (bg in OmmeshAppPrefs.CHAT_BACKGROUNDS) {
                        OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = bgLabel(bg),
                            checked = overrideBg == bg,
                            onSelect = {
                                AppSettingsStore.setChatBackgroundOverride(convId, bg, radioKey = radioKey)
                                bgSheetOpen = false
                            }
                        )
                    }
                }
            }
        }
    }
}

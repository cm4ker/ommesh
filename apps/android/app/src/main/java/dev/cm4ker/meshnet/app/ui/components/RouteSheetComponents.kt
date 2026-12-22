package dev.cm4ker.meshnet.app.ui.components

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.location.LosEngine
import dev.cm4ker.meshnet.app.location.LosVerdict
import dev.cm4ker.meshnet.app.location.toLinkRadio
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.routing.LinkGraph
import dev.cm4ker.meshnet.app.routing.MeasuredLeg
import dev.cm4ker.meshnet.app.routing.MeshRoutingTool
import dev.cm4ker.meshnet.app.routing.ROUTE_LIMIT_OPTIONS
import dev.cm4ker.meshnet.app.routing.RouteMode
import dev.cm4ker.meshnet.app.routing.RoutingEngine
import dev.cm4ker.meshnet.app.routing.contactHashBytes
import dev.cm4ker.meshnet.app.routing.contactLosEnd
import dev.cm4ker.meshnet.app.routing.contactRoute
import dev.cm4ker.meshnet.app.routing.currentRouteMode
import dev.cm4ker.meshnet.app.routing.inMinutesRu
import dev.cm4ker.meshnet.app.routing.isConversationType
import dev.cm4ker.meshnet.app.routing.limitLabelRu
import dev.cm4ker.meshnet.app.routing.relayOf
import dev.cm4ker.meshnet.app.routing.routeExpiresAtMs
import dev.cm4ker.meshnet.app.routing.sameRelays
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.screens.NodeSignInSheet
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.ommeshClassicRaised
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class PickMode { REPLACE, BEFORE }
private data class RelayPickTarget(val mode: PickMode, val index: Int)

private data class BlockedLegWarning(
    val from: LosEnd,
    val to: LosEnd
)

/**
 * Interactive Route Editor & Mode Selector Sheet over the live Mesh map.
 * 1-to-1 with `apps/web/src/components/tools/RouteSheet.tsx`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RouteSheetPanel(
    tool: MeshRoutingTool.Route,
    snapshot: SessionSnapshot,
    routingEngine: RoutingEngine,
    onOpenLos: (LosEnd, LosEnd, MeasuredLeg?) -> Unit,
    onToast: (String) -> Unit,
    onClose: () -> Unit,
    onUndoToast: ((msg: String, detail: String?, actionLabel: String?, action: (() -> Unit)?) -> Unit)? = null,
    onSendLogin: ((publicKey: String, password: String) -> Unit)? = null,
    onRelearnReturnPath: ((publicKey: String, password: String) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val routingState by routingEngine.state.collectAsState()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val contact = snapshot.contacts.find { it.publicKey.equals(tool.key, ignoreCase = true) }
    if (contact == null) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            ToolSheetHeader(
                title = i18n("tools.route.title"),
                subtitle = i18n("tools.contactGone"),
                onBack = onClose
            )
        }
        return
    }

    val key = contact.publicKey.lowercase()
    val name = contact.name.ifBlank { key.take(8) }
    val online = snapshot.status == SessionStatus.READY
    val isNode = contact.type == 2 || contact.type == 3 || contact.type == 4
    val login = snapshot.logins[key]
    val signedIn = login?.ok == true
    val relaysItself = contact.type == 2
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }
    var relearnSheetOpen by remember(key) { mutableStateOf(false) }
    var relearning by remember(key) { mutableStateOf(false) }
    var relearnStartedAtMs by remember(key) { mutableLongStateOf(0L) }
    val relearnCountdown = rememberRemoteCountdown(snapshot.remoteActive, key, "sign in by flood")
    val relearnActive = snapshot.remoteActive != null &&
        snapshot.remoteActive.key.equals(key, ignoreCase = true) &&
        snapshot.remoteActive.label == "sign in by flood"
    val relearnBusy = relearning || relearnActive

    LaunchedEffect(login?.atMs, login?.ok, relearning, relearnStartedAtMs) {
        if (!relearning || relearnStartedAtMs <= 0L) return@LaunchedEffect
        val rec = login ?: return@LaunchedEffect
        if (rec.atMs >= relearnStartedAtMs) {
            relearning = false
            if (rec.ok) {
                onToast(OmmeshI18n.t("node.console.relearned", "name" to name, lang = lang))
            } else {
                relearnSheetOpen = true
            }
        }
    }

    LaunchedEffect(relearning, relearnStartedAtMs) {
        if (!relearning || relearnStartedAtMs <= 0L) return@LaunchedEffect
        delay(15_500L)
        if (relearning) {
            relearning = false
            onToast(OmmeshI18n.t("node.signIn.noReply", "name" to name, lang = lang))
        }
    }

    fun triggerRelearn() {
        if (!online || !signedIn || relearnBusy) return
        val saved = readSavedNodePassword(prefs, key)
        if (saved != null && onRelearnReturnPath != null) {
            relearning = true
            relearnStartedAtMs = System.currentTimeMillis()
            onRelearnReturnPath(contact.publicKey, saved)
        } else {
            relearnSheetOpen = true
        }
    }
    val messaged = isConversationType(contact.type)
    val held = contactRoute(contact)
    val expiresAt = routeExpiresAtMs(contact, snapshot.routing)
    val editing = tool.draft != null
    val mode = currentRouteMode(contact, snapshot.routing)
    val shownMode = if (editing) RouteMode.OWN else mode

    val sizeBytes = contactHashBytes(contact.outPathLen, snapshot.deviceInfo?.pathHashMode)
    val hashes = (tool.draft ?: emptyList()).map { it.lowercase().take(sizeBytes * 2) }
    val p = routingState.pings[key]
    val draftPing = if (tool.draft != null && p?.via != null && sameRelays(p.via, tool.draft)) p else null
    val running = draftPing?.running == true
    val saving = routingState.savingRoute
    val routeError = routingState.lastRouteError

    fun nodeOf(k: String): ContactRecord? =
        snapshot.contacts.find { it.publicKey.equals(k, ignoreCase = true) }
            ?: relayOf(k, snapshot.contacts, key)

    fun hopName(k: String): String {
        val node = nodeOf(k)
        return node?.name?.ifBlank { node.publicKey.take(8) } ?: k
    }

    val hops = (if (editing) tool.draft!! else held.orEmpty()).map { h ->
        val exact = snapshot.contacts.find { it.publicKey.equals(h, ignoreCase = true) }
        exact?.publicKey?.lowercase() ?: relayOf(h, snapshot.contacts, key)?.publicKey?.lowercase() ?: h.lowercase()
    }

    var picking by remember { mutableStateOf<RelayPickTarget?>(null) }
    var hopActionIndex by remember { mutableStateOf<Int?>(null) }
    var settingsMenuOpen by remember { mutableStateOf(false) }
    var pendingSaveAction by remember(key) { mutableStateOf<Pair<String, Boolean>?>(null) } // toastMsg to closeDraft

    // Watch savingRoute completion so draft closes and success toast shows ONLY when save succeeds
    LaunchedEffect(saving, routeError, pendingSaveAction) {
        val pending = pendingSaveAction ?: return@LaunchedEffect
        if (!saving) {
            pendingSaveAction = null
            if (routeError.isNullOrBlank()) {
                if (pending.second) routingEngine.cancelRouteEdit()
                onToast(pending.first)
            }
        }
    }

    // Compute LoS clearance per leg while editing to display terrain-blocked leg warnings (`route.legBlocked`)
    var blockedLegs by remember(key) { mutableStateOf<List<BlockedLegWarning>>(emptyList()) }
    LaunchedEffect(editing, hops, snapshot.selfInfo?.lat, snapshot.selfInfo?.lon, contact.lat, contact.lon) {
        if (!editing) {
            blockedLegs = emptyList()
            return@LaunchedEffect
        }
        val selfInfo = snapshot.selfInfo
        if (selfInfo == null || !hasValidPosition(selfInfo.lat, selfInfo.lon)) {
            blockedLegs = emptyList()
            return@LaunchedEffect
        }
        val radio = selfInfo.toLinkRadio()
        val ends: List<LosEnd?> = buildList {
            add(
                LosEnd(
                    name = selfInfo.name.ifBlank { OmmeshI18n.t("tools.you", lang = lang) },
                    lat = selfInfo.lat,
                    lon = selfInfo.lon,
                    key = "self",
                    defaultHeightM = 1.5
                )
            )
            for (h in hops) {
                add(nodeOf(h)?.let { contactLosEnd(it) })
            }
            add(contactLosEnd(contact))
        }
        val found = ArrayList<BlockedLegWarning>()
        for (i in 0 until ends.lastIndex) {
            val a = ends[i] ?: continue
            val b = ends[i + 1] ?: continue
            val prof = LosEngine.fetchProfile(context, LatLon(a.lat, a.lon), LatLon(b.lat, b.lon)).getOrNull() ?: continue
            val res = LosEngine.compute(prof, resolveDefaultLosHeightM(a), resolveDefaultLosHeightM(b), radio)
            if (res.verdict == LosVerdict.BLOCKED) {
                found.add(BlockedLegWarning(a, b))
            }
        }
        blockedLegs = found
    }

    fun pickMode(next: RouteMode) {
        if (next == shownMode || saving) return
        if (editing && next != RouteMode.OWN) routingEngine.cancelRouteEdit()
        when (next) {
            RouteMode.AUTO -> {
                pendingSaveAction = OmmeshI18n.t("tools.route.autoAgain", lang = lang) to false
                routingEngine.useLearnedRoutes(key)
            }
            RouteMode.DIRECT -> {
                pendingSaveAction = OmmeshI18n.t("tools.route.setDirectDone", lang = lang) to false
                routingEngine.setRoute(key, emptyList())
            }
            RouteMode.FLOOD -> {
                val msg = OmmeshI18n.t(
                    if (messaged) "tools.route.everyToItFloods" else "tools.route.everyRequestToItFloods",
                    lang = lang
                )
                pendingSaveAction = msg to false
                routingEngine.setFloodPinned(key, true)
            }
            RouteMode.OWN -> routingEngine.editRoute(key, hops)
        }
    }

    fun saveDraft() {
        if (saving) return
        pendingSaveAction = OmmeshI18n.t("tools.route.saved", lang = lang) to true
        routingEngine.setRoute(key, hashes)
    }

    val learnedHint = remember(held, contact.pathSince, expiresAt, nowMs, messaged, lang) {
        if (held == null) {
            OmmeshI18n.t(
                if (messaged) "tools.route.nowUnknown" else "tools.route.nowUnknownRequests",
                lang = lang
            )
        } else {
            val route = if (held.isEmpty()) {
                OmmeshI18n.t("tools.routeWords.direct", lang = lang)
            } else {
                OmmeshI18n.t("tools.viaRelays", count = held.size, lang = lang)
            }
            val since = contact.pathSince
            val said = if (since != null && since > 0L) {
                OmmeshI18n.t("tools.route.now", "route" to route, "time" to formatAgo(since / 1000L), lang = lang)
            } else {
                OmmeshI18n.t("tools.route.nowRoute", "route" to route, lang = lang)
            }
            if (expiresAt != null) {
                "$said · ${OmmeshI18n.t("tools.route.forgotten", "when" to inMinutesRu(expiresAt - nowMs), lang = lang)}"
            } else {
                said
            }
        }
    }

    val cameBack = draftPing != null && !draftPing.running && draftPing.runs.any { it.ok }
    val nothingToCheck = hashes.isEmpty() && !relaysItself

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ToolSheetHeader(
            title = i18n("tools.route.to", "name" to name),
            subtitle = if (editing) i18n("tools.route.notSaved") else null,
            onBack = {
                if (editing) routingEngine.cancelRouteEdit() else onClose()
            },
            trailing = {
                OmmeshIconButton(onClick = { settingsMenuOpen = true }) {
                    OmmeshIcon(OmmeshIcons.More, tint = c.textMuted, size = 18.dp)
                }
            }
        )

        if (!routeError.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .clip(c.shape(8.dp))
                    .background(c.dangerSubtle)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OmmeshIcon(OmmeshIcons.Alert, tint = c.danger, size = 15.dp)
                Text(routeError, color = c.text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
            }
        }

        OmmeshGroup {
            // 1. Automatic
            RouteModeRow(
                label = i18n("tools.route.mode.auto"),
                hint = if (shownMode == RouteMode.AUTO) learnedHint else i18n("tools.route.mode.autoHint"),
                checked = shownMode == RouteMode.AUTO,
                enabled = online && !running && !saving,
                onClick = { pickMode(RouteMode.AUTO) },
                acts = {
                    if (shownMode == RouteMode.AUTO && held != null) {
                        SmallIconAction(
                            icon = OmmeshIcons.Refresh,
                            enabled = online && !saving,
                            busy = saving,
                            onClick = {
                                val prevHeld = held
                                val prevSince = contact.pathSince
                                routingEngine.forgetRoute(key)
                                val msg = OmmeshI18n.t("tools.route.forgot", lang = lang)
                                val detail = OmmeshI18n.t(
                                    if (messaged) "tools.route.forgotMessage" else "tools.route.forgotRequest",
                                    lang = lang
                                )
                                if (onUndoToast != null) {
                                    onUndoToast(
                                        msg,
                                        detail,
                                        OmmeshI18n.t("common.undo", lang = lang)
                                    ) {
                                        routingEngine.setRoute(key, prevHeld, prevSince)
                                        onToast(OmmeshI18n.t("tools.route.putBack", lang = lang))
                                    }
                                } else {
                                    onToast(msg)
                                }
                            }
                        )
                    }
                }
            )
            OmmeshRowDivider()

            // 2. Direct
            RouteModeRow(
                label = i18n("tools.route.mode.direct"),
                hint = i18n("tools.route.mode.directHint"),
                checked = shownMode == RouteMode.DIRECT,
                enabled = online && !running && !saving,
                onClick = { pickMode(RouteMode.DIRECT) }
            )
            OmmeshRowDivider()

            // 3. My own way
            RouteModeRow(
                label = i18n("tools.route.mode.own"),
                hint = if (shownMode == RouteMode.OWN) null else i18n("tools.route.mode.ownHint"),
                checked = shownMode == RouteMode.OWN,
                enabled = online && !running && !saving,
                onClick = { pickMode(RouteMode.OWN) },
                acts = {
                    if (shownMode == RouteMode.OWN && editing) {
                        if (running) {
                            SmallIconAction(
                                icon = OmmeshIcons.Stop,
                                enabled = true,
                                onClick = { routingEngine.stopPing(key) }
                            )
                        } else {
                            if (!nothingToCheck) {
                                SmallIconAction(
                                    icon = OmmeshIcons.Ping,
                                    primary = !cameBack,
                                    enabled = online && !saving,
                                    onClick = { routingEngine.ping(key, hashes) }
                                )
                            }
                            SmallIconAction(
                                icon = OmmeshIcons.Save,
                                primary = cameBack || nothingToCheck,
                                enabled = online && !saving,
                                busy = saving,
                                onClick = { saveDraft() }
                            )
                            SmallIconAction(
                                icon = OmmeshIcons.Close,
                                enabled = !saving,
                                onClick = { routingEngine.cancelRouteEdit() }
                            )
                        }
                    }
                }
            )
            if (shownMode == RouteMode.OWN) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Interactive chain: You › Hop 1 › Hop 2 › (+) › Contact (each › grouped with its item so it never orphans)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(i18n("tools.you"), color = c.textMuted, fontSize = 13.sp)
                        hops.forEachIndexed { idx, hopKey ->
                            val node = nodeOf(hopKey)
                            val onMap = node != null && contactLosEnd(node) != null
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text("›", color = c.textFaint, fontSize = 13.sp)
                                Row(
                                    modifier = Modifier
                                        .alpha(if (running || saving) 0.6f else 1f)
                                        .clip(c.shape(6.dp))
                                        .clickable(enabled = !running && !saving) {
                                            if (!editing) routingEngine.editRoute(key, hops)
                                            hopActionIndex = idx
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = hopName(hopKey),
                                        color = c.text,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (!onMap) {
                                        Canvas(modifier = Modifier.size(8.dp)) {
                                            val strokeW = 1.5.dp.toPx()
                                            val dash = PathEffect.dashPathEffect(floatArrayOf(2.5.dp.toPx(), 2.dp.toPx()))
                                            val stroke = Stroke(width = strokeW, pathEffect = dash)
                                            if (c.isSquareLook) {
                                                drawRect(
                                                    color = c.textMuted,
                                                    topLeft = Offset(strokeW / 2f, strokeW / 2f),
                                                    size = Size(size.width - strokeW, size.height - strokeW),
                                                    style = stroke
                                                )
                                            } else {
                                                drawCircle(
                                                    color = c.textMuted,
                                                    radius = (size.minDimension - strokeW) / 2f,
                                                    style = stroke
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text("›", color = c.textFaint, fontSize = 13.sp)
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .alpha(if (running || saving) 0.6f else 1f)
                                    .clip(c.shape(999.dp))
                                    .drawBehind {
                                        val strokeW = 1.5.dp.toPx()
                                        val dash = PathEffect.dashPathEffect(floatArrayOf(3.5.dp.toPx(), 3.dp.toPx()))
                                        val stroke = Stroke(width = strokeW, pathEffect = dash)
                                        if (c.isSquareLook) {
                                            drawRect(
                                                color = c.accent,
                                                topLeft = Offset(strokeW / 2f, strokeW / 2f),
                                                size = Size(size.width - strokeW, size.height - strokeW),
                                                style = stroke
                                            )
                                        } else {
                                            drawCircle(
                                                color = c.accent,
                                                radius = (size.minDimension - strokeW) / 2f,
                                                style = stroke
                                            )
                                        }
                                    }
                                    .clickable(enabled = !running && !saving) {
                                        if (!editing) routingEngine.editRoute(key, hops)
                                        picking = RelayPickTarget(PickMode.BEFORE, hops.size)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                OmmeshIcon(OmmeshIcons.Plus, tint = c.accent, size = 14.dp)
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text("›", color = c.textFaint, fontSize = 13.sp)
                            Text(name, color = c.textMuted, fontSize = 13.sp)
                        }
                    }

                    // Terrain-blocked leg warnings while editing (lean borderless `.tool-warn`)
                    if (editing && blockedLegs.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            blockedLegs.forEach { leg ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(c.shape(6.dp))
                                        .clickable { onOpenLos(leg.from, leg.to, null) }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OmmeshIcon(OmmeshIcons.Alert, tint = c.danger, size = 16.dp)
                                    Text(
                                        text = i18n("tools.route.legBlocked", "from" to leg.from.name, "to" to leg.to.name),
                                        color = c.danger,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 13.dp)
                                }
                            }
                        }
                    }

                    if (editing && draftPing != null) {
                        val names = pingNamesAlong(draftPing, contact, snapshot.contacts)
                        val relays = pingRelaysOf(draftPing)
                        val reach = if (draftPing.targetInChain) null else if (relays.isNotEmpty()) names.getOrNull(names.lastIndex - 1) else null
                        CheckResultCard(
                            p = draftPing,
                            names = names,
                            reach = reach,
                            placed = contactLosEnd(contact) != null,
                            contacts = snapshot.contacts,
                            onLeg = { idx ->
                                pingLegEnds(draftPing, contact, snapshot, idx)?.let { (a, b) ->
                                    onOpenLos(a, b, RoutingEngine.measuredLegs(draftPing).getOrNull(idx))
                                }
                            }
                        )
                    }

                    if (editing) {
                        Text(
                            text = i18n("tools.route.hintEditing"),
                            color = c.textMuted,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }
            OmmeshRowDivider()

            // 4. Always flood
            RouteModeRow(
                label = i18n("tools.route.alwaysFlood"),
                hint = i18n(if (messaged) "tools.route.mode.floodHint" else "tools.route.mode.floodRequestsHint"),
                checked = shownMode == RouteMode.FLOOD,
                enabled = online && !running && !saving,
                onClick = { pickMode(RouteMode.FLOOD) }
            )
        }

        if (isNode && !editing) {
            OmmeshGroup(
                title = i18n("tools.route.wayBack"),
                note = if (signedIn) null else i18n("tools.route.wayBackSignIn")
            ) {
                OmmeshActionRow(
                    icon = OmmeshIcons.Refresh,
                    label = i18n("node.console.relearn"),
                    value = if (relearnBusy) relearnCountdown else null,
                    air = true,
                    busy = relearnBusy,
                    disabled = !online || !signedIn || running || saving,
                    onClick = { triggerRelearn() }
                )
            }
        }

        if (relaysItself && !editing) {
            OmmeshGroup {
                OmmeshLinkRow(
                    icon = OmmeshIcons.Radio,
                    label = i18n("tools.route.checkFrom"),
                    hint = i18n("tools.route.checkFromHint"),
                    onClick = { routingEngine.openSpan(key) }
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Users,
                    label = i18n("tools.nb.title", "name" to name),
                    onClick = { routingEngine.openNeighbours(key) }
                )
            }
        }
    }

    if (relearnSheetOpen && onSendLogin != null) {
        NodeSignInSheet(
            contact = contact,
            online = online,
            login = login,
            remoteActive = snapshot.remoteActive,
            relearn = true,
            onSendLogin = { pwd -> onSendLogin(contact.publicKey, pwd) },
            onRelearnReturnPath = onRelearnReturnPath?.let { fn -> { pwd -> fn(contact.publicKey, pwd) } },
            onSignedIn = {
                relearnSheetOpen = false
                onToast(OmmeshI18n.t("node.console.relearned", "name" to name, lang = lang))
            },
            onDismiss = { relearnSheetOpen = false }
        )
    }

    // Hop action menu (Replace / Insert before / Remove)
    val activeHopIdx = hopActionIndex
    if (activeHopIdx != null && activeHopIdx in hops.indices) {
        ModalBottomSheet(
            onDismissRequest = { hopActionIndex = null },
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
                    text = hopName(hops[activeHopIdx]),
                    color = c.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    OmmeshLinkRow(
                        label = i18n("tools.route.hop.replace"),
                        showChevron = false,
                        onClick = {
                            hopActionIndex = null
                            picking = RelayPickTarget(PickMode.REPLACE, activeHopIdx)
                        }
                    )
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        label = i18n("tools.route.hop.before"),
                        showChevron = false,
                        onClick = {
                            hopActionIndex = null
                            picking = RelayPickTarget(PickMode.BEFORE, activeHopIdx)
                        }
                    )
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        label = i18n("tools.route.hop.remove"),
                        danger = true,
                        showChevron = false,
                        onClick = {
                            hopActionIndex = null
                            val next = hops.filterIndexed { i, _ -> i != activeHopIdx }
                            routingEngine.editRoute(key, next)
                        }
                    )
                }
            }
        }
    }

    // Relay Picker ModalBottomSheet (`RelayPicker` in RouteSheet.tsx)
    val activePick = picking
    if (activePick != null) {
        RelayPickerSheet(
            target = contact,
            hops = hops,
            pickTarget = activePick,
            sizeBytes = sizeBytes,
            snapshot = snapshot,
            routingEngine = routingEngine,
            hopName = ::hopName,
            onPick = { pickedKey ->
                val next = hops.toMutableList()
                if (activePick.mode == PickMode.REPLACE && activePick.index in next.indices) {
                    next[activePick.index] = pickedKey
                } else {
                    next.add(activePick.index.coerceIn(0, next.size), pickedKey)
                }
                picking = null
                routingEngine.editRoute(key, next)
            },
            onDismiss = { picking = null }
        )
    }

    // Route settings menu (per-contact expiration timer)
    if (settingsMenuOpen) {
        val ownReset = snapshot.routing.contacts[key]?.resetAfterMin
        val defaultLimitText = limitLabelRu(snapshot.routing.resetAfterMin)
        ModalBottomSheet(
            onDismissRequest = { settingsMenuOpen = false },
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
                    text = i18n("tools.route.settings"),
                    color = c.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                )
                OmmeshGroup(onSheet = true) {
                    OmmeshChoiceRow(
                        label = i18n("chats.notices.default", "level" to defaultLimitText),
                        checked = ownReset == null,
                        onSelect = {
                            routingEngine.setRouteReset(key, null, followDefault = true)
                            settingsMenuOpen = false
                        }
                    )
                    ROUTE_LIMIT_OPTIONS.forEach { opt ->
                        OmmeshRowDivider()
                        val selected = if (opt == null) ownReset == 0 else ownReset == opt
                        OmmeshChoiceRow(
                            label = limitLabelRu(opt),
                            checked = selected,
                            onSelect = {
                                routingEngine.setRouteReset(key, opt, followDefault = false)
                                settingsMenuOpen = false
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ToolSheetHeader(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OmmeshIconButton(onClick = onBack) {
            OmmeshIcon(OmmeshIcons.Back, tint = c.textMuted, size = 18.dp)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = c.text,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = c.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) trailing()
    }
}

@Composable
private fun RouteModeRow(
    label: String,
    hint: String?,
    checked: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    acts: (@Composable () -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = label,
                color = c.text,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Normal,
                modifier = Modifier.weight(1f)
            )
            if (acts != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    acts()
                }
            }
            Box(modifier = Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                if (checked) {
                    OmmeshIcon(OmmeshIcons.Check, tint = c.accent, size = 16.dp)
                }
            }
        }
        if (!hint.isNullOrBlank()) {
            Text(
                text = hint,
                color = c.textFaint,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun SmallIconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    primary: Boolean = false,
    enabled: Boolean = true,
    busy: Boolean = false,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val isClassic = c.look == ThemeLook.CLASSIC
    val shape = c.shape(4.dp)
    val bg = when {
        primary -> c.accent
        isClassic -> c.panel
        else -> c.elevated
    }
    Box(
        modifier = Modifier
            .size(24.dp)
            .alpha(if (enabled || busy) 1f else 0.45f)
            .clip(shape)
            .background(bg)
            .let { m ->
                when {
                    isClassic -> m.ommeshClassicRaised(c)
                    !primary -> m.border(1.dp, c.borderStrong, shape)
                    else -> m
                }
            }
            .clickable(enabled = enabled && !busy, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (busy) {
            OmmeshSpinner(size = 12.dp, color = if (primary) c.accentContrast else c.accent)
        } else {
            OmmeshIcon(
                icon,
                tint = if (primary) c.accentContrast else c.text,
                size = 16.dp
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RelayPickerSheet(
    target: ContactRecord,
    hops: List<String>,
    pickTarget: RelayPickTarget,
    sizeBytes: Int,
    snapshot: SessionSnapshot,
    routingEngine: RoutingEngine,
    hopName: (String) -> String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    var query by remember { mutableStateOf("") }
    val prev = if (pickTarget.index == 0) LinkGraph.SELF else hops.getOrElse(pickTarget.index - 1) { LinkGraph.SELF }
    val prevName = if (prev == LinkGraph.SELF) null else hopName(prev)
    var choices by remember { mutableStateOf(LinkGraph.RelayChoices(emptyList(), emptyList())) }
    LaunchedEffect(routingEngine, snapshot.contacts, snapshot.nodeNeighbours, prev, target.publicKey, hops, query, sizeBytes) {
        choices = withContext(Dispatchers.Default) {
            routingEngine.relayChoices(
                prev = prev,
                target = target.publicKey,
                taken = hops,
                query = query,
                sizeBytes = sizeBytes,
                contacts = snapshot.contacts
            )
        }
    }
    val title = when {
        pickTarget.mode == PickMode.REPLACE -> i18n("tools.route.pick.instead", "name" to hopName(hops.getOrElse(pickTarget.index) { "" }))
        pickTarget.index < hops.size -> i18n("tools.route.pick.before", "name" to hopName(hops[pickTarget.index]))
        prevName != null -> i18n("tools.route.pick.after", "name" to prevName)
        else -> i18n("tools.route.pick.afterYou")
    }
    val targetName = target.name.ifBlank { target.publicKey.take(8) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.elevated,
        contentColor = c.text,
        shape = c.sheetShape(),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OmmeshSheetGrab()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    color = c.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                OmmeshIconButton(onClick = onDismiss) {
                    OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                }
            }
            Box(modifier = Modifier.padding(horizontal = 12.dp)) {
                OmmeshSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = i18n("tools.route.pick.find"),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (choices.near.isEmpty() && choices.rest.isEmpty()) {
                Text(
                    text = i18n(if (query.isNotBlank()) "tools.route.pick.noneNamed" else "tools.route.pick.none"),
                    color = c.textMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    if (choices.near.isNotEmpty()) {
                        item {
                            Text(
                                text = (if (prevName != null) {
                                    i18n("tools.route.pick.near", "name" to prevName)
                                } else {
                                    i18n("tools.route.pick.nearYou")
                                }).uppercase(),
                                color = c.textFaint,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                        items(choices.near, key = { "near_${it.key}" }) { ch ->
                            RelayChoiceRow(ch, targetName, sizeBytes) { onPick(ch.key) }
                        }
                    }
                    if (choices.rest.isNotEmpty()) {
                        if (choices.near.isNotEmpty()) {
                            item {
                                Text(
                                    text = i18n("tools.route.pick.rest").uppercase(),
                                    color = c.textFaint,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp)
                                )
                            }
                        }
                        items(choices.rest, key = { "rest_${it.key}" }) { ch ->
                            RelayChoiceRow(ch, targetName, sizeBytes) { onPick(ch.key) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RelayChoiceRow(
    choice: LinkGraph.RelayChoice,
    targetName: String,
    sizeBytes: Int,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val nearEndText = if (choice.nearEnd) {
        OmmeshI18n.t("tools.route.pick.nearEnd", "name" to targetName, lang = lang)
    } else null
    val restBits = buildList {
        if (!choice.placed) add(OmmeshI18n.t("tools.route.offMap", lang = lang))
        val adv = choice.contact?.heardAtSecs ?: 0L
        if (adv > 0L) add(OmmeshI18n.t("tools.route.pick.heard", "time" to formatAgo(adv), lang = lang))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OmmeshAvatar(
            name = choice.contact?.name?.ifBlank { choice.key.take(6) } ?: choice.key.take(6),
            size = 32.dp,
            nodeType = 2
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = choice.contact?.name?.ifBlank { choice.key.take(8) } ?: i18n("tools.route.pick.unknown"),
                color = c.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (nearEndText != null || restBits.isNotEmpty()) {
                val subText = buildAnnotatedString {
                    if (nearEndText != null) {
                        withStyle(SpanStyle(color = c.accent, fontWeight = FontWeight.SemiBold)) {
                            append(nearEndText)
                        }
                        if (restBits.isNotEmpty()) {
                            append(" · ")
                        }
                    }
                    if (restBits.isNotEmpty()) {
                        append(restBits.joinToString(" · "))
                    }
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
        Text(
            text = choice.key.take(sizeBytes * 2).uppercase(),
            color = c.textFaint,
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

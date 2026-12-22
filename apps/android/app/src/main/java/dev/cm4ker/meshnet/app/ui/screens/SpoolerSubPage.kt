package dev.cm4ker.meshnet.app.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.McepFeatures
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.model.SpoolerParsers
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshChoiceRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshInfoRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.formatAgoMs
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import kotlinx.coroutines.delay
import java.util.Locale

private const val PREFS_SPOOLER = "ommesh_spooler_prefs"

internal fun readMainSpoolerKey(context: Context, radioKey: String?): String? {
    if (radioKey.isNullOrBlank()) return null
    return context.getSharedPreferences(PREFS_SPOOLER, Context.MODE_PRIVATE)
        .getString("main_${radioKey.lowercase(Locale.ROOT)}", null)
        ?.takeIf { it.isNotBlank() }
}

internal fun writeMainSpoolerKey(context: Context, radioKey: String?, nodeKey: String?) {
    if (radioKey.isNullOrBlank()) return
    val ed = context.getSharedPreferences(PREFS_SPOOLER, Context.MODE_PRIVATE).edit()
    val k = "main_${radioKey.lowercase(Locale.ROOT)}"
    if (nodeKey.isNullOrBlank()) ed.remove(k) else ed.putString(k, nodeKey.lowercase(Locale.ROOT))
    ed.apply()
}

internal fun spoolerCandidates(
    snapshot: SessionSnapshot,
    mainKey: String?
): Pair<List<ContactRecord>, List<ContactRecord>> {
    val spoolers = mutableListOf<ContactRecord>()
    val others = mutableListOf<ContactRecord>()
    for (c in snapshot.contacts) {
        if (c.type != 2) continue
        val lk = c.publicKey.lowercase(Locale.ROOT)
        if (SpoolerParsers.isNodeSpooler(snapshot, c) || lk == mainKey) spoolers.add(c)
        else others.add(c)
    }
    val cmp = compareBy<ContactRecord>({ it.publicKey.lowercase(Locale.ROOT) != mainKey }, { (it.name.ifBlank { it.publicKey }).lowercase(Locale.ROOT) })
    spoolers.sortWith(cmp)
    others.sortWith(cmp)
    return spoolers to others
}

/** Settings › Archive (Spooler) page for choosing the main spooler and managing companion catch-up. */
@Composable
internal fun SpoolerSubPage(snapshot: SessionSnapshot, controller: OmmeshController?) {
    val context = LocalContext.current
    val lang = LocalOmmeshLang.current
    val online = snapshot.status == SessionStatus.READY && snapshot.selfInfo != null
    val selfKey = snapshot.selfInfo?.publicKey
    var mainKey by remember(selfKey) { mutableStateOf(readMainSpoolerKey(context, selfKey)) }
    val (spoolers, others) = remember(snapshot.contacts, snapshot.nodeMcrs, snapshot.consoles, mainKey) {
        spoolerCandidates(snapshot, mainKey)
    }
    val allRepeaters = spoolers + others
    val preferred = mainKey?.let { mk -> allRepeaters.firstOrNull { it.publicKey.equals(mk, ignoreCase = true) } }
        ?: spoolers.firstOrNull()
    val status = remember(snapshot.consoles, snapshot.selfInfo?.publicKey) { SpoolerParsers.latestCatchupStatus(snapshot) }

    LaunchedEffect(online) {
        if (online) controller?.runOwnCli("catchup status")
    }
    LaunchedEffect(online, status?.active) {
        while (online && status?.active == true) {
            delay(2_000)
            controller?.runOwnCli("catchup status")
        }
    }

    OmmeshGroup(
        title = i18n("radio.spooler.mainGroup"),
        note = i18n("radio.spooler.mainNote")
    ) {
        OmmeshChoiceRow(
            label = i18n("radio.spooler.mainAuto"),
            checked = mainKey == null,
            onSelect = {
                mainKey = null
                writeMainSpoolerKey(context, selfKey, null)
            }
        )
        allRepeaters.forEach { rep ->
            val lk = rep.publicKey.lowercase(Locale.ROOT)
            val st = SpoolerParsers.latestSpoolerStats(snapshot, lk)
            OmmeshRowDivider()
            OmmeshChoiceRow(
                label = rep.name.ifBlank { rep.publicKey.take(12) },
                hint = st?.let { "${it.dm + it.grp} · ${it.fillPct}% · TTL ${it.ttlH} ч" },
                checked = mainKey == lk,
                onSelect = {
                    mainKey = lk
                    writeMainSpoolerKey(context, selfKey, lk)
                }
            )
        }
    }

    OmmeshGroup(title = i18n("radio.spooler.statusGroup")) {
        OmmeshInfoRow(
            label = i18n("radio.spooler.stateLabel"),
            value = if (status?.active == true) {
                OmmeshI18n.t("radio.spooler.stateRunning", "page" to maxOf(1, status.page), lang = lang)
            } else {
                i18n("radio.spooler.stateIdle")
            }
        )
        if (status != null) {
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.received"), value = status.rxItems.toString())
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.remaining"), value = status.remaining.toString())
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.cursor"), value = "${status.ram} / ${status.flash}", mono = true)
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.deferred"), value = status.deferred.toString())
        }
        OmmeshRowDivider()
        if (status?.active == true) {
            OmmeshActionRow(
                label = i18n("radio.spooler.stopNow"),
                danger = true,
                disabled = !online,
                onClick = {
                    controller?.runOwnCli("catchup stop")
                    controller?.runOwnCli("catchup status")
                }
            )
        } else {
            OmmeshActionRow(
                label = i18n("radio.spooler.fetchNow"),
                air = true,
                disabled = !online || preferred == null,
                onClick = {
                    val pfx = preferred?.publicKey?.take(12)
                    controller?.runOwnCli(if (pfx != null) "catchup $pfx" else "catchup")
                    controller?.runOwnCli("catchup status")
                }
            )
        }
        if ((status?.deferred ?: 0) > 0) {
            OmmeshRowDivider()
            OmmeshActionRow(
                label = i18n("radio.spooler.retryDeferred"),
                disabled = !online,
                onClick = {
                    controller?.runOwnCli("catchup retry")
                    controller?.runOwnCli("catchup status")
                }
            )
        }
        OmmeshRowDivider()
        OmmeshActionRow(
            label = i18n("radio.spooler.refresh"),
            disabled = !online,
            onClick = { controller?.runOwnCli("catchup status") }
        )
    }
}

/** Compact archive telemetry & action card rendered inside Repeater profiles. */
@Composable
internal fun SpoolerArchiveCard(
    snapshot: SessionSnapshot?,
    contact: ContactRecord,
    online: Boolean,
    signedIn: Boolean,
    onSendCli: ((String) -> Unit)?,
    onRunOwnCli: ((String) -> Unit)?,
    onToast: (String) -> Unit
) {
    if (contact.type != 2 || snapshot == null) return
    val lang = LocalOmmeshLang.current
    val k = contact.publicKey.lowercase(Locale.ROOT)
    val isSpooler = SpoolerParsers.isNodeSpooler(snapshot, contact)
    val st = SpoolerParsers.latestSpoolerStats(snapshot, k)
    val show = isSpooler || st != null || snapshot.nodeMcrs[k] != null ||
        dev.cm4ker.meshnet.app.model.isMcepFirmwareVersion(snapshot.ownerInfo[k]?.firmware)
    if (!show) return

    val canCatchup = isSpooler && snapshot.mcrs?.hasFeature(McepFeatures.SPOOLER_CLIENT, 1) == true && onRunOwnCli != null
    val title = if (st != null && st.atMs > 0L) {
        OmmeshI18n.t("node.spooler.titleAgo", "time" to formatAgoMs(st.atMs), lang = lang)
    } else {
        i18n("node.spooler.title")
    }
    val note = when {
        st?.needsFormat == true -> i18n("node.spooler.needsFormat")
        st != null && st.enabled && !st.timesync -> i18n("node.spooler.noClock")
        else -> null
    }
    val displayName = contact.name.ifBlank { contact.publicKey.take(12) }

    OmmeshGroup(title = title, note = note) {
        if (st != null) {
            OmmeshInfoRow(
                label = i18n("node.spooler.total"),
                value = "${st.dm + st.grp} (${OmmeshI18n.t("node.spooler.dmGrp", "dm" to st.dm, "grp" to st.grp, lang = lang)})"
            )
            OmmeshRowDivider()
            OmmeshInfoRow(
                label = i18n("node.spooler.fill"),
                value = "${st.fillPct}% · ${OmmeshI18n.t("node.spooler.ttlValue", "hours" to st.ttlH, lang = lang)}"
            )
            OmmeshRowDivider()
            OmmeshInfoRow(
                label = i18n("node.spooler.mode"),
                value = when {
                    st.needsFormat -> i18n("node.spooler.needsFormatShort")
                    !st.enabled -> i18n("node.spooler.disabled")
                    st.mode == "acl" -> i18n("node.spooler.modeAcl")
                    else -> i18n("node.spooler.modePublic")
                }
            )
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("node.spooler.served"), value = st.served.toString())
        }
        if (canCatchup) {
            if (st != null) OmmeshRowDivider()
            OmmeshActionRow(
                label = i18n("node.spooler.catchupRow"),
                hint = i18n("node.spooler.catchupHint"),
                air = true,
                disabled = !online,
                onClick = {
                    onRunOwnCli?.invoke("catchup ${contact.publicKey.take(12)}")
                    onRunOwnCli?.invoke("catchup status")
                    onToast(OmmeshI18n.t("mesh.profile.catchupStarted", "name" to displayName, lang = lang))
                }
            )
        }
        if (signedIn && onSendCli != null) {
            if (st != null || canCatchup) OmmeshRowDivider()
            OmmeshActionRow(
                label = if (st != null) i18n("node.readings.refresh") else i18n("node.spooler.askStats"),
                hint = i18n("node.spooler.statsHint"),
                air = true,
                disabled = !online,
                onClick = { onSendCli("spooler stats") }
            )
        }
    }
}

/** Live Catch-Up strip for Android `ChatsScreen`. */
@Composable
internal fun CatchUpStripAndroid(
    snapshot: SessionSnapshot,
    onRunOwnCli: ((String) -> Unit)?
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    if (snapshot.mcrs?.hasFeature(McepFeatures.SPOOLER_CLIENT, 1) != true || onRunOwnCli == null) return
    val status = remember(snapshot.consoles, snapshot.selfInfo?.publicKey) { SpoolerParsers.latestCatchupStatus(snapshot) }
    val online = snapshot.status == SessionStatus.READY

    LaunchedEffect(online, status?.active) {
        while (online && status?.active == true) {
            delay(2_000)
            onRunOwnCli("catchup status")
        }
    }

    if (status == null || (!status.active && status.deferred == 0)) return
    val text = if (status.active) {
        val page = maxOf(1, status.page)
        if (status.remaining > 0) {
            OmmeshI18n.t("chats.catchup.activeRem", "name" to "Spooler", "page" to page, "rx" to status.rxItems, "rem" to status.remaining, lang = lang)
        } else {
            OmmeshI18n.t("chats.catchup.active", "name" to "Spooler", "page" to page, "rx" to status.rxItems, lang = lang)
        }
    } else {
        OmmeshI18n.t("chats.catchup.deferred", count = status.deferred, lang = lang)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(c.shape(10.dp))
            .background(if (status.active) c.panel else c.warningSubtle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = text, color = c.text, fontSize = 12.5.sp, lineHeight = 16.sp)
            if (status.active) {
                val tot = status.rxItems + status.remaining
                val frac = if (tot > 0) (status.rxItems.toFloat() / tot.toFloat()).coerceIn(0.08f, 1f) else 0.25f
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(c.shape(2.dp))
                        .background(c.borderStrong)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(4.dp)
                            .background(c.accent)
                    )
                }
            }
        }
        if (status.active) {
            Text(
                text = i18n("chats.catchup.stop"),
                color = c.accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clickable {
                        onRunOwnCli("catchup stop")
                        onRunOwnCli("catchup status")
                    }
                    .padding(vertical = 4.dp)
            )
        } else if (status.deferred > 0) {
            Text(
                text = i18n("chats.catchup.retry"),
                color = c.accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clickable {
                        onRunOwnCli("catchup retry")
                        onRunOwnCli("catchup status")
                    }
                    .padding(vertical = 4.dp)
            )
        }
    }
}

/** Bottom sheet opened by the Chats header Archive button to pick a Repeater · Spooler. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CatchUpPickerSheet(
    snapshot: SessionSnapshot,
    onDismiss: () -> Unit,
    onPick: (ContactRecord) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val mainKey = remember(snapshot.selfInfo?.publicKey) { readMainSpoolerKey(context, snapshot.selfInfo?.publicKey) }
    val (spoolers, others) = remember(snapshot.contacts, snapshot.nodeMcrs, snapshot.consoles, mainKey) {
        spoolerCandidates(snapshot, mainKey)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.elevated,
        shape = c.sheetShape(),
        dragHandle = { OmmeshSheetGrab() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = i18n("chats.catchup.sheetTitle"),
                color = c.text,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Text(
                text = i18n("chats.catchup.sheetHint"),
                color = c.textMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            if (spoolers.isEmpty() && others.isEmpty()) {
                Text(
                    text = i18n("chats.catchup.none"),
                    color = c.textMuted,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                )
            } else {
                if (spoolers.isNotEmpty()) {
                    OmmeshGroup(title = i18n("chats.catchup.knownSpoolers")) {
                        spoolers.forEachIndexed { idx, rep ->
                            if (idx > 0) OmmeshRowDivider()
                            val lk = rep.publicKey.lowercase(Locale.ROOT)
                            val st = SpoolerParsers.latestSpoolerStats(snapshot, lk)
                            val meta = listOfNotNull(
                                if (lk == mainKey) i18n("chats.catchup.mainBadge") else null,
                                st?.let { "${it.dm + it.grp} · ${it.fillPct}%" }
                            ).joinToString(" · ").takeIf { it.isNotEmpty() }
                            OmmeshLinkRow(
                                label = rep.name.ifBlank { rep.publicKey.take(12) },
                                value = meta,
                                leading = { OmmeshAvatar(name = rep.name.ifBlank { rep.publicKey.take(8) }, size = 26.dp, nodeType = 2, spooler = true) },
                                onClick = {
                                    onDismiss()
                                    onPick(rep)
                                }
                            )
                        }
                    }
                }
                if (others.isNotEmpty()) {
                    OmmeshGroup(title = i18n("chats.catchup.otherRepeaters")) {
                        others.forEachIndexed { idx, rep ->
                            if (idx > 0) OmmeshRowDivider()
                            OmmeshLinkRow(
                                label = rep.name.ifBlank { rep.publicKey.take(12) },
                                leading = { OmmeshAvatar(name = rep.name.ifBlank { rep.publicKey.take(8) }, size = 26.dp, nodeType = 2) },
                                onClick = {
                                    onDismiss()
                                    onPick(rep)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

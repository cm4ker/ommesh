package dev.cm4ker.meshnet.app.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val PREFS_SPOOLER = "ommesh_spooler_prefs"

internal enum class CatchupWindowOption(val mode: String, val maxAgeS: Int, val labelKey: String) {
    AUTO("auto", 0, "chats.catchup.winAuto"),
    H2("window", 2 * 3600, "chats.catchup.win2h"),
    H12("window", 12 * 3600, "chats.catchup.win12h"),
    H24("window", 24 * 3600, "chats.catchup.win24h"),
    H72("window", 72 * 3600, "chats.catchup.win72h"),
}

private fun formatRangeTs(oldestTs: Long, newestTs: Long): String {
    val calA = Calendar.getInstance().apply { timeInMillis = oldestTs * 1000L }
    val calB = Calendar.getInstance().apply { timeInMillis = newestTs * 1000L }
    val sameDay = calA.get(Calendar.YEAR) == calB.get(Calendar.YEAR) &&
        calA.get(Calendar.DAY_OF_YEAR) == calB.get(Calendar.DAY_OF_YEAR)
    val hm = SimpleDateFormat("HH:mm", Locale.US)
    if (sameDay) {
        return "${hm.format(Date(oldestTs * 1000L))}–${hm.format(Date(newestTs * 1000L))}"
    }
    val dhm = SimpleDateFormat("dd.MM HH:mm", Locale.US)
    return "${dhm.format(Date(oldestTs * 1000L))}–${dhm.format(Date(newestTs * 1000L))}"
}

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
    val cmp = compareBy<ContactRecord>(
        { it.publicKey.lowercase(Locale.ROOT) != mainKey },
        { (it.name.ifBlank { it.publicKey }).lowercase(Locale.ROOT) }
    )
    spoolers.sortWith(cmp)
    others.sortWith(cmp)
    return spoolers to others
}

/** Settings › Archive (Spooler) page for choosing the main spooler and managing catch-up. */
@Composable
internal fun SpoolerSubPage(snapshot: SessionSnapshot, controller: OmmeshController?) {
    val context = LocalContext.current
    val lang = LocalOmmeshLang.current
    val online = snapshot.status == SessionStatus.READY && snapshot.selfInfo != null
    val direct = snapshot.mcrs?.supportsSpoolerDirect == true
    val selfKey = snapshot.selfInfo?.publicKey
    var mainKey by remember(selfKey) { mutableStateOf(readMainSpoolerKey(context, selfKey)) }
    val (spoolers, others) = remember(snapshot.contacts, snapshot.nodeMcrs, snapshot.consoles, mainKey) {
        spoolerCandidates(snapshot, mainKey)
    }
    val allRepeaters = spoolers + others
    val preferred = mainKey?.let { mk -> allRepeaters.firstOrNull { it.publicKey.equals(mk, ignoreCase = true) } }
        ?: spoolers.firstOrNull()
    val legacyStatus = remember(snapshot.consoles, snapshot.selfInfo?.publicKey) { SpoolerParsers.latestCatchupStatus(snapshot) }
    val sync = snapshot.mcspSync
    val cursor = preferred?.let { snapshot.mcspState.spoolers[it.publicKey.lowercase(Locale.ROOT)] }

    LaunchedEffect(online, direct) {
        if (online && !direct) controller?.runOwnCli("catchup status")
    }
    LaunchedEffect(online, direct, legacyStatus?.active) {
        while (online && !direct && legacyStatus?.active == true) {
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

    OmmeshGroup(
        title = i18n("radio.spooler.statusGroup"),
        note = if (direct) i18n("radio.spooler.directNote") else null
    ) {
        val isActive = if (direct) sync.active else legacyStatus?.active == true
        val activePage = if (direct) maxOf(1, sync.pages) else maxOf(1, legacyStatus?.page ?: 1)
        OmmeshInfoRow(
            label = i18n("radio.spooler.stateLabel"),
            value = if (isActive) {
                OmmeshI18n.t("radio.spooler.stateRunning", "page" to activePage, lang = lang)
            } else {
                i18n("radio.spooler.stateIdle")
            }
        )
        if (direct) {
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.modeLabel"), value = i18n("radio.spooler.modeDirect"))
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.knownHashes"), value = snapshot.mcspState.knownHashesCount.toString())
            if (cursor != null && cursor.covered.isNotEmpty()) {
                OmmeshRowDivider()
                OmmeshInfoRow(
                    label = i18n("radio.spooler.coveredRanges"),
                    value = cursor.covered.joinToString(", ") { (lo, hi) -> "$lo–$hi" },
                    mono = true
                )
            }
        } else if (legacyStatus != null) {
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.received"), value = legacyStatus.rxItems.toString())
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.remaining"), value = legacyStatus.remaining.toString())
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.cursor"), value = "${legacyStatus.ram} / ${legacyStatus.flash}", mono = true)
            OmmeshRowDivider()
            OmmeshInfoRow(label = i18n("radio.spooler.deferred"), value = legacyStatus.deferred.toString())
        }
        OmmeshRowDivider()
        if (isActive) {
            OmmeshActionRow(
                label = i18n("radio.spooler.stopNow"),
                danger = true,
                disabled = !online,
                onClick = {
                    if (direct) {
                        controller?.stopMcspSync()
                    } else {
                        controller?.runOwnCli("catchup stop")
                        controller?.runOwnCli("catchup status")
                    }
                }
            )
        } else {
            OmmeshActionRow(
                label = i18n("radio.spooler.fetchNow"),
                air = true,
                disabled = !online || preferred == null,
                onClick = {
                    val target = preferred ?: return@OmmeshActionRow
                    if (direct) {
                        controller?.startMcspSync(target.publicKey, "auto", 0)
                    } else {
                        controller?.runOwnCli("catchup ${target.publicKey.take(12)}")
                        controller?.runOwnCli("catchup status")
                    }
                }
            )
        }
        if (direct && !isActive && cursor?.hasOlder == true && preferred != null) {
            OmmeshRowDivider()
            OmmeshActionRow(
                label = i18n("radio.spooler.loadOlder"),
                air = true,
                disabled = !online,
                onClick = { controller?.startMcspSync(preferred.publicKey, "older", 0) }
            )
        }
        if (direct && cursor != null && preferred != null) {
            OmmeshRowDivider()
            OmmeshActionRow(
                label = i18n("radio.spooler.resetCursor"),
                onClick = { controller?.resetMcspCursor(preferred.publicKey) }
            )
        }
        if (!direct && (legacyStatus?.deferred ?: 0) > 0) {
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
        if (!direct) {
            OmmeshRowDivider()
            OmmeshActionRow(
                label = i18n("radio.spooler.refresh"),
                disabled = !online,
                onClick = { controller?.runOwnCli("catchup status") }
            )
        }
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
    onStartMcspSync: ((String, String, Int) -> Unit)? = null,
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

    val direct = snapshot.mcrs?.supportsSpoolerDirect == true
    val canCatchup = isSpooler && (
        (direct && onStartMcspSync != null) ||
            (!direct && snapshot.mcrs?.hasFeature(McepFeatures.SPOOLER_CLIENT, 1) == true && onRunOwnCli != null)
        )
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
                    if (direct && onStartMcspSync != null) {
                        onStartMcspSync(contact.publicKey, "auto", 0)
                    } else {
                        onRunOwnCli?.invoke("catchup ${contact.publicKey.take(12)}")
                        onRunOwnCli?.invoke("catchup status")
                    }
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

/** Live Catch-Up strip for Android `ChatsScreen` (MCSP v2.3 direct + legacy v1 fallback). */
@Composable
internal fun CatchUpStripAndroid(
    snapshot: SessionSnapshot,
    onRunOwnCli: ((String) -> Unit)?,
    onStartMcspSync: ((String, String, Int) -> Unit)? = null,
    onStopMcspSync: (() -> Unit)? = null,
    onDismissMcspSync: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val hasSpoolerClient = snapshot.mcrs?.hasFeature(McepFeatures.SPOOLER_CLIENT, 1) == true
    if (!hasSpoolerClient) return
    val direct = snapshot.mcrs?.supportsSpoolerDirect == true
    val online = snapshot.status == SessionStatus.READY

    if (direct) {
        val sync = snapshot.mcspSync
        if (!sync.active && sync.finishedAt == null) return
        val name = sync.peerName.ifBlank { "Spooler" }

        if (sync.active) {
            val (label, frac) = when (sync.phase) {
                "", "liveHashes" -> OmmeshI18n.t("chats.catchup.starting", "name" to name, lang = lang) to 0.12f
                "scanning" -> {
                    val txt = if (sync.oldestTs != null && sync.newestTs != null && sync.oldestTs > 0 && sync.newestTs > 0) {
                        OmmeshI18n.t(
                            "chats.catchup.scanningRange",
                            "name" to name,
                            "range" to formatRangeTs(sync.oldestTs, sync.newestTs),
                            "missing" to sync.missingTotal,
                            lang = lang
                        )
                    } else {
                        OmmeshI18n.t(
                            "chats.catchup.scanning",
                            "name" to name,
                            "pages" to maxOf(1, sync.pages),
                            "missing" to sync.missingTotal,
                            lang = lang
                        )
                    }
                    txt to (0.16f + sync.pages * 0.08f).coerceAtMost(0.48f)
                }
                else -> {
                    val tot = maxOf(1, sync.missingTotal)
                    val txt = OmmeshI18n.t(
                        "chats.catchup.fetching",
                        "name" to name,
                        "fetched" to sync.fetchedItems,
                        "total" to tot,
                        lang = lang
                    )
                    txt to (0.50f + (sync.fetchedItems.toFloat() / tot.toFloat()) * 0.50f).coerceIn(0.50f, 1f)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(c.shape(10.dp))
                    .background(c.panel)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (sync.historyGap) "$label · ${i18n("chats.catchup.gap")}" else label,
                        color = c.text,
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp
                    )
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
                Text(
                    text = i18n("chats.catchup.stop"),
                    color = c.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clickable { onStopMcspSync?.invoke() }
                        .padding(vertical = 4.dp)
                )
            }
            return
        }

        // Finished / error summary
        val bg = if (sync.error != null || sync.historyGap) c.warningSubtle else c.accentSubtle
        val text = when {
            sync.error != null -> "${name}: ${sync.error}"
            sync.ingestedCount > 0 -> OmmeshI18n.t(
                "chats.catchup.done",
                "name" to name,
                count = sync.ingestedCount,
                lang = lang
            )
            else -> OmmeshI18n.t("chats.catchup.doneEmpty", "name" to name, lang = lang)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .clip(c.shape(10.dp))
                .background(bg)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (sync.historyGap) "$text · ${i18n("chats.catchup.gap")}" else text,
                color = c.text,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                modifier = Modifier.weight(1f)
            )
            if (sync.hasOlder && !sync.peerKey.isNullOrBlank() && online && onStartMcspSync != null) {
                Text(
                    text = i18n("chats.catchup.older"),
                    color = c.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clickable { onStartMcspSync(sync.peerKey, "older", 0) }
                        .padding(vertical = 4.dp)
                )
            }
            OmmeshIconButton(onClick = { onDismissMcspSync?.invoke() }) {
                OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 15.dp, contentDescription = i18n("common.close"))
            }
        }
        return
    }

    // Legacy v1 CLI catch-up strip
    if (onRunOwnCli == null) return
    val status = remember(snapshot.consoles, snapshot.selfInfo?.publicKey) { SpoolerParsers.latestCatchupStatus(snapshot) }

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

/** Bottom sheet opened by the Chats header Archive button to pick time window & Repeater · Spooler. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CatchUpPickerSheet(
    snapshot: SessionSnapshot,
    onDismiss: () -> Unit,
    onPick: (ContactRecord, CatchupWindowOption) -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val direct = snapshot.mcrs?.supportsSpoolerDirect == true
    var selectedWindow by remember { mutableStateOf(CatchupWindowOption.AUTO) }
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
                text = i18n(if (direct) "chats.catchup.sheetHintDirect" else "chats.catchup.sheetHint"),
                color = c.textMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            if (direct) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CatchupWindowOption.entries.forEach { opt ->
                        val active = opt == selectedWindow
                        Box(
                            modifier = Modifier
                                .clip(c.shape(12.dp))
                                .background(if (active) c.selected else androidx.compose.ui.graphics.Color.Transparent)
                                .border(1.dp, c.borderStrong, c.shape(12.dp))
                                .clickable { selectedWindow = opt }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = i18n(opt.labelKey),
                                color = if (active) c.text else c.textMuted,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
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
                                    onPick(rep, selectedWindow)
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
                                    onPick(rep, selectedWindow)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

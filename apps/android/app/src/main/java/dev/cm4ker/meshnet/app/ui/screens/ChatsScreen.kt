package dev.cm4ker.meshnet.app.ui.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.location.PlaceFormat
import dev.cm4ker.meshnet.app.model.ChannelRecord
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.MessageRecord
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.NewBuildState
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.session.ReleaseInfo
import dev.cm4ker.meshnet.app.session.UpdateChecker
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.SharedDomainText
import dev.cm4ker.meshnet.app.text.TextFormat
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.ChannelAccess
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshBadge
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshRadioTag
import dev.cm4ker.meshnet.app.ui.components.OmmeshReactionBadge
import dev.cm4ker.meshnet.app.ui.components.OmmeshSearchField
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitch
import dev.cm4ker.meshnet.app.ui.components.OmmeshToastBanner
import dev.cm4ker.meshnet.app.ui.components.channelAccessOf
import dev.cm4ker.meshnet.app.ui.components.copyToClipboard
import dev.cm4ker.meshnet.app.ui.components.formatAgo
import dev.cm4ker.meshnet.app.ui.components.rememberBatteryChemistry
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.OmmeshChromeScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val SEARCH_PAGE_SIZE = 40
private const val TWO_APPS_WINDOW_MS = 5L * 60_000L
private const val KEYLESS_CHANNEL_INDEX = 255
private val MENTION_TOKEN_REGEX = Regex("@\\[([^\\]]+)]")

/**
 * Available APK/app update banner descriptor passed to [ChatsScreen].
 * Bridge from [NewBuildState] via [UpdateReleaseInfo.from].
 */
@Immutable
data class UpdateReleaseInfo(
    val version: String,
    val hasNews: Boolean = false,
    val news: ReleaseInfo? = null
) {
    companion object {
        fun from(state: NewBuildState, nowMs: Long = System.currentTimeMillis()): UpdateReleaseInfo? {
            val latest = state.latest?.takeIf { it.isNotBlank() } ?: return null
            if (!UpdateChecker.isStripShown(state, nowMs)) return null
            return UpdateReleaseInfo(
                version = latest,
                hasNews = state.news != null,
                news = state.news
            )
        }
    }
}

enum class ChatSortOrder(val shortKey: String, val fullKey: String, val storeKey: String) {
    RECENT("chats.order.latestShort", "chats.order.latest", "latest"),
    NAME("chats.order.nameShort", "chats.order.name", "name"),
    UNREAD("chats.order.unreadShort", "chats.order.unread", "unread");

    val shortLabel: String get() = OmmeshI18n.t(shortKey)
    val fullLabel: String get() = OmmeshI18n.t(fullKey)

    companion object {
        fun parse(raw: String?): ChatSortOrder = when (raw?.trim()?.lowercase(Locale.US)) {
            "name" -> NAME
            "unread" -> UNREAD
            else -> RECENT
        }
    }
}

data class ChatListItem(
    val conversationId: String,
    val title: String,
    val isChannel: Boolean,
    val channelAccess: ChannelAccess?,
    val nodeType: Int,
    val isFavourite: Boolean,
    val preview: String,
    val lastTimestamp: Long,
    val unread: Int,
    val hasUnreadReaction: Boolean = false,
    val unreadReactions: Int = if (hasUnreadReaction) 1 else 0,
    val staysListed: Boolean = isChannel
)

internal data class MessageSearchHit(
    val message: MessageRecord,
    val chat: ChatListItem
)

internal fun normalizeBlockedSenders(
    storeBlocked: Set<String>,
    extraBlocked: Set<String>
): Set<String> {
    if (storeBlocked.isEmpty() && extraBlocked.isEmpty()) return emptySet()
    val out = LinkedHashSet<String>(storeBlocked.size + extraBlocked.size)
    out.addAll(storeBlocked)
    for (raw in extraBlocked) {
        AppSettingsStore.normalizeBlockId(raw)?.let { out.add(it) }
    }
    return out
}

internal fun isMessageFromBlockedSender(
    convId: String,
    msg: MessageRecord,
    blocked: Set<String>,
    contactType: Int = 0
): Boolean {
    if (blocked.isEmpty() || msg.direction == MessageDirection.OUT) return false
    msg.roomAuthorPrefix?.let { return AppSettingsStore.roomBlockId(it) in blocked }
    val sender = msg.senderName?.takeIf { it.isNotBlank() } ?: return false
    if (convId.startsWith("ch:")) {
        val id = AppSettingsStore.channelBlockId(sender) ?: return false
        return id in blocked
    }
    if (contactType == 3) {
        // Historical rows have no author prefix; don't infer a key from the display name.
        val nameId = AppSettingsStore.channelBlockId(sender)
        if (nameId != null && nameId in blocked) return true
    }
    return false
}

internal fun foldChatSearchText(raw: String): String {
    if (raw.isEmpty()) return ""
    return SharedDomainText.decodeLookalikes(raw)
        .lowercase(Locale.ROOT)
        .replace('ё', 'е')
}

internal fun buildSearchSnippet(text: String, queryFolded: String, lead: Int = 24): String {
    if (queryFolded.isEmpty()) return text
    val first = foldChatSearchText(text).indexOf(queryFolded)
    if (first < 0 || first <= lead) return text
    val back = (first - 16).coerceAtLeast(0)
    val slice = text.substring(back, first)
    val spaceIdx = slice.indexOfFirst { it.isWhitespace() }
    var from = if (spaceIdx >= 0 && back + spaceIdx + 1 < first) back + spaceIdx + 1 else back
    if (from in text.indices && Character.isLowSurrogate(text[from]) && from + 1 < text.length) {
        from++
    }
    return "…${text.substring(from)}"
}

internal fun buildChatListItems(
    snapshot: SessionSnapshot,
    blocked: Set<String>,
    lang: String
): List<ChatListItem> {
    val list = ArrayList<ChatListItem>(snapshot.channels.size + snapshot.messages.size)
    val included = HashSet<String>()
    val contactsByKey = snapshot.contacts.associateBy { it.publicKey.lowercase(Locale.ROOT) }

    fun visibleUnreadReactions(convId: String, msgs: List<MessageRecord>): Int {
        if (blocked.isEmpty() || !convId.startsWith("ch:") || msgs.isEmpty()) {
            return snapshot.unreadReactionCounts[convId]
                ?: if (snapshot.unreadReactions.containsKey(convId)) 1 else 0
        }
        var count = 0
        for (m in msgs) {
            for (r in m.reactions) {
                if (!r.unread) continue
                val id = AppSettingsStore.channelBlockId(r.by)
                if (id == null || id !in blocked) count++
            }
        }
        return count
    }

    fun formatPreviewLine(msg: MessageRecord, isChannel: Boolean, contactType: Int): String {
        val body = formatChatPreviewText(msg.text, lang)
        return when {
            msg.direction == MessageDirection.OUT ->
                OmmeshI18n.t("chats.conversation.you", "text" to body, lang = lang)
            (isChannel || contactType == 3) && !msg.senderName.isNullOrBlank() ->
                "${msg.senderName}: $body"
            else -> body
        }
    }

    for (ch in snapshot.channels) {
        val convId = ch.conversationId
        included.add(convId)
        val msgs = snapshot.messages[convId].orEmpty()
        val last = msgs.lastOrNull { !isMessageFromBlockedSender(convId, it, blocked, contactType = 0) }
        val preview = last?.let { formatPreviewLine(it, isChannel = true, contactType = 0) }
            ?: OmmeshI18n.t("chats.row.quiet", lang = lang)
        val reactCount = visibleUnreadReactions(convId, msgs)
        list.add(
            ChatListItem(
                conversationId = convId,
                title = ch.name.ifBlank { OmmeshI18n.t("chats.conversation.channel", "index" to ch.index, lang = lang) },
                isChannel = true,
                channelAccess = channelAccessOf(ch.index, ch.name),
                nodeType = 0,
                isFavourite = false,
                preview = preview,
                lastTimestamp = last?.timestamp ?: 0L,
                unread = snapshot.unreadBubbleCount(convId),
                hasUnreadReaction = reactCount > 0,
                unreadReactions = reactCount,
                staysListed = true
            )
        )
    }

    for ((convId, msgs) in snapshot.messages) {
        if (convId in included || msgs.isEmpty()) continue
        included.add(convId)
        when {
            convId.startsWith("ch:") -> {
                val idx = convId.removePrefix("ch:").toIntOrNull() ?: 0
                val last = msgs.lastOrNull { !isMessageFromBlockedSender(convId, it, blocked, contactType = 0) }
                val title = if (idx == KEYLESS_CHANNEL_INDEX) {
                    OmmeshI18n.t("chats.conversation.keyless", lang = lang)
                } else {
                    OmmeshI18n.t("chats.conversation.channel", "index" to idx, lang = lang)
                }
                val access = if (idx == KEYLESS_CHANNEL_INDEX) ChannelAccess.KEYLESS else ChannelAccess.PUBLIC
                val reactCount = visibleUnreadReactions(convId, msgs)
                list.add(
                    ChatListItem(
                        conversationId = convId,
                        title = title,
                        isChannel = true,
                        channelAccess = access,
                        nodeType = 0,
                        isFavourite = false,
                        preview = last?.let { formatPreviewLine(it, isChannel = true, contactType = 0) }
                            ?: OmmeshI18n.t("chats.row.quiet", lang = lang),
                        lastTimestamp = last?.timestamp ?: 0L,
                        unread = snapshot.unreadBubbleCount(convId),
                        hasUnreadReaction = reactCount > 0,
                        unreadReactions = reactCount,
                        staysListed = false
                    )
                )
            }
            convId.startsWith("c:") -> {
                val key = convId.removePrefix("c:").lowercase(Locale.ROOT)
                val contact = contactsByKey[key] ?: snapshot.removedContacts[key]?.contact
                val nodeType = contact?.type ?: 1
                val last = msgs.lastOrNull { !isMessageFromBlockedSender(convId, it, blocked, contactType = nodeType) }
                val reactCount = visibleUnreadReactions(convId, msgs)
                list.add(
                    ChatListItem(
                        conversationId = convId,
                        title = contact?.name?.ifBlank { key.take(12) } ?: key.take(12),
                        isChannel = false,
                        channelAccess = null,
                        nodeType = nodeType,
                        isFavourite = contact != null && (contact.flags and 1) != 0,
                        preview = last?.let { formatPreviewLine(it, isChannel = false, contactType = nodeType) } ?: "",
                        lastTimestamp = last?.timestamp ?: 0L,
                        unread = snapshot.unreadBubbleCount(convId),
                        hasUnreadReaction = reactCount > 0,
                        unreadReactions = reactCount,
                        staysListed = false
                    )
                )
            }
            else -> {
                val prefix = convId.removePrefix("p:").take(12)
                val last = msgs.lastOrNull { !isMessageFromBlockedSender(convId, it, blocked, contactType = 1) }
                val reactCount = visibleUnreadReactions(convId, msgs)
                list.add(
                    ChatListItem(
                        conversationId = convId,
                        title = last?.senderName?.takeIf { it.isNotBlank() }
                            ?: OmmeshI18n.t("chats.conversation.unknown", "prefix" to prefix, lang = lang),
                        isChannel = false,
                        channelAccess = null,
                        nodeType = 1,
                        isFavourite = false,
                        preview = last?.let { formatPreviewLine(it, isChannel = false, contactType = 1) } ?: "",
                        lastTimestamp = last?.timestamp ?: 0L,
                        unread = snapshot.unreadBubbleCount(convId),
                        hasUnreadReaction = reactCount > 0,
                        unreadReactions = reactCount,
                        staysListed = false
                    )
                )
            }
        }
    }

    return list
}

internal fun searchMessagesAcrossChats(
    messagesByConv: Map<String, List<MessageRecord>>,
    chats: List<ChatListItem>,
    query: String,
    blocked: Set<String>
): List<MessageSearchHit> {
    val q = foldChatSearchText(query.trim())
    if (q.length < 2) return emptyList()
    val byId = chats.associateBy { it.conversationId }
    val hits = ArrayList<MessageSearchHit>(64)
    for ((convId, msgs) in messagesByConv) {
        val chat = byId[convId] ?: continue
        for (i in msgs.lastIndex downTo 0) {
            val m = msgs[i]
            if (isMessageFromBlockedSender(convId, m, blocked, chat.nodeType)) continue
            val foldedText = foldChatSearchText(m.text)
            if (foldedText.contains(q) ||
                (m.senderName != null && foldChatSearchText(m.senderName).contains(q))
            ) {
                hits.add(MessageSearchHit(m, chat))
            }
        }
    }
    hits.sortByDescending { maxOf(it.message.receivedAt, it.message.timestamp * 1000L) }
    return hits
}

private fun formatClockAhead(targetMs: Long, nowMs: Long, locale: Locale): String {
    val timeFmt = SimpleDateFormat("HH:mm", locale)
    val clock = timeFmt.format(Date(targetMs))
    return if (targetMs - nowMs < 86_400_000L) {
        clock
    } else {
        val dayFmt = SimpleDateFormat("EEE", locale)
        "${dayFmt.format(Date(targetMs))} $clock"
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChatsScreen(
    snapshot: SessionSnapshot,
    pinnedIds: Set<String>,
    mutedIds: Set<String>,
    drafts: Map<String, String> = emptyMap(),
    onTogglePin: (String) -> Unit,
    onToggleMute: (String) -> Unit,
    onMarkRead: (String) -> Unit = {},
    onDeleteConversation: (String) -> Unit = {},
    onRemoveChannel: (Int, Boolean) -> Unit = { _, _ -> },
    onCreateChannel: (Int, String, String?) -> Unit = { _, _, _ -> },
    onAddContactByKey: (String, String, Int) -> Unit = { _, _, _ -> },
    onOpenConversation: (String) -> Unit,
    onOpenProfile: (String) -> Unit = {},
    onOpenChannelInfo: (Int) -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenConversationAtMessage: ((String, String) -> Unit)? = null,
    onOpenQuietSettings: () -> Unit = {},
    onOpenNews: () -> Unit = {},
    onOpenUpdate: () -> Unit = {},
    onOpenRestore: () -> Unit = {},
    onOpenNodeProfile: ((String) -> Unit)? = null,
    onAddContactByKeyFull: ((key: String, name: String, kind: Int, lat: Double?, lon: Double?) -> Unit)? = null,
    availableUpdate: UpdateReleaseInfo? = null,
    unseenNews: String? = null,
    onDismissNews: () -> Unit = {},
    onDismissUpdate: () -> Unit = {},
    blockedSenders: Set<String> = emptySet(),
    showBlankRadioStrip: Boolean = false,
    onDismissBlankRadio: () -> Unit = {},
    radioMultiCount: Int = 1,
    backgroundUnread: Int = 0,
    reconnecting: Boolean = false,
    onRadioTagClick: (() -> Unit)? = null,
    onRadioTagLongClick: (() -> Unit)? = null,
    onRunOwnCli: ((String) -> Unit)? = null,
    onStartMcspSync: ((String, String, Int) -> Unit)? = null,
    onStopMcspSync: (() -> Unit)? = null,
    onDismissMcspSync: (() -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val locale = remember(lang) { if (lang == OmmeshI18n.LANG_RU) Locale.forLanguageTag("ru") else Locale.US }
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE) }
    LaunchedEffect(context) {
        AppSettingsStore.currentOrLoad(context)
    }
    val appPrefs by AppSettingsStore.prefs.collectAsState()

    var query by rememberSaveable { mutableStateOf("") }
    var searchLimit by remember { mutableIntStateOf(SEARCH_PAGE_SIZE) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var newChatOpen by remember { mutableStateOf(false) }
    var catchupSheetOpen by remember { mutableStateOf(false) }
    var twoAppsInfoOpen by remember { mutableStateOf(false) }
    var blankDismissed by remember(snapshot.selfInfo?.publicKey) { mutableStateOf(false) }
    var menuTarget by remember { mutableStateOf<ChatListItem?>(null) }
    var muteTarget by remember { mutableStateOf<ChatListItem?>(null) }
    var deleteTarget by remember { mutableStateOf<ChatListItem?>(null) }
    var removeChannelTarget by remember { mutableStateOf<ChannelRecord?>(null) }
    val online = snapshot.status == SessionStatus.READY
    var toastMsg by remember { mutableStateOf<String?>(null) }
    var quietMenuOpen by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val sortOrder = remember(appPrefs.chatSortOrder) { ChatSortOrder.parse(appPrefs.chatSortOrder) }
    val channelsFirst = appPrefs.chatChannelsFirst
    val batteryChem = rememberBatteryChemistry(prefs, snapshot.selfInfo?.publicKey)

    // Auto-refresh ticker for QuietChip expiry, scheduled quiet hours, timed chat mutes, and TwoAppsStrip
    LaunchedEffect(appPrefs, snapshot.sharedAt, nowMs) {
        val now = System.currentTimeMillis()
        val nextQuiet = appPrefs.nextQuietTurnAt(now)
        val nextMuteExpiry = appPrefs.muteUntil.values.filter { it > now }.minOrNull()
        val nextTwoAppsExpiry = snapshot.sharedAt?.let { at ->
            val end = at + TWO_APPS_WINDOW_MS
            if (end > now) end else null
        }
        val nextWake = listOfNotNull(nextQuiet, nextMuteExpiry, nextTwoAppsExpiry).minOrNull()
        if (nextWake != null) {
            val waitMs = (nextWake - now).coerceAtLeast(50L).coerceAtMost(3_600_000L) + 100L
            delay(waitMs)
            AppSettingsStore.expireMutes(System.currentTimeMillis())
            nowMs = System.currentTimeMillis()
        }
    }

    LaunchedEffect(query) {
        searchLimit = SEARCH_PAGE_SIZE
    }

    LaunchedEffect(toastMsg) {
        if (toastMsg != null) {
            delay(2_200)
            toastMsg = null
        }
    }

    val effectiveBlocked = remember(appPrefs.globalBlockedSenders, blockedSenders) {
        normalizeBlockedSenders(appPrefs.globalBlockedSenders, blockedSenders)
    }

    val allItems = remember(snapshot, effectiveBlocked, lang) {
        buildChatListItems(snapshot, effectiveBlocked, lang)
    }

    val comparator = remember(sortOrder) {
        when (sortOrder) {
            ChatSortOrder.RECENT -> compareByDescending<ChatListItem> { it.lastTimestamp }
                .thenBy { it.title.trimStart('#').lowercase(Locale.ROOT) }
            ChatSortOrder.NAME -> compareBy<ChatListItem> { it.title.trimStart('#').lowercase(Locale.ROOT) }
                .thenByDescending { it.lastTimestamp }
            ChatSortOrder.UNREAD -> compareByDescending<ChatListItem> { it.unread > 0 }
                .thenByDescending { it.lastTimestamp }
                .thenBy { it.title.trimStart('#').lowercase(Locale.ROOT) }
        }
    }

    val q = remember(query) { foldChatSearchText(query.trim()) }
    val pinnedRows = remember(allItems, pinnedIds, comparator) {
        allItems.filter { it.conversationId in pinnedIds }.sortedWith(comparator)
    }
    val regularRows = remember(allItems, pinnedIds, comparator) {
        allItems.filter { it.conversationId !in pinnedIds }.sortedWith(comparator)
    }
    val regularChannels = remember(regularRows, channelsFirst) {
        if (channelsFirst) regularRows.filter { it.isChannel } else emptyList()
    }
    val regularDirect = remember(regularRows, channelsFirst) {
        if (channelsFirst) regularRows.filter { !it.isChannel } else emptyList()
    }
    val unreadChatsCount = remember(allItems) { allItems.count { it.unread > 0 } }

    val matchedChats = remember(allItems, q, comparator) {
        if (q.isEmpty()) emptyList()
        else allItems.filter { foldChatSearchText(it.title).contains(q) }.sortedWith(comparator)
    }

    // Off-UI-thread debounced global message search with blocked-sender exclusion and pagination
    var allMatchedMessages by remember { mutableStateOf<List<MessageSearchHit>>(emptyList()) }
    LaunchedEffect(snapshot.messages, allItems, q, effectiveBlocked) {
        if (q.length < 2) {
            allMatchedMessages = emptyList()
            return@LaunchedEffect
        }
        delay(45)
        allMatchedMessages = withContext(Dispatchers.Default) {
            val byId = allItems.associateBy { it.conversationId }
            val hits = ArrayList<MessageSearchHit>(64)
            var checked = 0
            for ((convId, msgs) in snapshot.messages) {
                val chat = byId[convId] ?: continue
                for (i in msgs.lastIndex downTo 0) {
                    if ((++checked and 1023) == 0) {
                        if (currentCoroutineContext()[Job]?.isActive == false) return@withContext emptyList()
                    }
                    val m = msgs[i]
                    if (isMessageFromBlockedSender(convId, m, effectiveBlocked, chat.nodeType)) continue
                    val folded = foldChatSearchText(m.text)
                    if (folded.contains(q) || (m.senderName != null && foldChatSearchText(m.senderName).contains(q))) {
                        hits.add(MessageSearchHit(m, chat))
                    }
                }
            }
            hits.sortByDescending { maxOf(it.message.receivedAt, it.message.timestamp * 1000L) }
            hits
        }
    }
    val visibleMessageHits = remember(allMatchedMessages, searchLimit) {
        if (allMatchedMessages.size > searchLimit) allMatchedMessages.subList(0, searchLimit) else allMatchedMessages
    }

    val radioKey = snapshot.selfInfo?.publicKey.orEmpty()

    fun isRowQuietBadgeShown(convId: String): Boolean {
        val until = appPrefs.muteUntilFor(convId, radioKey)
        val timedActive = until <= 0L || until > nowMs
        val own = if (timedActive) appPrefs.chatNoticeLevelFor(convId, radioKey) else null
        return appPrefs.isChatMutedAt(convId, nowMs, radioKey) ||
            own == OmmeshAppPrefs.LEVEL_OFF ||
            own == OmmeshAppPrefs.LEVEL_MENTIONS
    }

    fun isRowMuted(convId: String): Boolean {
        val until = appPrefs.muteUntilFor(convId, radioKey)
        val timedActive = until <= 0L || until > nowMs
        val own = if (timedActive) appPrefs.chatNoticeLevelFor(convId, radioKey) else null
        return appPrefs.isChatMutedAt(convId, nowMs, radioKey) || own == OmmeshAppPrefs.LEVEL_OFF
    }

    val quietEnds = remember(appPrefs, nowMs) { appPrefs.quietEndsAt(nowMs) }
    val showTwoApps = snapshot.sharedAt != null && nowMs - snapshot.sharedAt < TWO_APPS_WINDOW_MS
    val showBlankStrip = showBlankRadioStrip && !blankDismissed &&
        snapshot.contacts.isEmpty() && snapshot.channels.size <= 1

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Exact `.list-head` (screens.css)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 52.dp)
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OmmeshChromeScale {
                    Text(
                        text = i18n("chats.list.title"),
                        color = c.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp
                    )
                }
                if (quietEnds != null) {
                    val forever = quietEnds >= OmmeshAppPrefs.QUIET_FOREVER
                    val untilLabel = if (forever) null else formatClockAhead(quietEnds, nowMs, locale)
                    val chipShape = c.shape(14.dp)
                    Surface(
                        color = c.panel,
                        shape = chipShape,
                        border = BorderStroke(1.dp, c.borderStrong),
                        modifier = Modifier
                            .height(28.dp)
                            .clip(chipShape)
                            .clickable { quietMenuOpen = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = if (forever) 7.dp else 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OmmeshIcon(OmmeshIcons.Moon, tint = c.accent, size = 14.dp)
                            if (untilLabel != null) {
                                Text(untilLabel, color = c.textMuted, fontSize = 11.5.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                val canSpoolerBtn = snapshot.mcrs?.hasFeature(dev.cm4ker.meshnet.app.model.McepFeatures.SPOOLER_CLIENT, 1) == true &&
                    (onStartMcspSync != null || onRunOwnCli != null)
                if (canSpoolerBtn) {
                    OmmeshIconButton(
                        onClick = { catchupSheetOpen = true },
                        enabled = snapshot.status == SessionStatus.READY
                    ) {
                        OmmeshIcon(
                            OmmeshIcons.Spooler,
                            tint = c.textMuted,
                            size = 18.dp,
                            contentDescription = i18n("chats.catchup.button")
                        )
                    }
                }
                if (snapshot.selfInfo != null) {
                    OmmeshRadioTag(
                        name = snapshot.selfInfo.name.ifBlank { i18n("connect.rail.theRadio") },
                        batteryPercent = snapshot.battery?.percent(batteryChem),
                        online = snapshot.status == SessionStatus.READY,
                        onClick = onRadioTagClick ?: onOpenSettings,
                        multiCount = radioMultiCount,
                        backgroundUnread = backgroundUnread,
                        reconnecting = reconnecting,
                        onLongClick = onRadioTagLongClick
                    )
                }
                OmmeshIconButton(onClick = { newChatOpen = true }) {
                    OmmeshIcon(
                        OmmeshIcons.Plus,
                        tint = c.textMuted,
                        size = 20.dp,
                        contentDescription = i18n("chats.newChat.title")
                    )
                }
            }

            // Exact `.search` (screens.css)
            OmmeshSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = i18n("chats.list.find"),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
            )

            // Top Strips matching ChatList.tsx:124-127
            if (showTwoApps) {
                ChatNoticeStrip(
                    text = i18n("chats.twoApps.strip"),
                    actionLabel = i18n("chats.twoApps.more"),
                    onAction = { twoAppsInfoOpen = true }
                )
            }
            if (!unseenNews.isNullOrBlank()) {
                ChatNoticeStrip(
                    text = i18n("app.news.strip", "version" to unseenNews),
                    actionLabel = i18n("app.news.open"),
                    onAction = onOpenNews,
                    onClose = onDismissNews,
                    closeLabel = i18n("app.news.hide")
                )
            }
            if (availableUpdate != null) {
                val hasNews = availableUpdate.hasNews || availableUpdate.news != null
                ChatNoticeStrip(
                    text = if (hasNews) {
                        i18n("app.newBuild.out", "version" to availableUpdate.version)
                    } else {
                        i18n("app.newBuild.strip", "version" to availableUpdate.version)
                    },
                    actionLabel = if (hasNews) i18n("app.news.open") else i18n("app.newBuild.download"),
                    onAction = onOpenUpdate,
                    onClose = onDismissUpdate,
                    closeLabel = i18n("app.newBuild.hide")
                )
            }
            if (showBlankStrip) {
                ChatNoticeStrip(
                    text = i18n("radio.backup.blank"),
                    actionLabel = i18n("radio.backup.restore"),
                    onAction = onOpenRestore,
                    onClose = {
                        blankDismissed = true
                        onDismissBlankRadio()
                    },
                    closeLabel = i18n("common.close")
                )
            }
            CatchUpStripAndroid(
                snapshot = snapshot,
                onRunOwnCli = onRunOwnCli,
                onStartMcspSync = onStartMcspSync,
                onStopMcspSync = onStopMcspSync,
                onDismissMcspSync = onDismissMcspSync
            )
            if (catchupSheetOpen && (onStartMcspSync != null || onRunOwnCli != null)) {
                CatchUpPickerSheet(
                    snapshot = snapshot,
                    onDismiss = { catchupSheetOpen = false },
                    onPick = { rep, win ->
                        if (snapshot.mcrs?.supportsSpoolerDirect == true && onStartMcspSync != null) {
                            onStartMcspSync(rep.publicKey, win.mode, win.maxAgeS)
                        } else if (onRunOwnCli != null) {
                            onRunOwnCli("catchup ${rep.publicKey.take(12)}")
                            onRunOwnCli("catchup status")
                        }
                        toastMsg = OmmeshI18n.t("mesh.profile.catchupStarted", "name" to rep.name.ifBlank { rep.publicKey.take(12) }, lang = lang)
                    }
                )
            }

            if (allItems.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = i18n("chats.list.empty"),
                        color = c.textMuted,
                        fontSize = 14.sp
                    )
                }
            } else if (q.isNotEmpty()) {
                // Search results mode (chats + paginated messages, matching ChatList.tsx:130-157)
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (matchedChats.isEmpty() && allMatchedMessages.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(i18n("chats.list.noMatch"), color = c.textMuted, fontSize = 14.sp)
                            }
                        }
                    }
                    if (matchedChats.isNotEmpty()) {
                        item(key = "sc-hdr") {
                            ListGroupLabel(i18n("chats.search.chats").uppercase())
                        }
                        items(matchedChats, key = { "sc:${it.conversationId}" }, contentType = { "chat" }) { item ->
                            ChatRow(
                                item = item,
                                pinned = item.conversationId in pinnedIds,
                                quietBadge = isRowQuietBadgeShown(item.conversationId),
                                draft = drafts[item.conversationId],
                                onClick = { onOpenConversation(item.conversationId) },
                                onLongClick = { menuTarget = item }
                            )
                        }
                    }
                    if (allMatchedMessages.isNotEmpty()) {
                        item(key = "sm-hdr") {
                            ListGroupLabel(
                                i18n("chats.search.messages", "count" to allMatchedMessages.size).uppercase()
                            )
                        }
                        items(visibleMessageHits, key = { "sm:${it.message.id}" }, contentType = { "msg_hit" }) { hit ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .clickable {
                                        if (onOpenConversationAtMessage != null) {
                                            onOpenConversationAtMessage(hit.chat.conversationId, hit.message.id)
                                        } else {
                                            onOpenConversation(hit.chat.conversationId)
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OmmeshAvatar(
                                    name = hit.chat.title,
                                    size = 44.dp,
                                    nodeType = hit.chat.nodeType,
                                    channel = hit.chat.channelAccess
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = hit.chat.title,
                                            color = c.text,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = formatAgo(hit.message.timestamp),
                                            color = c.textMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                    val prefix = when {
                                        hit.message.direction == MessageDirection.OUT -> "${i18n("chats.search.you")} "
                                        (hit.chat.isChannel || hit.chat.nodeType == 3) && !hit.message.senderName.isNullOrBlank() ->
                                            "${hit.message.senderName}: "
                                        else -> ""
                                    }
                                    val plainBody = remember(hit.message.text, lang) {
                                        TextFormat.plainText(
                                            PlaceFormat.textWithPlaces(
                                                SharedDomainText.decodeLookalikes(hit.message.text),
                                                OmmeshI18n.t("chats.place.preview", lang = lang)
                                            )
                                        )
                                    }
                                    val snippetText = remember(prefix, plainBody, q) {
                                        prefix + buildSearchSnippet(plainBody, q)
                                    }
                                    val highlighted = remember(snippetText, q, c) {
                                        buildHighlightedSnippet(snippetText, q, c.text, c.warning.copy(alpha = 0.34f))
                                    }
                                    Text(
                                        text = highlighted,
                                        color = c.textMuted,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        if (allMatchedMessages.size > visibleMessageHits.size) {
                            val remaining = minOf(SEARCH_PAGE_SIZE, allMatchedMessages.size - visibleMessageHits.size)
                            item(key = "sm-more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 44.dp)
                                        .clickable { searchLimit += SEARCH_PAGE_SIZE },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = i18n("chats.search.more", "count" to remaining),
                                        color = c.accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    // Exact `.list-summary` with count + SortButton
                    item(key = "summary") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 28.dp)
                                .padding(start = 12.dp, end = 8.dp, top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val countStr = buildString {
                                append(i18n("chats.list.count", count = allItems.size))
                                if (unreadChatsCount > 0) {
                                    append(" · ")
                                    append(i18n("chats.list.unread", count = unreadChatsCount))
                                }
                            }
                            Text(
                                text = countStr,
                                color = c.textMuted,
                                fontSize = 11.5.sp,
                                modifier = Modifier.weight(1f)
                            )
                            val changed = sortOrder != ChatSortOrder.RECENT || channelsFirst
                            Row(
                                modifier = Modifier
                                    .height(28.dp)
                                    .clip(c.shape(4.dp))
                                    .clickable { sortMenuOpen = true }
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                OmmeshIcon(
                                    OmmeshIcons.Sort,
                                    tint = if (changed) c.accent else c.textMuted,
                                    size = 14.dp
                                )
                                Text(
                                    text = i18n(sortOrder.shortKey),
                                    color = if (changed) c.accent else c.textMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                OmmeshIcon(
                                    OmmeshIcons.ChevronDown,
                                    tint = if (changed) c.accent else c.textMuted,
                                    size = 12.dp
                                )
                            }
                        }
                    }

                    val nonEmptyChannelGroups = if (channelsFirst) {
                        (if (pinnedRows.isNotEmpty()) 1 else 0) +
                            (if (regularChannels.isNotEmpty()) 1 else 0) +
                            (if (regularDirect.isNotEmpty()) 1 else 0)
                    } else 0
                    val showChannelGroupTitles = channelsFirst && nonEmptyChannelGroups > 1

                    // Pinned group
                    if (pinnedRows.isNotEmpty()) {
                        if (showChannelGroupTitles) {
                            item(key = "hdr-pinned") {
                                ListGroupLabel(i18n("chats.order.pinnedGroup").uppercase())
                            }
                        }
                        items(pinnedRows, key = { it.conversationId }) { item ->
                            ChatRow(
                                item = item,
                                pinned = true,
                                quietBadge = isRowQuietBadgeShown(item.conversationId),
                                draft = drafts[item.conversationId],
                                onClick = { onOpenConversation(item.conversationId) },
                                onLongClick = { menuTarget = item }
                            )
                        }
                        if (regularRows.isNotEmpty() && !showChannelGroupTitles) {
                            item(key = "pinned-divider") {
                                HorizontalDivider(color = c.borderStrong, thickness = 1.dp)
                            }
                        }
                    }

                    if (channelsFirst) {
                        if (regularChannels.isNotEmpty()) {
                            if (showChannelGroupTitles) {
                                item(key = "hdr-channels") {
                                    ListGroupLabel(i18n("chats.order.channelsGroup").uppercase())
                                }
                            }
                            items(regularChannels, key = { it.conversationId }) { item ->
                                ChatRow(
                                    item = item,
                                    pinned = false,
                                    quietBadge = isRowQuietBadgeShown(item.conversationId),
                                    draft = drafts[item.conversationId],
                                    onClick = { onOpenConversation(item.conversationId) },
                                    onLongClick = { menuTarget = item }
                                )
                            }
                        }
                        if (regularDirect.isNotEmpty()) {
                            if (showChannelGroupTitles) {
                                item(key = "hdr-direct") {
                                    ListGroupLabel(i18n("chats.order.directGroup").uppercase())
                                }
                            }
                            items(regularDirect, key = { it.conversationId }) { item ->
                                ChatRow(
                                    item = item,
                                    pinned = false,
                                    quietBadge = isRowQuietBadgeShown(item.conversationId),
                                    draft = drafts[item.conversationId],
                                    onClick = { onOpenConversation(item.conversationId) },
                                    onLongClick = { menuTarget = item }
                                )
                            }
                        }
                    } else {
                        items(regularRows, key = { it.conversationId }) { item ->
                            ChatRow(
                                item = item,
                                pinned = false,
                                quietBadge = isRowQuietBadgeShown(item.conversationId),
                                draft = drafts[item.conversationId],
                                onClick = { onOpenConversation(item.conversationId) },
                                onLongClick = { menuTarget = item }
                            )
                        }
                    }
                }
            }
        }

        // ToastHost
        OmmeshToastBanner(
            text = toastMsg,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        )
    }

    // TwoAppsStrip details dialog (ChatList.tsx:234-237)
    if (twoAppsInfoOpen) {
        AlertDialog(
            onDismissRequest = { twoAppsInfoOpen = false },
            shape = c.shape(12.dp),
            containerColor = c.elevated,
            titleContentColor = c.text,
            textContentColor = c.textMuted,
            title = { Text(i18n("chats.twoApps.strip"), fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = i18n("chats.twoApps.body", "name" to (snapshot.selfInfo?.name ?: "")),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Text(
                        text = i18n("chats.twoApps.body2"),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            },
            confirmButton = {
                OmmeshButton(onClick = { twoAppsInfoOpen = false }) {
                    Text(i18n("common.ok"), color = c.text, fontSize = 13.sp)
                }
            }
        )
    }

    // Exact web Sort chats Bottom Sheet (`openSortMenu` in ChatList.tsx:290-313)
    if (sortMenuOpen) {
        val (cornerBottomPad, _) = rememberBottomCornerClearance()
        val sheetShape = if (c.isSquareLook) c.shape(0.dp) else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        val cardShape = c.shape(12.dp)
        ModalBottomSheet(
            onDismissRequest = { sortMenuOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            shape = sheetShape,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(c.shape(999.dp))
                        .background(c.borderStrong)
                )
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 18.dp + cornerBottomPad),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = i18n("chats.order.menuTitle"),
                    color = c.text,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                )

                // Card 1: Order choices with accent checkmark
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(c.panel)
                        .border(1.dp, c.border, cardShape)
                ) {
                    ChatSortOrder.entries.forEachIndexed { idx, order ->
                        if (idx > 0) {
                            HorizontalDivider(color = c.border, thickness = 1.dp)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clickable {
                                    AppSettingsStore.update { it.copy(chatSortOrder = order.storeKey) }
                                    sortMenuOpen = false
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = i18n(order.fullKey),
                                color = c.text,
                                fontSize = 15.5.sp
                            )
                            if (sortOrder == order) {
                                OmmeshIcon(OmmeshIcons.Check, tint = c.accent, size = 18.dp)
                            }
                        }
                    }
                }

                // Card 2: Channels on top toggle card (stays open when flipped, matching web)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(c.panel)
                        .border(1.dp, c.border, cardShape)
                        .toggleable(channelsFirst, role = Role.Switch) { next ->
                            AppSettingsStore.update { it.copy(chatChannelsFirst = next) }
                        }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = i18n("chats.order.channelsFirst"),
                            color = c.text,
                            fontSize = 15.5.sp
                        )
                        Text(
                            text = if (channelsFirst) {
                                i18n("chats.order.channelsFirstOn")
                            } else {
                                i18n("chats.order.channelsFirstOff")
                            },
                            color = c.textMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 16.sp
                        )
                    }
                    OmmeshSwitch(
                        checked = channelsFirst,
                        onCheckedChange = null
                    )
                }
            }
        }
    }

    // Long-press chat actions sheet (full ChatList.tsx:411-429 parity)
    val target = menuTarget
    if (target != null) {
        val sheetShape = if (c.isSquareLook) c.shape(0.dp) else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        ModalBottomSheet(
            onDismissRequest = { menuTarget = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            shape = sheetShape,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(vertical = 12.dp)
            ) {
                Text(
                    text = target.title,
                    color = c.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                HorizontalDivider(color = c.border)
                val isPinned = target.conversationId in pinnedIds
                val isMuted = isRowMuted(target.conversationId)

                if (target.unread > 0 || target.unreadReactions > 0) {
                    ChatMenuSheetRow(
                        icon = OmmeshIcons.Check,
                        label = i18n("chats.row.markRead"),
                        onClick = {
                            onMarkRead(target.conversationId)
                            menuTarget = null
                        }
                    )
                    HorizontalDivider(color = c.border)
                }
                ChatMenuSheetRow(
                    icon = if (isMuted) OmmeshIcons.Bell else OmmeshIcons.BellOff,
                    label = if (isMuted) i18n("chats.row.unmute") else i18n("chats.row.mute"),
                    onClick = {
                        menuTarget = null
                        if (isMuted) {
                            AppSettingsStore.unmuteChat(target.conversationId, radioKey = radioKey)
                            if (target.conversationId in mutedIds) onToggleMute(target.conversationId)
                            toastMsg = OmmeshI18n.t("chats.row.unmute", lang = lang)
                        } else {
                            muteTarget = target
                        }
                    }
                )
                HorizontalDivider(color = c.border)
                ChatMenuSheetRow(
                    icon = if (isPinned) OmmeshIcons.PinOff else OmmeshIcons.Pin,
                    label = if (isPinned) i18n("chats.row.unpin") else i18n("chats.row.pin"),
                    onClick = {
                        onTogglePin(target.conversationId)
                        toastMsg = OmmeshI18n.t(
                            if (isPinned) "chats.list.unpinned" else "chats.list.pinned",
                            lang = lang
                        )
                        menuTarget = null
                    }
                )
                if (target.isChannel) {
                    val chIdx = target.conversationId.removePrefix("ch:").toIntOrNull()
                    if (chIdx != null) {
                        HorizontalDivider(color = c.border)
                        ChatMenuSheetRow(
                            icon = OmmeshIcons.Hash,
                            label = i18n("chats.channel.title"),
                            onClick = {
                                menuTarget = null
                                onOpenChannelInfo(chIdx)
                            }
                        )
                    }
                } else if (target.conversationId.startsWith("c:")) {
                    HorizontalDivider(color = c.border)
                    ChatMenuSheetRow(
                        icon = OmmeshIcons.Person,
                        label = i18n("chats.row.profile"),
                        onClick = {
                            val key = target.conversationId.removePrefix("c:")
                            menuTarget = null
                            if (onOpenNodeProfile != null) onOpenNodeProfile(key) else onOpenProfile(key)
                        }
                    )
                }
                if (target.isChannel || target.conversationId.startsWith("c:")) {
                    HorizontalDivider(color = c.border)
                    ChatMenuSheetRow(
                        icon = OmmeshIcons.Copy,
                        label = if (target.isChannel) i18n("chats.row.copyChannelName") else i18n("common.copyName"),
                        onClick = {
                            copyToClipboard(context, "name", target.title)
                            toastMsg = OmmeshI18n.t("common.copied", lang = lang)
                            menuTarget = null
                        }
                    )
                }
                val removableChannel = if (target.staysListed) {
                    snapshot.channels.find { it.conversationId == target.conversationId && it.index != 0 }
                } else null
                HorizontalDivider(color = c.border)
                ChatMenuSheetRow(
                    icon = if (target.staysListed && removableChannel != null) OmmeshIcons.Close else OmmeshIcons.Trash,
                    label = if (target.staysListed) i18n("chats.row.clearMessages") else i18n("chats.row.deleteChat"),
                    danger = true,
                    onClick = {
                        menuTarget = null
                        deleteTarget = target
                    }
                )
                if (removableChannel != null) {
                    HorizontalDivider(color = c.border)
                    ChatMenuSheetRow(
                        icon = OmmeshIcons.Trash,
                        label = i18n("chats.channel.remove"),
                        danger = true,
                        enabled = online,
                        onClick = {
                            menuTarget = null
                            removeChannelTarget = removableChannel
                        }
                    )
                }
            }
        }
    }

    // Localized Mute duration picker (1h / 8h / 2d / Always) matching ChatList.tsx:347-370
    val mTarget = muteTarget
    if (mTarget != null) {
        val sheetShape = if (c.isSquareLook) c.shape(0.dp) else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        ModalBottomSheet(
            onDismissRequest = { muteTarget = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            shape = sheetShape,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(vertical = 12.dp)
            ) {
                Text(
                    text = "${i18n("chats.row.muteTitle")} · ${mTarget.title}",
                    color = c.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                val options = listOf(
                    i18n("chats.row.muteHour") to OmmeshAppPrefs.HOUR_MS,
                    i18n("chats.row.muteHours") to 8L * OmmeshAppPrefs.HOUR_MS,
                    i18n("chats.row.muteDays") to 48L * OmmeshAppPrefs.HOUR_MS,
                    i18n("chats.row.muteAlways") to null
                )
                options.forEach { (label, durMs) ->
                    HorizontalDivider(color = c.border)
                    ChatMenuSheetRow(
                        icon = OmmeshIcons.BellOff,
                        label = label,
                        onClick = {
                            val now = System.currentTimeMillis()
                            val until = durMs?.let { now + it }
                            AppSettingsStore.setPerChatNoticeLevel(
                                mTarget.conversationId,
                                OmmeshAppPrefs.LEVEL_OFF,
                                until,
                                radioKey = radioKey
                            )
                            if (mTarget.conversationId !in mutedIds) {
                                onToggleMute(mTarget.conversationId)
                            }
                            nowMs = now
                            toastMsg = if (until != null) {
                                OmmeshI18n.t(
                                    "chats.row.mutedUntil",
                                    "time" to formatClockAhead(until, now, locale),
                                    lang = lang
                                )
                            } else {
                                OmmeshI18n.t("chats.row.noticesOff", lang = lang)
                            }
                            muteTarget = null
                        }
                    )
                }
            }
        }
    }

    // Confirm clear / delete conversation dialog (ChatList.tsx:179-202)
    val toDelete = deleteTarget
    if (toDelete != null) {
        val stays = toDelete.staysListed
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            shape = c.shape(12.dp),
            containerColor = c.elevated,
            titleContentColor = c.text,
            textContentColor = c.textMuted,
            title = {
                Text(
                    text = when {
                        stays -> i18n("chats.list.clearTitle", "name" to toDelete.title)
                        toDelete.isChannel -> i18n("chats.list.dropTitle", "name" to toDelete.title)
                        else -> i18n("chats.list.deleteTitle", "name" to toDelete.title)
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = when {
                        stays -> i18n("chats.list.clearBody")
                        toDelete.isChannel -> i18n("chats.list.dropBody")
                        else -> i18n("chats.list.deleteBody")
                    },
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                OmmeshButton(
                    onClick = {
                        onDeleteConversation(toDelete.conversationId)
                        if (!stays && toDelete.conversationId in pinnedIds) {
                            onTogglePin(toDelete.conversationId)
                        }
                        onMarkRead(toDelete.conversationId)
                        toastMsg = OmmeshI18n.t(
                            if (stays) "chats.list.cleared" else "chats.list.deleted",
                            lang = lang
                        )
                        deleteTarget = null
                    },
                    variant = OmmeshButtonVariant.DANGER
                ) {
                    Text(
                        text = if (stays) i18n("common.clear") else i18n("common.delete"),
                        color = c.danger,
                        fontSize = 13.sp
                    )
                }
            },
            dismissButton = {
                OmmeshButton(onClick = { deleteTarget = null }) {
                    Text(i18n("common.cancel"), color = c.text, fontSize = 13.sp)
                }
            }
        )
    }

    // Confirm remove channel from radio (+ optional local message deletion, #147)
    val chToRemove = removeChannelTarget
    if (chToRemove != null) {
        val convId = chToRemove.conversationId
        val hasMessages = snapshot.messages[convId].orEmpty().isNotEmpty()
        RemoveChannelConfirmDialog(
            channel = chToRemove,
            hasMessages = hasMessages,
            onConfirm = { dropMessages ->
                onRemoveChannel(chToRemove.index, dropMessages)
                if (convId in pinnedIds) {
                    onTogglePin(convId)
                }
                toastMsg = OmmeshI18n.t("chats.channel.removed", lang = lang)
                removeChannelTarget = null
            },
            onDismiss = { removeChannelTarget = null }
        )
    }

    // QuietChip quick menu (matches QuietChip in ChatList.tsx:319-344)
    if (quietMenuOpen && quietEnds != null) {
        val forever = quietEnds >= OmmeshAppPrefs.QUIET_FOREVER
        val sheetShape = if (c.isSquareLook) c.shape(0.dp) else RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        val quietHeader = if (forever) {
            i18n("radio.quiet.titleAlways")
        } else {
            i18n("radio.quiet.titleUntil", "time" to formatClockAhead(quietEnds, nowMs, locale))
        }
        ModalBottomSheet(
            onDismissRequest = { quietMenuOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            shape = sheetShape,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(vertical = 12.dp)
            ) {
                Text(
                    text = quietHeader,
                    color = c.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                HorizontalDivider(color = c.border)
                ChatMenuSheetRow(
                    icon = OmmeshIcons.Bell,
                    label = i18n("radio.quiet.turnOff"),
                    onClick = {
                        AppSettingsStore.setQuietOff()
                        nowMs = System.currentTimeMillis()
                        quietMenuOpen = false
                    }
                )
                if (!forever) {
                    HorizontalDivider(color = c.border)
                    ChatMenuSheetRow(
                        icon = OmmeshIcons.Plus,
                        label = i18n("radio.quiet.more"),
                        onClick = {
                            AppSettingsStore.extendQuietOneHour()
                            nowMs = System.currentTimeMillis()
                            quietMenuOpen = false
                        }
                    )
                }
                HorizontalDivider(color = c.border)
                ChatMenuSheetRow(
                    icon = OmmeshIcons.Moon,
                    label = i18n("radio.quiet.setUp"),
                    onClick = {
                        quietMenuOpen = false
                        onOpenQuietSettings()
                    }
                )
            }
        }
    }

    // Multi-step New Chat bottom sheet (exact NewChat.tsx parity)
    if (newChatOpen) {
        NewChatSheet(
            snapshot = snapshot,
            onDismiss = { newChatOpen = false },
            onOpenConversation = onOpenConversation,
            onCreateChannel = onCreateChannel,
            onAddContactByKey = onAddContactByKey,
            onAddContactByKeyFull = onAddContactByKeyFull,
            onOpenProfile = onOpenNodeProfile ?: onOpenProfile,
            online = snapshot.status == SessionStatus.READY
        )
    }
}

@Composable
private fun ChatNoticeStrip(
    text: String,
    actionLabel: String,
    onAction: () -> Unit,
    onClose: (() -> Unit)? = null,
    closeLabel: String? = null
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
            .clip(c.shape(10.dp))
            .background(c.accentSubtle)
            .padding(
                start = 12.dp,
                end = if (onClose != null) 6.dp else 12.dp,
                top = 8.dp,
                bottom = 8.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = text,
            color = c.text,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = actionLabel,
            color = c.accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(c.shape(4.dp))
                .clickable(onClick = onAction)
                .padding(horizontal = 4.dp, vertical = 4.dp)
        )
        if (onClose != null) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(c.shape(4.dp))
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                OmmeshIcon(
                    imageVector = OmmeshIcons.Close,
                    tint = c.textMuted,
                    size = 16.dp,
                    contentDescription = closeLabel
                )
            }
        }
    }
}

@Composable
private fun ChatMenuSheetRow(
    icon: ImageVector,
    label: String,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OmmeshIcon(icon, tint = if (danger) c.danger else c.textMuted, size = 18.dp)
        Text(
            text = label,
            color = if (danger) c.danger else c.text,
            fontSize = 14.sp
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    item: ChatListItem,
    pinned: Boolean,
    quietBadge: Boolean,
    draft: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 66.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OmmeshAvatar(
            name = item.title,
            size = 44.dp,
            nodeType = item.nodeType,
            channel = item.channelAccess
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.title,
                        color = c.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (item.isFavourite) {
                        OmmeshIcon(OmmeshIcons.StarFilled, tint = c.warning, size = 12.dp)
                    }
                    if (quietBadge) {
                        OmmeshIcon(OmmeshIcons.BellOff, tint = c.textFaint, size = 13.dp)
                    }
                }
                if (item.lastTimestamp > 0L) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatAgo(item.lastTimestamp),
                        color = c.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val draftTrimmed = draft?.trim().orEmpty()
                if (draftTrimmed.isNotEmpty()) {
                    val draftLabel = i18n("chats.row.draft")
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = c.danger, fontWeight = FontWeight.Medium)) {
                                append("$draftLabel ")
                            }
                            append(draftTrimmed)
                        },
                        color = c.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Text(
                        text = item.preview,
                        color = c.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (item.hasUnreadReaction || item.unreadReactions > 0) {
                    Spacer(Modifier.width(6.dp))
                    OmmeshReactionBadge()
                }
                if (item.unread > 0) {
                    Spacer(Modifier.width(8.dp))
                    OmmeshBadge(count = item.unread)
                } else if (!item.hasUnreadReaction && item.unreadReactions == 0 && pinned) {
                    Spacer(Modifier.width(8.dp))
                    OmmeshIcon(OmmeshIcons.Pin, tint = c.textFaint, size = 13.dp)
                }
            }
        }
    }
}

private fun buildHighlightedSnippet(
    text: String,
    queryFolded: String,
    highlightText: Color,
    highlightBg: Color
) = buildAnnotatedString {
    if (queryFolded.isEmpty()) {
        append(text)
        return@buildAnnotatedString
    }
    val folded = foldChatSearchText(text)
    if (folded.length != text.length) {
        append(text)
        return@buildAnnotatedString
    }
    var cursor = 0
    while (cursor < text.length) {
        val idx = folded.indexOf(queryFolded, cursor)
        if (idx < 0) {
            append(text.substring(cursor))
            break
        }
        if (idx > cursor) append(text.substring(cursor, idx))
        withStyle(SpanStyle(color = highlightText, background = highlightBg, fontWeight = FontWeight.SemiBold)) {
            append(text.substring(idx, (idx + queryFolded.length).coerceAtMost(text.length)))
        }
        cursor = idx + queryFolded.length
    }
}

@Composable
private fun ListGroupLabel(text: String) {
    val c = LocalOmmeshColors.current
    Text(
        text = text,
        color = c.textFaint,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.7.sp,
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)
    )
}

private fun formatChatPreviewText(raw: String, lang: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return OmmeshI18n.t("chats.row.quiet", lang = lang)
    val shown = SharedDomainText.decodeLookalikes(trimmed)
    val head = SharedDomainText.parseReplyHead(shown)
    val own = if (head?.quote != null && head.body.isNotBlank()) head.body else shown
    val placeLabel = OmmeshI18n.t("chats.place.preview", lang = lang)
    val place = PlaceFormat.placeMessage(own)
    if (place != null) {
        return if (place.caption.isNotBlank()) "📍 $placeLabel · ${place.caption}" else "📍 $placeLabel"
    }
    val demarked = MENTION_TOKEN_REGEX.replace(own, "@$1")
    return TextFormat.plainText(PlaceFormat.textWithPlaces(demarked, placeLabel))
}

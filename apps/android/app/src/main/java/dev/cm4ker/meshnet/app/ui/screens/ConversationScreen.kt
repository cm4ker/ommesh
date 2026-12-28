package dev.cm4ker.meshnet.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.view.KeyCharacterMap
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.attachments.AttachErrorCode
import dev.cm4ker.meshnet.app.attachments.AttachException
import dev.cm4ker.meshnet.app.attachments.AttachKind
import dev.cm4ker.meshnet.app.attachments.AttachmentsEngine
import dev.cm4ker.meshnet.app.attachments.AttachmentsSettings
import dev.cm4ker.meshnet.app.attachments.ClipboardAttachSource
import dev.cm4ker.meshnet.app.attachments.PickedAttachment
import dev.cm4ker.meshnet.app.attachments.StagedClipboardItem
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.location.LocateProblem
import dev.cm4ker.meshnet.app.location.PhoneLocationState
import dev.cm4ker.meshnet.app.location.PhoneLocationStore
import dev.cm4ker.meshnet.app.location.PlaceDraft
import dev.cm4ker.meshnet.app.location.PlaceDraftStore
import dev.cm4ker.meshnet.app.location.PlaceFormat
import dev.cm4ker.meshnet.app.location.PlaceMark
import dev.cm4ker.meshnet.app.location.PlaceMessageResult
import dev.cm4ker.meshnet.app.location.PlaceSource
import dev.cm4ker.meshnet.app.location.hasValidCoords
import dev.cm4ker.meshnet.app.model.ChunkedMessageList
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.MessageRecord
import dev.cm4ker.meshnet.app.model.MessageStatus
import dev.cm4ker.meshnet.app.model.RemovedContactRecord
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.model.ownReactionEmoji
import dev.cm4ker.meshnet.app.routing.routeSubtitleRu
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.text.AssembledGroup
import dev.cm4ker.meshnet.app.text.BodySegment
import dev.cm4ker.meshnet.app.text.ComposerCost
import dev.cm4ker.meshnet.app.text.ComposerEngine
import dev.cm4ker.meshnet.app.text.ComposerFormatChoice
import dev.cm4ker.meshnet.app.text.FoldedMultipart
import dev.cm4ker.meshnet.app.text.unreadBubbles
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.MentionQuery
import dev.cm4ker.meshnet.app.text.MultipartAssembler
import dev.cm4ker.meshnet.app.text.MultipartAssemblyStatus
import dev.cm4ker.meshnet.app.text.MultipartBodyPiece
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.SharedDomainText
import dev.cm4ker.meshnet.app.text.TextFormat
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.AttachComposerBar
import dev.cm4ker.meshnet.app.ui.components.AttachMenuSheet
import dev.cm4ker.meshnet.app.ui.components.BubbleMetaRow
import dev.cm4ker.meshnet.app.ui.components.ByKeyNoteCard
import dev.cm4ker.meshnet.app.ui.components.ChannelAccess
import dev.cm4ker.meshnet.app.ui.components.ChatBackdropCanvas
import dev.cm4ker.meshnet.app.ui.components.ChatDay
import dev.cm4ker.meshnet.app.ui.components.ChatDaysSheet
import dev.cm4ker.meshnet.app.ui.components.ChatDisplayItem
import dev.cm4ker.meshnet.app.ui.components.ChatFloatingDayOverlay
import dev.cm4ker.meshnet.app.ui.components.ChatScrollStick
import dev.cm4ker.meshnet.app.ui.components.ChatZoom
import dev.cm4ker.meshnet.app.ui.components.ChatZoomAnchor
import dev.cm4ker.meshnet.app.ui.components.ChatZoomVisibleItem
import dev.cm4ker.meshnet.app.ui.components.HiddenSenderStrip
import dev.cm4ker.meshnet.app.ui.components.HoldMenuReactPeopleSection
import dev.cm4ker.meshnet.app.ui.components.HoldRingButton
import dev.cm4ker.meshnet.app.ui.components.LinkPreviewSection
import dev.cm4ker.meshnet.app.ui.components.LockedRoomFooter
import dev.cm4ker.meshnet.app.ui.components.MathFormulaView
import dev.cm4ker.meshnet.app.ui.components.MessageDetailsSheet
import dev.cm4ker.meshnet.app.ui.components.NextChatPullBar
import dev.cm4ker.meshnet.app.ui.components.NoChannelFooter
import dev.cm4ker.meshnet.app.ui.components.NotContactFooter
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshBadge
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshEmojiPicker
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshSearchField
import dev.cm4ker.meshnet.app.ui.components.OmmeshToastBanner
import dev.cm4ker.meshnet.app.ui.components.PlaceComposerBar
import dev.cm4ker.meshnet.app.ui.components.PlaceComposerPanel
import dev.cm4ker.meshnet.app.ui.components.PlacePickerScreen
import dev.cm4ker.meshnet.app.ui.components.PlaceThumbCanvas
import dev.cm4ker.meshnet.app.ui.components.PlaceViewScreen
import dev.cm4ker.meshnet.app.ui.components.ReactionChipsRow
import dev.cm4ker.meshnet.app.ui.components.ReactionPeekOverlay
import dev.cm4ker.meshnet.app.ui.components.ReactionStore
import dev.cm4ker.meshnet.app.ui.components.RemovedContactFooter
import dev.cm4ker.meshnet.app.ui.components.SelectionFormatToolbar
import dev.cm4ker.meshnet.app.ui.components.StagedAttachment
import dev.cm4ker.meshnet.app.ui.components.StagedPhase
import dev.cm4ker.meshnet.app.ui.components.UiReactionGroup
import dev.cm4ker.meshnet.app.ui.components.UnrelayedBubbleStrip
import dev.cm4ker.meshnet.app.ui.components.VisibleItemMetric
import dev.cm4ker.meshnet.app.ui.components.buildChatDisplayItems
import dev.cm4ker.meshnet.app.ui.components.buildUiReactors
import dev.cm4ker.meshnet.app.ui.components.channelAccessOf
import dev.cm4ker.meshnet.app.ui.components.computeChatDays
import dev.cm4ker.meshnet.app.ui.components.copyToClipboard
import dev.cm4ker.meshnet.app.ui.components.findDayIndexForMessage
import dev.cm4ker.meshnet.app.ui.components.formatPickedMessagesCopy
import dev.cm4ker.meshnet.app.ui.components.formatPlaceWords
import dev.cm4ker.meshnet.app.ui.components.formatTechLabel
import dev.cm4ker.meshnet.app.ui.components.furthestSeenMessageIdForRead
import dev.cm4ker.meshnet.app.ui.components.groupUiReactions
import dev.cm4ker.meshnet.app.ui.components.hasValidPosition
import dev.cm4ker.meshnet.app.ui.components.isDirectMessageGaveUp
import dev.cm4ker.meshnet.app.ui.components.isDirectMessageTrying
import dev.cm4ker.meshnet.app.ui.components.isMessageRetryLooping
import dev.cm4ker.meshnet.app.ui.components.locateErrorMessage
import dev.cm4ker.meshnet.app.ui.components.nodeKindRu
import dev.cm4ker.meshnet.app.ui.components.rememberLinkMarkInlineContent
import dev.cm4ker.meshnet.app.ui.components.resolveRadioGpsPosition
import dev.cm4ker.meshnet.app.ui.components.routeLabelRu
import dev.cm4ker.meshnet.app.ui.components.sharePlainText
import dev.cm4ker.meshnet.app.ui.components.formatDayLabel
import androidx.compose.material3.LocalTextStyle
import dev.cm4ker.meshnet.app.ui.theme.LCD_FONT_SIZE_ADJUST
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshTextScale
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.senderNameColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val BUBBLE_BODY_STYLE = TextStyle(
    fontSize = 14.sp,
    lineHeight = 20.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )
)

private val COMPOSE_TAG_STYLE = TextStyle(
    fontSize = 11.sp,
    lineHeight = 15.sp,
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontFeatureSettings = "tnum",
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )
)

private data class ParsedReply(
    val mention: String?,
    val gap: String,
    val quote: String?,
    val body: String
)

private fun parseReplyHead(text: String): ParsedReply? {
    val h = SharedDomainText.parseReplyHead(text) ?: return null
    return ParsedReply(mention = h.mention, gap = h.gap, quote = h.quote, body = h.body)
}

private data class InspectedPlaceTarget(
    val place: PlaceMark,
    val caption: String,
    val isOutgoing: Boolean,
    val sender: String?,
    val timestamp: Long
)

private data class ComposerToast(
    val title: String,
    val detail: String? = null,
    val isError: Boolean = false,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

private val HH_MM_TABLE: Array<String> = Array(1440) { minOfDay ->
    val h = minOfDay / 60
    val m = minOfDay % 60
    val c = CharArray(5)
    c[0] = ('0'.code + h / 10).toChar()
    c[1] = ('0'.code + h % 10).toChar()
    c[2] = ':'
    c[3] = ('0'.code + m / 10).toChar()
    c[4] = ('0'.code + m % 10).toChar()
    String(c)
}

private fun fastFormatHhMm(tsSec: Long, tzOffsetSec: Long): String {
    if (tsSec <= 0L) return ""
    val localSec = tsSec + tzOffsetSec
    val modDay = ((localSec % 86_400L) + 86_400L) % 86_400L
    return HH_MM_TABLE[(modDay / 60L).toInt()]
}

private fun fastDayBucket(tsSec: Long, tzOffsetSec: Long): Long =
    if (tsSec <= 0L) -1L else (tsSec + tzOffsetSec) / 86_400L

@Immutable
private data class ParsedBodyCacheEntry(
    val replyHead: ParsedReply?,
    val displayBody: String,
    val jumboCount: Int,
    val place: PlaceMessageResult?,
    val hasRich: Boolean,
    val linkUrls: List<String>,
    val timeStr: String
)

@Immutable
private data class PreparedMessageRow(
    val msg: MessageRecord,
    val showDay: Boolean,
    val dayLabel: String,
    val isLead: Boolean,
    val showSenderHeader: Boolean,
    val showChannelAvatar: Boolean,
    val timeStr: String,
    val replyHead: ParsedReply?,
    val displayBody: String,
    val jumboCount: Int,
    val place: PlaceMessageResult?,
    val hasRich: Boolean,
    val linkUrls: List<String>,
    val assembly: AssembledGroup? = null
)

/** Jumbo emoji sizing matching Web's `.jumbo-1/2/3` (`1 -> 52sp`, `2 -> 40sp`, `3 -> 32sp`). */
internal fun jumboEmojiFontSp(count: Int): Int = when (count) {
    1 -> 72
    2 -> 56
    3 -> 44
    else -> 14
}

private class ConversationConfig(
    val conversationId: String,
    val snapshot: SessionSnapshot,
    val messagesFlow: StateFlow<ChunkedMessageList>?,
    val isAppForeground: Boolean,
    val backdropEnabled: Boolean,
    val largeEmoji: Boolean,
    val homoglyphsEnabled: Boolean,
    val linkPreviewsEnabled: Boolean,
    val initialDraft: String,
    val initialJumpMessageId: String?,
    val initialFindSender: String?,
    val nextUnreadChat: Triple<String, String, Int>?
)

private class ConversationCallbacks(
    val onDraftChange: (String) -> Unit,
    val onOpenChannelInfo: ((Int) -> Unit)?,
    val onOpenContactProfile: ((String) -> Unit)?,
    val onOpenContactRoute: ((String) -> Unit)?,
    val onOpenAttachmentsSettings: () -> Unit,
    val onShowOnMeshMap: ((Double, Double) -> Unit)?,
    val onSendAdvert: ((Boolean) -> Unit)?,
    val onSendReaction: (String, String) -> Unit,
    val onClearUnreadReactions: () -> Unit,
    val onDeleteMessage: (String) -> Unit,
    val onRetryMessage: (String, Boolean) -> Unit,
    val onBack: () -> Unit,
    val onSend: (String) -> Unit,
    val onSendOptions: ((text: String, flood: Boolean, original: String?) -> Unit)?,
    val onDiscardQueued: ((String) -> Unit)?,
    val onCancelRetry: ((String) -> Unit)?,
    val onSetViewing: ((String?, Boolean) -> Unit)?,
    val onMarkReadUpTo: ((String) -> Unit)?,
    val onMarkReactionsRead: ((List<String>) -> Unit)?,
    val onRetryReaction: ((String, String) -> Unit)?,
    val onRestoreRemovedContact: ((String) -> Unit)?,
    val onAddContactFromBanner: ((String) -> Unit)?,
    val onDeleteConversation: (() -> Unit)?,
    val onOpenNextUnread: ((String) -> Unit)?,
    val onUndoDeleteMessages: ((List<MessageRecord>) -> Unit)?,
    val onBlockSenderGlobal: ((String) -> Unit)?,
    val onRequestTelemetry: (() -> Unit)?
)

private class ConversationUiState(
    conversationId: String,
    initialDraft: String,
    initialFindSender: String?,
    initialPinnedToBottom: Boolean,
    prefs: SharedPreferences
) {
    /** Whether the viewport is pinned to live incoming messages (parity with `stuck` in `ChatView.tsx`). */
    var pinnedToBottom by mutableStateOf(initialPinnedToBottom)
    /** Set while the user is actively dragging/wheeling the message list so programmatic/IME resizes never unpin. */
    var userInputScrolling by mutableStateOf(false)
    /** Temporary per-chat text scale while pinched away from the reader's usual size (`null` = normal). */
    var chatZoomScale by mutableStateOf<Float?>(null)
    /** Anchor captured before a zoom reflow so `LazyColumn` keeps the pinched line under the fingers. */
    var pendingZoomAnchor: ChatZoomAnchor? = null
    var legacyBlockedSenders by mutableStateOf(
        prefs.getStringSet("blocked_senders_$conversationId", null)?.toSet() ?: emptySet()
    )
    var unfoldedHiddenRuns by mutableStateOf<Set<String>>(emptySet())
    val draftState = TextFieldState(
        initialText = initialDraft,
        initialSelection = TextRange(initialDraft.length)
    )
    val draftText: String get() = draftState.text.toString()
    val draftSelection: TextRange get() = draftState.selection
    fun setDraft(text: String, selection: TextRange = TextRange(text.length)) {
        val start = selection.start.coerceIn(0, text.length)
        val end = selection.end.coerceIn(0, text.length)
        draftState.edit {
            replace(0, length, text)
            this.selection = TextRange(start, end)
        }
    }
    var attachRun by mutableIntStateOf(0)
    private var appliedInitialFindSender: String? = initialFindSender
    var searching by mutableStateOf(!initialFindSender.isNullOrBlank())
    var searchQuery by mutableStateOf("")
    var findSender by mutableStateOf(initialFindSender?.takeIf { it.isNotBlank() })
    var replyTarget by mutableStateOf<MessageRecord?>(null)
    var autoQuoteLine by mutableStateOf("")
    var selecting by mutableStateOf(false)
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
    var flashMsgId by mutableStateOf<String?>(null)
    var dayPickerDayIdx by mutableStateOf<Int?>(null)
    var cursiveOverride by mutableStateOf(false)
    var shorteningLink by mutableStateOf(false)
    var placePickerOpen by mutableStateOf(false)
    var staged by mutableStateOf<StagedAttachment?>(null)
    var uploadJob by mutableStateOf<kotlinx.coroutines.Job?>(null)
    var matchCursor by mutableIntStateOf(0)
    val revealedSpoilersByMsg = mutableStateMapOf<String, Set<Int>>()
    val returnStack = mutableStateListOf<String>()
    val revealOffsetPx = mutableFloatStateOf(0f)
    var clearedUnreadReactIds by mutableStateOf<Set<String>>(emptySet())
    var freshReactMsgIds by mutableStateOf<Set<String>>(emptySet())
    var nextPullPx by mutableFloatStateOf(0f)
    val nextHapticFired = booleanArrayOf(false)
    val userScrollTickState = mutableIntStateOf(0)
    var matchDisplayIndices by mutableStateOf<List<Int>>(emptyList())
    var matchMsgIds by mutableStateOf<Set<String>>(emptySet())

    fun applyInitialFindSender(nextInitial: String?) {
        if (appliedInitialFindSender != nextInitial) {
            appliedInitialFindSender = nextInitial
            searching = !nextInitial.isNullOrBlank()
            findSender = nextInitial?.takeIf { it.isNotBlank() }
        }
    }

    fun exitSelecting() {
        selecting = false
        selectedIds = emptySet()
    }

    fun cancelSearch() {
        searching = false
        searchQuery = ""
        findSender = null
    }

    fun toggleSelect(msgId: String) {
        val next = if (msgId in selectedIds) selectedIds - msgId else selectedIds + msgId
        selectedIds = next
        if (next.isEmpty()) selecting = false
    }

    fun toggleHiddenRun(runId: String) {
        unfoldedHiddenRuns = if (runId in unfoldedHiddenRuns) {
            unfoldedHiddenRuns - runId
        } else {
            unfoldedHiddenRuns + runId
        }
    }

    fun dropStaged(context: Context) {
        attachRun++
        uploadJob?.cancel()
        uploadJob = null
        AttachmentsEngine.cleanupStagedTempFile(context, staged?.picked?.uri)
        staged = null
    }
}

private class ConversationOverlayState {
    var inspectedMsg by mutableStateOf<MessageRecord?>(null)
    var longPressTarget by mutableStateOf<Pair<MessageRecord, Float>?>(null)
    var holdMenuExpanded by mutableStateOf(false)
    var holdMenuPeopleOpen by mutableStateOf(false)
    var peekingReaction by mutableStateOf<UiReactionGroup?>(null)
    var toastState by mutableStateOf<ComposerToast?>(null)
    val composerFocusRequester = FocusRequester()
    var inspectedPlace by mutableStateOf<InspectedPlaceTarget?>(null)
    var headerInfoSheetOpen by mutableStateOf(false)
    var whoPickMatches by mutableStateOf<Pair<String, List<ContactRecord>>?>(null)
    var whoUnknownMsg by mutableStateOf<MessageRecord?>(null)
    var attachMenuOpen by mutableStateOf(false)
    var sendMenuOpen by mutableStateOf(false)
    var deleteConvConfirmOpen by mutableStateOf(false)

    fun dismissHoldMenu() {
        longPressTarget = null
        holdMenuExpanded = false
        holdMenuPeopleOpen = false
    }

    fun showToast(
        title: String,
        detail: String? = null,
        isError: Boolean = false,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        toastState = ComposerToast(title, detail, isError, actionLabel, onAction)
    }
}

private class ConversationLaunchers {
    var onPhotoPicked: (android.net.Uri) -> Unit = {}
    var onFilePicked: (android.net.Uri) -> Unit = {}
    var onLocationPermResult: (Map<String, Boolean>) -> Unit = {}
    var launchPhoto: () -> Unit = {}
    var launchFile: () -> Unit = {}
    var launchLocationPerm: () -> Unit = {}
}

private class ConversationDerivedState(
    val prefs: SharedPreferences,
    val appPrefs: OmmeshAppPrefs,
    val lang: String,
    val previewMode: String,
    val previewsAllowed: Boolean,
    val previewsAutoLoad: Boolean,
    val effectiveBackground: String,
    val messages: List<MessageRecord>,
    val foldedMultipart: FoldedMultipart,
    val isChannel: Boolean,
    val isPrefixOnly: Boolean,
    val targetContact: ContactRecord?,
    val removedContact: RemovedContactRecord?,
    val isKeylessChannel: Boolean,
    val channelExists: Boolean,
    val isSlotlessChannel: Boolean,
    val isLockedRoom: Boolean,
    val isDirect: Boolean,
    val isMany: Boolean,
    val selfName: String?,
    val displayItems: List<ChatDisplayItem>,
    val initialUnread: Int,
    val unreadBubbleCount: Int,
    val firstUnreadMsgId: String?,
    val listState: LazyListState,
    val scope: CoroutineScope,
    val unreadReactionMsgIdList: List<String>,
    val unreadReactionTotalCount: Int,
    val nextPullThresholdPx: Float,
    val listNestedScroll: NestedScrollConnection,
    val timeFmt: SimpleDateFormat,
    val attachSettings: AttachmentsSettings,
    val phoneState: PhoneLocationState,
    val radioKey: String,
    val radioAt: LatLon?,
    val radioHasGps: Boolean,
    val mePos: LatLon?,
    val place: PlaceDraft?,
    val title: String,
    val subtitle: String?,
    val nodeType: Int,
    val channelAccess: ChannelAccess?,
    val qTrim: String,
    val hasSearchCriteria: Boolean,
    val tzOffsetSec: Long,
    val bodyCache: android.util.LruCache<String, ParsedBodyCacheEntry>,
    val dayLabelCache: HashMap<Long, String>,
    val chatDays: List<ChatDay>,
    val isReadOnlyFooter: Boolean,
    val isNeverHeardByKeyDm: Boolean,
    val online: Boolean
)

private class ConversationComposerMetrics(
    val mentionPrefix: String,
    val mentionBytes: Int,
    val emptyText: Boolean,
    val nothing: Boolean,
    val bodyTrim: String,
    val packOn: Boolean,
    val packNear: Boolean,
    val packCursive: Boolean,
    val packedBody: String,
    val cost: ComposerCost,
    val ceiling: Int,
    val textBudget: Int,
    val typedBodyBytes: Int,
    val packedBodyBytes: Int,
    val savedBytes: Int,
    val shownUsed: Int,
    val shownBudget: Int,
    val overBytes: Int,
    val overLimit: Boolean,
    val nearLimit: Boolean,
    val airtimeText: String?,
    val uploading: Boolean,
    val activeMention: MentionQuery?,
    val mentionMatches: List<String>,
    val hasComposerSelection: Boolean,
    val activeFormatChoices: Set<ComposerFormatChoice>
)

private fun isSenderBlockedInChat(
    appPrefs: OmmeshAppPrefs,
    conversationId: String,
    isChannel: Boolean,
    legacyBlockedSenders: Set<String>,
    senderName: String?,
    roomAuthorPrefix: String? = null
): Boolean {
    if (AppSettingsStore.isSenderBlocked(
            appPrefs, conversationId, senderName, roomAuthorPrefix, isSignedRoomPost = roomAuthorPrefix != null
        )) return true
    return isChannel && senderName != null && senderName in legacyBlockedSenders
}

private fun isReactionBlockedInChat(
    appPrefs: OmmeshAppPrefs,
    isChannel: Boolean,
    legacyBlockedSenders: Set<String>,
    by: String
): Boolean {
    if (AppSettingsStore.isReactionBlocked(appPrefs, by)) return true
    return isChannel && by in legacyBlockedSenders
}

private class ConversationActions(
    val context: Context,
    val config: ConversationConfig,
    val callbacks: ConversationCallbacks,
    val ui: ConversationUiState,
    val overlay: ConversationOverlayState,
    val derived: ConversationDerivedState,
    val launchers: ConversationLaunchers,
    private val focusManager: FocusManager,
    private val keyboardController: SoftwareKeyboardController?
) {
    fun hideKeyboard() {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    fun isSenderNameBlocked(senderName: String?): Boolean =
        isSenderBlockedInChat(
            derived.appPrefs,
            config.conversationId,
            derived.isChannel,
            ui.legacyBlockedSenders,
            senderName
        )

    fun isReactionByBlocked(by: String): Boolean =
        isReactionBlockedInChat(
            derived.appPrefs,
            derived.isChannel,
            ui.legacyBlockedSenders,
            by
        )

    fun canReact(msg: MessageRecord): Boolean {
        if (config.snapshot.status != SessionStatus.READY) return false
        val open = if (derived.isChannel) derived.channelExists else derived.targetContact?.type == 1
        if (!open) return false
        return msg.direction == MessageDirection.IN ||
            msg.status == MessageStatus.SENT ||
            msg.status == MessageStatus.DELIVERED
    }

    fun visibleReactionsFor(msg: MessageRecord): List<UiReactionGroup> =
        groupUiReactions(
            reactions = msg.reactions,
            selfName = derived.selfName,
            isChannel = derived.isChannel,
            isBlocked = ::isReactionByBlocked
        )

    fun reactToMessage(msg: MessageRecord, emoji: String) {
        if (!canReact(msg)) {
            overlay.showToast(
                title = OmmeshI18n.t("common.error.notConnected"),
                isError = true
            )
            return
        }
        val currentMine = ownReactionEmoji(msg.reactions, derived.selfName)
        if (emoji != currentMine) {
            ReactionStore.note(context, emoji)
        }
        callbacks.onSendReaction(msg.id, emoji)
    }

    fun askForBucket() {
        overlay.showToast(
            title = OmmeshI18n.t("chats.attach.notSet"),
            detail = OmmeshI18n.t("chats.attach.notSetDetail"),
            actionLabel = OmmeshI18n.t("chats.attach.setUp"),
            onAction = callbacks.onOpenAttachmentsSettings
        )
    }

    fun insertLink(link: String) {
        val current = ui.draftText
        val glue = if (current.trim().isEmpty()) "" else " "
        val next = current + glue + link
        ui.setDraft(next)
        val clean = if (ui.autoQuoteLine.isNotEmpty() && next.startsWith(ui.autoQuoteLine)) {
            next.removePrefix(ui.autoQuoteLine)
        } else next
        callbacks.onDraftChange(clean)
    }

    private fun reportTooBig(kind: AttachKind, name: String, size: Long) {
        if (kind == AttachKind.FILE) {
            overlay.showToast(
                title = OmmeshI18n.t(
                    "chats.attach.tooBig",
                    "name" to name,
                    "size" to AttachmentsEngine.sizeText(size),
                    "max" to AttachmentsEngine.sizeText(AttachmentsEngine.MAX_FILE_BYTES),
                    lang = derived.lang
                ),
                isError = true
            )
        } else {
            overlay.showToast(
                title = OmmeshI18n.t(
                    "chats.attach.photoTooBig",
                    "size" to AttachmentsEngine.sizeText(size),
                    "max" to AttachmentsEngine.sizeText(AttachmentsEngine.MAX_PHOTO_BYTES),
                    lang = derived.lang
                ),
                isError = true
            )
        }
    }

    private fun takesAttachment(kind: AttachKind, picked: PickedAttachment): Boolean {
        if (kind == AttachKind.FILE && picked.size > AttachmentsEngine.MAX_FILE_BYTES) {
            reportTooBig(kind, picked.name, picked.size)
            return false
        }
        if (kind == AttachKind.PHOTO && picked.size > AttachmentsEngine.MAX_PHOTO_BYTES) {
            reportTooBig(kind, picked.name, picked.size)
            return false
        }
        return true
    }

    private suspend fun uploadOne(kind: AttachKind, picked: PickedAttachment): Boolean {
        val id = "${System.currentTimeMillis()}-${picked.hashCode()}"
        var uploadBytes: ByteArray? = null
        var uploadName = picked.name
        var uploadMime = picked.mimeType
        var uploadSize = picked.size
        var thumb: Bitmap? = null

        if (kind == AttachKind.PHOTO) {
            ui.staged = StagedAttachment(id, kind, picked, picked.size, null, StagedPhase.UPLOADING, 0f)
            val compressed = runCatching { AttachmentsEngine.compressPhoto(context, picked) }.getOrNull()
            if (compressed == null) {
                ui.staged = StagedAttachment(id, kind, picked, picked.size, null, StagedPhase.ERROR, 0f, AttachErrorCode.PHOTO)
                return false
            }
            uploadBytes = compressed.bytes
            uploadName = compressed.name
            uploadMime = compressed.mimeType
            uploadSize = compressed.bytes.size.toLong()
            thumb = compressed.thumb
        }

        ui.staged = StagedAttachment(id, kind, picked, uploadSize, thumb, StagedPhase.UPLOADING, 0f)
        return try {
            val settings = AttachmentsEngine.load(context)
            val key = AttachmentsEngine.keyFor(kind, uploadName, uploadMime)
            val putUrl = AttachmentsEngine.presignPut(settings, key)
            AttachmentsEngine.putBytes(
                url = putUrl,
                contentLength = uploadSize,
                openStream = {
                    uploadBytes?.inputStream()
                        ?: context.contentResolver.openInputStream(picked.uri)
                        ?: throw AttachException(AttachErrorCode.NETWORK)
                },
                fileName = uploadName,
                contentType = uploadMime,
                onProgress = { share ->
                    ui.staged = ui.staged?.takeIf { it.id == id }?.copy(progress = share)
                }
            )
            ui.staged = null
            AttachmentsEngine.cleanupStagedTempFile(context, picked.uri)
            insertLink(AttachmentsEngine.linkFor(key, settings))
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: AttachException) {
            ui.staged = ui.staged?.takeIf { it.id == id }?.copy(phase = StagedPhase.ERROR, errorCode = e.code, statusCode = e.status)
            false
        } catch (_: Throwable) {
            ui.staged = ui.staged?.takeIf { it.id == id }?.copy(phase = StagedPhase.ERROR, errorCode = AttachErrorCode.NETWORK, statusCode = 0)
            false
        }
    }

    fun startUpload(kind: AttachKind, picked: PickedAttachment) {
        if (!takesAttachment(kind, picked)) return
        val prevUri = ui.staged?.picked?.uri
        if (prevUri != null && prevUri != picked.uri) {
            AttachmentsEngine.cleanupStagedTempFile(context, prevUri)
        }
        val runId = ++ui.attachRun
        ui.uploadJob?.cancel()
        ui.uploadJob = derived.scope.launch {
            if (uploadOne(kind, picked) && ui.attachRun == runId) {
                ui.uploadJob = null
            }
        }
    }

    /**
     * Stages every pasted clipboard/IME item immediately while its temporary URI permission is
     * valid, then compresses and uploads them one after another. A failure stops the queue and
     * keeps the staged cache file so Retry works even after the clipboard changes.
     */
    fun startClipboardSources(sources: List<ClipboardAttachSource>, keepAlive: Any? = null) {
        if (sources.isEmpty()) return
        AttachmentsEngine.cleanupStagedTempFile(context, ui.staged?.picked?.uri)
        val runId = ++ui.attachRun
        ui.uploadJob?.cancel()
        ui.uploadJob = derived.scope.launch {
            val stagedItems = mutableListOf<StagedClipboardItem>()
            try {
                for (source in sources) {
                    if (ui.attachRun != runId) return@launch
                    stagedItems.add(AttachmentsEngine.stageClipboardSource(context, source))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                for (item in stagedItems) {
                    if (item is StagedClipboardItem.Ready) {
                        AttachmentsEngine.cleanupStagedTempFile(context, item.picked.uri)
                    }
                }
                throw e
            } finally {
                // Keep any IME InputContentInfo Parcelable strongly reachable until staging finishes.
                if (keepAlive != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N_MR1) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        val info = (keepAlive as? android.os.Bundle)
                            ?.getParcelable<android.view.inputmethod.InputContentInfo>("EXTRA_INPUT_CONTENT_INFO")
                        info?.releasePermission()
                    }
                }
            }

            for ((idx, item) in stagedItems.withIndex()) {
                if (ui.attachRun != runId) {
                    for (rest in idx until stagedItems.size) {
                        val rem = stagedItems[rest]
                        if (rem is StagedClipboardItem.Ready) {
                            AttachmentsEngine.cleanupStagedTempFile(context, rem.picked.uri)
                        }
                    }
                    return@launch
                }
                when (item) {
                    is StagedClipboardItem.TooBig -> reportTooBig(item.kind, item.name, item.size)
                    StagedClipboardItem.Unreadable -> overlay.showToast(
                        title = OmmeshI18n.t("chats.attach.photoFailed", lang = derived.lang),
                        isError = true
                    )
                    is StagedClipboardItem.Ready -> {
                        val ok = try {
                            uploadOne(item.kind, item.picked)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            for (rest in idx until stagedItems.size) {
                                val rem = stagedItems[rest]
                                if (rem is StagedClipboardItem.Ready) {
                                    AttachmentsEngine.cleanupStagedTempFile(context, rem.picked.uri)
                                }
                            }
                            throw e
                        }
                        if (!ok) {
                            // Keep the failed item's cache file for Retry; drop any unstarted files behind it.
                            for (rest in (idx + 1) until stagedItems.size) {
                                val rem = stagedItems[rest]
                                if (rem is StagedClipboardItem.Ready) {
                                    AttachmentsEngine.cleanupStagedTempFile(context, rem.picked.uri)
                                }
                            }
                            return@launch
                        }
                    }
                }
            }
            if (ui.attachRun == runId) {
                ui.uploadJob = null
            }
        }
    }

    fun pasteFromClipboard() {
        if (!AttachmentsEngine.attachmentsReady(derived.attachSettings)) {
            askForBucket()
            return
        }
        val sources = AttachmentsEngine.readClipboardSources(context)
        if (sources.isEmpty()) {
            overlay.showToast(OmmeshI18n.t("chats.attach.clipboardEmpty", lang = derived.lang))
            return
        }
        startClipboardSources(sources)
    }

    @OptIn(ExperimentalFoundationApi::class)
    fun handleReceivedContent(content: TransferableContent): TransferableContent? {
        val clip = content.clipEntry.clipData
        val sources = AttachmentsEngine.extractClipboardSources(context, clip, allowInlineDataUri = true)
        if (sources.isEmpty()) return content
        if (!AttachmentsEngine.attachmentsReady(derived.attachSettings)) {
            askForBucket()
        } else {
            startClipboardSources(sources, keepAlive = content.platformTransferableContent?.extras)
        }
        val desc = clip.description
        return content.consume { item ->
            AttachmentsEngine.isAttachableClipItem(context, item, desc) ||
                (item.uri == null && (
                    item.htmlText?.contains("data:image/", ignoreCase = true) == true ||
                        item.text?.toString()?.contains("data:image/", ignoreCase = true) == true
                    ))
        }
    }

    fun locatePhoneForPlace() {
        derived.scope.launch {
            val res = PhoneLocationStore.locateOnce(context)
            res.onFailure {
                val prob = PhoneLocationStore.state.value.problem
                overlay.showToast(locateErrorMessage(prob, derived.lang), isError = true)
                val radioAt = derived.radioAt
                if (radioAt != null) {
                    PlaceDraftStore.update(context, derived.radioKey, config.conversationId) {
                        it.copy(source = PlaceSource.RADIO, lat = radioAt.lat, lon = radioAt.lon, accuracy = null)
                    }
                } else {
                    ui.placePickerOpen = true
                }
            }.onSuccess { fix ->
                PlaceDraftStore.update(context, derived.radioKey, config.conversationId) {
                    if (it.source == PlaceSource.PHONE) it.copy(lat = fix.lat, lon = fix.lon, accuracy = fix.accuracy) else it
                }
            }
        }
    }

    fun handleLocationPermissionResult(granted: Map<String, Boolean>) {
        val ok = granted.values.any { it }
        if (ok) {
            locatePhoneForPlace()
        } else {
            PhoneLocationStore.noteProblem(LocateProblem.DENIED)
            overlay.showToast(locateErrorMessage(LocateProblem.DENIED, derived.lang), isError = true)
            val radioAt = derived.radioAt
            if (radioAt != null) {
                PlaceDraftStore.update(context, derived.radioKey, config.conversationId) {
                    it.copy(source = PlaceSource.RADIO, lat = radioAt.lat, lon = radioAt.lon, accuracy = null)
                }
            } else {
                ui.placePickerOpen = true
            }
        }
    }

    fun requestPhoneFixIfNeeded() {
        val currentFix = PhoneLocationStore.state.value.fix
        if (currentFix != null && System.currentTimeMillis() - currentFix.atMs < 60_000L) return
        if (PhoneLocationStore.hasPermission(context)) {
            locatePhoneForPlace()
        } else {
            launchers.launchLocationPerm()
        }
    }

    fun attachPlace() {
        hideKeyboard()
        PhoneLocationStore.seedLastKnown(context)
        val fix = PhoneLocationStore.state.value.fix
        val source = PlaceFormat.firstSource(
            fix = fix,
            canLocate = true,
            radio = derived.radioAt,
            radioGps = derived.radioHasGps
        )
        val rough = PlaceDraftStore.startsRough(context, derived.radioKey, config.conversationId, derived.isMany)
        if (source == null) {
            ui.placePickerOpen = true
            return
        }
        if (source == PlaceSource.RADIO && derived.radioHasGps) {
            callbacks.onRequestTelemetry?.invoke()
        }
        val lat = if (source == PlaceSource.PHONE) (fix?.lat ?: 0.0) else (derived.radioAt?.lat ?: 0.0)
        val lon = if (source == PlaceSource.PHONE) (fix?.lon ?: 0.0) else (derived.radioAt?.lon ?: 0.0)
        val acc = if (source == PlaceSource.PHONE) fix?.accuracy else null
        PlaceDraftStore.set(
            context,
            derived.radioKey,
            config.conversationId,
            PlaceDraft(source = source, lat = lat, lon = lon, accuracy = acc, rough = rough, open = true)
        )
        if (source == PlaceSource.PHONE) {
            requestPhoneFixIfNeeded()
        }
    }

    fun startReply(msg: MessageRecord) {
        val msgs = derived.messages
        val msgIdx = msgs.indexOfLast { it.id == msg.id }
        val laterFromSame = if (msgIdx >= 0) {
            msgs.subList(msgIdx + 1, msgs.size)
                .filter { it.direction == msg.direction && it.senderName == msg.senderName }
                .takeLast(12)
                .map { it.text }
        } else {
            emptyList()
        }
        val snippet = ComposerEngine.quoteOf(
            msg.text,
            later = laterFromSame,
            placeFallback = OmmeshI18n.t("chats.place.preview", lang = derived.lang)
        )
        val quoteLine = if (snippet.isNotEmpty()) ">$snippet\n" else ""
        val curText = ui.draftText
        val base = if (ui.autoQuoteLine.isNotEmpty() && curText.startsWith(ui.autoQuoteLine)) {
            curText.removePrefix(ui.autoQuoteLine)
        } else {
            curText
        }
        val nextDraft = quoteLine + base
        ui.replyTarget = msg
        ui.autoQuoteLine = quoteLine
        ui.setDraft(nextDraft)
        callbacks.onDraftChange(base)
        runCatching { overlay.composerFocusRequester.requestFocus() }
    }

    fun cancelReply() {
        val curText = ui.draftText
        val nextDraft = if (ui.autoQuoteLine.isNotEmpty() && curText.startsWith(ui.autoQuoteLine)) {
            curText.removePrefix(ui.autoQuoteLine)
        } else {
            curText
        }
        ui.replyTarget = null
        ui.autoQuoteLine = ""
        ui.setDraft(nextDraft)
        callbacks.onDraftChange(nextDraft)
    }

    fun prepareRow(displayIdx: Int, item: ChatDisplayItem.MessageItem): PreparedMessageRow {
        val msg = item.msg
        val items = derived.displayItems
        val prev = (items.getOrNull(displayIdx - 1) as? ChatDisplayItem.MessageItem)?.msg
        val next = (items.getOrNull(displayIdx + 1) as? ChatDisplayItem.MessageItem)?.msg
        val tz = derived.tzOffsetSec
        val day = fastDayBucket(msg.timestamp, tz)
        val prevDay = if (prev != null) fastDayBucket(prev.timestamp, tz) else -1L
        val nextDay = if (next != null) fastDayBucket(next.timestamp, tz) else -1L
        val showDay = msg.timestamp > 0L && (prev == null || day != prevDay)
        val isIn = msg.direction == MessageDirection.IN
        val samePrevSender = prev != null &&
            prev.direction == msg.direction &&
            prev.senderName == msg.senderName &&
            !showDay &&
            msg.id != derived.firstUnreadMsgId
        val sameNextSender = next != null &&
            next.direction == msg.direction &&
            next.senderName == msg.senderName &&
            day == nextDay &&
            next.id != derived.firstUnreadMsgId

        val cacheKey = "${msg.id}\u0000${msg.text.hashCode()}"
        var parsed = derived.bodyCache.get(cacheKey)
        if (parsed == null) {
            val shown = if (derived.appPrefs.readCyrillic) SharedDomainText.decodeLookalikes(msg.text) else msg.text
            val replyHead = parseReplyHead(shown)
            val displayBody = replyHead?.body ?: shown
            val hasRich = TextFormat.hasFormattingOrTokens(displayBody)
            val placeRes = PlaceFormat.placeMessage(displayBody)
            val linkUrls = if (derived.previewsAllowed && placeRes == null && hasRich) {
                TextFormat.extractPreviewUrls(displayBody)
            } else {
                emptyList()
            }
            val jumbo = if (replyHead == null && placeRes == null) {
                SharedDomainText.emojiOnlyCount(displayBody) ?: 0
            } else 0
            parsed = ParsedBodyCacheEntry(
                replyHead = replyHead,
                displayBody = displayBody,
                jumboCount = jumbo,
                place = placeRes,
                hasRich = hasRich,
                linkUrls = linkUrls,
                timeStr = fastFormatHhMm(msg.timestamp, tz)
            )
            derived.bodyCache.put(cacheKey, parsed)
        }
        val dayLabel = if (showDay) {
            derived.dayLabelCache.getOrPut(day) { formatDayLabel(msg.timestamp) }
        } else ""

        return PreparedMessageRow(
            msg = msg,
            showDay = showDay,
            dayLabel = dayLabel,
            isLead = !samePrevSender && displayIdx > 0 && !showDay,
            showSenderHeader = derived.isMany && isIn && !samePrevSender && !msg.senderName.isNullOrBlank(),
            showChannelAvatar = derived.isMany && isIn && !sameNextSender,
            timeStr = parsed.timeStr,
            replyHead = parsed.replyHead,
            displayBody = parsed.displayBody,
            jumboCount = parsed.jumboCount,
            place = parsed.place,
            hasRich = parsed.hasRich,
            linkUrls = parsed.linkUrls,
            assembly = derived.foldedMultipart.byAnchor[msg.id]
        )
    }

    fun sendWire(composer: ConversationComposerMetrics, raw: Boolean, flood: Boolean) {
        val p = derived.place
        val rawFits = composer.typedBodyBytes <= composer.textBudget
        if (composer.nothing || (p != null && !p.isReady()) || (if (raw) !rawFits else composer.overLimit) || composer.uploading) return
        val pLine = if (p != null) {
            if (p.source != PlaceSource.POINT) {
                PlaceDraftStore.rememberRough(context, derived.radioKey, config.conversationId, p.rough)
            }
            PlaceDraftStore.set(context, derived.radioKey, config.conversationId, null)
            if (composer.emptyText) p.wireLine() else "${p.wireLine()} "
        } else ""
        val wireBody = if (composer.emptyText) "" else if (raw) composer.bodyTrim else composer.packedBody
        val wireFull = composer.mentionPrefix + pLine + wireBody
        val origFull = if (!raw && !composer.emptyText && composer.packedBody != composer.bodyTrim) {
            composer.mentionPrefix + pLine + composer.bodyTrim
        } else null
        if (callbacks.onSendOptions != null) {
            callbacks.onSendOptions.invoke(wireFull, flood, origFull)
        } else {
            callbacks.onSend(wireFull)
        }
        ui.pinnedToBottom = true
        ui.setDraft("")
        ui.replyTarget = null
        ui.autoQuoteLine = ""
        ui.cursiveOverride = false
        callbacks.onDraftChange("")
    }

    fun replaceShortLink(originalText: String, shortUrl: String) {
        val cur = ui.draftText
        val idx = cur.indexOf(originalText)
        if (idx >= 0) {
            val next = cur.substring(0, idx) + shortUrl + cur.substring(idx + originalText.length)
            ui.setDraft(next)
            callbacks.onDraftChange(next)
        }
    }

    fun sendSplitParts(parts: List<String>, firstLead: String) {
        ui.pinnedToBottom = true
        ui.setDraft("")
        ui.replyTarget = null
        ui.autoQuoteLine = ""
        ui.cursiveOverride = false
        callbacks.onDraftChange("")
        parts.forEachIndexed { idx, part ->
            val full = (if (idx == 0) firstLead else "") + part
            if (callbacks.onSendOptions != null) callbacks.onSendOptions.invoke(full, false, null) else callbacks.onSend(full)
        }
    }

    fun toggleSelectionFormat(choice: ComposerFormatChoice) {
        val sel = ui.draftSelection
        val start = sel.min
        val end = sel.max
        val res = TextFormat.toggleSelectionFormat(ui.draftText, start, end, choice) ?: return
        ui.setDraft(res.text, TextRange(res.start, res.end))
        val clean = if (ui.autoQuoteLine.isNotEmpty() && res.text.startsWith(ui.autoQuoteLine)) {
            res.text.removePrefix(ui.autoQuoteLine)
        } else res.text
        callbacks.onDraftChange(clean)
    }

    fun pickMention(mention: MentionQuery, who: String) {
        val tag = ComposerEngine.mentionOf(who)
        val curText = ui.draftText
        val start = mention.start.coerceIn(0, curText.length)
        val end = ui.draftSelection.start.coerceIn(start, curText.length)
        val next = curText.substring(0, start) + tag + curText.substring(end)
        val caret = start + tag.length
        ui.setDraft(next, TextRange(caret))
        callbacks.onDraftChange(next)
    }

    fun openHeaderInfoOrProfile() {
        val chIdx = if (derived.isChannel && !derived.isKeylessChannel) {
            config.conversationId.removePrefix("ch:").toIntOrNull()
        } else null
        val contactKey = if (config.conversationId.startsWith("c:")) {
            config.conversationId.removePrefix("c:")
        } else null
        when {
            chIdx != null && callbacks.onOpenChannelInfo != null -> callbacks.onOpenChannelInfo.invoke(chIdx)
            contactKey != null && derived.targetContact != null && callbacks.onOpenContactProfile != null ->
                callbacks.onOpenContactProfile.invoke(contactKey)
            else -> overlay.headerInfoSheetOpen = true
        }
    }

    fun onSenderClicked(msg: MessageRecord) {
        hideKeyboard()
        val sender = msg.senderName?.ifBlank { null }
        if (sender != null && !ui.selecting) {
            val prefix = msg.roomAuthorPrefix
            val found = config.snapshot.contacts.filter {
                if (prefix != null) it.publicKey.startsWith(prefix, ignoreCase = true)
                else it.name.equals(sender, ignoreCase = true)
            }
            when {
                found.size == 1 && callbacks.onOpenContactProfile != null ->
                    callbacks.onOpenContactProfile.invoke(found[0].publicKey)
                found.size > 1 -> overlay.whoPickMatches = sender to found
                else -> overlay.whoUnknownMsg = msg
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConversationScreen(
    conversationId: String,
    snapshot: SessionSnapshot,
    messagesFlow: StateFlow<ChunkedMessageList>? = null,
    isAppForeground: Boolean = true,
    backdropEnabled: Boolean,
    largeEmoji: Boolean = true,
    homoglyphsEnabled: Boolean = true,
    linkPreviewsEnabled: Boolean = false,
    initialDraft: String = "",
    onDraftChange: (String) -> Unit = {},
    onOpenChannelInfo: ((Int) -> Unit)? = null,
    onOpenContactProfile: ((String) -> Unit)? = null,
    onOpenContactRoute: ((String) -> Unit)? = null,
    onOpenAttachmentsSettings: () -> Unit = {},
    onShowOnMeshMap: ((Double, Double) -> Unit)? = null,
    onSendAdvert: ((Boolean) -> Unit)? = null,
    onSendReaction: (String, String) -> Unit = { _, _ -> },
    onClearUnreadReactions: () -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onRetryMessage: (String, Boolean) -> Unit = { _, _ -> },
    onBack: () -> Unit,
    onSend: (String) -> Unit,
    initialJumpMessageId: String? = null,
    initialFindSender: String? = null,
    onSendOptions: ((text: String, flood: Boolean, original: String?) -> Unit)? = null,
    onDiscardQueued: ((String) -> Unit)? = null,
    onCancelRetry: ((String) -> Unit)? = null,
    onSetViewing: ((String?, Boolean) -> Unit)? = null,
    onMarkReadUpTo: ((String) -> Unit)? = null,
    onMarkReactionsRead: ((List<String>) -> Unit)? = null,
    onRetryReaction: ((String, String) -> Unit)? = null,
    onRestoreRemovedContact: ((String) -> Unit)? = null,
    onAddContactFromBanner: ((String) -> Unit)? = null,
    onDeleteConversation: (() -> Unit)? = null,
    onOpenNextUnread: ((String) -> Unit)? = null,
    nextUnreadChat: Triple<String, String, Int>? = null,
    onUndoDeleteMessages: ((List<MessageRecord>) -> Unit)? = null,
    onBlockSenderGlobal: ((String) -> Unit)? = null,
    onRequestTelemetry: (() -> Unit)? = null
) {
    val config = ConversationConfig(
        conversationId = conversationId,
        snapshot = snapshot,
        messagesFlow = messagesFlow,
        isAppForeground = isAppForeground,
        backdropEnabled = backdropEnabled,
        largeEmoji = largeEmoji,
        homoglyphsEnabled = homoglyphsEnabled,
        linkPreviewsEnabled = linkPreviewsEnabled,
        initialDraft = initialDraft,
        initialJumpMessageId = initialJumpMessageId,
        initialFindSender = initialFindSender,
        nextUnreadChat = nextUnreadChat
    )
    val callbacks = ConversationCallbacks(
        onDraftChange = onDraftChange,
        onOpenChannelInfo = onOpenChannelInfo,
        onOpenContactProfile = onOpenContactProfile,
        onOpenContactRoute = onOpenContactRoute,
        onOpenAttachmentsSettings = onOpenAttachmentsSettings,
        onShowOnMeshMap = onShowOnMeshMap,
        onSendAdvert = onSendAdvert,
        onSendReaction = onSendReaction,
        onClearUnreadReactions = onClearUnreadReactions,
        onDeleteMessage = onDeleteMessage,
        onRetryMessage = onRetryMessage,
        onBack = onBack,
        onSend = onSend,
        onSendOptions = onSendOptions,
        onDiscardQueued = onDiscardQueued,
        onCancelRetry = onCancelRetry,
        onSetViewing = onSetViewing,
        onMarkReadUpTo = onMarkReadUpTo,
        onMarkReactionsRead = onMarkReactionsRead,
        onRetryReaction = onRetryReaction,
        onRestoreRemovedContact = onRestoreRemovedContact,
        onAddContactFromBanner = onAddContactFromBanner,
        onDeleteConversation = onDeleteConversation,
        onOpenNextUnread = onOpenNextUnread,
        onUndoDeleteMessages = onUndoDeleteMessages,
        onBlockSenderGlobal = onBlockSenderGlobal,
        onRequestTelemetry = onRequestTelemetry
    )
    ConversationScreenBody(config = config, callbacks = callbacks)
}

@Composable
private fun rememberConversationLaunchers(): ConversationLaunchers {
    val holder = remember { ConversationLaunchers() }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) holder.onPhotoPicked(uri)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) holder.onFilePicked(uri)
    }
    val locationPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        holder.onLocationPermResult(granted)
    }
    holder.launchPhoto = { photoPicker.launch("image/*") }
    holder.launchFile = { filePicker.launch("*/*") }
    holder.launchLocationPerm = {
        locationPerm.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }
    return holder
}

@Composable
private fun ConversationScreenBody(
    config: ConversationConfig,
    callbacks: ConversationCallbacks
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }

    // Ensure reactive stores are loaded
    remember(context) {
        AppSettingsStore.currentOrLoad(context)
        AttachmentsEngine.load(context)
        PlaceDraftStore.ensureLoaded(context)
    }

    val ui = remember(config.conversationId, prefs) {
        ConversationUiState(
            conversationId = config.conversationId,
            initialDraft = config.initialDraft,
            initialFindSender = config.initialFindSender,
            initialPinnedToBottom = config.initialJumpMessageId == null,
            prefs = prefs
        )
    }
    remember(config.conversationId, config.initialFindSender) {
        ui.applyInitialFindSender(config.initialFindSender)
        Unit
    }
    val overlay = remember { ConversationOverlayState() }
    val launchers = rememberConversationLaunchers()
    val derived = rememberConversationDerived(config, callbacks, ui, prefs)

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val actions = remember(context, config, callbacks, ui, overlay, derived, launchers, focusManager, keyboardController) {
        ConversationActions(context, config, callbacks, ui, overlay, derived, launchers, focusManager, keyboardController)
    }
    launchers.onPhotoPicked = { uri ->
        val picked = AttachmentsEngine.inspectUri(context, uri)
        actions.startUpload(AttachKind.PHOTO, picked)
    }
    launchers.onFilePicked = { uri ->
        val picked = AttachmentsEngine.inspectUri(context, uri)
        actions.startUpload(AttachKind.FILE, picked)
    }
    launchers.onLocationPermResult = { granted ->
        actions.handleLocationPermissionResult(granted)
    }

    ConversationPreEffects(config, callbacks, ui, overlay, derived)

    if (ui.placePickerOpen) {
        ConversationPlacePickerOverlay(config, ui, derived)
        return
    }
    val placeDetailFull = overlay.inspectedPlace
    if (placeDetailFull != null) {
        ConversationPlaceViewOverlay(placeDetailFull, callbacks, overlay, derived)
        return
    }

    ConversationMainContent(config, callbacks, ui, overlay, derived, actions)
}

@Composable
private fun rememberConversationDerived(
    config: ConversationConfig,
    callbacks: ConversationCallbacks,
    ui: ConversationUiState,
    prefs: SharedPreferences
): ConversationDerivedState {
    val lang = LocalOmmeshLang.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val conversationId = config.conversationId
    val snapshot = config.snapshot

    val previewMode = remember(appPrefs.previewMode, config.linkPreviewsEnabled, prefs) {
        if (prefs.contains("preview_mode")) appPrefs.previewMode
        else if (config.linkPreviewsEnabled) OmmeshAppPrefs.PREVIEW_AUTO
        else OmmeshAppPrefs.PREVIEW_TAP
    }
    val previewsAllowed = previewMode != OmmeshAppPrefs.PREVIEW_OFF
    val previewsAutoLoad = previewMode == OmmeshAppPrefs.PREVIEW_AUTO

    val convRadioKey = snapshot.selfInfo?.publicKey
    val effectiveBackground = remember(appPrefs.chatBackgroundOverrides, appPrefs.chatBackground, conversationId, convRadioKey, config.backdropEnabled, prefs) {
        val override = appPrefs.chatBackgroundOverrideFor(conversationId, convRadioKey)
        when {
            override != null -> override
            prefs.contains("chat_background") || appPrefs.chatBackground != OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND ->
                appPrefs.chatBackground
            config.backdropEnabled -> "doodles"
            else -> "none"
        }
    }

    val flowMessages = config.messagesFlow?.collectAsState()?.value
    val rawMessages: List<MessageRecord> = flowMessages ?: snapshot.messages[conversationId].orEmpty()
    // Reassemble incoming split messages (#128) via Rust meshcore-domain; tick once a second only while assembling.
    var assemblyTick by remember(conversationId) { mutableIntStateOf(0) }
    val foldedMultipart = remember(rawMessages, assemblyTick) {
        MultipartAssembler.foldMessages(rawMessages, System.currentTimeMillis())
    }
    LaunchedEffect(foldedMultipart.hasAssembling) {
        if (!foldedMultipart.hasAssembling) return@LaunchedEffect
        while (true) {
            delay(1000L)
            assemblyTick += 1
        }
    }
    val messages: List<MessageRecord> = foldedMultipart.messages
    val isChannel = conversationId.startsWith("ch:")
    val isPrefixOnly = conversationId.startsWith("p:")
    val contactKeyLower = remember(conversationId) {
        if (conversationId.startsWith("c:")) conversationId.removePrefix("c:").lowercase(Locale.US) else null
    }
    val targetContact = remember(contactKeyLower, snapshot.contacts) {
        if (contactKeyLower != null) {
            snapshot.contacts.find { it.publicKey.equals(contactKeyLower, ignoreCase = true) }
        } else null
    }
    val removedContact = remember(contactKeyLower, targetContact, snapshot.removedContacts) {
        if (contactKeyLower != null && targetContact == null) {
            snapshot.removedContacts.entries
                .firstOrNull { it.key.equals(contactKeyLower, ignoreCase = true) }
                ?.value
        } else null
    }
    val isKeylessChannel = conversationId == "ch:-1"
    val channelExists = remember(conversationId, snapshot.channels) {
        if (!isChannel) false
        else {
            val idx = conversationId.removePrefix("ch:").toIntOrNull()
            idx != null && snapshot.channels.any { it.index == idx }
        }
    }
    val isSlotlessChannel = isChannel && !isKeylessChannel && snapshot.channels.isNotEmpty() && !channelExists
    val isLockedRoom = remember(targetContact, snapshot.logins) {
        val ct = targetContact ?: return@remember false
        if (ct.type != 3) return@remember false
        val login = snapshot.logins[ct.publicKey] ?: snapshot.logins[ct.publicKey.lowercase(Locale.US)]
        login?.ok != true
    }
    val isDirect = !isChannel && targetContact?.type != 3
    val isMany = isChannel || targetContact?.type == 3
    val selfName = snapshot.selfInfo?.name?.ifBlank { null }

    val displayItems = remember(messages, appPrefs.globalBlockedSenders, ui.legacyBlockedSenders, ui.unfoldedHiddenRuns, isChannel) {
        buildChatDisplayItems(
            messages = messages,
            isBlocked = { m ->
                m.direction == MessageDirection.IN &&
                    isSenderBlockedInChat(appPrefs, conversationId, isChannel, ui.legacyBlockedSenders, m.senderName, m.roomAuthorPrefix)
            },
            unfoldedRunIds = ui.unfoldedHiddenRuns
        )
    }

    val unreadPackets = snapshot.unread[conversationId] ?: 0
    val unreadRows = remember(rawMessages, unreadPackets, foldedMultipart.anchorOf) {
        if (unreadPackets == 0) emptyList() else unreadBubbles(
            rawMessages.asSequence().filter { it.direction == MessageDirection.IN }.map { it.id }.toList(),
            unreadPackets,
            foldedMultipart.anchorOf
        )
    }

    // Lock the initial unread divider once messages are available so arriving messages never
    // shift the "N new messages" banner downward while the reader scrolls through the backlog.
    var initialUnread by remember(conversationId) { mutableIntStateOf(0) }
    var firstUnreadMsgId by remember(conversationId) { mutableStateOf<String?>(null) }
    var unreadDividerLocked by remember(conversationId) { mutableStateOf(false) }
    if (!unreadDividerLocked && messages.isNotEmpty()) {
        initialUnread = unreadRows.size
        firstUnreadMsgId = unreadRows.firstOrNull()
        if (config.initialJumpMessageId == null && appPrefs.openAtUnread && firstUnreadMsgId != null) {
            ui.pinnedToBottom = false
        }
        unreadDividerLocked = true
    }

    val initialScrollIdx = remember(conversationId) {
        val jumpIdx = config.initialJumpMessageId?.let { jid ->
            displayItems.indexOfFirst { it is ChatDisplayItem.MessageItem && it.msg.id == jid }
        }?.takeIf { it >= 0 }
        val unreadIdx = if (jumpIdx == null && appPrefs.openAtUnread && firstUnreadMsgId != null) {
            displayItems.indexOfFirst { it is ChatDisplayItem.MessageItem && it.msg.id == firstUnreadMsgId }
                .takeIf { it >= 0 }
        } else null
        jumpIdx ?: unreadIdx ?: (displayItems.size - 1).coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialScrollIdx)
    val scope = rememberCoroutineScope()

    val unreadReactionMsgIdList = remember(
        conversationId,
        snapshot.unreadReactionMsgIds,
        snapshot.unreadReactions,
        messages,
        ui.clearedUnreadReactIds
    ) {
        val fromSnapshot = snapshot.unreadReactionMsgIds[conversationId].orEmpty()
        val fromMessages = messages.filter { m -> m.reactions.any { it.unread } }.map { it.id }
        val fromLegacy = snapshot.unreadReactions[conversationId]?.takeIf { it.isNotEmpty() }?.let(::listOf).orEmpty()
        val combined = LinkedHashSet<String>()
        combined.addAll(fromSnapshot)
        combined.addAll(fromMessages)
        combined.addAll(fromLegacy)
        combined.removeAll(ui.clearedUnreadReactIds)
        if (combined.size <= 1) return@remember combined.toList()
        val orderMap = HashMap<String, Int>(messages.size)
        messages.forEachIndexed { idx, m -> orderMap[m.id] = idx }
        combined.sortedBy { orderMap[it] ?: Int.MAX_VALUE }
    }
    val unreadReactionTotalCount = remember(
        snapshot.unreadReactionCounts[conversationId],
        unreadReactionMsgIdList,
        ui.clearedUnreadReactIds
    ) {
        val snapCount = snapshot.unreadReactionCounts[conversationId] ?: 0
        if (ui.clearedUnreadReactIds.isEmpty() && snapCount > 0) snapCount
        else unreadReactionMsgIdList.size
    }

    val nextPullThresholdPx = with(density) { 88.dp.toPx() }
    val nextPullMaxPx = with(density) { 124.dp.toPx() }
    val latestNextChat by rememberUpdatedState(config.nextUnreadChat)
    val latestOnOpenNext by rememberUpdatedState(callbacks.onOpenNextUnread)
    val latestPullEnabled by rememberUpdatedState(!ui.searching && !ui.selecting && config.nextUnreadChat != null && callbacks.onOpenNextUnread != null)
    val latestDisplayItemCount by rememberUpdatedState(displayItems.size)

    val listNestedScroll = remember(conversationId, nextPullThresholdPx, nextPullMaxPx, ui) {
        object : NestedScrollConnection {
            private var lastTickMs = 0L
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && abs(available.y) > 0.5f) {
                    ui.userInputScrolling = true
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastTickMs >= 120L) {
                        lastTickMs = now
                        ui.userScrollTickState.intValue += 1
                    }
                    if (available.y > 0f && ui.nextPullPx > 0f) {
                        val consumedY = minOf(available.y, ui.nextPullPx)
                        ui.nextPullPx = (ui.nextPullPx - consumedY).coerceAtLeast(0f)
                        if (ui.nextPullPx < nextPullThresholdPx) ui.nextHapticFired[0] = false
                        return Offset(0f, consumedY)
                    }
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && latestPullEnabled && available.y < 0f) {
                    val lastVis = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                    val atBottom = latestDisplayItemCount == 0 || lastVis >= latestDisplayItemCount - 1
                    if (atBottom) {
                        val add = (-available.y) * 0.55f
                        val next = (ui.nextPullPx + add).coerceIn(0f, nextPullMaxPx)
                        if (next >= nextPullThresholdPx && !ui.nextHapticFired[0]) {
                            ui.nextHapticFired[0] = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        ui.nextPullPx = next
                        return Offset(0f, available.y)
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (ui.nextPullPx > 0f) {
                    val fired = ui.nextPullPx >= nextPullThresholdPx
                    val target = latestNextChat
                    val start = ui.nextPullPx
                    ui.nextHapticFired[0] = false
                    if (fired && target != null) {
                        ui.nextPullPx = 0f
                        latestOnOpenNext?.invoke(target.first)
                    } else {
                        animate(start, 0f, animationSpec = tween(180)) { v, _ -> ui.nextPullPx = v }
                    }
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val attachSettings by AttachmentsEngine.settings.collectAsState()
    val placeDrafts by PlaceDraftStore.drafts.collectAsState()
    val phoneState by PhoneLocationStore.state.collectAsState()
    val radioKey = snapshot.selfInfo?.publicKey.orEmpty()
    val radioGpsStatus = remember(snapshot.selfInfo, snapshot.customVars, snapshot.telemetry["self"]) {
        resolveRadioGpsPosition(snapshot.selfInfo, snapshot.customVars, snapshot.telemetry["self"])
    }
    val radioAt = radioGpsStatus.position
    val radioHasGps = radioGpsStatus.hasGps
    val mePos: LatLon? = remember(phoneState.fix, radioAt) {
        val fix = phoneState.fix
        if (fix != null && System.currentTimeMillis() - fix.atMs <= 10 * 60_000L && hasValidCoords(fix.lat, fix.lon)) {
            LatLon(fix.lat, fix.lon)
        } else {
            radioAt
        }
    }
    val place = placeDrafts["$radioKey/$conversationId"]

    val headerInfo = remember(conversationId, snapshot, lang, removedContact) {
        when {
            isKeylessChannel -> {
                Triple(
                    OmmeshI18n.t("chats.conversation.keyless", lang = lang),
                    OmmeshI18n.t("chats.keyless.subtitle", lang = lang),
                    Pair(0, ChannelAccess.PUBLIC as ChannelAccess?)
                )
            }
            conversationId.startsWith("ch:") -> {
                val idx = conversationId.removePrefix("ch:").toIntOrNull() ?: 0
                val ch = snapshot.channels.find { it.index == idx }
                val fallback = OmmeshI18n.t("chats.conversation.channel", "index" to idx, lang = lang)
                val name = ch?.name?.ifBlank { fallback } ?: fallback
                val access = channelAccessOf(idx, name)
                val sub = if (isSlotlessChannel) OmmeshI18n.t("chats.channel.gone", lang = lang) else null
                Triple(name, sub, Pair(0, access))
            }
            conversationId.startsWith("c:") -> {
                val key = conversationId.removePrefix("c:")
                val contact = targetContact ?: removedContact?.contact
                val name = contact?.name?.ifBlank { key.take(8) } ?: key.take(8)
                val route = when {
                    removedContact != null -> OmmeshI18n.t("chats.chat.notOnRadio", lang = lang)
                    targetContact != null -> routeSubtitleRu(targetContact, snapshot.routing, System.currentTimeMillis()).text + " ›"
                    else -> OmmeshI18n.t("mesh.hops.none", lang = lang) + " ›"
                }
                Triple(name, route, Pair(contact?.type ?: 1, null))
            }
            conversationId.startsWith("p:") -> {
                val prefix = conversationId.removePrefix("p:").uppercase(Locale.US)
                Triple(
                    OmmeshI18n.t("chats.conversation.unknown", "prefix" to prefix, lang = lang),
                    OmmeshI18n.t("chats.chat.notOnRadio", lang = lang),
                    Pair(1, null)
                )
            }
            else -> Triple(conversationId, null, Pair(1, null))
        }
    }
    val (title, subtitle, avatarMeta) = headerInfo
    val (nodeType, channelAccess) = avatarMeta

    val qTrim = ui.searchQuery.trim()
    val hasSearchCriteria = qTrim.isNotEmpty() || !ui.findSender.isNullOrBlank()
    val tzOffsetSec = remember { TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L }
    val bodyCache = remember(conversationId, appPrefs.readCyrillic, previewsAllowed) {
        android.util.LruCache<String, ParsedBodyCacheEntry>(512)
    }
    val dayLabelCache = remember(lang) { HashMap<Long, String>(32) }
    val chatDays = remember(displayItems, tzOffsetSec, lang) {
        val rawMsgs = ArrayList<MessageRecord>(displayItems.size)
        val dispIndexByMsgIdx = IntArray(displayItems.size)
        var msgPos = 0
        for (i in displayItems.indices) {
            val item = displayItems[i] as? ChatDisplayItem.MessageItem ?: continue
            rawMsgs.add(item.msg)
            dispIndexByMsgIdx[msgPos++] = i
        }
        computeChatDays(rawMsgs, tzOffsetSec) { ts ->
            val bucket = fastDayBucket(ts, tzOffsetSec)
            dayLabelCache.getOrPut(bucket) { formatDayLabel(ts) }
        }.map { d ->
            val mappedIdx = dispIndexByMsgIdx.getOrElse(d.fromIndex) { d.fromIndex }
            if (mappedIdx == d.fromIndex) d else d.copy(fromIndex = mappedIdx)
        }
    }

    val isReadOnlyFooter = isPrefixOnly || removedContact != null || isKeylessChannel || isSlotlessChannel || isLockedRoom
    val isNeverHeardByKeyDm = targetContact != null && targetContact.type == 1 && targetContact.lastAdvert == 0L && messages.isEmpty()
    val online = snapshot.status == SessionStatus.READY

    return ConversationDerivedState(
        prefs = prefs,
        appPrefs = appPrefs,
        lang = lang,
        previewMode = previewMode,
        previewsAllowed = previewsAllowed,
        previewsAutoLoad = previewsAutoLoad,
        effectiveBackground = effectiveBackground,
        messages = messages,
        foldedMultipart = foldedMultipart,
        isChannel = isChannel,
        isPrefixOnly = isPrefixOnly,
        targetContact = targetContact,
        removedContact = removedContact,
        isKeylessChannel = isKeylessChannel,
        channelExists = channelExists,
        isSlotlessChannel = isSlotlessChannel,
        isLockedRoom = isLockedRoom,
        isDirect = isDirect,
        isMany = isMany,
        selfName = selfName,
        displayItems = displayItems,
        initialUnread = initialUnread,
        unreadBubbleCount = unreadRows.size,
        firstUnreadMsgId = firstUnreadMsgId,
        listState = listState,
        scope = scope,
        unreadReactionMsgIdList = unreadReactionMsgIdList,
        unreadReactionTotalCount = unreadReactionTotalCount,
        nextPullThresholdPx = nextPullThresholdPx,
        listNestedScroll = listNestedScroll,
        timeFmt = timeFmt,
        attachSettings = attachSettings,
        phoneState = phoneState,
        radioKey = radioKey,
        radioAt = radioAt,
        radioHasGps = radioHasGps,
        mePos = mePos,
        place = place,
        title = title,
        subtitle = subtitle,
        nodeType = nodeType,
        channelAccess = channelAccess,
        qTrim = qTrim,
        hasSearchCriteria = hasSearchCriteria,
        tzOffsetSec = tzOffsetSec,
        bodyCache = bodyCache,
        dayLabelCache = dayLabelCache,
        chatDays = chatDays,
        isReadOnlyFooter = isReadOnlyFooter,
        isNeverHeardByKeyDm = isNeverHeardByKeyDm,
        online = online
    )
}

@Composable
private fun rememberComposerMetrics(
    config: ConversationConfig,
    ui: ConversationUiState,
    derived: ConversationDerivedState
): ConversationComposerMetrics {
    val snapshot = config.snapshot
    val appPrefs = derived.appPrefs
    val draftText = ui.draftText
    val draftSelection = ui.draftSelection
    val mentionPrefix = remember(ui.replyTarget, derived.isMany, derived.title, snapshot.selfInfo?.name) {
        val rt = ui.replyTarget ?: return@remember ""
        val who = rt.senderName?.ifBlank { null }
            ?: if (rt.direction == MessageDirection.OUT) snapshot.selfInfo?.name else derived.title
        if (derived.isMany && !who.isNullOrBlank()) "@[$who] " else ""
    }
    val mentionBytes = remember(mentionPrefix) { mentionPrefix.toByteArray(Charsets.UTF_8).size }
    val userBodyAfterQuote = remember(draftText, ui.autoQuoteLine) {
        if (ui.autoQuoteLine.isNotEmpty() && draftText.startsWith(ui.autoQuoteLine)) {
            draftText.removePrefix(ui.autoQuoteLine).trim()
        } else {
            draftText.trim()
        }
    }
    val emptyText = userBodyAfterQuote.isEmpty()
    if (emptyText && ui.cursiveOverride) ui.cursiveOverride = false
    val nothing = emptyText && derived.place == null
    val placeLine = remember(derived.place) { derived.place?.wireLine().orEmpty() }
    val channelNamePrefix = if (derived.isChannel) "${snapshot.selfInfo?.name.orEmpty()}: " else ""
    val wirePrefix = remember(channelNamePrefix, mentionPrefix, placeLine) {
        channelNamePrefix + mentionPrefix + if (placeLine.isNotEmpty()) "$placeLine " else ""
    }
    val ceiling = remember(derived.isChannel, derived.targetContact?.type) {
        ComposerEngine.ceilingOf(isChannel = derived.isChannel, isRoom = derived.targetContact?.type == 3)
    }
    val headerBytes = remember(derived.isChannel, derived.targetContact?.outPathLen) {
        ComposerEngine.headerBytes(
            isChannel = derived.isChannel,
            pathBytes = if (derived.isChannel) 0 else ComposerEngine.pathBytes(derived.targetContact?.outPathLen ?: 0xff)
        )
    }
    val bodyTrim = if (emptyText) "" else draftText.trim()
    val packOn = appPrefs.lookalikesExact || appPrefs.lookalikesNear || appPrefs.lookalikesCursive || ui.cursiveOverride
    val packNear = appPrefs.lookalikesNear || ui.cursiveOverride
    val packCursive = appPrefs.lookalikesCursive || ui.cursiveOverride
    val packedBody = remember(bodyTrim, packOn, packNear, packCursive) {
        ComposerEngine.packLookalikes(
            bodyTrim,
            on = packOn,
            near = packNear,
            cursive = packCursive
        )
    }
    val cost = remember(bodyTrim, packedBody, wirePrefix, ceiling, headerBytes, snapshot.selfInfo) {
        ComposerEngine.costOf(
            typedText = bodyTrim,
            packedText = packedBody,
            prefixText = wirePrefix,
            ceiling = ceiling,
            header = headerBytes,
            spreadingFactor = snapshot.selfInfo?.spreadingFactor,
            bandwidthHz = snapshot.selfInfo?.bandwidthHz,
            codingRate = snapshot.selfInfo?.codingRate
        )
    }
    val textBudget = cost.budget
    val typedBodyBytes = cost.typed
    val packedBodyBytes = cost.used
    val savedBytes = (cost.typed - cost.used).coerceAtLeast(0)
    val placeLineBytes = if (placeLine.isNotEmpty()) ComposerEngine.utf8Bytes(placeLine) + 1 else 0
    val shownUsed = cost.used + if (placeLine.isNotEmpty()) (if (!emptyText) placeLineBytes else placeLineBytes - 1) else 0
    val shownBudget = cost.budget + placeLineBytes
    val overBytes = cost.over
    val overLimit = overBytes > 0
    val nearLimit = !overLimit && cost.used >= (cost.budget * 0.8)
    val airtimeText = remember(cost.airMs, derived.lang) {
        cost.airMs?.let { ms ->
            val v = String.format(if (derived.lang == "ru") Locale.forLanguageTag("ru") else Locale.US, "%.2f", ms / 1000.0)
            OmmeshI18n.t("chats.composer.seconds", "value" to v, lang = derived.lang)
        }
    }
    val uploading = ui.staged?.phase == StagedPhase.UPLOADING

    val activeMention = remember(draftText, draftSelection, derived.isMany) {
        if (!derived.isMany || draftSelection.start != draftSelection.end) null
        else ComposerEngine.mentionQuery(draftText, draftSelection.start)
    }
    val mentionPeople = remember(
        activeMention != null,
        derived.isMany,
        derived.messages.size,
        snapshot.contacts,
        snapshot.selfInfo?.name,
        appPrefs.globalBlockedSenders,
        ui.legacyBlockedSenders
    ) {
        if (!derived.isMany || activeMention == null) emptyList()
        else {
            val selfN = snapshot.selfInfo?.name.orEmpty()
            val seen = LinkedHashSet<String>(64)
            val startIdx = (derived.messages.size - 400).coerceAtLeast(0)
            for (i in derived.messages.lastIndex downTo startIdx) {
                val s = derived.messages[i].senderName
                if (!s.isNullOrBlank() && !s.equals(selfN, ignoreCase = true) &&
                    !isSenderBlockedInChat(appPrefs, config.conversationId, derived.isChannel, ui.legacyBlockedSenders, s, derived.messages[i].roomAuthorPrefix)
                ) {
                    seen.add(s)
                    if (seen.size >= 64) break
                }
            }
            for (ct in snapshot.contacts) {
                if (ct.type == 1 && ct.name.isNotBlank() && !ct.name.equals(selfN, ignoreCase = true) &&
                    !isSenderBlockedInChat(appPrefs, config.conversationId, derived.isChannel, ui.legacyBlockedSenders, ct.name)
                ) {
                    seen.add(ct.name)
                }
            }
            seen.toList()
        }
    }
    val mentionMatches = remember(activeMention, mentionPeople) {
        if (activeMention == null) emptyList()
        else ComposerEngine.findMentionMatches(mentionPeople, activeMention.query)
    }

    val hasComposerSelection = !ui.selecting && !ui.searching && !derived.isReadOnlyFooter &&
        draftSelection.length > 0 && draftText.isNotEmpty()
    val activeFormatChoices = remember(draftText, draftSelection, hasComposerSelection) {
        if (!hasComposerSelection) emptySet()
        else ComposerFormatChoice.entries
            .filter { ch -> TextFormat.isSelectionFormatted(draftText, draftSelection.min, draftSelection.max, ch) }
            .toSet()
    }

    return ConversationComposerMetrics(
        mentionPrefix = mentionPrefix,
        mentionBytes = mentionBytes,
        emptyText = emptyText,
        nothing = nothing,
        bodyTrim = bodyTrim,
        packOn = packOn,
        packNear = packNear,
        packCursive = packCursive,
        packedBody = packedBody,
        cost = cost,
        ceiling = ceiling,
        textBudget = textBudget,
        typedBodyBytes = typedBodyBytes,
        packedBodyBytes = packedBodyBytes,
        savedBytes = savedBytes,
        shownUsed = shownUsed,
        shownBudget = shownBudget,
        overBytes = overBytes,
        overLimit = overLimit,
        nearLimit = nearLimit,
        airtimeText = airtimeText,
        uploading = uploading,
        activeMention = activeMention,
        mentionMatches = mentionMatches,
        hasComposerSelection = hasComposerSelection,
        activeFormatChoices = activeFormatChoices
    )
}

@Composable
private fun ConversationPreEffects(
    config: ConversationConfig,
    callbacks: ConversationCallbacks,
    ui: ConversationUiState,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState
) {
    val context = LocalContext.current
    val conversationId = config.conversationId
    val currentUnread = config.snapshot.unread[conversationId] ?: 0

    // Persist typed or pasted text edits to DraftsStore whenever the composer state changes.
    val latestOnDraftChange by rememberUpdatedState(callbacks.onDraftChange)
    LaunchedEffect(ui.draftState) {
        var lastClean = config.initialDraft
        snapshotFlow { ui.draftState.text.toString() }
            .collect { current ->
                val clean = if (ui.autoQuoteLine.isNotEmpty() && current.startsWith(ui.autoQuoteLine)) {
                    current.removePrefix(ui.autoQuoteLine)
                } else {
                    current
                }
                if (clean != lastClean) {
                    lastClean = clean
                    latestOnDraftChange(clean)
                }
            }
    }
    DisposableEffect(ui) {
        onDispose {
            AttachmentsEngine.cleanupStagedTempFile(context, ui.staged?.picked?.uri)
        }
    }

    // Track whether the viewport is currently at the live bottom of the conversation.
    val isAtBottom by remember(derived.listState, derived.displayItems.size) {
        derivedStateOf {
            val total = derived.displayItems.size
            if (total == 0) return@derivedStateOf true
            val visible = derived.listState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf false
            !derived.listState.canScrollForward || visible.last().index >= total - 1
        }
    }
    val effectiveAtBottom = ChatScrollStick.effectiveAtBottom(
        isSearching = ui.searching,
        pinnedToBottom = ui.pinnedToBottom,
        layoutAtBottom = isAtBottom
    )

    // Keep the Rust session informed of which conversation is actually mounted on screen.
    val latestOnSetViewing by rememberUpdatedState(callbacks.onSetViewing)
    DisposableEffect(conversationId) {
        val openAtBottom = ui.pinnedToBottom && !ui.searching && (config.snapshot.unread[conversationId] ?: 0) == 0
        latestOnSetViewing?.invoke(conversationId, openAtBottom)
        onDispose {
            latestOnSetViewing?.invoke(null, false)
        }
    }
    LaunchedEffect(conversationId, effectiveAtBottom, config.isAppForeground) {
        if (config.isAppForeground) {
            latestOnSetViewing?.invoke(conversationId, effectiveAtBottom)
        }
    }

    // Telegram-style scroll-based reading: advance the read watermark ONLY through messages
    // that have actually appeared inside the foreground viewport.
    val latestDisplayItems by rememberUpdatedState(derived.displayItems)
    val latestOnMarkReadUpTo by rememberUpdatedState(callbacks.onMarkReadUpTo)
    val latestReadThrough by rememberUpdatedState(derived.foldedMultipart.readThrough)
    LaunchedEffect(
        conversationId,
        derived.listState,
        config.isAppForeground,
        currentUnread > 0,
        derived.displayItems.size
    ) {
        if (!config.isAppForeground || currentUnread <= 0 || latestOnMarkReadUpTo == null) {
            return@LaunchedEffect
        }
        var lastReportedId: String? = null
        snapshotFlow {
            val info = derived.listState.layoutInfo
            val metrics = info.visibleItemsInfo.map { vi ->
                VisibleItemMetric(index = vi.index, offset = vi.offset, size = vi.size)
            }
            furthestSeenMessageIdForRead(
                displayItems = latestDisplayItems,
                visibleItems = metrics,
                viewportStartOffset = info.viewportStartOffset,
                viewportEndOffset = info.viewportEndOffset,
                canScrollForward = derived.listState.canScrollForward
            )?.let { latestReadThrough[it] ?: it }
        }.collect { seenId ->
            if (seenId != null && seenId != lastReportedId) {
                lastReportedId = seenId
                latestOnMarkReadUpTo?.invoke(seenId)
            }
        }
    }

    // Clear unread reactions ONLY as those messages actually scroll into the foreground viewport!
    LaunchedEffect(conversationId, derived.listState, derived.unreadReactionMsgIdList, config.isAppForeground) {
        if (!config.isAppForeground || derived.unreadReactionMsgIdList.isEmpty()) return@LaunchedEffect
        val pendingSet = derived.unreadReactionMsgIdList.toHashSet()
        snapshotFlow {
            derived.listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
        }.collect { visibleKeys ->
            val seenNow = visibleKeys.filter { it in pendingSet && it !in ui.clearedUnreadReactIds }
            if (seenNow.isNotEmpty()) {
                ui.clearedUnreadReactIds = ui.clearedUnreadReactIds + seenNow
                ui.freshReactMsgIds = ui.freshReactMsgIds + seenNow
                if (callbacks.onMarkReactionsRead != null) {
                    callbacks.onMarkReactionsRead.invoke(seenNow)
                } else if (seenNow.size >= pendingSet.size) {
                    callbacks.onClearUnreadReactions()
                }
                derived.scope.launch {
                    delay(1_400L)
                    ui.freshReactMsgIds = ui.freshReactMsgIds - seenNow.toSet()
                }
            }
        }
    }

    // Jump straight to `initialJumpMessageId` when supplied (e.g. global search hit)
    LaunchedEffect(conversationId, config.initialJumpMessageId, derived.displayItems.size) {
        val targetId = config.initialJumpMessageId ?: return@LaunchedEffect
        val idx = derived.displayItems.indexOfFirst { it is ChatDisplayItem.MessageItem && it.msg.id == targetId }
        if (idx >= 0) {
            ui.pinnedToBottom = false
            derived.listState.scrollToItem(idx)
            ui.flashMsgId = targetId
        }
    }

    // BackHandler closes HoldMenu -> Multi-select -> In-chat search cleanly
    BackHandler(enabled = overlay.longPressTarget != null || ui.selecting || ui.searching) {
        when {
            overlay.longPressTarget != null -> overlay.dismissHoldMenu()
            ui.selecting -> ui.exitSelecting()
            ui.searching -> ui.cancelSearch()
        }
    }

    // Watch phone GPS live while a phone-sourced place is in the composer; follow radio GPS updates too
    DisposableEffect(derived.place?.source == PlaceSource.PHONE) {
        if (derived.place?.source == PlaceSource.PHONE) {
            val stop = PhoneLocationStore.startWatch(context)
            onDispose { stop() }
        } else {
            onDispose {}
        }
    }
    LaunchedEffect(derived.phoneState.fix, derived.radioAt, derived.place?.source) {
        val p = derived.place ?: return@LaunchedEffect
        val fix = derived.phoneState.fix
        val radioAt = derived.radioAt
        if (p.source == PlaceSource.PHONE && fix != null &&
            (fix.lat != p.lat || fix.lon != p.lon || fix.accuracy != p.accuracy)
        ) {
            PlaceDraftStore.update(context, derived.radioKey, conversationId) {
                it.copy(lat = fix.lat, lon = fix.lon, accuracy = fix.accuracy)
            }
        } else if (p.source == PlaceSource.RADIO && radioAt != null &&
            (radioAt.lat != p.lat || radioAt.lon != p.lon)
        ) {
            PlaceDraftStore.update(context, derived.radioKey, conversationId) {
                it.copy(lat = radioAt.lat, lon = radioAt.lon)
            }
        }
    }
}

@Composable
private fun ConversationPlacePickerOverlay(
    config: ConversationConfig,
    ui: ConversationUiState,
    derived: ConversationDerivedState
) {
    val context = LocalContext.current
    val place = derived.place
    val fix = derived.phoneState.fix
    val radioAt = derived.radioAt
    val contacts = config.snapshot.contacts
    val startCenter = remember(place, fix, radioAt, contacts) {
        when {
            place != null && place.isReady() -> LatLon(place.lat, place.lon) to 15.0
            fix != null -> LatLon(fix.lat, fix.lon) to 15.0
            radioAt != null -> radioAt to 15.0
            else -> {
                val placed = contacts.filter { hasValidCoords(it.lat, it.lon) }
                if (placed.isNotEmpty()) {
                    LatLon(placed.map { it.lat }.average(), placed.map { it.lon }.average()) to 11.0
                } else {
                    LatLon(55.7558, 37.6173) to 4.0
                }
            }
        }
    }
    PlacePickerScreen(
        initialCenter = startCenter.first,
        initialZoom = startCenter.second,
        me = derived.mePos,
        contacts = contacts,
        onDone = { pickedPt ->
            PlaceDraftStore.set(
                context,
                derived.radioKey,
                config.conversationId,
                PlaceDraft(
                    source = PlaceSource.POINT,
                    lat = pickedPt.lat,
                    lon = pickedPt.lon,
                    accuracy = null,
                    rough = place?.rough ?: false,
                    open = true
                )
            )
            ui.placePickerOpen = false
        },
        onBack = { ui.placePickerOpen = false }
    )
}

@Composable
private fun ConversationPlaceViewOverlay(
    placeDetailFull: InspectedPlaceTarget,
    callbacks: ConversationCallbacks,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState
) {
    PlaceViewScreen(
        lat = placeDetailFull.place.lat,
        lon = placeDetailFull.place.lon,
        approx = placeDetailFull.place.rough,
        caption = placeDetailFull.caption,
        title = i18n("chats.place.title"),
        isOutgoing = placeDetailFull.isOutgoing,
        me = derived.mePos,
        onShowOnMeshMap = callbacks.onShowOnMeshMap?.let { cb ->
            { lat, lon ->
                overlay.inspectedPlace = null
                cb(lat, lon)
            }
        },
        onBack = { overlay.inspectedPlace = null },
        sender = placeDetailFull.sender,
        timestamp = placeDetailFull.timestamp,
        accuracyM = placeDetailFull.place.u,
        placeLabel = placeDetailFull.place.label
    )
}

@Composable
private fun ConversationMainEffects(
    config: ConversationConfig,
    ui: ConversationUiState,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState
) {
    LaunchedEffect(ui.flashMsgId) {
        if (ui.flashMsgId != null) {
            delay(1_800L)
            ui.flashMsgId = null
        }
    }
    LaunchedEffect(overlay.toastState) {
        val current = overlay.toastState
        if (current != null) {
            delay(if (current.actionLabel != null) 7_500L else if (current.isError) 4_200L else 2_400L)
            overlay.toastState = null
        }
    }

    LaunchedEffect(derived.displayItems, ui.searching, derived.qTrim, ui.findSender) {
        if (!ui.searching || !derived.hasSearchCriteria) {
            ui.matchDisplayIndices = emptyList()
            ui.matchMsgIds = emptySet()
            ui.matchCursor = 0
            return@LaunchedEffect
        }
        val hits = withContext(Dispatchers.Default) {
            val idxOut = ArrayList<Int>(32)
            val idOut = HashSet<String>(32)
            val senderFilter = ui.findSender?.trim()
            val qTrim = derived.qTrim
            for (i in derived.displayItems.indices) {
                val item = derived.displayItems[i] as? ChatDisplayItem.MessageItem ?: continue
                val m = item.msg
                if (!senderFilter.isNullOrEmpty()) {
                    val mSender = m.senderName?.trim()
                    if (m.direction != MessageDirection.IN || !mSender.equals(senderFilter, ignoreCase = true)) {
                        continue
                    }
                }
                val textOk = if (qTrim.isEmpty()) true else {
                    m.text.contains(qTrim, ignoreCase = true) ||
                        SharedDomainText.decodeLookalikes(m.text).contains(qTrim, ignoreCase = true) ||
                        (m.senderName?.contains(qTrim, ignoreCase = true) == true)
                }
                if (textOk) {
                    idxOut.add(i)
                    idOut.add(m.id)
                }
            }
            idxOut to idOut
        }
        ui.matchDisplayIndices = hits.first
        ui.matchMsgIds = hits.second
        if (hits.first.isNotEmpty()) {
            ui.matchCursor = hits.first.lastIndex
            val target = hits.first[ui.matchCursor]
            ui.pinnedToBottom = false
            if (abs(target - derived.listState.firstVisibleItemIndex) > 25) {
                derived.listState.scrollToItem(target)
            } else {
                derived.listState.animateScrollToItem(target)
            }
        } else {
            ui.matchCursor = 0
        }
    }

    val density = LocalDensity.current
    val stickThresholdPx = remember(density) { with(density) { ChatScrollStick.STICK_THRESHOLD_DP.dp.roundToPx() } }
    val isDraggedState = derived.listState.interactionSource.collectIsDraggedAsState()
    val latestDisplayItems by rememberUpdatedState(derived.displayItems)

    // Update `pinnedToBottom` ONLY from user-driven drags/flings/wheel scrolls,
    // never from IME/composer viewport resizes or arriving messages.
    LaunchedEffect(derived.listState, stickThresholdPx) {
        var trackingUserScroll = false
        snapshotFlow {
            val info = derived.listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            val dist = ChatScrollStick.distanceFromBottomPx(
                totalItemsCount = info.totalItemsCount,
                lastVisibleIndex = last?.index ?: -1,
                lastVisibleOffset = last?.offset ?: 0,
                lastVisibleSize = last?.size ?: 0,
                viewportEndOffset = info.viewportEndOffset,
                afterContentPadding = info.afterContentPadding,
                canScrollForward = derived.listState.canScrollForward
            )
            ScrollTrackSample(
                dragged = isDraggedState.value || ui.userInputScrolling,
                scrolling = derived.listState.isScrollInProgress,
                distanceFromBottomPx = dist,
                totalItemsCount = info.totalItemsCount
            )
        }.collect { sample ->
            if (sample.dragged) {
                trackingUserScroll = true
            }
            if (trackingUserScroll) {
                if (sample.totalItemsCount > 0) {
                    ui.pinnedToBottom = ChatScrollStick.isWithinStickThreshold(
                        distanceFromBottomPx = sample.distanceFromBottomPx,
                        thresholdPx = stickThresholdPx
                    )
                }
                if (!isDraggedState.value && !sample.scrolling) {
                    ui.userInputScrolling = false
                    trackingUserScroll = false
                }
            }
        }
    }

    // Compensate for viewport height changes (IME open/close, multiline composer growth, reply/overflow bars)
    // so the live bottom stays right above the composer while typing (parity with `ChatView.tsx` ResizeObserver).
    LaunchedEffect(derived.listState, config.conversationId) {
        var prevViewportHeight = 0
        snapshotFlow { derived.listState.layoutInfo.viewportSize.height }.collect { nextHeight ->
            if (nextHeight <= 0) {
                prevViewportHeight = 0
                return@collect
            }
            val prevHeight = prevViewportHeight
            prevViewportHeight = nextHeight
            val items = latestDisplayItems
            when (
                val action = ChatScrollStick.onViewportHeightChanged(
                    prevHeightPx = prevHeight,
                    nextHeightPx = nextHeight,
                    pinnedToBottom = ui.pinnedToBottom,
                    totalItemsCount = items.size,
                    canScrollForward = derived.listState.canScrollForward
                )
            ) {
                ChatScrollStick.ViewportResizeAction.None -> Unit
                is ChatScrollStick.ViewportResizeAction.PinToBottom -> {
                    if (action.shrunkPx > 0f) {
                        safeScrollBy(derived.listState, action.shrunkPx)
                    }
                    if (derived.listState.canScrollForward && items.isNotEmpty()) {
                        scrollListToBottom(derived.listState, items.lastIndex)
                    }
                }
                is ChatScrollStick.ViewportResizeAction.ShiftBy -> {
                    safeScrollBy(derived.listState, action.deltaPx)
                }
            }
        }
    }

    val lastDisplayKey = derived.displayItems.lastOrNull()?.key
    val prevListRef = remember(config.conversationId) {
        object {
            var count: Int = derived.displayItems.size
            var lastKey: String? = lastDisplayKey
            var initialized: Boolean = false
        }
    }
    LaunchedEffect(config.conversationId, derived.displayItems.size, lastDisplayKey) {
        val prevCount = prevListRef.count
        val prevLastKey = prevListRef.lastKey
        val firstRun = !prevListRef.initialized
        val nextCount = derived.displayItems.size
        prevListRef.count = nextCount
        prevListRef.lastKey = lastDisplayKey
        prevListRef.initialized = true

        if (nextCount == 0 || ui.searching) return@LaunchedEffect

        if ((firstRun || prevCount == 0) && config.initialJumpMessageId == null) {
            val unreadIdx = if (derived.appPrefs.openAtUnread && derived.firstUnreadMsgId != null) {
                derived.displayItems.indexOfFirst {
                    it is ChatDisplayItem.MessageItem && it.msg.id == derived.firstUnreadMsgId
                }.takeIf { it >= 0 }
            } else null
            if (unreadIdx != null) {
                if (prevCount == 0) {
                    derived.listState.scrollToItem(unreadIdx)
                }
                snapshotFlow { derived.listState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
                ui.pinnedToBottom = !derived.listState.canScrollForward
            } else {
                ui.pinnedToBottom = true
                scrollListToBottom(derived.listState, nextCount - 1)
            }
            return@LaunchedEffect
        }

        val appendedAtEnd = prevCount > 0 && nextCount >= prevCount && lastDisplayKey != prevLastKey
        if (!appendedAtEnd) return@LaunchedEffect

        val currentUnread = config.snapshot.unread[config.conversationId] ?: 0
        val lastItem = derived.displayItems.lastOrNull() as? ChatDisplayItem.MessageItem
        val lastIsOutgoing = lastItem?.msg?.direction == MessageDirection.OUT
        when (
            ChatScrollStick.onItemsAppended(
                isSearching = ui.searching,
                isAppForeground = config.isAppForeground,
                pinnedToBottom = ui.pinnedToBottom,
                currentUnread = currentUnread,
                lastIsOutgoing = lastIsOutgoing
            )
        ) {
            ChatScrollStick.AppendAction.SCROLL_TO_BOTTOM_AND_PIN -> {
                ui.pinnedToBottom = true
                scrollListToBottom(derived.listState, nextCount - 1)
            }
            ChatScrollStick.AppendAction.UNPIN_AND_STAY -> {
                ui.pinnedToBottom = false
            }
            ChatScrollStick.AppendAction.KEEP_POSITION -> Unit
        }
    }
}

private data class ScrollTrackSample(
    val dragged: Boolean,
    val scrolling: Boolean,
    val distanceFromBottomPx: Int,
    val totalItemsCount: Int
)

private suspend fun safeScrollBy(listState: LazyListState, deltaPx: Float) {
    if (abs(deltaPx) <= 0.5f) return
    try {
        listState.scrollBy(deltaPx)
    } catch (e: CancellationException) {
        if (!currentCoroutineContext().isActive) throw e
    }
}

private suspend fun scrollListToBottom(listState: LazyListState, lastIndex: Int) {
    if (lastIndex < 0) return
    try {
        listState.scrollToItem(lastIndex)
        var guard = 0
        while (listState.canScrollForward && guard < 3) {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            val remaining = if (last != null && last.index == lastIndex) {
                (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset)
                    .coerceAtLeast(0)
            } else {
                info.viewportSize.height.coerceAtLeast(1)
            }
            if (remaining <= 0) break
            val consumed = listState.scrollBy(remaining.toFloat())
            if (consumed <= 0.5f) break
            guard++
        }
    } catch (e: CancellationException) {
        if (!currentCoroutineContext().isActive) throw e
    }
}

@Composable
private fun ConversationMainContent(
    config: ConversationConfig,
    callbacks: ConversationCallbacks,
    ui: ConversationUiState,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState,
    actions: ConversationActions
) {
    val c = LocalOmmeshColors.current
    val composer = rememberComposerMetrics(config, ui, derived)
    ConversationMainEffects(config, ui, overlay, derived)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.bg)
                .imePadding()
        ) {
            ConversationTopHeader(
                ui = ui,
                derived = derived,
                actions = actions,
                callbacks = callbacks
            )

            ConversationMessageFeed(
                config = config,
                callbacks = callbacks,
                ui = ui,
                overlay = overlay,
                derived = derived,
                composer = composer,
                actions = actions,
                modifier = Modifier.weight(1f)
            )

            ConversationComposerSection(
                config = config,
                callbacks = callbacks,
                ui = ui,
                overlay = overlay,
                derived = derived,
                composer = composer,
                actions = actions
            )
        }

        val lpTarget = overlay.longPressTarget
        if (lpTarget != null) {
            ConversationHoldMenuOverlay(
                lpTarget = lpTarget,
                config = config,
                callbacks = callbacks,
                ui = ui,
                overlay = overlay,
                derived = derived,
                actions = actions
            )
        }
    }

    ConversationDialogsAndSheets(
        config = config,
        callbacks = callbacks,
        ui = ui,
        overlay = overlay,
        derived = derived,
        composer = composer,
        actions = actions
    )
}

/* ============================================================================
 * Extracted ConversationScreen Sections (keeps ConversationScreen < 64KB JVM bytecode)
 * ============================================================================ */

@Composable
private fun ConversationTopHeader(
    ui: ConversationUiState,
    derived: ConversationDerivedState,
    actions: ConversationActions,
    callbacks: ConversationCallbacks
) {
    val c = LocalOmmeshColors.current
    if (ui.selecting) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.bg)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OmmeshIconButton(onClick = { ui.exitSelecting() }) {
                    OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 20.dp)
                }
                Text(
                    text = i18n("chats.pick.count", count = ui.selectedIds.size),
                    color = c.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
            }
            HorizontalDivider(color = c.border, thickness = 1.dp)
        }
    } else if (ui.searching) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.bg)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OmmeshSearchField(
                    value = ui.searchQuery,
                    onValueChange = { ui.searchQuery = it },
                    placeholder = i18n("chats.find.placeholder"),
                    trailingNote = if (derived.hasSearchCriteria) {
                        if (ui.matchDisplayIndices.isEmpty()) "0" else "${ui.matchCursor + 1}/${ui.matchDisplayIndices.size}"
                    } else null,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = i18n("common.cancel"),
                    color = c.accent,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(c.shape(4.dp))
                        .clickable { ui.cancelSearch() }
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                )
            }
            val findSender = ui.findSender
            if (!findSender.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(c.shape(14.dp))
                            .background(c.accentSubtle)
                            .border(1.dp, c.accent.copy(alpha = 0.45f), c.shape(14.dp))
                            .clickable { ui.findSender = null }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OmmeshAvatar(name = findSender, size = 18.dp)
                        Text(
                            text = findSender,
                            color = c.accent,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        OmmeshIcon(OmmeshIcons.Close, tint = c.accent, size = 13.dp)
                    }
                }
            }
            HorizontalDivider(color = c.border, thickness = 1.dp)
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.bg)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OmmeshIconButton(onClick = {
                    actions.hideKeyboard()
                    callbacks.onBack()
                }) {
                    OmmeshIcon(OmmeshIcons.Back, tint = c.textMuted, size = 20.dp)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(c.shape(6.dp))
                        .clickable { actions.openHeaderInfoOrProfile() }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OmmeshAvatar(
                        name = derived.title,
                        size = 32.dp,
                        nodeType = derived.nodeType,
                        channel = derived.channelAccess
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = derived.title,
                            color = c.text,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!derived.subtitle.isNullOrBlank()) {
                            Text(
                                text = derived.subtitle,
                                color = c.textMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                OmmeshIconButton(onClick = { ui.searching = true }) {
                    OmmeshIcon(OmmeshIcons.Search, tint = c.textMuted, size = 18.dp)
                }
            }
            HorizontalDivider(color = c.border, thickness = 1.dp)
        }
    }
}

@Composable
private fun ConversationMessageFeed(
    config: ConversationConfig,
    callbacks: ConversationCallbacks,
    ui: ConversationUiState,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState,
    composer: ConversationComposerMetrics,
    actions: ConversationActions,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val lang = derived.lang
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val appPrefs = derived.appPrefs
    val displayItems = derived.displayItems
    val listState = derived.listState
    val scope = derived.scope
    val baseDensity = LocalDensity.current
    val baseScale = LocalOmmeshTextScale.current
    val lookFontMultiplier = if (c.look == ThemeLook.LCD) LCD_FONT_SIZE_ADJUST else 1f
    val minSpanPx = with(baseDensity) { ChatZoom.MIN_SPAN_DP.dp.toPx() }
    val slopPx = with(baseDensity) { ChatZoom.SLOP_DP.dp.toPx() }
    val latestBaseScale by rememberUpdatedState(baseScale)
    val latestDisplayNotEmpty by rememberUpdatedState(displayItems.isNotEmpty())
    val latestActions by rememberUpdatedState(actions)

    // Changing the app's text size setting drops any temporary chat zoom (parity with `useChatZoom`).
    LaunchedEffect(baseScale) {
        ui.chatZoomScale = null
        ui.pendingZoomAnchor = null
    }

    // Hold the pinched line under the fingers right after `LazyColumn` re-measures at the new scale.
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo }.collect { info ->
            val anchor = ui.pendingZoomAnchor ?: return@collect
            ui.pendingZoomAnchor = null
            val visible = info.visibleItemsInfo.map { vi ->
                ChatZoomVisibleItem(
                    key = vi.key,
                    index = vi.index,
                    offset = vi.offset,
                    size = vi.size
                )
            }
            val delta = ChatZoom.computeAnchorCorrection(visible, anchor)
            if (delta != 0f) {
                listState.scrollBy(delta)
            }
        }
    }

    val effectiveListDensity = remember(baseDensity, ui.chatZoomScale, lookFontMultiplier) {
        val zoom = ui.chatZoomScale
        if (zoom == null) baseDensity
        else Density(density = baseDensity.density, fontScale = zoom * lookFontMultiplier)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(minSpanPx, slopPx) {
                // Smooth temporary two-finger pinch-to-zoom for chat messages (parity with `apps/web/src/lib/chatZoom.ts`).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var tracking = false
                    var pinching = false
                    var hadPinch = false
                    var idA: PointerId? = null
                    var idB: PointerId? = null
                    var startSpan = 0f
                    var startScale = latestBaseScale
                    var liveScale = startScale
                    var anchor: ChatZoomAnchor? = null

                    fun settleActivePinch() {
                        if (!pinching) return
                        val prevZoom = ui.chatZoomScale
                        val prevEffective = prevZoom ?: latestBaseScale
                        val settled = ChatZoom.settleScale(liveScale, latestBaseScale)
                        val nextEffective = settled ?: latestBaseScale
                        if (nextEffective != prevEffective) {
                            ui.pendingZoomAnchor = anchor
                        }
                        ui.chatZoomScale = settled
                        if (settled == null && prevZoom != null) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            settleActivePinch()
                            if (hadPinch) {
                                event.changes.forEach { it.consume() }
                            }
                            break
                        }

                        if (pressed.size >= 2 && latestDisplayNotEmpty) {
                            val pA = if (tracking && idA != null) pressed.firstOrNull { it.id == idA } else null
                            val pB = if (tracking && idB != null) pressed.firstOrNull { it.id == idB } else null

                            if (!tracking || pA == null || pB == null) {
                                val first = pressed[0]
                                val second = pressed[1]
                                val span = hypot(
                                    second.position.x - first.position.x,
                                    second.position.y - first.position.y
                                )
                                if (span >= minSpanPx) {
                                    tracking = true
                                    pinching = false
                                    idA = first.id
                                    idB = second.id
                                    startSpan = span
                                    startScale = ui.chatZoomScale ?: latestBaseScale
                                    liveScale = startScale
                                    anchor = null
                                }
                            } else {
                                val span = hypot(
                                    pB.position.x - pA.position.x,
                                    pB.position.y - pA.position.y
                                )
                                if (!pinching && abs(span - startSpan) >= slopPx) {
                                    pinching = true
                                    hadPinch = true
                                    // Re-anchor span and list item when crossing slop so zoom begins with zero jump.
                                    startSpan = span
                                    startScale = ui.chatZoomScale ?: latestBaseScale
                                    liveScale = startScale
                                    val midY = (pA.position.y + pB.position.y) / 2f
                                    val info = listState.layoutInfo
                                    val visible = info.visibleItemsInfo.map { vi ->
                                        ChatZoomVisibleItem(
                                            key = vi.key,
                                            index = vi.index,
                                            offset = vi.offset,
                                            size = vi.size
                                        )
                                    }
                                    anchor = ChatZoom.findAnchor(
                                        visibleItems = visible,
                                        targetOffsetPx = midY + info.viewportStartOffset
                                    )
                                }
                                if (pinching) {
                                    event.changes.forEach { it.consume() }
                                    val nextScale = ChatZoom.pinchScale(
                                        startScale = startScale,
                                        startSpanPx = startSpan,
                                        spanPx = span,
                                        minSpanPx = minSpanPx
                                    )
                                    val prevEffective = ui.chatZoomScale ?: latestBaseScale
                                    liveScale = nextScale
                                    if (nextScale != prevEffective) {
                                        ui.pendingZoomAnchor = anchor
                                    }
                                    if (ui.chatZoomScale != nextScale) {
                                        ui.chatZoomScale = nextScale
                                    }
                                }
                            }
                        } else {
                            settleActivePinch()
                            tracking = false
                            pinching = false
                            idA = null
                            idB = null
                            anchor = null
                            if (hadPinch) {
                                // Absorb the remaining finger's release so lifting one finger slightly early does not scroll or tap.
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { latestActions.hideKeyboard() })
            }
    ) {
        ChatBackdropCanvas(
            background = derived.effectiveBackground,
            isDark = c.isDark,
            strength = appPrefs.bgStrength,
            scale = appPrefs.bgScale
        )

        if (displayItems.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                if (derived.isNeverHeardByKeyDm && derived.targetContact != null) {
                    val selfKey = config.snapshot.selfInfo?.publicKey
                    ByKeyNoteCard(
                        contactName = derived.title,
                        online = derived.online,
                        selfKey = selfKey,
                        onSendAdvert = callbacks.onSendAdvert?.let { cb ->
                            {
                                cb(true)
                                overlay.showToast(OmmeshI18n.t("radio.home.floodSent", lang = lang))
                            }
                        },
                        onCopyMyKey = {
                            val k = selfKey.orEmpty()
                            if (k.isNotEmpty()) {
                                copyToClipboard(context, "pubkey", k)
                                overlay.showToast(OmmeshI18n.t("common.copied", lang = lang))
                            }
                        }
                    )
                } else {
                    Surface(
                        color = c.panel.copy(alpha = 0.9f),
                        shape = c.shape(10.dp)
                    ) {
                        Text(
                            text = when {
                                ui.searching -> i18n("chats.find.none")
                                derived.isChannel -> i18n("chats.chat.emptyChannel")
                                else -> i18n("chats.chat.empty")
                            },
                            color = c.textMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        } else {
            CompositionLocalProvider(LocalDensity provides effectiveListDensity) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationY = -ui.nextPullPx }
                    .nestedScroll(derived.listNestedScroll),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(
                    count = displayItems.size,
                    key = { idx -> displayItems[idx].key },
                    contentType = { idx ->
                        when (val it = displayItems[idx]) {
                            is ChatDisplayItem.HiddenRunItem -> "hidden_run"
                            is ChatDisplayItem.MessageItem -> {
                                val r = actions.prepareRow(idx, it)
                                when {
                                    r.showDay -> "day_msg"
                                    r.jumboCount > 0 -> "emoji"
                                    r.place != null -> "place"
                                    r.linkUrls.isNotEmpty() -> "link"
                                    r.msg.direction == MessageDirection.OUT -> "out"
                                    else -> "in"
                                }
                            }
                        }
                    }
                ) { index ->
                    when (val item = displayItems[index]) {
                        is ChatDisplayItem.HiddenRunItem -> {
                            HiddenSenderStrip(
                                run = item,
                                onToggle = { ui.toggleHiddenRun(it) }
                            )
                        }
                        is ChatDisplayItem.MessageItem -> {
                            val row = actions.prepareRow(index, item)
                            val msg = row.msg

                            if (row.showDay) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(c.shape(10.dp))
                                            .background(c.panel)
                                            .clickable {
                                                actions.hideKeyboard()
                                                if (derived.chatDays.isNotEmpty()) {
                                                    ui.dayPickerDayIdx = findDayIndexForMessage(derived.chatDays, index).coerceAtLeast(0)
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = row.dayLabel,
                                            color = c.textMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }

                            if (msg.id == derived.firstUnreadMsgId && derived.initialUnread > 0 && !ui.searching) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .background(c.accentSubtle)
                                        .padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = i18n("chats.chat.newMessages", count = derived.initialUnread),
                                        color = c.accent,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }

                            val isSearchMatch = ui.searching && derived.hasSearchCriteria && msg.id in ui.matchMsgIds
                            val isActiveMatch = (isSearchMatch && ui.matchDisplayIndices.getOrNull(ui.matchCursor) == index) || ui.flashMsgId == msg.id
                            val isFaded = item.fromHidden || (ui.searching && !ui.findSender.isNullOrBlank() && !isSearchMatch)
                            val rowTechLabel = remember(msg.id, msg.snr, msg.hops, msg.flood, lang) {
                                formatTechLabel(msg, lang)
                            }
                            val rowRevealedSpoilers = ui.revealedSpoilersByMsg[msg.id].orEmpty()

                            MessageRow(
                                row = row,
                                isChannel = derived.isChannel,
                                isDirect = derived.isDirect,
                                isMany = derived.isMany,
                                largeEmoji = config.largeEmoji,
                                previewMode = derived.previewMode,
                                linkPreviewsEnabled = derived.previewsAutoLoad,
                                selfName = config.snapshot.selfInfo?.name,
                                scope = scope,
                                reactions = actions.visibleReactionsFor(msg),
                                canReact = actions.canReact(msg) && !ui.selecting,
                                pulseFreshReaction = msg.id in ui.freshReactMsgIds,
                                mePos = derived.mePos,
                                bodyStyle = BUBBLE_BODY_STYLE,
                                highlightMatch = isActiveMatch,
                                highlightQuery = if (isSearchMatch && derived.qTrim.isNotEmpty()) derived.qTrim else null,
                                faded = isFaded,
                                selecting = ui.selecting,
                                picked = msg.id in ui.selectedIds,
                                techLabel = rowTechLabel,
                                revealOffsetPxState = ui.revealOffsetPx,
                                revealedSpoilers = rowRevealedSpoilers,
                                onRevealSpoilerIndex = { spanIdx ->
                                    val cur = ui.revealedSpoilersByMsg[msg.id].orEmpty()
                                    ui.revealedSpoilersByMsg[msg.id] = cur + spanIdx
                                },
                                onToggleReaction = { emoji -> actions.reactToMessage(msg, emoji) },
                                onRetryReaction = { emoji ->
                                    if (callbacks.onRetryReaction != null) {
                                        callbacks.onRetryReaction.invoke(msg.id, emoji)
                                    } else {
                                        actions.reactToMessage(msg, emoji)
                                    }
                                },
                                onPeekReaction = { overlay.peekingReaction = it },
                                onReply = { actions.startReply(msg) },
                                onRetryOnce = { callbacks.onRetryMessage(msg.id, false) },
                                onKeepTrying = { callbacks.onRetryMessage(msg.id, true) },
                                onCancelRetry = { callbacks.onCancelRetry?.invoke(msg.id) },
                                onToast = { overlay.showToast(it) },
                                onJumpToQuote = { mention, quote ->
                                    val qPrefix = quote?.removeSuffix("...")?.trim().orEmpty()
                                    val targetIdx = displayItems.indexOfLast { candItem ->
                                        val cand = (candItem as? ChatDisplayItem.MessageItem)?.msg ?: return@indexOfLast false
                                        cand.id != msg.id &&
                                            (mention == null || cand.senderName.equals(mention, ignoreCase = true) || (!derived.isMany && cand.direction == MessageDirection.IN)) &&
                                            (qPrefix.isEmpty() ||
                                                cand.text.contains(qPrefix, ignoreCase = true) ||
                                                SharedDomainText.decodeLookalikes(cand.text).contains(qPrefix, ignoreCase = true))
                                    }
                                    if (targetIdx >= 0) {
                                        val targetMsg = (displayItems[targetIdx] as ChatDisplayItem.MessageItem).msg
                                        ui.returnStack.add(msg.id)
                                        ui.flashMsgId = targetMsg.id
                                        ui.pinnedToBottom = false
                                        scope.launch { listState.animateScrollToItem(targetIdx) }
                                    } else {
                                        overlay.showToast(OmmeshI18n.t("chats.reply.notFound", lang = lang))
                                    }
                                },
                                onOpenPlace = { placeRes ->
                                    actions.hideKeyboard()
                                    overlay.inspectedPlace = InspectedPlaceTarget(
                                        place = placeRes.place,
                                        caption = placeRes.caption,
                                        isOutgoing = msg.direction == MessageDirection.OUT,
                                        sender = if (msg.direction == MessageDirection.OUT) null else (msg.senderName?.ifBlank { null } ?: derived.title),
                                        timestamp = msg.timestamp
                                    )
                                },
                                onOpenInlinePlace = { mark ->
                                    actions.hideKeyboard()
                                    overlay.inspectedPlace = InspectedPlaceTarget(
                                        place = mark,
                                        caption = "",
                                        isOutgoing = msg.direction == MessageDirection.OUT,
                                        sender = if (msg.direction == MessageDirection.OUT) null else (msg.senderName?.ifBlank { null } ?: derived.title),
                                        timestamp = msg.timestamp
                                    )
                                },
                                onSenderClick = { actions.onSenderClicked(msg) },
                                onClick = {
                                    actions.hideKeyboard()
                                    if (ui.selecting) ui.toggleSelect(msg.id)
                                    else overlay.inspectedMsg = msg
                                },
                                onLongClick = { yPx ->
                                    actions.hideKeyboard()
                                    if (!ui.selecting) {
                                        overlay.holdMenuExpanded = false
                                        overlay.holdMenuPeopleOpen = false
                                        overlay.longPressTarget = msg to yPx
                                    }
                                }
                            )
                        }
                    }
                }
            }
            }
        }

        // Pull-to-next-unread bar revealed under bottom of message list
        NextChatPullBar(
            pullPx = ui.nextPullPx,
            thresholdPx = derived.nextPullThresholdPx,
            nextUnreadChat = config.nextUnreadChat,
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        // Floating day chip (isolated so scroll never recomposes ConversationScreen)
        if (displayItems.isNotEmpty() && derived.chatDays.isNotEmpty()) {
            ChatFloatingDayOverlay(
                listState = listState,
                days = derived.chatDays,
                userScrollTickState = ui.userScrollTickState,
                onTapDay = { tappedDayIdx ->
                    actions.hideKeyboard()
                    ui.dayPickerDayIdx = tappedDayIdx
                },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }

        // Pinch-to-zoom reset pill (top-right, shown while messages are temporarily zoomed away from usual size)
        var lastZoomPct by remember { mutableIntStateOf(100) }
        val activeZoom = ui.chatZoomScale
        if (activeZoom != null) {
            lastZoomPct = (activeZoom * 100f).roundToInt()
        }
        val resetZoomLabel = i18n("chats.chat.resetZoom")
        AnimatedVisibility(
            visible = activeZoom != null,
            enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.94f, animationSpec = tween(160)),
            exit = fadeOut(tween(160)) + scaleOut(targetScale = 0.94f, animationSpec = tween(160)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 10.dp, end = 12.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(c.shape(999.dp))
                    .background(c.elevated.copy(alpha = 0.94f))
                    .border(1.dp, c.borderStrong, c.shape(999.dp))
                    .semantics { contentDescription = resetZoomLabel }
                    .clickable {
                        val currentZoom = ui.chatZoomScale ?: return@clickable
                        val info = listState.layoutInfo
                        val visible = info.visibleItemsInfo.map { vi ->
                            ChatZoomVisibleItem(
                                key = vi.key,
                                index = vi.index,
                                offset = vi.offset,
                                size = vi.size
                            )
                        }
                        val midOffset = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                        if (currentZoom != latestBaseScale) {
                            ui.pendingZoomAnchor = ChatZoom.findAnchor(visible, midOffset)
                        }
                        ui.chatZoomScale = null
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = "$lastZoomPct%",
                    color = c.textMuted,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )
                OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 12.dp)
            }
        }

        val showComposeTag = !ui.selecting && !ui.searching && !derived.isReadOnlyFooter && !composer.nothing && composer.mentionMatches.isEmpty()

        // Floating Jump Column: Unread Reactions heart FAB + Scroll-Down / Return-to-Reply FAB
        ChatFloatingJumpColumn(
            listState = listState,
            totalCount = displayItems.size,
            unreadCount = if (!ui.searching && !ui.selecting) derived.unreadBubbleCount else 0,
            hasReturnTarget = ui.returnStack.isNotEmpty(),
            unreadReactionCount = if (!ui.searching && !ui.selecting) derived.unreadReactionTotalCount else 0,
            onJumpUnreadReaction = {
                val nextId = derived.unreadReactionMsgIdList.firstOrNull()
                if (nextId != null) {
                    val idx = displayItems.indexOfFirst { it is ChatDisplayItem.MessageItem && it.msg.id == nextId }
                    if (idx >= 0) {
                        ui.flashMsgId = nextId
                        ui.pinnedToBottom = false
                        scope.launch {
                            listState.animateScrollToItem(idx)
                            if (!listState.canScrollForward) ui.pinnedToBottom = true
                        }
                    }
                }
            },
            onJumpBottomOrReturn = {
                scope.launch {
                    if (ui.returnStack.isNotEmpty()) {
                        val originId = ui.returnStack.removeAt(ui.returnStack.lastIndex)
                        val idx = displayItems.indexOfFirst { it is ChatDisplayItem.MessageItem && it.msg.id == originId }
                        if (idx >= 0) {
                            ui.flashMsgId = originId
                            ui.pinnedToBottom = false
                            listState.animateScrollToItem(idx)
                            if (!listState.canScrollForward) ui.pinnedToBottom = true
                            return@launch
                        }
                    }
                    if (displayItems.isNotEmpty()) {
                        val last = displayItems.lastIndex
                        ui.pinnedToBottom = true
                        if (abs(last - listState.firstVisibleItemIndex) > 40) {
                            scrollListToBottom(listState, last)
                        } else {
                            listState.animateScrollToItem(last)
                            if (listState.canScrollForward) {
                                scrollListToBottom(listState, last)
                            }
                        }
                    }
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp, bottom = if (showComposeTag) 34.dp else 14.dp)
        )

        // Floating Selection Formatting Toolbar above composer when composer text is selected
        if (composer.hasComposerSelection && composer.mentionMatches.isEmpty()) {
            SelectionFormatToolbar(
                activeChoices = composer.activeFormatChoices,
                onToggleChoice = { actions.toggleSelectionFormat(it) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 6.dp)
            )
        }

        // Floating mention autocomplete popup
        val activeMention = composer.activeMention
        if (!ui.selecting && !ui.searching && !derived.isReadOnlyFooter && activeMention != null && composer.mentionMatches.isNotEmpty()) {
            Surface(
                color = c.elevated,
                shape = c.shape(12.dp),
                border = BorderStroke(1.dp, c.borderStrong),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .heightIn(max = 190.dp)
            ) {
                LazyColumn(modifier = Modifier.padding(4.dp)) {
                    itemsIndexed(composer.mentionMatches) { _, who ->
                        val tag = ComposerEngine.mentionOf(who)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(c.shape(8.dp))
                                .clickable { actions.pickMention(activeMention, who) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OmmeshAvatar(name = who, size = 24.dp)
                            Text(
                                text = who,
                                color = c.text,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = i18n("chats.composer.bytes", "bytes" to ComposerEngine.utf8Bytes(tag)),
                                color = c.textFaint,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }

        // Floating byte/airtime pill (`.compose-tag`)
        if (showComposeTag) {
            val tagShape = c.shape(4.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 0.dp)
                    .clip(tagShape)
                    .background(c.bg)
                    .border(
                        1.dp,
                        when {
                            composer.overLimit -> c.danger.copy(alpha = 0.5f)
                            composer.nearLimit -> c.warning.copy(alpha = 0.5f)
                            else -> c.border
                        },
                        tagShape
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        composer.overLimit -> {
                            Text(
                                text = i18n("chats.composer.bytesOver", "bytes" to composer.overBytes),
                                color = c.danger,
                                style = COMPOSE_TAG_STYLE
                            )
                        }
                        composer.nearLimit -> {
                            Text(
                                text = i18n("chats.composer.usedOf", "used" to composer.shownUsed, "budget" to composer.shownBudget),
                                color = c.warning,
                                style = COMPOSE_TAG_STYLE
                            )
                        }
                        else -> {
                            Text(
                                text = i18n("chats.composer.bytes", "bytes" to composer.shownUsed),
                                color = c.textMuted,
                                style = COMPOSE_TAG_STYLE
                            )
                            if (composer.savedBytes > 0) {
                                Text(
                                    text = " −${composer.savedBytes}",
                                    color = c.success,
                                    style = COMPOSE_TAG_STYLE
                                )
                            }
                            if (composer.airtimeText != null) {
                                Text(
                                    text = " · ${composer.airtimeText}",
                                    color = c.textMuted,
                                    style = COMPOSE_TAG_STYLE
                                )
                            }
                        }
                    }
                }
            }
        }

        // Reaction hold-to-peek floating tooltip
        val peekGroup = overlay.peekingReaction
        if (peekGroup != null) {
            ReactionPeekOverlay(
                group = peekGroup,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp)
            )
        }

        // Unified OmmeshToastBanner (supports error tone + Undo countdown ring!)
        val activeToast = overlay.toastState
        OmmeshToastBanner(
            text = activeToast?.title,
            detail = activeToast?.detail,
            isError = activeToast?.isError == true,
            actionLabel = activeToast?.actionLabel,
            onAction = activeToast?.onAction?.let { act ->
                {
                    overlay.toastState = null
                    act()
                }
            },
            onDismiss = { overlay.toastState = null },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 14.dp, vertical = 12.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun ConversationComposerSection(
    config: ConversationConfig,
    callbacks: ConversationCallbacks,
    ui: ConversationUiState,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState,
    composer: ConversationComposerMetrics,
    actions: ConversationActions
) {
    val c = LocalOmmeshColors.current
    val lang = derived.lang
    val context = LocalContext.current
    val density = LocalDensity.current
    val conversationId = config.conversationId
    val radioKey = derived.radioKey
    val place = derived.place
    val draftText = ui.draftText

    // Overflow recovery options
    val longLink = remember(composer.overLimit, draftText, derived.previewsAllowed) {
        if (composer.overLimit && derived.previewsAllowed) ComposerEngine.longestLink(draftText) else null
    }
    val hasCyr = remember(composer.overLimit, draftText) {
        composer.overLimit && ComposerEngine.hasCyrillic(draftText)
    }
    val cursiveCost = remember(composer.overLimit, composer.packCursive, hasCyr, composer.bodyTrim) {
        if (!composer.overLimit || composer.packCursive || !hasCyr) null
        else {
            val all = ComposerEngine.utf8Bytes(ComposerEngine.packLookalikes(composer.bodyTrim, on = true, near = true, cursive = true))
            if (all < composer.packedBodyBytes) all else null
        }
    }
    val translitCost = remember(composer.overLimit, hasCyr, composer.bodyTrim, composer.packOn, composer.packNear, composer.packCursive) {
        if (!composer.overLimit || !hasCyr) null
        else ComposerEngine.utf8Bytes(
            ComposerEngine.packLookalikes(
                ComposerEngine.translit(composer.bodyTrim),
                on = composer.packOn,
                near = composer.packNear,
                cursive = composer.packCursive
            )
        )
    }
    val splitCount = remember(composer.overLimit, composer.packedBody, composer.textBudget) {
        if (composer.overLimit) ComposerEngine.splitPartsGrouped(composer.packedBody, composer.textBudget, 0).size else 0
    }

    // Footer: PickBar / FindBar / 4 Read-only footers / Composer
    when {
        ui.selecting -> {
            val pickedMessages = remember(ui.selectedIds, derived.messages) {
                derived.messages.filter { it.id in ui.selectedIds }
            }
            val canReplyPicked = derived.isMany && !derived.isReadOnlyFooter && pickedMessages.size == 1 &&
                (pickedMessages[0].direction == MessageDirection.OUT || !pickedMessages[0].senderName.isNullOrBlank())
            val pickedText = remember(pickedMessages, derived.isChannel, derived.title, derived.selfName, derived.appPrefs.readCyrillic, lang) {
                formatPickedMessagesCopy(pickedMessages, derived.isChannel, derived.title, derived.selfName, derived.appPrefs.readCyrillic, lang)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.bg)
                    .navigationBarsPadding()
            ) {
                HorizontalDivider(color = c.border, thickness = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    if (canReplyPicked) {
                        PickBarAction(
                            icon = OmmeshIcons.Reply,
                            label = i18n("chats.message.reply"),
                            tint = c.text,
                            modifier = Modifier.weight(1f)
                        ) {
                            val target = pickedMessages[0]
                            ui.exitSelecting()
                            actions.startReply(target)
                        }
                    }
                    PickBarAction(
                        icon = OmmeshIcons.Copy,
                        label = i18n("chats.pick.copy"),
                        tint = c.text,
                        enabled = pickedMessages.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        val count = pickedMessages.size
                        copyToClipboard(context, "messages", pickedText)
                        overlay.showToast(OmmeshI18n.t("chats.pick.copied", count = count, lang = lang))
                        ui.exitSelecting()
                    }
                    PickBarAction(
                        icon = OmmeshIcons.Share,
                        label = i18n("common.share"),
                        tint = c.text,
                        enabled = pickedMessages.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        sharePlainText(context, pickedText)
                        ui.exitSelecting()
                    }
                    PickBarAction(
                        icon = OmmeshIcons.Trash,
                        label = i18n("chats.pick.delete"),
                        tint = c.danger,
                        enabled = pickedMessages.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        val snapshotDeleted = pickedMessages.flatMap { m ->
                            derived.foldedMultipart.partRecords[m.id] ?: listOf(m)
                        }
                        val deletedBubbleCount = pickedMessages.size
                        ui.exitSelecting()
                        snapshotDeleted.forEach { callbacks.onDeleteMessage(it.id) }
                        overlay.showToast(
                            title = OmmeshI18n.t("chats.pick.deleted", count = deletedBubbleCount, lang = lang),
                            actionLabel = if (callbacks.onUndoDeleteMessages != null) OmmeshI18n.t("common.undo", lang = lang) else null,
                            onAction = callbacks.onUndoDeleteMessages?.let { undo -> { undo(snapshotDeleted) } }
                        )
                    }
                }
            }
        }
        ui.searching -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.bg)
                    .navigationBarsPadding()
            ) {
                HorizontalDivider(color = c.border, thickness = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = when {
                            !derived.hasSearchCriteria -> ""
                            ui.matchDisplayIndices.isEmpty() -> i18n("chats.find.none")
                            else -> i18n(
                                "chats.find.count",
                                "n" to (ui.matchCursor + 1),
                                "count" to ui.matchDisplayIndices.size
                            )
                        },
                        color = c.textMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    OmmeshIconButton(
                        onClick = {
                            if (ui.matchDisplayIndices.isNotEmpty()) {
                                val next = if (ui.matchCursor > 0) ui.matchCursor - 1 else ui.matchDisplayIndices.lastIndex
                                ui.matchCursor = next
                                ui.pinnedToBottom = false
                                derived.scope.launch { derived.listState.animateScrollToItem(ui.matchDisplayIndices[next]) }
                            }
                        },
                        enabled = ui.matchDisplayIndices.size > 1
                    ) {
                        OmmeshIcon(OmmeshIcons.ChevronUp, tint = c.textMuted, size = 19.dp)
                    }
                    OmmeshIconButton(
                        onClick = {
                            if (ui.matchDisplayIndices.isNotEmpty()) {
                                val next = if (ui.matchCursor < ui.matchDisplayIndices.lastIndex) ui.matchCursor + 1 else 0
                                ui.matchCursor = next
                                ui.pinnedToBottom = false
                                derived.scope.launch { derived.listState.animateScrollToItem(ui.matchDisplayIndices[next]) }
                            }
                        },
                        enabled = ui.matchDisplayIndices.size > 1
                    ) {
                        OmmeshIcon(OmmeshIcons.ChevronDown, tint = c.textMuted, size = 19.dp)
                    }
                }
            }
        }
        derived.isPrefixOnly -> {
            val prefixHex = conversationId.removePrefix("p:")
            NotContactFooter(
                prefixHex = prefixHex,
                online = derived.online,
                onSendAdvert = callbacks.onSendAdvert?.let { cb ->
                    {
                        cb(true)
                        overlay.showToast(OmmeshI18n.t("radio.home.floodSent", lang = lang))
                    }
                },
                onAddContact = callbacks.onAddContactFromBanner?.let { cb -> { cb(prefixHex) } }
            )
        }
        derived.removedContact != null -> {
            val removedContact = derived.removedContact
            RemovedContactFooter(
                removed = removedContact,
                online = derived.online,
                onPutBack = {
                    callbacks.onRestoreRemovedContact?.invoke(removedContact.contact.publicKey)
                    overlay.showToast(
                        OmmeshI18n.t(
                            "contacts.notOnRadio.added",
                            "name" to removedContact.contact.name.ifBlank { removedContact.contact.publicKey.take(6) },
                            lang = lang
                        )
                    )
                }
            )
        }
        derived.isKeylessChannel || derived.isSlotlessChannel -> {
            NoChannelFooter(
                keyless = derived.isKeylessChannel,
                onAbout = { overlay.headerInfoSheetOpen = true },
                onDelete = if (callbacks.onDeleteConversation != null) ({ overlay.deleteConvConfirmOpen = true }) else null
            )
        }
        derived.isLockedRoom && derived.targetContact != null -> {
            val targetContact = derived.targetContact
            LockedRoomFooter(
                roomName = derived.title,
                onOpenLogin = { callbacks.onOpenContactProfile?.invoke(targetContact.publicKey) }
            )
        }
        else -> {
            val (composerCornerBottom, _) = rememberBottomCornerClearance()
            val imeVisible = WindowInsets.ime.getBottom(density) > 0
            val composerBottomPad = if (imeVisible) 8.dp else 8.dp + composerCornerBottom
            val boxShape = c.shape(16.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.bg)
                    .navigationBarsPadding()
                    .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = composerBottomPad)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(boxShape)
                            .border(
                                1.dp,
                                if (draftText.isNotEmpty() || ui.replyTarget != null || place != null) c.textFaint else c.borderStrong,
                                boxShape
                            )
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Reply bar
                            val rt = ui.replyTarget
                            if (rt != null) {
                                val replyAuthor = rt.senderName?.ifBlank { null }
                                    ?: if (rt.direction == MessageDirection.OUT) (config.snapshot.selfInfo?.name ?: i18n("chats.details.you")) else derived.title
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OmmeshIcon(OmmeshIcons.Reply, tint = c.accent, size = 15.dp)
                                    Text(
                                        text = replyAuthor,
                                        color = c.accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (composer.mentionBytes > 0) {
                                        Text(
                                            text = i18n("chats.composer.plusBytes", "bytes" to composer.mentionBytes),
                                            color = c.textFaint,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    OmmeshIconButton(onClick = { actions.cancelReply() }, size = 24.dp) {
                                        OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
                                    }
                                }
                                HorizontalDivider(
                                    color = c.text.copy(alpha = 0.12f),
                                    thickness = 1.dp
                                )
                            }

                            // Place panel / folded bar
                            if (place != null) {
                                if (place.open) {
                                    PlaceComposerPanel(
                                        place = place,
                                        phoneProblem = derived.phoneState.problem,
                                        radioAt = derived.radioAt,
                                        onSelectSource = { src ->
                                            when (src) {
                                                PlaceSource.POINT -> ui.placePickerOpen = true
                                                PlaceSource.PHONE -> {
                                                    val fix = derived.phoneState.fix
                                                    PlaceDraftStore.update(context, radioKey, conversationId) {
                                                        it.copy(
                                                            source = PlaceSource.PHONE,
                                                            lat = fix?.lat ?: it.lat,
                                                            lon = fix?.lon ?: it.lon,
                                                            accuracy = fix?.accuracy
                                                        )
                                                    }
                                                    if (fix == null || derived.phoneState.problem == LocateProblem.DENIED || derived.phoneState.problem == LocateProblem.OFF) {
                                                        actions.requestPhoneFixIfNeeded()
                                                    }
                                                }
                                                PlaceSource.RADIO -> {
                                                    val radioAt = derived.radioAt
                                                    if (radioAt == null) {
                                                        overlay.showToast(OmmeshI18n.t("mesh.spot.noPosition", lang = lang), isError = true)
                                                    } else {
                                                        if (derived.radioHasGps) callbacks.onRequestTelemetry?.invoke()
                                                        PlaceDraftStore.update(context, radioKey, conversationId) {
                                                            it.copy(source = PlaceSource.RADIO, lat = radioAt.lat, lon = radioAt.lon, accuracy = null)
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onSelectRough = { r ->
                                            PlaceDraftStore.update(context, radioKey, conversationId) { it.copy(rough = r) }
                                        },
                                        onPickPoint = { ui.placePickerOpen = true },
                                        onRemove = { PlaceDraftStore.set(context, radioKey, conversationId, null) }
                                    )
                                } else {
                                    PlaceComposerBar(
                                        place = place,
                                        phoneProblem = derived.phoneState.problem,
                                        onOpen = {
                                            actions.hideKeyboard()
                                            PlaceDraftStore.update(context, radioKey, conversationId) { it.copy(open = true) }
                                        },
                                        onRemove = { PlaceDraftStore.set(context, radioKey, conversationId, null) }
                                    )
                                }
                            }

                            // Overflow recovery bar
                            if (composer.overLimit || ui.cursiveOverride) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (composer.overLimit) {
                                            i18n("chats.composer.tooLong", "over" to composer.overBytes, "max" to composer.textBudget)
                                        } else {
                                            i18n("chats.composer.cursiveOn")
                                        },
                                        color = if (composer.overLimit) c.danger else c.textMuted,
                                        fontSize = 12.5.sp
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (composer.overLimit && longLink != null && derived.previewsAllowed) {
                                            ComposerRecoveryChip(
                                                label = i18n(if (ui.shorteningLink) "chats.composer.shortening" else "chats.composer.shorten"),
                                                cost = i18n("chats.composer.shortLive"),
                                                enabled = !ui.shorteningLink
                                            ) {
                                                ui.shorteningLink = true
                                                derived.scope.launch {
                                                    val res = ComposerEngine.shortenLink(longLink.href)
                                                    ui.shorteningLink = false
                                                    res.onSuccess { short ->
                                                        actions.replaceShortLink(longLink.text, short)
                                                    }.onFailure { err ->
                                                        overlay.showToast(
                                                            title = OmmeshI18n.t(
                                                                if (err.message == "busy") "chats.composer.shortBusy" else "chats.composer.shortFailed",
                                                                lang = lang
                                                            ),
                                                            isError = true
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (composer.overLimit && longLink == null && splitCount >= 2) {
                                            ComposerRecoveryChip(label = i18n("chats.composer.sendIn", "count" to splitCount)) {
                                                val parts = ComposerEngine.splitPartsGrouped(
                                                    composer.packedBody,
                                                    composer.textBudget,
                                                    ComposerEngine.nextSplitGroupId()
                                                )
                                                val p = place
                                                val firstLead = composer.mentionPrefix + if (p != null) {
                                                    if (p.source != PlaceSource.POINT) PlaceDraftStore.rememberRough(context, radioKey, conversationId, p.rough)
                                                    PlaceDraftStore.set(context, radioKey, conversationId, null)
                                                    "${p.wireLine()} "
                                                } else ""
                                                actions.sendSplitParts(parts, firstLead)
                                            }
                                        }
                                        if (ui.cursiveOverride) {
                                            ComposerRecoveryChip(
                                                label = "✓ ${i18n("chats.composer.cursive")}",
                                                active = true
                                            ) {
                                                ui.cursiveOverride = false
                                            }
                                        } else if (cursiveCost != null) {
                                            ComposerRecoveryChip(
                                                label = i18n("chats.composer.cursive"),
                                                cost = if (cursiveCost <= composer.textBudget) {
                                                    i18n("chats.composer.fits")
                                                } else {
                                                    i18n("chats.composer.minusBytes", "bytes" to (composer.packedBodyBytes - cursiveCost))
                                                }
                                            ) {
                                                ui.cursiveOverride = true
                                            }
                                        }
                                        if (translitCost != null) {
                                            ComposerRecoveryChip(
                                                label = i18n("chats.composer.translit"),
                                                cost = if (translitCost <= composer.textBudget) {
                                                    i18n("chats.composer.fits")
                                                } else {
                                                    i18n("chats.composer.minusBytes", "bytes" to (composer.packedBodyBytes - translitCost))
                                                }
                                            ) {
                                                val next = ComposerEngine.translit(draftText)
                                                ui.setDraft(next)
                                                callbacks.onDraftChange(next)
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider(color = c.text.copy(alpha = 0.12f), thickness = 1.dp)
                            }

                            // Staged attachment upload bar
                            val curStaged = ui.staged
                            if (curStaged != null) {
                                AttachComposerBar(
                                    staged = curStaged,
                                    onRetry = { actions.startUpload(curStaged.kind, curStaged.picked) },
                                    onCancel = { ui.dropStaged(context) }
                                )
                            }

                            // Composer input row
                            val latestActions by rememberUpdatedState(actions)
                            val receiveContentListener = remember {
                                ReceiveContentListener { transferableContent ->
                                    latestActions.handleReceivedContent(transferableContent)
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(3.dp),
                                verticalAlignment = Alignment.Bottom
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 36.dp)
                                        .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    BasicTextField(
                                        state = ui.draftState,
                                        textStyle = LocalTextStyle.current.copy(
                                            color = c.text,
                                            fontSize = 16.sp,
                                            lineHeight = 22.sp
                                        ),
                                        cursorBrush = SolidColor(c.accent),
                                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 5),
                                        keyboardOptions = KeyboardOptions(
                                            capitalization = KeyboardCapitalization.Sentences,
                                            autoCorrectEnabled = true,
                                            keyboardType = KeyboardType.Text
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .contentReceiver(receiveContentListener)
                                            .focusRequester(overlay.composerFocusRequester)
                                            .onPreviewKeyEvent { event ->
                                                val native = event.nativeKeyEvent
                                                when (
                                                    classifyHardwareEnter(
                                                        keyCode = native.keyCode,
                                                        action = native.action,
                                                        deviceId = native.deviceId,
                                                        isShiftPressed = event.isShiftPressed,
                                                        isCtrlPressed = event.isCtrlPressed,
                                                        isAltPressed = event.isAltPressed,
                                                        isMetaPressed = event.isMetaPressed
                                                    )
                                                ) {
                                                    HardwareEnterAction.SEND -> {
                                                        val canSend = !composer.uploading &&
                                                            !composer.nothing &&
                                                            !(place != null && !place.isReady()) &&
                                                            !composer.overLimit
                                                        if (canSend) {
                                                            actions.sendWire(composer, raw = false, flood = false)
                                                        }
                                                        true
                                                    }
                                                    HardwareEnterAction.INSERT_NEWLINE -> {
                                                        val cur = ui.draftText
                                                        val sel = ui.draftSelection
                                                        val start = sel.min.coerceIn(0, cur.length)
                                                        val end = sel.max.coerceIn(start, cur.length)
                                                        val nextText = cur.substring(0, start) + "\n" + cur.substring(end)
                                                        ui.setDraft(nextText, TextRange(start + 1))
                                                        val cleanDraft = if (ui.autoQuoteLine.isNotEmpty() && nextText.startsWith(ui.autoQuoteLine)) {
                                                            nextText.removePrefix(ui.autoQuoteLine)
                                                        } else {
                                                            nextText
                                                        }
                                                        callbacks.onDraftChange(cleanDraft)
                                                        true
                                                    }
                                                    HardwareEnterAction.IGNORE -> false
                                                }
                                            }
                                            .onFocusChanged { st ->
                                                if (st.isFocused && place?.open == true) {
                                                    PlaceDraftStore.update(context, radioKey, conversationId) { it.copy(open = false) }
                                                }
                                            }
                                    )
                                }

                                // Attach button
                                val attachReady = AttachmentsEngine.attachmentsReady(derived.attachSettings)
                                HoldRingButton(
                                    onTap = {
                                        if (!attachReady) actions.askForBucket()
                                        else overlay.showToast(OmmeshI18n.t("chats.attach.hold", lang = lang))
                                    },
                                    onHold = {
                                        if (!attachReady) actions.askForBucket()
                                        else {
                                            actions.hideKeyboard()
                                            overlay.attachMenuOpen = true
                                        }
                                    },
                                    showHoldRing = true
                                ) { holding ->
                                    OmmeshIcon(
                                        OmmeshIcons.Attach,
                                        tint = if (holding) c.accent else c.textMuted,
                                        size = 18.dp
                                    )
                                }

                                // Send / Place / Hold-Send button (supports both Flood for DMs & Send as typed!)
                                val canHoldSend = (derived.isDirect && derived.targetContact != null) || composer.savedBytes > 0
                                when {
                                    composer.uploading -> {
                                        Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                            OmmeshIcon(OmmeshIcons.Clock, tint = c.textFaint, size = 18.dp)
                                        }
                                    }
                                    composer.nothing -> {
                                        HoldRingButton(
                                            onTap = { overlay.showToast(OmmeshI18n.t("chats.place.holdHint", lang = lang)) },
                                            onHold = { actions.attachPlace() },
                                            showHoldRing = true
                                        ) {
                                            OmmeshIcon(OmmeshIcons.Location, tint = c.accent, size = 19.dp)
                                        }
                                    }
                                    place != null && !place.isReady() -> {
                                        Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                            OmmeshIcon(OmmeshIcons.Send, tint = c.textFaint, size = 18.dp)
                                        }
                                    }
                                    composer.overLimit -> {
                                        Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                            OmmeshIcon(OmmeshIcons.Send, tint = c.danger, size = 18.dp)
                                        }
                                    }
                                    derived.online -> {
                                        HoldRingButton(
                                            onTap = { actions.sendWire(composer, raw = false, flood = false) },
                                            onHold = { if (canHoldSend) overlay.sendMenuOpen = true },
                                            background = c.accent,
                                            showHoldRing = canHoldSend
                                        ) {
                                            OmmeshIcon(OmmeshIcons.Send, tint = c.accentContrast, size = 18.dp)
                                        }
                                    }
                                    else -> {
                                        HoldRingButton(
                                            onTap = { actions.sendWire(composer, raw = false, flood = false) },
                                            onHold = { if (canHoldSend) overlay.sendMenuOpen = true },
                                            background = c.chrome,
                                            showHoldRing = canHoldSend
                                        ) {
                                            OmmeshIcon(OmmeshIcons.Clock, tint = c.text, size = 18.dp)
                                        }
                                    }
                                }
                            }

                            // 16-byte cipher block meter
                            if (draftText.isNotEmpty() || ui.replyTarget != null || place != null) {
                                val fraction = ((composer.cost.prefix + composer.cost.used).toFloat() / composer.ceiling.toFloat()).coerceIn(0.02f, 1f)
                                val barColor = when {
                                    composer.overLimit -> c.danger
                                    composer.nearLimit -> c.warning
                                    else -> c.accent
                                }
                                val tickColor = c.textFaint.copy(alpha = 0.45f)
                                val blockEdges = remember(composer.ceiling) { ComposerEngine.blockEdges(composer.ceiling) }
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp)
                                        .height(3.dp)
                                ) {
                                    val w = size.width
                                    val h = size.height
                                    drawRoundRect(
                                        color = barColor,
                                        size = Size(w * fraction, h),
                                        cornerRadius = CornerRadius(h, h)
                                    )
                                    for (edge in blockEdges) {
                                        val x = w * (edge.toFloat() / composer.ceiling.toFloat())
                                        drawLine(
                                            color = tickColor,
                                            start = Offset(x, 0f),
                                            end = Offset(x, h),
                                            strokeWidth = 1.dp.toPx()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationHoldMenuOverlay(
    lpTarget: Pair<MessageRecord, Float>,
    config: ConversationConfig,
    callbacks: ConversationCallbacks,
    ui: ConversationUiState,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState,
    actions: ConversationActions
) {
    val c = LocalOmmeshColors.current
    val lang = derived.lang
    val context = LocalContext.current
    val density = LocalDensity.current
    val isChannel = derived.isChannel
    val isMany = derived.isMany
    val selfName = derived.selfName
    val holdMenuExpanded = overlay.holdMenuExpanded
    val holdMenuPeopleOpen = overlay.holdMenuPeopleOpen

    val (lpRaw, anchorYPx) = lpTarget
    val lpMsg = derived.messages.lastOrNull { it.id == lpRaw.id } ?: lpRaw
    val lpCanReact = actions.canReact(lpMsg)
    val lpMineEmoji = ownReactionEmoji(lpMsg.reactions, selfName)
    val lpIsOut = lpMsg.direction == MessageDirection.OUT
    val lpLooping = isMessageRetryLooping(lpMsg)
    val lpRetryable = lpIsOut && lpMsg.status in setOf(MessageStatus.UNHEARD, MessageStatus.UNCONFIRMED, MessageStatus.FAILED)
    val lpQueued = lpIsOut && lpMsg.status == MessageStatus.QUEUED
    val lpSender = lpMsg.senderName?.ifBlank { null }
    val lpIsBlocked = lpSender != null && actions.isSenderNameBlocked(lpSender)
    val lpReactors = remember(lpMsg.reactions, selfName, isChannel, derived.appPrefs.globalBlockedSenders, ui.legacyBlockedSenders) {
        buildUiReactors(lpMsg.reactions, selfName, isChannel, actions::isReactionByBlocked)
    }
    val screenH = LocalConfiguration.current.screenHeightDp.dp
    val anchorYDp = with(density) { anchorYPx.toDp() }
    val topSafe = 84.dp
    val openPickerH = 352.dp
    val tallPickerH = (screenH - topSafe - 110.dp).coerceAtLeast(openPickerH)
    val approxMenuH = when {
        holdMenuExpanded -> openPickerH
        holdMenuPeopleOpen -> 340.dp
        isChannel && !lpIsOut && lpSender != null -> 400.dp
        else -> 320.dp
    }
    val maxTopForBubble = (screenH - approxMenuH - 130.dp).coerceAtLeast(topSafe)
    val compactBubbleTop = anchorYDp.coerceIn(topSafe, maxTopForBubble)
    val riseRangePx = with(density) { (compactBubbleTop - topSafe).coerceAtLeast(120.dp).toPx() }
    val foldThresholdPx = riseRangePx + with(density) { 100.dp.toPx() }
    var sheetOffsetPx by remember(lpMsg.id, holdMenuExpanded) {
        mutableFloatStateOf(if (holdMenuExpanded) riseRangePx else 0f)
    }
    var animJob by remember(lpMsg.id, holdMenuExpanded) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val stripEmojis = remember(lpMsg.id, holdMenuExpanded) { ReactionStore.strip(context) }

    fun animateSheetTo(target: Float, onDone: (() -> Unit)? = null) {
        animJob?.cancel()
        val start = sheetOffsetPx
        animJob = derived.scope.launch {
            animate(initialValue = start, targetValue = target, animationSpec = tween(180)) { value, _ ->
                sheetOffsetPx = value
            }
            onDone?.invoke()
        }
    }

    fun settleSheet(velocityY: Float = 0f) {
        val cur = sheetOffsetPx
        when {
            cur > foldThresholdPx || (velocityY > 1400f && cur > riseRangePx * 0.9f) -> overlay.holdMenuExpanded = false
            velocityY < -500f -> animateSheetTo(0f)
            velocityY > 500f -> animateSheetTo(riseRangePx)
            cur < riseRangePx * 0.5f -> animateSheetTo(0f)
            else -> animateSheetTo(riseRangePx)
        }
    }

    val emojiNestedScroll = remember(lpMsg.id, holdMenuExpanded, riseRangePx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0f && sheetOffsetPx > 0f) {
                    animJob?.cancel()
                    val prev = sheetOffsetPx
                    val next = (prev + available.y).coerceAtLeast(0f)
                    sheetOffsetPx = next
                    return Offset(0f, next - prev)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f) {
                    animJob?.cancel()
                    val prev = sheetOffsetPx
                    val next = (prev + available.y).coerceIn(0f, foldThresholdPx + 60f)
                    sheetOffsetPx = next
                    return Offset(0f, next - prev)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (available.y < -400f && sheetOffsetPx > 0f) {
                    animateSheetTo(0f)
                    return available
                }
                if (available.y > 400f && sheetOffsetPx > 0f) {
                    settleSheet(available.y)
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (sheetOffsetPx > 0f && sheetOffsetPx != riseRangePx) {
                    settleSheet(available.y)
                }
                return Velocity.Zero
            }
        }
    }

    val bubbleTravelPx = with(density) { (compactBubbleTop - topSafe).coerceAtLeast(0.dp).toPx() }
    val openPickerHPx = with(density) { openPickerH.toPx() }
    val tallPickerHPx = with(density) { tallPickerH.toPx() }
    val corner18Px = with(density) {
        if (c.look == ThemeLook.LCD || c.look == ThemeLook.CLASSIC) 0f else 18.dp.toPx()
    }
    val dynamicPickerShape = remember(riseRangePx, openPickerHPx, tallPickerHPx, corner18Px) {
        object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                val frac = (1f - (sheetOffsetPx / riseRangePx)).coerceIn(0f, 1f)
                val visH = (openPickerHPx + (tallPickerHPx - openPickerHPx) * frac).coerceIn(1f, size.height)
                return Outline.Rounded(
                    RoundRect(
                        left = 0f,
                        top = 0f,
                        right = size.width,
                        bottom = visH,
                        cornerRadius = CornerRadius(corner18Px, corner18Px)
                    )
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                actions.hideKeyboard()
                overlay.dismissHoldMenu()
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = if (holdMenuExpanded) topSafe else compactBubbleTop,
                    start = if (holdMenuExpanded) 8.dp else if (lpIsOut) 12.dp else if (isMany) 46.dp else 12.dp,
                    end = if (holdMenuExpanded) 8.dp else 12.dp
                )
                .graphicsLayer {
                    translationY = if (holdMenuExpanded) {
                        val frac = (1f - (sheetOffsetPx / riseRangePx)).coerceIn(0f, 1f)
                        if (sheetOffsetPx <= riseRangePx) bubbleTravelPx * (1f - frac)
                        else bubbleTravelPx + (sheetOffsetPx - riseRangePx)
                    } else 0f
                },
            horizontalAlignment = if (lpIsOut) Alignment.End else Alignment.Start
        ) {
            Box(
                modifier = Modifier
                    .padding(
                        start = if (holdMenuExpanded && !lpIsOut && isMany) 38.dp else 0.dp,
                        end = if (holdMenuExpanded && lpIsOut) 4.dp else 0.dp
                    )
                    .scale(1.02f)
                    .shadow(10.dp, c.shape(16.dp))
            ) {
                MessageBubbleSurface(
                    msg = lpMsg,
                    showSender = isMany && !lpIsOut && !lpSender.isNullOrBlank(),
                    isDirect = derived.isDirect,
                    selfName = config.snapshot.selfInfo?.name,
                    timeStr = if (lpMsg.timestamp > 0) derived.timeFmt.format(Date(lpMsg.timestamp * 1000L)) else "",
                    reactions = actions.visibleReactionsFor(lpMsg),
                    canReact = false,
                    pulseFreshReaction = false,
                    mePos = derived.mePos,
                    bodyStyle = BUBBLE_BODY_STYLE,
                    readCyrillic = derived.appPrefs.readCyrillic,
                    previewMode = derived.previewMode,
                    linkPreviewsAllowed = derived.previewsAllowed,
                    linkPreviewsEnabled = derived.previewsAutoLoad,
                    highlightMatch = false,
                    highlightQuery = null,
                    picked = false,
                    revealedSpoilers = ui.revealedSpoilersByMsg[lpMsg.id].orEmpty(),
                    onRevealSpoilerIndex = {},
                    assembly = derived.foldedMultipart.byAnchor[lpMsg.id],
                    onToggleReaction = {},
                    onRetryReaction = {},
                    onPeekReaction = {},
                    onRetryOnce = {},
                    onKeepTrying = {},
                    onCancelRetry = {},
                    onToast = {},
                    onJumpToQuote = { _, _ -> },
                    onOpenPlace = {},
                    onOpenInlinePlace = {},
                    onClick = {},
                    onLongClick = {}
                )
            }

            Spacer(Modifier.height(8.dp))

            Surface(
                color = c.elevated,
                shape = if (holdMenuExpanded) dynamicPickerShape else c.shape(14.dp),
                shadowElevation = if (holdMenuExpanded) 0.dp else 14.dp,
                modifier = Modifier
                    .then(
                        if (holdMenuExpanded) Modifier
                            .fillMaxWidth()
                            .height(tallPickerH)
                            .graphicsLayer {
                                clip = true
                                shape = dynamicPickerShape
                            }
                        else Modifier.width(264.dp)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
            ) {
                if (holdMenuExpanded && lpCanReact) {
                    OmmeshEmojiPicker(
                        context = context,
                        activeEmoji = lpMineEmoji,
                        fixedListHeight = (tallPickerH - 64.dp).coerceAtLeast(280.dp),
                        nestedScrollConnection = emojiNestedScroll,
                        onExpandFull = { animateSheetTo(0f) },
                        onToggleExpand = {
                            animateSheetTo(if (sheetOffsetPx > riseRangePx * 0.5f) 0f else riseRangePx)
                        },
                        onDragHandle = { dy ->
                            animJob?.cancel()
                            sheetOffsetPx = (sheetOffsetPx + dy).coerceIn(0f, foldThresholdPx + 60f)
                        },
                        onDragHandleEnd = { settleSheet() },
                        onPick = { emoji ->
                            actions.reactToMessage(lpMsg, emoji)
                            overlay.dismissHoldMenu()
                        },
                        onFold = { overlay.holdMenuExpanded = false }
                    )
                } else {
                    Column(modifier = Modifier.padding(vertical = 6.dp)) {
                        if (lpCanReact) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                stripEmojis.forEach { emoji ->
                                    val active = lpMineEmoji == emoji
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(42.dp)
                                            .clip(c.shape(12.dp))
                                            .background(if (active) c.accentSubtle else Color.Transparent)
                                            .clickable {
                                                actions.reactToMessage(lpMsg, emoji)
                                                overlay.dismissHoldMenu()
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(text = emoji, fontSize = 23.sp)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clickable {
                                            overlay.holdMenuPeopleOpen = false
                                            overlay.holdMenuExpanded = true
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(c.shape(999.dp))
                                            .background(c.panel),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        OmmeshIcon(OmmeshIcons.ChevronDown, tint = c.textMuted, size = 15.dp)
                                    }
                                }
                            }
                        }

                        // Expandable `"N reactions · You, Alice..."` people list inside HoldMenu!
                        if (lpReactors.isNotEmpty()) {
                            HoldMenuReactPeopleSection(
                                reactors = lpReactors,
                                selfName = selfName,
                                expanded = holdMenuPeopleOpen,
                                onToggleExpanded = { overlay.holdMenuPeopleOpen = it }
                            )
                        }

                        if (!holdMenuPeopleOpen) {
                            if (lpCanReact || lpReactors.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .height(6.dp)
                                        .background(c.hover)
                                )
                            }
                            if (!derived.isReadOnlyFooter) {
                                HoldMenuRow(
                                    icon = OmmeshIcons.Reply,
                                    label = i18n("chats.message.reply"),
                                    onClick = {
                                        overlay.dismissHoldMenu()
                                        actions.startReply(lpMsg)
                                    }
                                )
                            }
                            HoldMenuRow(
                                icon = OmmeshIcons.Copy,
                                label = i18n("chats.message.copyText"),
                                onClick = {
                                    val txt = if (derived.appPrefs.readCyrillic) SharedDomainText.decodeLookalikes(lpMsg.text) else lpMsg.text
                                    copyToClipboard(context, "message", txt)
                                    overlay.showToast(OmmeshI18n.t("common.copied", lang = lang))
                                    overlay.dismissHoldMenu()
                                }
                            )
                            HoldMenuRow(
                                icon = OmmeshIcons.Share,
                                label = i18n("common.share"),
                                onClick = {
                                    val txt = if (derived.appPrefs.readCyrillic) SharedDomainText.decodeLookalikes(lpMsg.text) else lpMsg.text
                                    overlay.dismissHoldMenu()
                                    sharePlainText(context, txt)
                                }
                            )
                            HoldMenuRow(
                                icon = OmmeshIcons.Select,
                                label = i18n("chats.message.select"),
                                onClick = {
                                    overlay.dismissHoldMenu()
                                    ui.selecting = true
                                    ui.selectedIds = setOf(lpMsg.id)
                                }
                            )
                            if (lpQueued) {
                                HoldMenuRow(
                                    icon = OmmeshIcons.Trash,
                                    label = i18n("chats.message.dontSend"),
                                    danger = true,
                                    onClick = {
                                        overlay.dismissHoldMenu()
                                        if (callbacks.onDiscardQueued != null) callbacks.onDiscardQueued.invoke(lpMsg.id)
                                        else callbacks.onDeleteMessage(lpMsg.id)
                                    }
                                )
                            }
                            if (lpLooping) {
                                HoldMenuRow(
                                    icon = OmmeshIcons.Stop,
                                    label = i18n("chats.message.stopTrying"),
                                    onClick = {
                                        overlay.dismissHoldMenu()
                                        callbacks.onCancelRetry?.invoke(lpMsg.id)
                                    }
                                )
                            }
                            if (lpRetryable && !lpLooping) {
                                HoldMenuRow(
                                    icon = OmmeshIcons.Alert,
                                    label = i18n(if (derived.isDirect) "chats.message.sendAgainFlood" else "chats.message.sendAgain"),
                                    onClick = {
                                        overlay.dismissHoldMenu()
                                        callbacks.onRetryMessage(lpMsg.id, false)
                                    }
                                )
                                if (lpMsg.status == MessageStatus.UNHEARD || lpMsg.status == MessageStatus.UNCONFIRMED) {
                                    HoldMenuRow(
                                        icon = OmmeshIcons.Refresh,
                                        label = i18n("chats.message.keepTrying"),
                                        onClick = {
                                            overlay.dismissHoldMenu()
                                            callbacks.onRetryMessage(lpMsg.id, true)
                                        }
                                    )
                                }
                            }
                            HoldMenuRow(
                                icon = OmmeshIcons.Nodes,
                                label = i18n("chats.message.travelled"),
                                onClick = {
                                    overlay.dismissHoldMenu()
                                    overlay.inspectedMsg = lpMsg
                                }
                            )
                            if (!lpQueued) {
                                HoldMenuRow(
                                    icon = OmmeshIcons.Trash,
                                    label = i18n("common.delete"),
                                    danger = true,
                                    onClick = {
                                        overlay.dismissHoldMenu()
                                        val deleted = derived.foldedMultipart.partRecords[lpMsg.id] ?: listOf(lpMsg)
                                        deleted.forEach { callbacks.onDeleteMessage(it.id) }
                                        overlay.showToast(
                                            title = OmmeshI18n.t("chats.pick.deleted", count = 1, lang = lang),
                                            actionLabel = if (callbacks.onUndoDeleteMessages != null) OmmeshI18n.t("common.undo", lang = lang) else null,
                                            onAction = callbacks.onUndoDeleteMessages?.let { undo -> { undo(deleted) } }
                                        )
                                    }
                                )
                            }

                            if (isChannel && !lpIsOut && !lpSender.isNullOrBlank()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .height(6.dp)
                                        .background(c.hover)
                                )
                                HoldMenuRow(
                                    icon = OmmeshIcons.Block,
                                    label = i18n(
                                        if (lpIsBlocked) "chats.blocked.unblock" else "chats.blocked.block",
                                        "name" to lpSender
                                    ),
                                    hint = if (!lpIsBlocked) i18n("chats.blocked.byName") else null,
                                    danger = !lpIsBlocked,
                                    onClick = {
                                        val blockId = AppSettingsStore.channelBlockId(lpSender)
                                        if (lpIsBlocked) {
                                            if (blockId != null) AppSettingsStore.unblockSender(blockId)
                                            if (lpSender in ui.legacyBlockedSenders) {
                                                val next = ui.legacyBlockedSenders - lpSender
                                                ui.legacyBlockedSenders = next
                                                derived.prefs.edit().apply {
                                                    if (next.isEmpty()) remove("blocked_senders_${config.conversationId}")
                                                    else putStringSet("blocked_senders_${config.conversationId}", next)
                                                }.apply()
                                            }
                                            overlay.showToast(OmmeshI18n.t("chats.blocked.unblocked", "name" to lpSender, lang = lang))
                                        } else {
                                            AppSettingsStore.blockChannelSender(lpSender)
                                            if (blockId != null) callbacks.onBlockSenderGlobal?.invoke(blockId)
                                            overlay.showToast(
                                                title = OmmeshI18n.t("chats.blocked.blocked", "name" to lpSender, lang = lang),
                                                actionLabel = OmmeshI18n.t("common.undo", lang = lang),
                                                onAction = {
                                                    if (blockId != null) AppSettingsStore.unblockSender(blockId)
                                                }
                                            )
                                        }
                                        overlay.dismissHoldMenu()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationDialogsAndSheets(
    config: ConversationConfig,
    callbacks: ConversationCallbacks,
    ui: ConversationUiState,
    overlay: ConversationOverlayState,
    derived: ConversationDerivedState,
    composer: ConversationComposerMetrics,
    actions: ConversationActions
) {
    val c = LocalOmmeshColors.current
    val lang = derived.lang
    val context = LocalContext.current
    val snapshot = config.snapshot

    // Full MessageDetails sheet (`MessageDetails.tsx` 1-to-1)
    val inspectedMsg = overlay.inspectedMsg
    if (inspectedMsg != null) {
        val anchorId = derived.foldedMultipart.anchorOf[inspectedMsg.id] ?: inspectedMsg.id
        val detailMsg = derived.messages.lastOrNull { it.id == anchorId } ?: inspectedMsg
        val detailAssembly = derived.foldedMultipart.byAnchor[anchorId]
        val detailParts = derived.foldedMultipart.partRecords[anchorId].orEmpty()
        val peerForDetail = if (derived.isChannel) {
            detailMsg.senderName?.ifBlank { null } ?: derived.title
        } else derived.title
        MessageDetailsSheet(
            msg = detailMsg,
            peerName = peerForDetail,
            isChannel = derived.isChannel,
            contacts = snapshot.contacts,
            reactions = actions.visibleReactionsFor(detailMsg),
            readCyrillic = derived.appPrefs.readCyrillic,
            onOpenContactProfile = callbacks.onOpenContactProfile,
            onRetryMessage = { id, flood ->
                callbacks.onRetryMessage(id, flood)
                overlay.showToast(OmmeshI18n.t("chats.message.sendAgain", lang = lang))
            },
            onCopyText = { txt ->
                copyToClipboard(context, "message", txt)
                overlay.showToast(OmmeshI18n.t("common.copied", lang = lang))
            },
            onDismiss = { overlay.inspectedMsg = null },
            assembly = detailAssembly,
            partRecords = detailParts
        )
    }

    // Attach Menu Sheet
    if (overlay.attachMenuOpen) {
        AttachMenuSheet(
            onPickPhoto = { actions.launchers.launchPhoto() },
            onPickFile = { actions.launchers.launchFile() },
            onPasteClipboard = { actions.pasteFromClipboard() },
            onDismiss = { overlay.attachMenuOpen = false }
        )
    }

    // Jump-to-day sheet
    val dayPickerDayIdx = ui.dayPickerDayIdx
    if (dayPickerDayIdx != null && derived.chatDays.isNotEmpty()) {
        ChatDaysSheet(
            days = derived.chatDays,
            currentDayIndex = dayPickerDayIdx,
            onSelectDay = { day ->
                ui.dayPickerDayIdx = null
                ui.pinnedToBottom = false
                derived.scope.launch {
                    derived.listState.scrollToItem(
                        day.fromIndex.coerceIn(0, (derived.displayItems.size - 1).coerceAtLeast(0)),
                        scrollOffset = 0
                    )
                    if (!derived.listState.canScrollForward) {
                        ui.pinnedToBottom = true
                    }
                }
            },
            onDismiss = { ui.dayPickerDayIdx = null }
        )
    }

    // Hold-on-Send menu: BOTH "Send by flood" (DMs) AND "Send as typed" (when savedBytes > 0)
    if (overlay.sendMenuOpen) {
        val rawFits = composer.typedBodyBytes <= composer.textBudget
        ModalBottomSheet(
            onDismissRequest = { overlay.sendMenuOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = 12.dp, bottom = 18.dp)
            ) {
                if (derived.isDirect && derived.targetContact != null) {
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Waves,
                        label = i18n("chats.composer.sendFlood"),
                        hint = i18n("chats.composer.sendFloodHint"),
                        showChevron = false,
                        onClick = {
                            overlay.sendMenuOpen = false
                            actions.sendWire(composer, raw = false, flood = true)
                        }
                    )
                }
                if (composer.savedBytes > 0) {
                    if (derived.isDirect && derived.targetContact != null) OmmeshRowDivider()
                    OmmeshLinkRow(
                        icon = OmmeshIcons.TextIcon,
                        label = i18n("chats.composer.sendAsTyped"),
                        hint = if (rawFits) {
                            i18n("chats.composer.asTypedHint", "bytes" to composer.savedBytes)
                        } else {
                            i18n("chats.composer.asTypedTooLong")
                        },
                        disabled = !rawFits,
                        showChevron = false,
                        onClick = {
                            overlay.sendMenuOpen = false
                            if (rawFits) actions.sendWire(composer, raw = true, flood = false)
                        }
                    )
                }
            }
        }
    }

    // Delete gone channel confirmation dialog
    if (overlay.deleteConvConfirmOpen && callbacks.onDeleteConversation != null) {
        AlertDialog(
            onDismissRequest = { overlay.deleteConvConfirmOpen = false },
            containerColor = c.elevated,
            titleContentColor = c.text,
            textContentColor = c.textMuted,
            title = { Text(i18n("chats.list.dropTitle", "name" to derived.title)) },
            text = { Text(i18n("chats.list.dropBody")) },
            confirmButton = {
                OmmeshButton(
                    onClick = {
                        overlay.deleteConvConfirmOpen = false
                        callbacks.onDeleteConversation.invoke()
                        overlay.showToast(OmmeshI18n.t("chats.list.deleted", lang = lang))
                    },
                    variant = OmmeshButtonVariant.DANGER,
                    size = OmmeshButtonSize.SM
                ) {
                    Text(i18n("common.delete"), color = c.danger)
                }
            },
            dismissButton = {
                OmmeshButton(
                    onClick = { overlay.deleteConvConfirmOpen = false },
                    size = OmmeshButtonSize.SM
                ) {
                    Text(i18n("common.cancel"), color = c.text)
                }
            }
        )
    }

    // Multiple contacts with the same sender name
    val whoPickMatches = overlay.whoPickMatches
    if (whoPickMatches != null) {
        ModalBottomSheet(
            onDismissRequest = { overlay.whoPickMatches = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = 14.dp, bottom = 18.dp)
            ) {
                Text(
                    text = i18n("chats.chat.sameName", "name" to whoPickMatches.first, count = whoPickMatches.second.size),
                    color = c.textMuted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
                whoPickMatches.second.forEach { contact ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                overlay.whoPickMatches = null
                                callbacks.onOpenContactProfile?.invoke(contact.publicKey)
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OmmeshAvatar(name = contact.name, size = 30.dp, nodeType = contact.type)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(contact.name, color = c.text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = "${nodeKindRu(contact.type)} · ${routeLabelRu(contact.outPathLen) ?: i18n("chats.chat.flood")}",
                                color = c.textMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }
    }

    // Unknown sender sheet
    val whoUnknownMsg = overlay.whoUnknownMsg
    if (whoUnknownMsg != null) {
        val senderName = whoUnknownMsg.senderName?.ifBlank { "?" } ?: "?"
        ModalBottomSheet(
            onDismissRequest = { overlay.whoUnknownMsg = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = 14.dp, bottom = 18.dp)
            ) {
                Text(
                    text = i18n("chats.chat.noAdvert", "name" to senderName),
                    color = c.textMuted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
                if (!derived.isReadOnlyFooter) {
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Reply,
                        label = i18n("chats.message.reply"),
                        showChevron = false,
                        onClick = {
                            overlay.whoUnknownMsg = null
                            actions.startReply(whoUnknownMsg)
                        }
                    )
                }
                OmmeshLinkRow(
                    icon = OmmeshIcons.Search,
                    label = i18n("chats.writers.theirs"),
                    showChevron = false,
                    onClick = {
                        overlay.whoUnknownMsg = null
                        ui.findSender = senderName
                        ui.searching = true
                    }
                )
                OmmeshLinkRow(
                    icon = OmmeshIcons.Copy,
                    label = i18n("common.copyName"),
                    showChevron = false,
                    onClick = {
                        copyToClipboard(context, "name", senderName)
                        overlay.showToast(OmmeshI18n.t("common.copied", lang = lang))
                        overlay.whoUnknownMsg = null
                    }
                )
            }
        }
    }

    // Header Info Sheet (Keyless explanation / fallback contact or channel info)
    if (overlay.headerInfoSheetOpen) {
        val contact = derived.targetContact ?: derived.removedContact?.contact
        val writers = remember(derived.messages) {
            derived.messages.mapNotNull { it.senderName?.ifBlank { null } }.distinct()
        }
        ModalBottomSheet(
            onDismissRequest = { overlay.headerInfoSheetOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.bg,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OmmeshAvatar(name = derived.title, size = 48.dp, nodeType = derived.nodeType, channel = derived.channelAccess)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(derived.title, color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        if (!derived.subtitle.isNullOrBlank()) {
                            Text(derived.subtitle.removeSuffix(" ›"), color = c.textMuted, fontSize = 12.5.sp)
                        } else if (derived.isChannel) {
                            Text(
                                text = i18n(if (derived.channelAccess == ChannelAccess.PUBLIC) "chats.newChat.publicShort" else "chats.newChat.privateShort"),
                                color = c.textMuted,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                    OmmeshIconButton(onClick = { overlay.headerInfoSheetOpen = false }) {
                        OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                    }
                }
                if (derived.isKeylessChannel) {
                    Text(
                        text = i18n("chats.keyless.about"),
                        color = c.textMuted,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
                OmmeshGroup {
                    if (contact != null) {
                        val routeSub = routeSubtitleRu(contact, snapshot.routing, System.currentTimeMillis())
                        OmmeshLinkRow(
                            label = i18n("radio.air.route"),
                            value = routeSub.text,
                            showChevron = callbacks.onOpenContactRoute != null,
                            onClick = {
                                if (callbacks.onOpenContactRoute != null) {
                                    overlay.headerInfoSheetOpen = false
                                    callbacks.onOpenContactRoute.invoke(contact.publicKey)
                                }
                            }
                        )
                        OmmeshRowDivider()
                        OmmeshLinkRow(
                            label = i18n("radio.advanced.publicKey"),
                            value = contact.publicKey.take(12).uppercase(Locale.US) + "…",
                            showChevron = false,
                            onClick = {
                                copyToClipboard(context, "pubkey", contact.publicKey)
                                overlay.showToast(OmmeshI18n.t("common.copied", lang = lang))
                            }
                        )
                        if (hasValidPosition(contact.lat, contact.lon)) {
                            OmmeshRowDivider()
                            OmmeshLinkRow(
                                label = i18n("chats.place.title"),
                                value = PlaceFormat.coordsText(contact.lat, contact.lon),
                                showChevron = false
                            )
                        }
                    } else {
                        OmmeshLinkRow(
                            label = i18n("chats.search.chats"),
                            value = i18n("chats.chat.dayCount", count = derived.messages.size),
                            showChevron = false
                        )
                        if (writers.isNotEmpty()) {
                            OmmeshRowDivider()
                            OmmeshLinkRow(
                                label = i18n("chats.channel.writers"),
                                value = writers.take(4).joinToString(", ") + if (writers.size > 4) " +${writers.size - 4}" else "",
                                showChevron = false
                            )
                        }
                    }
                }
            }
        }
    }
}

/* ============================================================================
 * Backward-Compatible TiledChatBackdrop (called by RadioScreen.kt:1645!)
 * ============================================================================ */

@Composable
internal fun TiledChatBackdrop(isDark: Boolean) {
    ChatBackdropCanvas(
        background = "doodles",
        isDark = isDark,
        strength = 100,
        scale = 100
    )
}

/* ============================================================================
 * Helper Composables
 * ============================================================================ */

@Composable
private fun PickBarAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    Column(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(c.shape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.4f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        OmmeshIcon(icon, tint = tint, size = 19.dp)
        Spacer(Modifier.height(3.dp))
        Text(label, color = tint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ComposerRecoveryChip(
    label: String,
    cost: String? = null,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val chipShape = c.shape(10.dp)
    Row(
        modifier = Modifier
            .clip(chipShape)
            .background(if (active) c.selected else c.bg)
            .border(1.dp, c.borderStrong, chipShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(text = label, color = c.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        if (!cost.isNullOrBlank()) {
            Text(text = cost, color = c.textFaint, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun ChatFloatingJumpColumn(
    listState: androidx.compose.foundation.lazy.LazyListState,
    totalCount: Int,
    unreadCount: Int,
    hasReturnTarget: Boolean,
    unreadReactionCount: Int,
    onJumpUnreadReaction: () -> Unit,
    onJumpBottomOrReturn: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val fabShape = c.shape(999.dp)
    val showJumpButton by remember(totalCount, hasReturnTarget, unreadCount) {
        derivedStateOf {
            if (hasReturnTarget) return@derivedStateOf true
            if (unreadCount > 0) return@derivedStateOf true
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalCount > 0 && lastVisible < totalCount - 2
        }
    }

    if (!showJumpButton && unreadReactionCount <= 0) return

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (unreadReactionCount > 0) {
            Box {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .shadow(4.dp, fabShape)
                        .clip(fabShape)
                        .background(c.elevated)
                        .border(1.dp, c.borderStrong, fabShape)
                        .clickable(onClick = onJumpUnreadReaction),
                    contentAlignment = Alignment.Center
                ) {
                    OmmeshIcon(OmmeshIcons.HeartFilled, tint = c.danger, size = 18.dp)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 4.dp, y = (-6).dp)
                        .height(16.dp)
                        .widthIn(min = 16.dp)
                        .clip(c.shape(999.dp))
                        .background(c.danger)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = unreadReactionCount.toString(),
                        color = c.accentContrast,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 10.sp
                    )
                }
            }
        }
        if (showJumpButton) {
            Box {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .shadow(4.dp, fabShape)
                        .clip(fabShape)
                        .background(c.elevated)
                        .border(1.dp, c.borderStrong, fabShape)
                        .clickable(onClick = onJumpBottomOrReturn),
                    contentAlignment = Alignment.Center
                ) {
                    OmmeshIcon(
                        imageVector = OmmeshIcons.ChevronDown,
                        tint = if (hasReturnTarget) c.accent else c.textMuted,
                        size = 18.dp
                    )
                }
                if (unreadCount > 0 && !hasReturnTarget) {
                    OmmeshBadge(
                        count = unreadCount,
                        compact = true,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 4.dp, y = (-6).dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun HoldMenuRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    hint: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val fg = if (danger) c.danger else c.text
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OmmeshIcon(icon, tint = fg, size = 17.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = fg,
                fontSize = 15.sp,
                lineHeight = 20.sp
            )
            if (!hint.isNullOrBlank()) {
                Text(
                    text = hint,
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

/* ============================================================================
 * MessageRow (Swipe-Right Reply + Swipe-Left SNR/Hops Reveal + 3-Level Jumbo)
 * ============================================================================ */

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(
    row: PreparedMessageRow,
    isChannel: Boolean,
    isDirect: Boolean,
    isMany: Boolean,
    largeEmoji: Boolean,
    previewMode: String,
    linkPreviewsEnabled: Boolean,
    selfName: String?,
    scope: kotlinx.coroutines.CoroutineScope,
    reactions: List<UiReactionGroup>,
    canReact: Boolean,
    pulseFreshReaction: Boolean,
    mePos: LatLon?,
    bodyStyle: TextStyle,
    highlightMatch: Boolean,
    highlightQuery: String?,
    faded: Boolean,
    selecting: Boolean,
    picked: Boolean,
    techLabel: String,
    revealOffsetPxState: androidx.compose.runtime.MutableFloatState,
    revealedSpoilers: Set<Int>,
    onRevealSpoilerIndex: (Int) -> Unit,
    onToggleReaction: (String) -> Unit,
    onRetryReaction: (String) -> Unit,
    onPeekReaction: (UiReactionGroup?) -> Unit,
    onReply: () -> Unit,
    onRetryOnce: () -> Unit,
    onKeepTrying: () -> Unit,
    onCancelRetry: () -> Unit,
    onToast: (String) -> Unit,
    onJumpToQuote: (String?, String?) -> Unit,
    onOpenPlace: (PlaceMessageResult) -> Unit,
    onOpenInlinePlace: (PlaceMark) -> Unit,
    onSenderClick: () -> Unit,
    onClick: () -> Unit,
    onLongClick: (Float) -> Unit
) {
    val msg = row.msg
    val c = LocalOmmeshColors.current
    val haptics = LocalHapticFeedback.current
    val isOut = msg.direction == MessageDirection.OUT
    val looping = isMessageRetryLooping(msg)
    val gaveUp = isDirectMessageGaveUp(msg, isDirect)
    val isBad = isOut && (msg.status == MessageStatus.FAILED || msg.status == MessageStatus.UNHEARD || (looping && !isDirect) || gaveUp)
    val isAssembling = row.assembly != null && row.assembly.status != MultipartAssemblyStatus.COMPLETE
    val jumboCount = if (largeEmoji && !isBad && !looping && !isAssembling) row.jumboCount else 0
    var replyDragPx by remember(msg.id) { mutableFloatStateOf(0f) }
    val hapticFired = remember(msg.id) { booleanArrayOf(false) }
    val rowCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val currentOnReply by rememberUpdatedState(onReply)
    val density = LocalDensity.current
    val maxPullPx = with(density) { 48.dp.toPx() }
    val triggerPx = with(density) { 28.dp.toPx() }
    val maxRevealPx = with(density) { 76.dp.toPx() }
    val pullProgress = (replyDragPx / triggerPx).coerceIn(0f, 1f)
    val revealProgress = (-revealOffsetPxState.floatValue / maxRevealPx).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (faded) 0.52f else 1f)
            .onPlaced { coords -> rowCoords[0] = coords }
            .padding(top = if (row.isLead) 8.dp else 1.dp, bottom = 1.dp)
            .let { mod -> if (selecting) mod.clickable(onClick = onClick) else mod }
    ) {
        if (pullProgress > 0.05f && !selecting) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .size(28.dp)
                    .alpha(pullProgress)
                    .scale(0.6f + pullProgress * 0.4f),
                contentAlignment = Alignment.Center
            ) {
                OmmeshIcon(OmmeshIcons.Reply, tint = c.accent, size = 18.dp)
            }
        }

        // Right-edge SNR/hops reveal column (slides into view on swipe-left!)
        if (techLabel.isNotEmpty() && revealProgress > 0.04f && !selecting) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .widthIn(max = 74.dp)
                    .padding(end = 2.dp)
                    .alpha(revealProgress),
                horizontalAlignment = Alignment.End
            ) {
                techLabel.split(" · ").forEach { part ->
                    Text(
                        text = part,
                        color = c.textMuted,
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (selecting) {
            val ringShape = c.shape(999.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 4.dp, bottom = 3.dp)
                    .size(22.dp)
                    .clip(ringShape)
                    .background(if (picked) c.accent else c.bg.copy(alpha = 0.55f))
                    .border(
                        1.5.dp,
                        if (picked) c.accent else c.text.copy(alpha = 0.4f),
                        ringShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (picked) {
                    OmmeshIcon(OmmeshIcons.Check, tint = c.accentContrast, size = 13.dp)
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = if (selecting) 34.dp else 0.dp)
                .graphicsLayer {
                    translationX = replyDragPx + revealOffsetPxState.floatValue
                }
                .pointerInput(selecting) {
                    if (selecting) return@pointerInput
                    var mode = 0 // 0 = undecided, 1 = reply (right), -1 = reveal (left)
                    detectHorizontalDragGestures(
                        onDragStart = {
                            mode = 0
                            hapticFired[0] = false
                        },
                        onDragEnd = {
                            if (mode == 1) {
                                val shouldReply = replyDragPx >= triggerPx
                                val start = replyDragPx
                                if (start > 0f) {
                                    scope.launch {
                                        animate(start, 0f, animationSpec = tween(150)) { v, _ -> replyDragPx = v }
                                    }
                                }
                                if (shouldReply) currentOnReply()
                            } else if (mode == -1) {
                                val start = revealOffsetPxState.floatValue
                                if (start < 0f) {
                                    scope.launch {
                                        animate(start, 0f, animationSpec = tween(180)) { v, _ ->
                                            revealOffsetPxState.floatValue = v
                                        }
                                    }
                                }
                            }
                            mode = 0
                            hapticFired[0] = false
                        },
                        onDragCancel = {
                            val startR = replyDragPx
                            if (startR > 0f) {
                                scope.launch {
                                    animate(startR, 0f, animationSpec = tween(150)) { v, _ -> replyDragPx = v }
                                }
                            }
                            val startL = revealOffsetPxState.floatValue
                            if (startL < 0f) {
                                scope.launch {
                                    animate(startL, 0f, animationSpec = tween(180)) { v, _ ->
                                        revealOffsetPxState.floatValue = v
                                    }
                                }
                            }
                            mode = 0
                            hapticFired[0] = false
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            if (mode == 0) {
                                mode = if (dragAmount >= 0f) 1 else -1
                            }
                            if (mode == 1) {
                                val next = (replyDragPx + dragAmount).coerceIn(0f, maxPullPx)
                                if (next >= triggerPx && !hapticFired[0]) {
                                    hapticFired[0] = true
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                replyDragPx = next
                            } else {
                                val next = (revealOffsetPxState.floatValue + dragAmount).coerceIn(-maxRevealPx, 0f)
                                revealOffsetPxState.floatValue = next
                            }
                        }
                    )
                },
            horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Bottom
        ) {
            if (isMany && !isOut) {
                Box(
                    modifier = Modifier
                        .width(34.dp)
                        .padding(end = 6.dp),
                    contentAlignment = Alignment.BottomStart
                ) {
                    if (row.showChannelAvatar) {
                        Box(
                            modifier = Modifier
                                .clip(c.shape(999.dp))
                                .clickable(enabled = !selecting, onClick = onSenderClick)
                        ) {
                            OmmeshAvatar(name = msg.senderName ?: "?", size = 28.dp)
                        }
                    }
                }
            }

            if (jumboCount > 0) {
                val emojiBasePx = jumboEmojiFontSp(jumboCount)
                val densityNow = LocalDensity.current
                val lookMult = if (c.look == ThemeLook.LCD) LCD_FONT_SIZE_ADJUST else 1f
                val activeScale = densityNow.fontScale / lookMult
                val cappedEmojiSp = with(densityNow) { (emojiBasePx * minOf(activeScale, 1.5f)).dp.toSp() }
                Column(
                    modifier = Modifier
                        .clip(c.shape(16.dp))
                        .background(if (picked) c.accent.copy(alpha = 0.35f) else Color.Transparent)
                        .combinedClickable(
                            onClick = onClick,
                            onLongClick = {
                                if (!selecting) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    val y = rowCoords[0]?.takeIf { it.isAttached }?.positionInRoot()?.y ?: 300f
                                    onLongClick(y)
                                }
                            }
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalAlignment = if (isOut) Alignment.End else Alignment.Start
                ) {
                    if (row.showSenderHeader && !msg.senderName.isNullOrBlank()) {
                        Text(
                            text = msg.senderName,
                            color = senderNameColor(msg.senderName, c.isDark),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(c.shape(4.dp))
                                .clickable(enabled = !selecting, onClick = onSenderClick)
                        )
                    }
                    Text(
                        text = row.displayBody.trim(),
                        fontSize = cappedEmojiSp,
                        lineHeight = cappedEmojiSp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (reactions.isNotEmpty()) {
                            ReactionChipsRow(
                                reactions = reactions,
                                canReact = canReact,
                                pulseFresh = pulseFreshReaction,
                                onToggleReaction = onToggleReaction,
                                onRetryReaction = onRetryReaction,
                                onPeekChange = onPeekReaction
                            )
                        }
                        if (row.timeStr.isNotEmpty() || isOut) {
                            Box(
                                modifier = Modifier
                                    .clip(c.shape(10.dp))
                                    .background(c.panel)
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                BubbleMetaRow(
                                    timeStr = row.timeStr,
                                    isOut = isOut,
                                    status = msg.status,
                                    faintColor = c.textFaint,
                                    accentColor = c.accent,
                                    dangerColor = c.danger,
                                    echoCount = msg.echoes.size,
                                    attempt = msg.attempt,
                                    maxAttempts = msg.maxAttempts,
                                    nextRetryAt = msg.nextRetryAt,
                                    isDirectTrying = isDirectMessageTrying(msg, isDirect)
                                )
                            }
                        }
                    }
                }
                return
            }

            MessageBubbleSurface(
                msg = msg,
                showSender = row.showSenderHeader,
                isDirect = isDirect,
                selfName = selfName,
                timeStr = row.timeStr,
                reactions = reactions,
                canReact = canReact,
                pulseFreshReaction = pulseFreshReaction,
                mePos = mePos,
                bodyStyle = bodyStyle,
                previewMode = previewMode,
                linkPreviewsAllowed = previewMode != OmmeshAppPrefs.PREVIEW_OFF,
                linkPreviewsEnabled = linkPreviewsEnabled,
                highlightMatch = highlightMatch,
                highlightQuery = highlightQuery,
                picked = picked,
                revealedSpoilers = revealedSpoilers,
                onRevealSpoilerIndex = onRevealSpoilerIndex,
                preReplyHead = row.replyHead,
                preDisplayBody = row.displayBody,
                prePlace = row.place,
                preHasRich = row.hasRich,
                preLinkUrls = row.linkUrls,
                assembly = row.assembly,
                onToggleReaction = onToggleReaction,
                onRetryReaction = onRetryReaction,
                onPeekReaction = onPeekReaction,
                onRetryOnce = onRetryOnce,
                onKeepTrying = onKeepTrying,
                onCancelRetry = onCancelRetry,
                onToast = onToast,
                onJumpToQuote = onJumpToQuote,
                onOpenPlace = onOpenPlace,
                onOpenInlinePlace = onOpenInlinePlace,
                onSenderClick = onSenderClick,
                onClick = onClick,
                onLongClick = {
                    if (!selecting) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val y = rowCoords[0]?.takeIf { it.isAttached }?.positionInRoot()?.y ?: 300f
                        onLongClick(y)
                    }
                }
            )
        }
    }
}

/* ============================================================================
 * MessageBubbleSurface (Code Blocks, $$Math$$, Per-Spoiler, Inline geo:/LinkMark,
 *                       All 7 MessageStatus + Countdown Strip)
 * ============================================================================ */

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleSurface(
    msg: MessageRecord,
    showSender: Boolean,
    isDirect: Boolean,
    selfName: String?,
    timeStr: String,
    reactions: List<UiReactionGroup>,
    canReact: Boolean,
    pulseFreshReaction: Boolean,
    mePos: LatLon?,
    bodyStyle: TextStyle,
    readCyrillic: Boolean = true,
    previewMode: String = OmmeshAppPrefs.PREVIEW_AUTO,
    linkPreviewsAllowed: Boolean = true,
    linkPreviewsEnabled: Boolean = false,
    highlightMatch: Boolean,
    highlightQuery: String?,
    picked: Boolean,
    revealedSpoilers: Set<Int>,
    onRevealSpoilerIndex: (Int) -> Unit,
    preReplyHead: ParsedReply? = null,
    preDisplayBody: String? = null,
    prePlace: PlaceMessageResult? = null,
    preHasRich: Boolean? = null,
    preLinkUrls: List<String>? = null,
    assembly: AssembledGroup? = null,
    onToggleReaction: (String) -> Unit,
    onRetryReaction: (String) -> Unit,
    onPeekReaction: (UiReactionGroup?) -> Unit,
    onRetryOnce: () -> Unit,
    onKeepTrying: () -> Unit,
    onCancelRetry: () -> Unit,
    onToast: (String) -> Unit,
    onJumpToQuote: (String?, String?) -> Unit,
    onOpenPlace: (PlaceMessageResult) -> Unit,
    onOpenInlinePlace: (PlaceMark) -> Unit,
    onSenderClick: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val density = LocalDensity.current
    val isOut = msg.direction == MessageDirection.OUT
    val looping = isMessageRetryLooping(msg)
    val directTrying = isDirectMessageTrying(msg, isDirect)
    val gaveUp = isDirectMessageGaveUp(msg, isDirect)
    val isUnheard = isOut && msg.status == MessageStatus.UNHEARD
    val isFailed = isOut && msg.status == MessageStatus.FAILED
    val isBad = isOut && (isFailed || isUnheard || (looping && !isDirect) || gaveUp)
    val isAssembling = assembly != null && assembly.status != MultipartAssemblyStatus.COMPLETE
    val isIncomplete = assembly != null && assembly.status == MultipartAssemblyStatus.INCOMPLETE
    val showBottomStrip = isBad || (isOut && looping && msg.nextRetryAt != null)

    val bubbleShape = c.shape(16.dp)
    val bubbleBg = when {
        picked -> c.accent
        isBad -> c.bubbleBad
        isIncomplete -> c.bubbleIncomplete
        isAssembling -> c.bubbleAssembling
        isOut -> c.bubbleOut
        else -> c.bubbleIn
    }
    val textColor = if (picked) c.accentContrast else c.bubbleText
    val mutedColor = if (picked) c.accentContrast.copy(alpha = 0.8f) else c.bubbleTextMuted
    val faintColor = if (picked) c.accentContrast.copy(alpha = 0.7f) else c.bubbleTextFaint
    val accentColor = if (picked) c.accentContrast else c.bubbleAccent
    val dangerColor = if (picked) c.accentContrast else c.bubbleDanger
    val warningColor = if (picked) c.accentContrast else c.bubbleWarning
    val partsBadgeText = assembly?.let { asm ->
        if (asm.status == MultipartAssemblyStatus.COMPLETE) {
            i18n("chats.multipart.badgeComplete", "total" to asm.total)
        } else {
            i18n("chats.multipart.badgePartial", "received" to asm.received, "total" to asm.total)
        }
    }
    val partsBadgeBg = when {
        picked -> c.accentContrast.copy(alpha = 0.16f)
        isIncomplete -> warningColor.copy(alpha = 0.18f)
        isAssembling -> accentColor.copy(alpha = 0.15f)
        else -> textColor.copy(alpha = 0.09f)
    }
    val partsBadgeColor = when {
        picked -> c.accentContrast
        isIncomplete -> warningColor
        isAssembling -> accentColor
        else -> mutedColor
    }
    val bubbleAccentSubtle = if (picked) Color.Unspecified else c.bubbleAccentSubtle
    val mentionCornerDp = c.radius(4.dp)
    val codeBg = textColor.copy(alpha = 0.13f)
    val spoilerBg = faintColor.copy(alpha = 0.85f)
    val highlightBg = c.warning.copy(alpha = 0.35f)

    val shownFallback = if (preDisplayBody != null) null else remember(msg.text, readCyrillic) {
        if (readCyrillic) SharedDomainText.decodeLookalikes(msg.text) else msg.text
    }
    val replyHead = if (preDisplayBody != null) preReplyHead else remember(shownFallback) { parseReplyHead(shownFallback ?: msg.text) }
    val displayBody = preDisplayBody ?: (replyHead?.body ?: shownFallback ?: msg.text)
    val place = if (preDisplayBody != null) prePlace else remember(displayBody) { PlaceFormat.placeMessage(displayBody) }
    val hasRich = preHasRich ?: remember(displayBody) { TextFormat.hasFormattingOrTokens(displayBody) }
    val linkUrls = preLinkUrls ?: remember(displayBody, place, hasRich, linkPreviewsAllowed) {
        if (!linkPreviewsAllowed || place != null || !hasRich) emptyList()
        else TextFormat.extractPreviewUrls(displayBody)
    }

    val linkMarkUrlsSet = remember(linkUrls, linkPreviewsAllowed) {
        if (linkPreviewsAllowed && linkUrls.isNotEmpty()) linkUrls.toSet() else emptySet()
    }
    val linkMarkInlineContent = rememberLinkMarkInlineContent(
        messageId = msg.id,
        urls = linkUrls,
        previewMode = previewMode,
        accentColor = accentColor,
        mutedColor = faintColor,
        onToast = onToast
    )

    val parsedNodes = remember(displayBody, place, hasRich) {
        if (place != null || !hasRich) null else TextFormat.parse(displayBody)
    }
    val segments = remember(parsedNodes) {
        val nodes = parsedNodes ?: return@remember null
        if (!TextFormat.needsBlockLayout(nodes)) null else TextFormat.splitBodySegments(nodes)
    }
    val hasBlocks = segments != null && segments.any { it !is BodySegment.Inline }

    val openGeoMark: (String) -> Unit = remember(onOpenInlinePlace) {
        { markStr -> PlaceFormat.placeOfMark(markStr)?.let(onOpenInlinePlace) }
    }

    val needsRichInline = replyHead != null || hasRich || !highlightQuery.isNullOrBlank()
    val fullAnnotatedText = remember(
        msg.text, replyHead, displayBody, hasRich, hasBlocks,
        revealedSpoilers, selfName, accentColor, textColor, bubbleAccentSubtle,
        highlightQuery, linkMarkUrlsSet
    ) {
        if (hasBlocks || !needsRichInline) null
        else buildAnnotatedString {
            if (replyHead != null) {
                appendReplyHead(replyHead, selfName, accentColor, picked, onJumpToQuote)
                if (displayBody.isNotEmpty()) {
                    append(if (replyHead.quote != null) "\n" else replyHead.gap.ifEmpty { " " })
                }
            }
            TextFormat.appendFormatted(
                builder = this,
                text = displayBody,
                selfName = selfName,
                accentColor = accentColor,
                accentSubtle = bubbleAccentSubtle,
                textColor = textColor,
                codeBg = codeBg,
                spoilerBg = spoilerBg,
                spoilerRevealed = false,
                revealedSpoilers = revealedSpoilers,
                onRevealSpoilerIndex = onRevealSpoilerIndex,
                onOpenPlaceMark = openGeoMark,
                highlightQuery = highlightQuery,
                highlightBg = highlightBg,
                inlineLinkMarkUrls = linkMarkUrlsSet,
                annotateSelfMention = true
            )
        }
    }

    val dashEffect = remember(density) {
        with(density) { PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) }
    }
    val cornerPx = with(density) { if (c.look == ThemeLook.LCD || c.look == ThemeLook.CLASSIC) 0f else 16.dp.toPx() }

    Box(
        modifier = Modifier
            .then(
                if (place != null) Modifier.width(260.dp)
                else Modifier.widthIn(min = 56.dp, max = 288.dp)
            )
            .clip(bubbleShape)
            .background(bubbleBg)
            .then(
                when {
                    highlightMatch -> Modifier.border(2.dp, c.accent, bubbleShape)
                    isIncomplete -> Modifier.border(1.dp, warningColor.copy(alpha = 0.55f), bubbleShape)
                    isAssembling -> Modifier.drawBehind {
                        val sw = 1.5.dp.toPx()
                        drawRoundRect(
                            color = accentColor.copy(alpha = 0.58f),
                            topLeft = Offset(sw / 2f, sw / 2f),
                            size = Size(size.width - sw, size.height - sw),
                            cornerRadius = CornerRadius(cornerPx, cornerPx),
                            style = Stroke(width = sw, pathEffect = dashEffect)
                        )
                    }
                    isUnheard -> Modifier.drawBehind {
                        val sw = 1.5.dp.toPx()
                        drawRoundRect(
                            color = dangerColor.copy(alpha = 0.65f),
                            topLeft = Offset(sw / 2f, sw / 2f),
                            size = Size(size.width - sw, size.height - sw),
                            cornerRadius = CornerRadius(cornerPx, cornerPx),
                            style = Stroke(width = sw, pathEffect = dashEffect)
                        )
                    }
                    else -> Modifier
                }
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = if (place != null) Modifier.fillMaxWidth() else Modifier) {
            // Place thumbnail header
            if (place != null) {
                if (showSender && !msg.senderName.isNullOrBlank()) {
                    Text(
                        text = msg.senderName,
                        color = if (picked) c.accentContrast else senderNameColor(msg.senderName, c.bubbleIsDark),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(start = 11.dp, end = 11.dp, top = 7.dp, bottom = 4.dp)
                            .clip(c.shape(4.dp))
                            .clickable(onClick = onSenderClick)
                    )
                }
                val placeDraft = remember(place.place.lat, place.place.lon, place.place.rough) {
                    PlaceDraft(
                        source = PlaceSource.POINT,
                        lat = place.place.lat,
                        lon = place.place.lon,
                        accuracy = null,
                        rough = place.place.rough,
                        open = false
                    )
                }
                PlaceThumbCanvas(
                    place = placeDraft,
                    height = 118.dp,
                    phoneProblem = null,
                    forceRough = place.place.rough,
                    showCross = false,
                    me = mePos,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenPlace(place) }
                )
            }

            Column(
                modifier = Modifier
                    .then(if (place != null) Modifier.fillMaxWidth() else Modifier)
                    .padding(start = 11.dp, end = 11.dp, top = 6.dp, bottom = 6.dp)
            ) {
                if (place == null && isAssembling && assembly != null) {
                    // Header: sender name + live assembling countdown / incomplete state
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (showSender && !msg.senderName.isNullOrBlank()) {
                            Text(
                                text = msg.senderName,
                                color = if (picked) c.accentContrast else senderNameColor(msg.senderName, c.bubbleIsDark),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(c.shape(4.dp))
                                    .clickable(onClick = onSenderClick)
                            )
                        } else {
                            Spacer(Modifier.width(1.dp))
                        }
                        val stateLabel = if (isIncomplete) {
                            i18n("chats.multipart.incomplete")
                        } else {
                            val secs = ((assembly.remainingMs + 999L) / 1000L).coerceAtLeast(1L)
                            i18n("chats.multipart.assembling", "seconds" to secs)
                        }
                        Text(
                            text = stateLabel,
                            color = if (isIncomplete) warningColor else accentColor,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                    // Top segmented bar showing received vs waiting/missing slots 1..N
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        assembly.present.forEach { got ->
                            val segColor = when {
                                got -> accentColor
                                isIncomplete -> warningColor.copy(alpha = 0.65f)
                                else -> accentColor.copy(alpha = 0.28f)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp)
                                    .clip(c.shape(999.dp))
                                    .background(segColor)
                            )
                        }
                    }
                } else if (place == null && showSender && !msg.senderName.isNullOrBlank()) {
                    Text(
                        text = msg.senderName,
                        color = if (picked) c.accentContrast else senderNameColor(msg.senderName, c.bubbleIsDark),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(c.shape(4.dp))
                            .clickable(onClick = onSenderClick)
                            .padding(bottom = 1.dp)
                    )
                }

                // Place details & formatted caption
                if (place != null) {
                    val words = remember(place, mePos, isOut, lang) {
                        formatPlaceWords(
                            lat = place.place.lat,
                            lon = place.place.lon,
                            rough = place.place.rough,
                            accuracyM = place.place.u,
                            me = mePos,
                            isOutgoing = isOut,
                            lang = lang
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(text = words.head, color = textColor, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        if (words.side.isNotEmpty()) {
                            Text(text = "· ${words.side}", color = mutedColor, fontSize = 13.sp)
                        }
                    }
                    if (words.sub.isNotEmpty()) {
                        Text(text = words.sub, color = mutedColor, fontSize = 11.5.sp)
                    }
                    val fullCap = remember(place) {
                        listOf(place.place.label.trim(), place.caption.trim()).filter { it.isNotEmpty() }.joinToString("\n")
                    }
                    if (fullCap.isNotEmpty()) {
                        val capAnnotated = remember(fullCap, revealedSpoilers, selfName, accentColor, textColor, bubbleAccentSubtle, highlightQuery) {
                            buildAnnotatedString {
                                TextFormat.appendFormatted(
                                    builder = this,
                                    text = fullCap,
                                    selfName = selfName,
                                    accentColor = accentColor,
                                    accentSubtle = bubbleAccentSubtle,
                                    textColor = textColor,
                                    codeBg = codeBg,
                                    spoilerBg = spoilerBg,
                                    spoilerRevealed = false,
                                    revealedSpoilers = revealedSpoilers,
                                    onRevealSpoilerIndex = onRevealSpoilerIndex,
                                    onOpenPlaceMark = openGeoMark,
                                    highlightQuery = highlightQuery,
                                    highlightBg = highlightBg,
                                    annotateSelfMention = true
                                )
                            }
                        }
                        BubbleRichText(
                            text = capAnnotated,
                            color = textColor,
                            style = bodyStyle,
                            mentionBg = bubbleAccentSubtle,
                            cornerRadiusDp = mentionCornerDp,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    }
                }

                // Message Body composable (handles A2 assembling pieces, inline text & block code/math segments!)
                @Composable
                fun MessageBodyContent() {
                    if (place != null) return
                    if (isAssembling && assembly != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            assembly.pieces.forEachIndexed { idx, piece ->
                                when (piece) {
                                    is MultipartBodyPiece.Gap -> {
                                        val gapLabel = if (isIncomplete) {
                                            if (piece.from == piece.to) {
                                                i18n("chats.multipart.missingOne", "index" to piece.from, "total" to assembly.total)
                                            } else {
                                                i18n("chats.multipart.missingRange", "from" to piece.from, "to" to piece.to, "total" to assembly.total)
                                            }
                                        } else {
                                            if (piece.from == piece.to) {
                                                i18n("chats.multipart.waitingOne", "index" to piece.from, "total" to assembly.total)
                                            } else {
                                                i18n("chats.multipart.waitingRange", "from" to piece.from, "to" to piece.to, "total" to assembly.total)
                                            }
                                        }
                                        val gapColor = if (isIncomplete) warningColor else accentColor
                                        val gapShape = c.shape(8.dp)
                                        Row(
                                            modifier = Modifier
                                                .clip(gapShape)
                                                .background(gapColor.copy(alpha = 0.12f))
                                                .drawBehind {
                                                    val sw = 1.dp.toPx()
                                                    val cr = 8.dp.toPx()
                                                    drawRoundRect(
                                                        color = gapColor.copy(alpha = 0.5f),
                                                        topLeft = Offset(sw / 2f, sw / 2f),
                                                        size = Size(size.width - sw, size.height - sw),
                                                        cornerRadius = CornerRadius(cr, cr),
                                                        style = Stroke(width = sw, pathEffect = dashEffect)
                                                    )
                                                }
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            if (isIncomplete) {
                                                OmmeshIcon(OmmeshIcons.Alert, tint = gapColor, size = 12.dp)
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .size(6.dp)
                                                        .clip(c.shape(999.dp))
                                                        .background(gapColor)
                                                )
                                            }
                                            Text(
                                                text = gapLabel,
                                                color = gapColor,
                                                fontSize = 11.5.sp,
                                                lineHeight = 15.sp
                                            )
                                        }
                                    }
                                    is MultipartBodyPiece.Text -> {
                                        val pieceText = remember(piece.text, readCyrillic) {
                                            if (readCyrillic) SharedDomainText.decodeLookalikes(piece.text) else piece.text
                                        }
                                        val pieceReplyHead = remember(pieceText, idx) {
                                            if (idx == 0) parseReplyHead(pieceText) else null
                                        }
                                        val pieceBody = pieceReplyHead?.body ?: pieceText
                                        val pieceAnnotated = remember(
                                            pieceReplyHead, pieceBody, revealedSpoilers, selfName,
                                            accentColor, textColor, bubbleAccentSubtle, highlightQuery
                                        ) {
                                            buildAnnotatedString {
                                                if (pieceReplyHead != null) {
                                                    appendReplyHead(pieceReplyHead, selfName, accentColor, picked, onJumpToQuote)
                                                    if (pieceBody.isNotEmpty()) {
                                                        append(if (pieceReplyHead.quote != null) "\n" else pieceReplyHead.gap.ifEmpty { " " })
                                                    }
                                                }
                                                TextFormat.appendFormatted(
                                                    builder = this,
                                                    text = pieceBody,
                                                    selfName = selfName,
                                                    accentColor = accentColor,
                                                    accentSubtle = bubbleAccentSubtle,
                                                    textColor = textColor,
                                                    codeBg = codeBg,
                                                    spoilerBg = spoilerBg,
                                                    spoilerRevealed = false,
                                                    revealedSpoilers = revealedSpoilers,
                                                    onRevealSpoilerIndex = onRevealSpoilerIndex,
                                                    onOpenPlaceMark = openGeoMark,
                                                    highlightQuery = highlightQuery,
                                                    highlightBg = highlightBg,
                                                    annotateSelfMention = true
                                                )
                                            }
                                        }
                                        if (pieceAnnotated.isNotEmpty()) {
                                            BubbleRichText(
                                                text = pieceAnnotated,
                                                color = textColor,
                                                style = bodyStyle,
                                                mentionBg = bubbleAccentSubtle,
                                                cornerRadiusDp = mentionCornerDp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        return
                    }
                    if (hasBlocks && segments != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            if (replyHead != null) {
                                val headAnn = remember(replyHead, selfName, accentColor, picked) {
                                    buildAnnotatedString {
                                        appendReplyHead(replyHead, selfName, accentColor, picked, onJumpToQuote)
                                    }
                                }
                                BubbleRichText(
                                    text = headAnn,
                                    color = textColor,
                                    style = bodyStyle,
                                    mentionBg = bubbleAccentSubtle,
                                    cornerRadiusDp = mentionCornerDp
                                )
                            }
                            segments.forEach { seg ->
                                when (seg) {
                                    is BodySegment.Inline -> {
                                        val segAnn = remember(
                                            seg.nodes, seg.spoilerOffset, revealedSpoilers, selfName,
                                            accentColor, textColor, bubbleAccentSubtle, highlightQuery, linkMarkUrlsSet
                                        ) {
                                            buildAnnotatedString {
                                                TextFormat.appendNodes(
                                                    builder = this,
                                                    nodes = seg.nodes,
                                                    spoilerOffset = seg.spoilerOffset,
                                                    selfName = selfName,
                                                    accentColor = accentColor,
                                                    accentSubtle = bubbleAccentSubtle,
                                                    textColor = textColor,
                                                    codeBg = codeBg,
                                                    spoilerBg = spoilerBg,
                                                    spoilerRevealed = false,
                                                    revealedSpoilers = revealedSpoilers,
                                                    onRevealSpoilerIndex = onRevealSpoilerIndex,
                                                    onOpenPlaceMark = openGeoMark,
                                                    highlightQuery = highlightQuery,
                                                    highlightBg = highlightBg,
                                                    inlineLinkMarkUrls = linkMarkUrlsSet,
                                                    annotateSelfMention = true
                                                )
                                            }
                                        }
                                        if (segAnn.isNotEmpty()) {
                                            BubbleRichText(
                                                text = segAnn,
                                                inlineContent = linkMarkInlineContent,
                                                color = textColor,
                                                style = bodyStyle,
                                                mentionBg = bubbleAccentSubtle,
                                                cornerRadiusDp = mentionCornerDp
                                            )
                                        }
                                    }
                                    is BodySegment.CodeBlock -> {
                                        val blockShape = c.shape(8.dp)
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(blockShape)
                                                .background(codeBg)
                                                .border(1.dp, c.border, blockShape)
                                                .horizontalScroll(rememberScrollState())
                                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                        ) {
                                            Text(
                                                text = seg.code,
                                                color = textColor,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.5.sp,
                                                lineHeight = 17.sp
                                            )
                                        }
                                    }
                                    is BodySegment.MathBlock -> {
                                        MathFormulaView(
                                            tex = seg.tex,
                                            display = seg.display,
                                            textColor = textColor,
                                            baseFontSize = bodyStyle.fontSize
                                        )
                                    }
                                }
                            }
                        }
                    } else if (fullAnnotatedText != null) {
                        if (fullAnnotatedText.isNotEmpty()) {
                            BubbleRichText(
                                text = fullAnnotatedText,
                                inlineContent = linkMarkInlineContent,
                                color = textColor,
                                style = bodyStyle,
                                mentionBg = bubbleAccentSubtle,
                                cornerRadiusDp = mentionCornerDp
                            )
                        }
                    } else if (displayBody.isNotEmpty()) {
                        Text(
                            text = displayBody,
                            color = textColor,
                            style = bodyStyle
                        )
                    }
                }

                val textLen = fullAnnotatedText?.length ?: displayBody.length
                val hasNewline = hasBlocks || (fullAnnotatedText?.contains('\n') ?: displayBody.contains('\n'))
                val maxInlineChars = (24f / density.fontScale.coerceAtLeast(1f)).toInt()
                val inlineMeta = place == null && !isAssembling && !hasBlocks && linkUrls.isEmpty() && reactions.isEmpty() &&
                    textLen <= maxInlineChars && !hasNewline && !showBottomStrip && !directTrying && msg.status != MessageStatus.QUEUED

                if (place == null && inlineMeta) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f, fill = false)) {
                            MessageBodyContent()
                        }
                        BubbleMetaRow(
                            timeStr = timeStr,
                            isOut = isOut,
                            status = msg.status,
                            faintColor = faintColor,
                            accentColor = accentColor,
                            dangerColor = dangerColor,
                            echoCount = msg.echoes.size,
                            attempt = msg.attempt,
                            maxAttempts = msg.maxAttempts,
                            nextRetryAt = msg.nextRetryAt,
                            isDirectTrying = directTrying,
                            hideOutStatus = isBad,
                            partsBadgeText = partsBadgeText,
                            partsBadgeBg = partsBadgeBg,
                            partsBadgeColor = partsBadgeColor,
                            modifier = Modifier.padding(bottom = 1.dp)
                        )
                    }
                } else if (place == null && reactions.isNotEmpty()) {
                    BubbleBodyAndFootLayout(
                        body = {
                            Column {
                                MessageBodyContent()
                                if (linkUrls.isNotEmpty()) {
                                    LinkPreviewSection(
                                        urls = linkUrls,
                                        autoLoad = linkPreviewsEnabled,
                                        textColor = textColor,
                                        mutedColor = mutedColor,
                                        accentColor = accentColor,
                                        messageId = msg.id,
                                        previewMode = previewMode,
                                        inlineMarksActive = linkMarkUrlsSet.isNotEmpty(),
                                        onToast = onToast
                                    )
                                }
                            }
                        },
                        reactions = {
                            ReactionChipsRow(
                                reactions = reactions,
                                canReact = canReact,
                                pulseFresh = pulseFreshReaction,
                                onToggleReaction = onToggleReaction,
                                onRetryReaction = onRetryReaction,
                                onPeekChange = onPeekReaction
                            )
                        },
                        meta = {
                            BubbleMetaRow(
                                timeStr = timeStr,
                                isOut = isOut,
                                status = msg.status,
                                faintColor = faintColor,
                                accentColor = accentColor,
                                dangerColor = dangerColor,
                                echoCount = msg.echoes.size,
                                attempt = msg.attempt,
                                maxAttempts = msg.maxAttempts,
                                nextRetryAt = msg.nextRetryAt,
                                isDirectTrying = directTrying,
                                hideOutStatus = isBad,
                                partsBadgeText = partsBadgeText,
                                partsBadgeBg = partsBadgeBg,
                                partsBadgeColor = partsBadgeColor
                            )
                        }
                    )
                } else {
                    MessageBodyContent()
                    if (place == null && linkUrls.isNotEmpty()) {
                        LinkPreviewSection(
                            urls = linkUrls,
                            autoLoad = linkPreviewsEnabled,
                            textColor = textColor,
                            mutedColor = mutedColor,
                            accentColor = accentColor,
                            messageId = msg.id,
                            previewMode = previewMode,
                            inlineMarksActive = linkMarkUrlsSet.isNotEmpty(),
                            onToast = onToast
                        )
                    }
                    if (place != null && reactions.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 5.dp),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Box(modifier = Modifier.weight(1f, fill = false)) {
                                ReactionChipsRow(
                                    reactions = reactions,
                                    canReact = canReact,
                                    pulseFresh = pulseFreshReaction,
                                    onToggleReaction = onToggleReaction,
                                    onRetryReaction = onRetryReaction,
                                    onPeekChange = onPeekReaction
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            BubbleMetaRow(
                                timeStr = timeStr,
                                isOut = isOut,
                                status = msg.status,
                                faintColor = faintColor,
                                accentColor = accentColor,
                                dangerColor = dangerColor,
                                echoCount = msg.echoes.size,
                                attempt = msg.attempt,
                                maxAttempts = msg.maxAttempts,
                                nextRetryAt = msg.nextRetryAt,
                                isDirectTrying = directTrying,
                                hideOutStatus = isBad
                            )
                        }
                    } else {
                        BubbleMetaRow(
                            timeStr = timeStr,
                            isOut = isOut,
                            status = msg.status,
                            faintColor = faintColor,
                            accentColor = accentColor,
                            dangerColor = dangerColor,
                            echoCount = msg.echoes.size,
                            attempt = msg.attempt,
                            maxAttempts = msg.maxAttempts,
                            nextRetryAt = msg.nextRetryAt,
                            isDirectTrying = directTrying,
                            hideOutStatus = isBad,
                            partsBadgeText = partsBadgeText,
                            partsBadgeBg = partsBadgeBg,
                            partsBadgeColor = partsBadgeColor,
                            modifier = Modifier
                                .align(Alignment.End)
                                .padding(top = 4.dp)
                        )
                    }
                }
            }

            // Bottom strip for UNHEARD (dual retry), active retry countdown + Stop, gave-up UNCONFIRMED, or FAILED
            if (showBottomStrip) {
                UnrelayedBubbleStrip(
                    msg = msg,
                    isDirect = isDirect,
                    dangerColor = dangerColor,
                    mutedColor = mutedColor,
                    onRetryOnce = onRetryOnce,
                    onKeepTrying = onKeepTrying,
                    onCancelRetry = onCancelRetry
                )
            }
        }
    }
}

private fun androidx.compose.ui.text.AnnotatedString.Builder.appendReplyHead(
    replyHead: ParsedReply,
    selfName: String?,
    accentColor: Color,
    picked: Boolean,
    onJumpToQuote: (String?, String?) -> Unit
) {
    val headStart = length
    if (!replyHead.mention.isNullOrBlank()) {
        val isSelf = !selfName.isNullOrBlank() && replyHead.mention.equals(selfName, ignoreCase = true)
        val mStart = length
        pushStyle(
            SpanStyle(
                color = accentColor,
                fontWeight = FontWeight.Medium
            )
        )
        append("@${replyHead.mention}")
        pop()
        if (isSelf && !picked) {
            addStringAnnotation(TextFormat.SELF_MENTION_TAG, "", mStart, length)
        }
    }
    if (replyHead.quote != null) {
        if (!replyHead.mention.isNullOrBlank()) append(replyHead.gap.ifEmpty { " " })
        pushStyle(SpanStyle(color = accentColor, fontWeight = FontWeight.Normal))
        append(">${TextFormat.plainText(replyHead.quote)}")
        pop()
    }
    val headEnd = length
    addLink(
        clickable = LinkAnnotation.Clickable(
            tag = "reply_head",
            linkInteractionListener = { onJumpToQuote(replyHead.mention, replyHead.quote) }
        ),
        start = headStart,
        end = headEnd
    )
}

/**
 * Renders rich message text and draws soft rounded pills behind [TextFormat.SELF_MENTION_TAG] spans
 * (matching `.mention.me` in `links.css`: `border-radius: 4px`, translucent `--accent-subtle`).
 */
@Composable
private fun BubbleRichText(
    text: AnnotatedString,
    color: Color,
    style: TextStyle,
    mentionBg: Color,
    cornerRadiusDp: Dp,
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
    modifier: Modifier = Modifier
) {
    val mentionRanges = remember(text) {
        text.getStringAnnotations(TextFormat.SELF_MENTION_TAG, 0, text.length)
    }
    if (mentionRanges.isEmpty() || mentionBg == Color.Unspecified) {
        Text(
            text = text,
            inlineContent = inlineContent,
            color = color,
            style = style,
            modifier = modifier
        )
        return
    }
    var layoutResult by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = text,
        inlineContent = inlineContent,
        color = color,
        style = style,
        onTextLayout = { layoutResult = it },
        modifier = modifier.drawBehind {
            val lr = layoutResult ?: return@drawBehind
            val radPx = cornerRadiusDp.toPx()
            val padX = 2.5.dp.toPx()
            val padY = 0.5.dp.toPx()
            for (range in mentionRanges) {
                if (range.start >= range.end || range.end > text.length) continue
                val startLine = lr.getLineForOffset(range.start)
                val endLine = lr.getLineForOffset((range.end - 1).coerceAtLeast(range.start))
                for (line in startLine..endLine) {
                    val lineStart = if (line == startLine) range.start else lr.getLineStart(line)
                    val lineEnd = if (line == endLine) range.end else lr.getLineEnd(line, visibleEnd = true)
                    if (lineStart >= lineEnd) continue
                    val left = lr.getHorizontalPosition(lineStart, usePrimaryDirection = true)
                    val right = if (line < endLine || (line + 1 < lr.lineCount && lr.getLineStart(line + 1) == lineEnd)) {
                        lr.getLineRight(line)
                    } else {
                        lr.getHorizontalPosition(lineEnd, usePrimaryDirection = true)
                    }
                    val minX = minOf(left, right) - padX
                    val maxX = maxOf(left, right) + padX
                    val top = lr.getLineTop(line) + padY
                    val bottom = lr.getLineBottom(line) - padY
                    if (maxX > minX && bottom > top) {
                        drawRoundRect(
                            color = mentionBg,
                            topLeft = Offset(minX, top),
                            size = Size(maxX - minX, bottom - top),
                            cornerRadius = CornerRadius(radPx, radPx)
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun BubbleBodyAndFootLayout(
    body: @Composable () -> Unit,
    reactions: @Composable () -> Unit,
    meta: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    Layout(
        content = {
            Box { body() }
            Box { reactions() }
            Box { meta() }
        },
        modifier = modifier
    ) { measurables, constraints ->
        val maxW = constraints.maxWidth
        val gapPx = 10.dp.roundToPx()
        val topGapPx = 5.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val bodyPlaceable = measurables[0].measure(loose)
        val metaPlaceable = measurables[2].measure(loose)
        val availReactsW = (maxW - metaPlaceable.width - gapPx).coerceAtLeast(0)
        val reactsPlaceable = measurables[1].measure(
            constraints.copy(minWidth = 0, maxWidth = availReactsW, minHeight = 0)
        )
        val footMinW = reactsPlaceable.width + gapPx + metaPlaceable.width
        val width = maxOf(bodyPlaceable.width, footMinW).coerceIn(constraints.minWidth, maxW)
        val footH = maxOf(reactsPlaceable.height, metaPlaceable.height)
        val footY = if (bodyPlaceable.height > 0) bodyPlaceable.height + topGapPx else 0
        val height = (footY + footH).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            bodyPlaceable.placeRelative(0, 0)
            reactsPlaceable.placeRelative(0, footY + (footH - reactsPlaceable.height))
            metaPlaceable.placeRelative(
                (width - metaPlaceable.width).coerceAtLeast(0),
                footY + (footH - metaPlaceable.height)
            )
        }
    }
}

internal enum class HardwareEnterAction {
    IGNORE,
    SEND,
    INSERT_NEWLINE
}

/**
 * Classifies Enter key events on the Android chat composer so a connected hardware/Bluetooth
 * keyboard sends on plain Enter (while Shift+Enter and Ctrl/Alt/Meta+Enter insert a newline),
 * without changing the on-screen virtual keyboard's newline behavior (#148).
 */
internal fun classifyHardwareEnter(
    keyCode: Int,
    action: Int,
    deviceId: Int,
    isShiftPressed: Boolean,
    isCtrlPressed: Boolean,
    isAltPressed: Boolean,
    isMetaPressed: Boolean
): HardwareEnterAction {
    if (action != AndroidKeyEvent.ACTION_DOWN) return HardwareEnterAction.IGNORE
    if (keyCode != AndroidKeyEvent.KEYCODE_ENTER && keyCode != AndroidKeyEvent.KEYCODE_NUMPAD_ENTER) {
        return HardwareEnterAction.IGNORE
    }
    if (deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD) return HardwareEnterAction.IGNORE
    if (isShiftPressed) return HardwareEnterAction.IGNORE
    if (isCtrlPressed || isAltPressed || isMetaPressed) return HardwareEnterAction.INSERT_NEWLINE
    return HardwareEnterAction.SEND
}

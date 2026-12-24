package dev.cm4ker.meshnet.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.location.CommunityCell
import dev.cm4ker.meshnet.app.location.CommunityCoverage
import dev.cm4ker.meshnet.app.location.CommunityCoverageStore
import dev.cm4ker.meshnet.app.location.CourseAnchor
import dev.cm4ker.meshnet.app.location.CoverageTone
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.location.PhoneFix
import dev.cm4ker.meshnet.app.location.PhoneLocationStore
import dev.cm4ker.meshnet.app.location.PlaceFormat
import dev.cm4ker.meshnet.app.location.SurveyHexGrid
import dev.cm4ker.meshnet.app.location.SurveyPhase
import dev.cm4ker.meshnet.app.location.SurveyRecord
import dev.cm4ker.meshnet.app.location.SurveyStore
import dev.cm4ker.meshnet.app.location.SurveyToolState
import dev.cm4ker.meshnet.app.location.SurveyView
import dev.cm4ker.meshnet.app.location.geoCourseStep
import dev.cm4ker.meshnet.app.location.geoDistanceMeters
import dev.cm4ker.meshnet.app.location.geoScaleBar
import dev.cm4ker.meshnet.app.location.lastAskIndex
import dev.cm4ker.meshnet.app.location.locateErrorMessageRu
import dev.cm4ker.meshnet.app.location.toLinkRadio
import dev.cm4ker.meshnet.app.location.toneFor
import dev.cm4ker.meshnet.app.location.unitMercatorX
import dev.cm4ker.meshnet.app.location.unitMercatorY
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.DomainHelpers
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.routing.EMPTY_OVERLAY
import dev.cm4ker.meshnet.app.routing.HandleKind
import dev.cm4ker.meshnet.app.routing.LineMark
import dev.cm4ker.meshnet.app.routing.LineTone
import dev.cm4ker.meshnet.app.routing.MapHandle
import dev.cm4ker.meshnet.app.routing.MapOverlay
import dev.cm4ker.meshnet.app.routing.MeasuredLeg
import dev.cm4ker.meshnet.app.routing.MeshRoutingTool
import dev.cm4ker.meshnet.app.routing.OverlayLine
import dev.cm4ker.meshnet.app.routing.RoutingEngine
import dev.cm4ker.meshnet.app.routing.contactRoute
import dev.cm4ker.meshnet.app.routing.coverageOverlay
import dev.cm4ker.meshnet.app.routing.formatRoundDistanceRu
import dev.cm4ker.meshnet.app.routing.hearsOverlay
import dev.cm4ker.meshnet.app.routing.passesNeighbourFilter
import dev.cm4ker.meshnet.app.routing.relayOf
import dev.cm4ker.meshnet.app.routing.routeWordsRu
import dev.cm4ker.meshnet.app.routing.surveyOverlay
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.KeepReason
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.TidyRuleManager
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.CoverageCellPanel
import dev.cm4ker.meshnet.app.ui.components.LocalTopBannerPresent
import dev.cm4ker.meshnet.app.ui.components.LosEnd
import dev.cm4ker.meshnet.app.ui.components.MapCameraState
import dev.cm4ker.meshnet.app.ui.components.NeighboursSheetPanel
import dev.cm4ker.meshnet.app.ui.components.NodeReadingsMath
import dev.cm4ker.meshnet.app.ui.components.OmmeshActionRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshChoiceRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshConfirmDialog
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshSearchField
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectOption
import dev.cm4ker.meshnet.app.ui.components.OmmeshSelectRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitchRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshToastBanner
import dev.cm4ker.meshnet.app.ui.components.OsmTileCache
import dev.cm4ker.meshnet.app.ui.components.RouteSheetPanel
import dev.cm4ker.meshnet.app.ui.components.SpanSheetPanel
import dev.cm4ker.meshnet.app.ui.components.SurveyBadge
import dev.cm4ker.meshnet.app.ui.components.SurveySheetPanel
import dev.cm4ker.meshnet.app.ui.components.WhoHearsPanel
import dev.cm4ker.meshnet.app.ui.components.mapGestures
import dev.cm4ker.meshnet.app.ui.components.rememberBatteryTypesMap
import dev.cm4ker.meshnet.app.ui.components.rememberMapCameraState
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.components.bearingCompassRu
import dev.cm4ker.meshnet.app.ui.components.copyToClipboard
import dev.cm4ker.meshnet.app.ui.components.distanceKm
import dev.cm4ker.meshnet.app.ui.components.formatAgo
import dev.cm4ker.meshnet.app.ui.components.formatDistanceRu
import dev.cm4ker.meshnet.app.ui.components.hasValidPosition
import dev.cm4ker.meshnet.app.ui.components.nodeKindRu
import dev.cm4ker.meshnet.app.ui.components.routeHopsCount
import dev.cm4ker.meshnet.app.ui.components.trailingEmoji
import dev.cm4ker.meshnet.app.R
import dev.cm4ker.meshnet.app.ui.theme.LCD_FONT_SIZE_ADJUST
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import dev.cm4ker.meshnet.app.ui.theme.OmmeshSharedTokens
import dev.cm4ker.meshnet.app.ui.theme.ThemeLook
import dev.cm4ker.meshnet.app.ui.theme.avatarBgColor
import dev.cm4ker.meshnet.app.ui.theme.avatarFgColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

enum class NodeKindFilter(val id: String, val labelKey: String) {
    ALL("all", "mesh.filter.all"),
    FAVOURITES("favourites", "mesh.filter.favourites"),
    YOURS("yours", "mesh.filter.yours"),
    PEOPLE("people", "mesh.filter.people"),
    REPEATERS("repeaters", "mesh.filter.repeaters"),
    SPOOLERS("spoolers", "mesh.filter.spoolers"),
    ROOMS("rooms", "mesh.filter.rooms"),
    SENSORS("sensors", "mesh.filter.sensors");

    val label: String get() = OmmeshI18n.t(labelKey)
}

enum class NodeSortOrder(val id: String, val labelKey: String) {
    RECENT("heard", "mesh.order.heard"),
    NEAR("nearest", "mesh.order.near"),
    RELAYS("relays", "mesh.order.relays"),
    NAME("name", "mesh.order.name");

    val label: String get() = OmmeshI18n.t(labelKey)
}

private val SILENT_DAY_OPTIONS: List<Pair<Int?, String>> = listOf(
    null to "mesh.silent.never",
    7 to "mesh.silent.week",
    30 to "mesh.silent.month",
    90 to "mesh.silent.months3"
)

private fun silentSpanKey(days: Int?): String = when (days) {
    7 -> "mesh.silent.overWeek"
    30 -> "mesh.silent.overMonth"
    90 -> "mesh.silent.overMonths3"
    else -> "mesh.silent.overMonth"
}

private enum class SurveyFollowMode { COURSE, NORTH, ALL, LOOSE }

private enum class FollowPillAnchor { FIT, LOCATE }

private const val SURVEY_FOLLOW_ZOOM = 15.5

/** Bundled mutable UI states for NodesScreen so its BoxWithConstraints lambda stays well under Dalvik's 256-register threshold under R8. */
@androidx.compose.runtime.Stable
private class NodesScreenUiState(
    initialGrouping: Boolean,
    initialFollowPrefCourse: Boolean
) {
    var showSilentTemp by mutableStateOf(false)
    var filterOpen by mutableStateOf(false)
    var cleanUpOpen by mutableStateOf(false)
    var grouping by mutableStateOf(initialGrouping)
    var removingJob by mutableStateOf<Job?>(null)
    var removingDone by mutableIntStateOf(0)
    var removingTotal by mutableIntStateOf(0)
    var removingStopped by mutableStateOf(false)
    var internalProfileKey by mutableStateOf<String?>(null)
    var groupNodes by mutableStateOf<List<ContactRecord>?>(null)
    var pickedCoverageCellId by mutableStateOf<String?>(null)
    var whoHearsOpen by mutableStateOf(false)
    var internalSurveyTool by mutableStateOf<SurveyToolState?>(null)
    var addingHeardKey by mutableStateOf<String?>(null)
    var lastHearsFitId by mutableStateOf<String?>(null)
    var lastFittedSurveyId by mutableStateOf<String?>(null)
    var locating by mutableStateOf(false)
    var spotMenu by mutableStateOf<LatLon?>(null)
    var picking by mutableStateOf(false)
    var pickedKeys by mutableStateOf<Set<String>>(emptySet())
    var confirmBatchDelete by mutableStateOf(false)
    var toastMsg by mutableStateOf<String?>(null)
    var toastDetail by mutableStateOf<String?>(null)
    var toastActionLabel by mutableStateOf<String?>(null)
    var toastAction by mutableStateOf<(() -> Unit)?>(null)
    var overlayLosPair by mutableStateOf<Triple<LosEnd, LosEnd, MeasuredLeg?>?>(null)
    var camInitialized by mutableStateOf(false)
    var showPhoneDot by mutableStateOf(false)
    var followPrefCourse by mutableStateOf(initialFollowPrefCourse)
    var followMode by mutableStateOf(SurveyFollowMode.LOOSE)
    var followZoom by mutableDoubleStateOf(SURVEY_FOLLOW_ZOOM)
    var lastFollowedFix by mutableStateOf<PhoneFix?>(null)
    var lastFollowMode by mutableStateOf<SurveyFollowMode?>(null)
    var lastFollowViewSize by mutableStateOf(0f to 0f)
    var lastPinchZoomAtMs by mutableStateOf(0L)
    var followPillText by mutableStateOf<String?>(null)
    var followPillAnchor by mutableStateOf(FollowPillAnchor.LOCATE)
    var courseAnchor by mutableStateOf<CourseAnchor?>(null)
    var courseDeg by mutableStateOf<Double?>(null)
    var phoneMoving by mutableStateOf(false)
    var pendingLocateSize by mutableStateOf(1080f to 1600f)
    var pendingSurveyStart by mutableStateOf<Boolean?>(null)
    var searchFocused by mutableStateOf(false)

    fun showFollowPill(text: String, anchor: FollowPillAnchor) {
        followPillAnchor = anchor
        followPillText = text
    }

    fun showToast(
        msg: String,
        detail: String? = null,
        actionLabel: String? = null,
        action: (() -> Unit)? = null
    ) {
        toastMsg = msg
        toastDetail = detail
        toastActionLabel = actionLabel
        toastAction = action
    }

    fun showSimpleToast(msg: String) = showToast(msg)

    fun clearToast() {
        toastMsg = null
        toastDetail = null
        toastActionLabel = null
        toastAction = null
    }
}

/** Bundled sheet-body callbacks so NodesScreen's BoxWithConstraints lambda stays compact under R8. */
private class MeshSheetBodyActions(
    val onStepBackRoutingTool: () -> Unit,
    val onCloseAllRoutingToolsAndReturn: () -> Unit,
    val onDismissRoutingTools: () -> Unit,
    val onSendLogin: (String, String) -> Unit,
    val onRelearnReturnPath: (String, String) -> Unit,
    val onSelectProfile: (String?) -> Unit,
    val onSetActiveSurveyTool: (SurveyToolState?) -> Unit,
    val onStepBackSurveyTool: () -> Unit,
    val onEndSurveyNow: () -> Unit,
    val onDeleteSurveyNow: (SurveyRecord) -> Unit,
    val onStartWhoHearsAsk: () -> Unit,
    val onAddHeard: (dev.cm4ker.meshnet.app.model.DiscoverHitRecord) -> Unit,
    val onStartSurvey: () -> Unit,
    val onStopRemove: () -> Unit
)

/** Bundled profile-sheet callbacks so NodesScreen's BoxWithConstraints lambda stays compact under R8. */
private class NodeProfileActions(
    val mutedIds: Set<String>,
    val onToggleMute: (String) -> Unit,
    val onOpenConversation: (String) -> Unit,
    val onOpenNodePage: (String, NodeSubPageKind) -> Unit,
    val onSendLogin: (String, String) -> Unit,
    val onRelearnReturnPath: (String, String) -> Unit,
    val onLogout: (String) -> Unit,
    val onSendTelemetryReq: (String) -> Unit,
    val onSendStatusReq: (String) -> Unit,
    val onRequestOwnerInfo: (String) -> Unit,
    val onRequestNodeMcrs: (String) -> Unit,
    val onResetNodeClock: (String) -> Unit,
    val onForgetNode: (String) -> Unit,
    val onRestartReadingLine: (String, String, (String?) -> Unit) -> Unit,
    val onClearNodeReadings: (String, (String?) -> Unit) -> Unit,
    val onRestoreNodeReadings: (String) -> Unit,
    val onSetContactFavourite: (String, Boolean) -> Unit,
    val onRenameContact: (String, String) -> Unit,
    val onShareContactOverRadio: (String) -> Unit,
    val onSendCli: (String, String) -> Unit,
    val onOpenConsole: (String) -> Unit,
    val onResetContactPath: (String) -> Unit,
    val onRemoveContact: (String) -> Unit,
    val onCaptureToolReturnProfile: (String?) -> Unit
)

/** Draws a crisp 1dp top rim following the top edge & top rounded corners of a bottom sheet. */
private fun Modifier.sheetTopBorder(color: Color, cornerRadiusDp: Dp): Modifier = drawWithContent {
    drawContent()
    val strokeW = 1.dp.toPx()
    val half = strokeW / 2f
    val r = cornerRadiusDp.toPx().coerceAtMost(minOf(size.width / 2f, size.height))
    val path = Path().apply {
        if (r > 0.5f) {
            moveTo(half, r)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(half, half, r * 2f - half, r * 2f - half),
                startAngleDegrees = 180f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false
            )
            lineTo(size.width - r, half)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(size.width - r * 2f + half, half, size.width - half, r * 2f - half),
                startAngleDegrees = 270f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false
            )
        } else {
            moveTo(0f, half)
            lineTo(size.width, half)
        }
    }
    drawPath(path = path, color = color, style = Stroke(width = strokeW))
}

/**
 * Lightweight 10dp top shadow scrim drawn as a single gradient quad above a bottom sheet.
 * Replaces Compose `Modifier.shadow(14.dp)` which triggers expensive multi-pass Gaussian elevation
 * shadows over the live map on mid-range GPUs (e.g. Mali-G71) on every frame.
 */
private fun Modifier.sheetTopScrim(isDark: Boolean): Modifier = drawWithContent {
    val h = 10.dp.toPx()
    val alpha = if (isDark) 0.34f else 0.12f
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color.Transparent, Color.Black.copy(alpha = alpha)),
            startY = -h,
            endY = 0f
        ),
        topLeft = Offset(0f, -h),
        size = androidx.compose.ui.geometry.Size(size.width, h)
    )
    drawContent()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun NodesScreen(
    snapshot: SessionSnapshot,
    controller: OmmeshController? = null,
    routingEngine: RoutingEngine? = null,
    surveyTool: SurveyToolState? = null,
    onSurveyToolChange: ((SurveyToolState?) -> Unit)? = null,
    selectedProfileKey: String? = null,
    onSelectProfile: ((String?) -> Unit)? = null,
    onCaptureToolReturnProfile: (String?) -> Unit = {},
    onStepBackRoutingTool: () -> Unit = { routingEngine?.closeTool() },
    onCloseAllRoutingToolsAndReturn: () -> Unit = { routingEngine?.closeAllTools() },
    onDismissRoutingTools: () -> Unit = { routingEngine?.closeAllTools() },
    focusTarget: Pair<Int, LatLon>? = null,
    mutedIds: Set<String> = emptySet(),
    onToggleMute: (String) -> Unit = {},
    onSendLogin: (String, String) -> Unit = { _, _ -> },
    onRelearnReturnPath: (String, String) -> Unit = { _, _ -> },
    onLogout: (String) -> Unit = {},
    onSendTelemetryReq: (String) -> Unit = {},
    onSendStatusReq: (String) -> Unit = {},
    onRequestOwnerInfo: (String) -> Unit = {},
    onRequestNodeMcrs: (String) -> Unit = {},
    onResetNodeClock: (String) -> Unit = {},
    onForgetNode: (String) -> Unit = {},
    onRestartReadingLine: (String, String, (String?) -> Unit) -> Unit = { _, _, cb -> cb(null) },
    onClearNodeReadings: (String, (String?) -> Unit) -> Unit = { _, cb -> cb(null) },
    onRestoreNodeReadings: (String) -> Unit = {},
    onSetContactFavourite: (String, Boolean) -> Unit = { _, _ -> },
    onRenameContact: (String, String) -> Unit = { _, _ -> },
    onShareContactOverRadio: (String) -> Unit = {},
    onSendNodeDiscover: (Int) -> Unit = {},
    onStopNodeDiscover: () -> Unit = {},
    onAddHeardContact: (String, Int) -> Unit = { _, _ -> },
    onSendCli: (String, String) -> Unit = { _, _ -> },
    onOpenConsole: (String) -> Unit = {},
    onOpenNodePage: (String, NodeSubPageKind) -> Unit = { _, _ -> },
    onOpenConversation: (String) -> Unit,
    onResetContactPath: (String) -> Unit = {},
    onRemoveContact: (String) -> Unit = {},
    onSetPosition: (Double, Double) -> Unit = { _, _ -> },
    onSendAdvert: (Boolean) -> Unit = {}
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val topBannerPresent = LocalTopBannerPresent.current
    val statusBarTopPx = if (topBannerPresent) 0f else WindowInsets.statusBars.getTop(density).toFloat()
    val statusBarTopDp = with(density) { statusBarTopPx.toDp() }
    val mapPrefs = remember(context) { context.getSharedPreferences("ommesh_map_prefs", Context.MODE_PRIVATE) }
    val appSharedPrefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }
    val appPrefs by AppSettingsStore.prefs.collectAsState()
    val latestSnapshot by rememberUpdatedState(snapshot)
    val contactsFull = controller?.contactsFull?.collectAsState()?.value ?: false
    val savedPasswordKeys = remember(snapshot.contacts, appSharedPrefs) {
        TidyRuleManager.readSavedPasswordKeys(appSharedPrefs, snapshot.contacts)
    }

    var query by rememberSaveable { mutableStateOf("") }
    var kindFilter by remember {
        val savedId = mapPrefs.getString("mesh_filter", NodeKindFilter.ALL.id)
        mutableStateOf(NodeKindFilter.entries.firstOrNull { it.id == savedId } ?: NodeKindFilter.ALL)
    }
    var sortOrder by remember {
        val savedId = mapPrefs.getString("mesh_sort", NodeSortOrder.RECENT.id)
        mutableStateOf(NodeSortOrder.entries.firstOrNull { it.id == savedId } ?: NodeSortOrder.RECENT)
    }
    var pinnedFirst by remember {
        mutableStateOf(mapPrefs.getBoolean("mesh_fav_first", false))
    }
    androidx.compose.runtime.DisposableEffect(mapPrefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == "mesh_sort") {
                val id = sp.getString("mesh_sort", NodeSortOrder.RECENT.id)
                sortOrder = NodeSortOrder.entries.firstOrNull { it.id == id } ?: NodeSortOrder.RECENT
            } else if (key == "mesh_fav_first") {
                pinnedFirst = sp.getBoolean("mesh_fav_first", false)
            }
        }
        mapPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { mapPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var silentDays by remember {
        val savedDays = mapPrefs.getInt("mesh_silent_days", 0)
        mutableStateOf(if (savedDays > 0) savedDays else null)
    }
    val ui = rememberSaveable(
        saver = listSaver<NodesScreenUiState, Any?>(
            save = { st ->
                listOf(
                    st.grouping,
                    st.followPrefCourse,
                    st.showSilentTemp,
                    st.pickedCoverageCellId,
                    st.whoHearsOpen,
                    st.camInitialized,
                    st.showPhoneDot,
                    st.followMode.name,
                    st.followZoom,
                    st.courseDeg,
                    st.phoneMoving
                )
            },
            restore = { list ->
                NodesScreenUiState(
                    initialGrouping = (list.getOrNull(0) as? Boolean) ?: true,
                    initialFollowPrefCourse = (list.getOrNull(1) as? Boolean) ?: true
                ).apply {
                    showSilentTemp = (list.getOrNull(2) as? Boolean) ?: false
                    pickedCoverageCellId = list.getOrNull(3) as? String
                    whoHearsOpen = (list.getOrNull(4) as? Boolean) ?: false
                    camInitialized = (list.getOrNull(5) as? Boolean) ?: false
                    showPhoneDot = (list.getOrNull(6) as? Boolean) ?: false
                    (list.getOrNull(7) as? String)?.let { name ->
                        runCatching { SurveyFollowMode.valueOf(name) }.getOrNull()?.let { followMode = it }
                    }
                    (list.getOrNull(8) as? Double)?.let { followZoom = it }
                    courseDeg = list.getOrNull(9) as? Double
                    phoneMoving = (list.getOrNull(10) as? Boolean) ?: false
                }
            }
        )
    ) {
        NodesScreenUiState(
            initialGrouping = mapPrefs.getBoolean("grouping_on", true),
            initialFollowPrefCourse = mapPrefs.getBoolean("survey_follow_course", true)
        )
    }

    fun updateKindFilter(next: NodeKindFilter) {
        kindFilter = next
        mapPrefs.edit().putString("mesh_filter", next.id).apply()
    }
    fun updateSortOrder(next: NodeSortOrder) {
        sortOrder = next
        mapPrefs.edit().putString("mesh_sort", next.id).apply()
    }
    fun updatePinnedFirst(next: Boolean) {
        pinnedFirst = next
        mapPrefs.edit().putBoolean("mesh_fav_first", next).apply()
    }
    fun updateSilentDays(next: Int?) {
        silentDays = next
        ui.showSilentTemp = false
        mapPrefs.edit().putInt("mesh_silent_days", next ?: 0).apply()
    }

    val activeProfileKey = if (onSelectProfile != null) selectedProfileKey else ui.internalProfileKey
    val setActiveProfileKey: (String?) -> Unit = { key ->
        if (onSelectProfile != null) onSelectProfile(key) else ui.internalProfileKey = key
    }
    val activeProfileContact = remember(activeProfileKey, snapshot.contacts) {
        activeProfileKey?.let { key ->
            snapshot.contacts.find { it.publicKey.equals(key, ignoreCase = true) }
        }
    }
    val activeSurveyTool = if (onSurveyToolChange != null) surveyTool else ui.internalSurveyTool
    val setActiveSurveyTool: (SurveyToolState?) -> Unit = { next ->
        if (onSurveyToolChange != null) onSurveyToolChange(next) else ui.internalSurveyTool = next
    }

    val surveyState by SurveyStore.state.collectAsState()
    val runningSurvey = remember(surveyState.run?.id, surveyState.list) {
        surveyState.run?.let { r -> surveyState.list.firstOrNull { it.id == r.id } }
    }
    val isSurveying = surveyState.run != null && runningSurvey != null
    val displayedSurvey = remember(activeSurveyTool, runningSurvey, surveyState.list) {
        when {
            activeSurveyTool?.view == SurveyView.RUN -> runningSurvey
            activeSurveyTool?.id != null -> surveyState.list.firstOrNull { it.id == activeSurveyTool.id } ?: runningSurvey
            else -> runningSurvey
        }
    }
    val surveyOnlyKey = if (activeSurveyTool != null && activeSurveyTool.view != SurveyView.RUN) activeSurveyTool.only else null
    val pickedSurveyPointIdx = if (activeSurveyTool != null && displayedSurvey != null &&
        (activeSurveyTool.id == null || activeSurveyTool.id == displayedSurvey.id)
    ) activeSurveyTool.point else null
    // Match apps/web/src/components/Mesh.tsx#shownPoint: while a survey runs, draw links from its latest point.
    val shownSurveyPointIdx = when {
        pickedSurveyPointIdx != null -> pickedSurveyPointIdx
        isSurveying && displayedSurvey != null &&
            (activeSurveyTool == null || activeSurveyTool.view == SurveyView.RUN) &&
            displayedSurvey.points.isNotEmpty() -> displayedSurvey.points.lastIndex
        else -> null
    }

    val coverageLayer by CommunityCoverageStore.state.collectAsState()
    LaunchedEffect(Unit) {
        CommunityCoverageStore.hydrateIfOn(context)
    }
    LaunchedEffect(coverageLayer.on) {
        if (!coverageLayer.on) ui.pickedCoverageCellId = null
    }
    val pickedCell = remember(ui.pickedCoverageCellId, coverageLayer.data, coverageLayer.on) {
        if (!coverageLayer.on) null else ui.pickedCoverageCellId?.let { CommunityCoverageStore.findCell(coverageLayer.data, it) }
    }
    LaunchedEffect(ui.pickedCoverageCellId, pickedCell) {
        if (ui.pickedCoverageCellId != null && pickedCell == null && coverageLayer.data != null) {
            ui.pickedCoverageCellId = null
        }
    }

    val routingState = routingEngine?.state?.collectAsState()?.value
    val activeRoutingTool = routingState?.activeTool
    val nonRoutingOverlay = remember(
        snapshot.contacts,
        snapshot.selfInfo,
        snapshot.nodeNeighbours,
        snapshot.discoveredNodes,
        activeRoutingTool,
        activeProfileContact?.publicKey,
        ui.whoHearsOpen,
        activeSurveyTool,
        isSurveying,
        displayedSurvey,
        shownSurveyPointIdx,
        pickedCell
    ) {
        when {
            activeRoutingTool != null -> null
            activeSurveyTool != null && shownSurveyPointIdx != null && displayedSurvey != null ->
                surveyOverlay(displayedSurvey, shownSurveyPointIdx, snapshot)
            pickedCell != null ->
                coverageOverlay(pickedCell, snapshot)
            ui.whoHearsOpen ->
                hearsOverlay(snapshot)
            activeSurveyTool == null && shownSurveyPointIdx != null && displayedSurvey != null && activeProfileContact == null ->
                surveyOverlay(displayedSurvey, shownSurveyPointIdx, snapshot)
            routingEngine != null -> null
            else -> EMPTY_OVERLAY
        }
    }
    var rustOverlay by remember { mutableStateOf(EMPTY_OVERLAY) }
    val needsRustOverlay = nonRoutingOverlay == null && routingEngine != null
    LaunchedEffect(
        needsRustOverlay,
        routingEngine,
        snapshot.contacts,
        snapshot.selfInfo,
        snapshot.nodeNeighbours,
        snapshot.discoveredNodes,
        routingState,
        activeProfileContact?.publicKey
    ) {
        if (!needsRustOverlay) return@LaunchedEffect
        val engine = routingEngine ?: return@LaunchedEffect
        val selectedKey = activeProfileContact?.publicKey
        // Compute Rust overlay off the main thread so DB flushes on sessionHandler never stall UI (#232).
        rustOverlay = withContext(Dispatchers.Default) {
            engine.computeOverlay(selectedKey)
        }
    }
    val activeOverlay = nonRoutingOverlay ?: rustOverlay

    val self = snapshot.selfInfo
    val selfHasPos = self != null && hasValidPosition(self.lat, self.lon)
    val baseLat = if (selfHasPos) self!!.lat else 55.00
    val baseLon = if (selfHasPos) self!!.lon else 73.37

    // Draw-phase-only geographic camera (0 recompositions during pan/pinch/fling/flyTo!)
    val camera = rememberMapCameraState(baseLat, baseLon, 10.5)

    val phoneState by PhoneLocationStore.state.collectAsState()

    LaunchedEffect(ui.followPillText, ui.followPillAnchor) {
        if (ui.followPillText != null) {
            delay(1_800L)
            ui.followPillText = null
        }
    }

    LaunchedEffect(isSurveying) {
        if (isSurveying) {
            ui.showPhoneDot = true
            ui.followZoom = SURVEY_FOLLOW_ZOOM
            ui.lastFollowedFix = null
            ui.lastFollowMode = null
            if (ui.followMode == SurveyFollowMode.LOOSE) {
                ui.followMode = if (ui.followPrefCourse) SurveyFollowMode.COURSE else SurveyFollowMode.NORTH
            }
        } else {
            ui.followMode = SurveyFollowMode.LOOSE
            ui.courseAnchor = null
            ui.courseDeg = null
            ui.phoneMoving = false
            ui.lastFollowedFix = null
            ui.lastFollowMode = null
            if (abs(camera.bearing) >= 0.5) {
                camera.resetBearingNorth(scope)
            }
        }
    }

    val listState = rememberLazyListState()
    var listOrderInit by remember { mutableStateOf(false) }
    LaunchedEffect(kindFilter, sortOrder, pinnedFirst, silentDays, query) {
        if (listOrderInit) {
            listState.scrollToItem(0)
        } else {
            listOrderInit = true
        }
    }

    // Smooth GPU-translated 3-detent Pull-Sheet (peek / half / full), preserved across tab switches
    val sheetFracAnim = rememberSaveable(
        saver = listSaver<Animatable<Float, AnimationVector1D>, Float>(
            save = { listOf(it.value) },
            restore = { list -> Animatable(list.getOrElse(0) { 0.46f }) }
        )
    ) { Animatable(0.46f) }
    // Separate Pull-Sheet for Node Profile (`PULL_HALF = 0.56f`, `full = 0.92f` matching PullSheet.tsx)
    val profileSheetFracAnim = remember { Animatable(0f) }
    val profileScrollState = rememberScrollState()

    LaunchedEffect(activeRoutingTool) {
        if (activeRoutingTool != null) {
            ui.pickedCoverageCellId = null
            ui.groupNodes = null
            ui.whoHearsOpen = false
            setActiveSurveyTool(null)
            if (sheetFracAnim.value < 0.44f) {
                sheetFracAnim.animateTo(0.50f, tween(210))
            }
        }
    }
    LaunchedEffect(activeSurveyTool?.view, activeSurveyTool?.point) {
        if (activeSurveyTool != null) {
            ui.pickedCoverageCellId = null
            ui.groupNodes = null
            ui.whoHearsOpen = false
            val target = if (activeSurveyTool.view == SurveyView.RUN && activeSurveyTool.point == null) 0.34f else 0.48f
            if (sheetFracAnim.value < target - 0.04f || activeSurveyTool.view == SurveyView.RUN) {
                sheetFracAnim.animateTo(target, tween(210))
            }
        }
    }

    LaunchedEffect(ui.toastMsg, ui.toastActionLabel) {
        if (ui.toastMsg != null) {
            delay(if (ui.toastActionLabel != null) 8_000L else 2_200L)
            ui.clearToast()
        }
    }

    // After "+ Добавить" on an unknown repeater in WhoHears, open its profile once the contact is stored.
    LaunchedEffect(ui.addingHeardKey, snapshot.contacts) {
        val targetKey = ui.addingHeardKey ?: return@LaunchedEffect
        val added = snapshot.contacts.find { it.publicKey.equals(targetKey, ignoreCase = true) }
        if (added != null) {
            ui.addingHeardKey = null
            ui.whoHearsOpen = false
            setActiveProfileKey(added.publicKey)
        }
    }
    LaunchedEffect(ui.addingHeardKey) {
        if (ui.addingHeardKey != null) {
            delay(5_000L)
            ui.addingHeardKey = null
        }
    }

    val filterChanged = kindFilter != NodeKindFilter.ALL ||
        sortOrder != NodeSortOrder.RECENT ||
        pinnedFirst ||
        silentDays != null

    val yoursKeys = remember(snapshot.contacts, snapshot.logins, snapshot.statusHistory, savedPasswordKeys) {
        buildSet {
            for (c in snapshot.contacts) {
                if (TidyRuleManager.isYours(snapshot, savedPasswordKeys, c)) {
                    add(c.publicKey.lowercase(Locale.ROOT))
                }
            }
        }
    }
    val effectiveSort = if (sortOrder == NodeSortOrder.NEAR && !selfHasPos) NodeSortOrder.RECENT else sortOrder
    val rustFilterId = if (kindFilter == NodeKindFilter.SPOOLERS) NodeKindFilter.REPEATERS.id else kindFilter.id
    val nodeOrderStrict = remember(snapshot.contacts, snapshot.logins, snapshot.nodeMcrs, snapshot.consoles, yoursKeys, query, kindFilter, effectiveSort, pinnedFirst, silentDays, self) {
        val base = DomainHelpers.filterAndSortNodes(
            contacts = snapshot.contacts,
            logins = snapshot.logins,
            filter = rustFilterId,
            sort = effectiveSort.id,
            favouritesFirst = pinnedFirst,
            query = query,
            silentDays = silentDays,
            nowSecs = System.currentTimeMillis() / 1000L,
            selfLat = if (selfHasPos) self!!.lat else null,
            selfLon = if (selfHasPos) self!!.lon else null,
            yoursKeys = yoursKeys
        )
        if (kindFilter == NodeKindFilter.SPOOLERS) {
            base.copy(contacts = base.contacts.filter { dev.cm4ker.meshnet.app.model.SpoolerParsers.isNodeSpooler(snapshot, it) })
        } else base
    }
    val nodeOrderAllSilent = remember(snapshot.contacts, snapshot.logins, snapshot.nodeMcrs, snapshot.consoles, yoursKeys, query, kindFilter, effectiveSort, pinnedFirst, ui.showSilentTemp, self) {
        if (!ui.showSilentTemp || silentDays == null) null else {
            val base = DomainHelpers.filterAndSortNodes(
                contacts = snapshot.contacts,
                logins = snapshot.logins,
                filter = rustFilterId,
                sort = effectiveSort.id,
                favouritesFirst = pinnedFirst,
                query = query,
                silentDays = null,
                nowSecs = System.currentTimeMillis() / 1000L,
                selfLat = if (selfHasPos) self!!.lat else null,
                selfLon = if (selfHasPos) self!!.lon else null,
                yoursKeys = yoursKeys
            )
            if (kindFilter == NodeKindFilter.SPOOLERS) {
                base.copy(contacts = base.contacts.filter { dev.cm4ker.meshnet.app.model.SpoolerParsers.isNodeSpooler(snapshot, it) })
            } else base
        }
    }
    val filteredNodes = if (ui.showSilentTemp && nodeOrderAllSilent != null) nodeOrderAllSilent.contacts else nodeOrderStrict.contacts
    val hiddenSilentCount = nodeOrderStrict.hiddenSilent
    val visiblePickedKeys = remember(ui.pickedKeys, filteredNodes) {
        if (ui.pickedKeys.isEmpty()) emptyList() else {
            val vis = filteredNodes.mapTo(HashSet(filteredNodes.size)) { it.publicKey }
            ui.pickedKeys.filter { it in vis }
        }
    }

    val activeRun = surveyState.run
    val showSurveyBadge = runningSurvey != null && activeRun != null &&
        activeRoutingTool == null && ui.pickedCoverageCellId == null && !ui.whoHearsOpen &&
        (activeSurveyTool == null || activeSurveyTool.view == SurveyView.RUN)
    val badgeExtraTopPx = if (showSurveyBadge) 84f * density.density else 0f
    val mapPadTopPx = statusBarTopPx + 56f * density.density + badgeExtraTopPx
    val mapPadRightPx = 64f * density.density

    fun visibleCenterFor(viewW: Float, viewH: Float, coverFrac: Float): Offset {
        val visibleAboveH = max(140f, (1f - coverFrac.coerceIn(0f, 0.92f)) * viewH)
        val safeTop = (statusBarTopPx + 28f * density.density + badgeExtraTopPx).coerceIn(0f, visibleAboveH * 0.42f)
        val safeRight = (32f * density.density).coerceIn(0f, viewW * 0.25f)
        val cx = (viewW - safeRight) / 2f
        val cy = safeTop + (visibleAboveH - safeTop) / 2f
        return Offset(cx, cy)
    }

    fun settleSheet(
        velocityYPxPerSec: Float = 0f,
        peekFrac: Float = 0.12f,
        halfFrac: Float = 0.46f,
        fullFrac: Float = 0.94f
    ) {
        val cur = sheetFracAnim.value
        val detents = listOf(peekFrac, halfFrac, fullFrac)
        val target = when {
            velocityYPxPerSec < -550f -> detents.firstOrNull { it > cur + 0.03f } ?: fullFrac
            velocityYPxPerSec > 550f -> detents.lastOrNull { it < cur - 0.03f } ?: peekFrac
            else -> detents.minBy { abs(it - cur) }
        }
        scope.launch { sheetFracAnim.animateTo(target, tween(210)) }
    }

    fun dismissProfileSheet() {
        scope.launch {
            try {
                profileSheetFracAnim.animateTo(0f, tween(200, easing = FastOutSlowInEasing))
            } finally {
                // Always clear the active profile even if the close animation is cancelled (#232).
                setActiveProfileKey(null)
            }
        }
    }

    fun settleProfileSheet(
        velocityYPxPerSec: Float = 0f,
        half: Float = 0.56f,
        full: Float = 0.94f
    ) {
        val cur = profileSheetFracAnim.value
        val target = when {
            velocityYPxPerSec < -550f -> if (cur < half - 0.02f) half else full
            velocityYPxPerSec > 550f -> if (cur > half + 0.02f) half else 0f
            cur < half - 0.14f -> 0f
            abs(cur - half) <= abs(cur - full) -> half
            else -> full
        }
        if (target <= 0.01f) {
            dismissProfileSheet()
        } else {
            scope.launch { profileSheetFracAnim.animateTo(target, tween(210, easing = FastOutSlowInEasing)) }
        }
    }

    fun locatePhone(viewW: Float, viewH: Float, coverFrac: Float = if (activeProfileContact != null) profileSheetFracAnim.value else sheetFracAnim.value) {
        if (ui.locating) return
        ui.locating = true
        scope.launch {
            val res = PhoneLocationStore.locateOnce(context)
            ui.locating = false
            res.onSuccess { fix ->
                ui.showPhoneDot = true
                val center = visibleCenterFor(viewW, viewH, coverFrac)
                camera.easeTo(fix.lat, fix.lon, max(14.0, camera.zoom), viewW, viewH, density.density, scope, center.x, center.y)
            }.onFailure {
                ui.toastMsg = locateErrorMessageRu(PhoneLocationStore.state.value.problem)
                if (selfHasPos) {
                    val center = visibleCenterFor(viewW, viewH, coverFrac)
                    camera.easeTo(self!!.lat, self.lon, max(13.0, camera.zoom), viewW, viewH, density.density, scope, center.x, center.y)
                }
            }
        }
    }

    fun stopSequentialRemove() {
        ui.removingStopped = true
        ui.removingJob?.cancel()
        ui.removingJob = null
    }

    fun runSequentialRemove(keys: List<String>) {
        if (keys.isEmpty() || ui.removingJob != null) return
        ui.removingStopped = false
        ui.removingDone = 0
        ui.removingTotal = keys.size
        val removedKeys = ArrayList<String>(keys.size)
        ui.removingJob = scope.launch {
            try {
                for (pk in keys) {
                    if (ui.removingStopped || latestSnapshot.status != SessionStatus.READY) break
                    onRemoveContact(pk)
                    removedKeys.add(pk)
                    ui.removingDone += 1
                    // Wait briefly for the radio to confirm contact removal before sending the next one
                    val deadline = System.currentTimeMillis() + 1_200L
                    while (System.currentTimeMillis() < deadline) {
                        if (latestSnapshot.contacts.none { it.publicKey.equals(pk, ignoreCase = true) }) break
                        delay(80)
                    }
                    delay(120)
                }
            } finally {
                val count = removedKeys.size
                ui.removingJob = null
                ui.removingTotal = 0
                ui.removingDone = 0
                if (count > 0) {
                    val canRestore = controller != null
                    ui.showToast(
                        msg = OmmeshI18n.t("contacts.cleanUp.removed", count = count, lang = lang),
                        actionLabel = if (canRestore) OmmeshI18n.t("common.undo", lang = lang) else null,
                        action = if (canRestore) {
                            {
                                ui.clearToast()
                                scope.launch {
                                    var restored = 0
                                    for (rk in removedKeys) {
                                        if (latestSnapshot.status != SessionStatus.READY) break
                                        controller?.restoreContact(rk)
                                        restored += 1
                                        delay(220)
                                    }
                                    if (restored > 0) {
                                        ui.showSimpleToast(OmmeshI18n.t("contacts.cleanUp.putBack", count = restored, lang = lang))
                                    }
                                }
                            }
                        } else null
                    )
                }
            }
        }
    }

    fun launchSurveyNow(fromHold: Boolean) {
        val ctrl = controller
        if (ctrl == null || snapshot.status != SessionStatus.READY) {
            ui.showSimpleToast(OmmeshI18n.t("tools.survey.needRadio", lang = lang))
            return
        }
        val id = SurveyStore.startSurvey(context, ctrl) { msg, detail ->
            ui.showToast(msg, detail)
        } ?: return
        if (fromHold) {
            SurveyStore.markHoldUsed(context)
        }
        onDismissRoutingTools()
        ui.pickedCoverageCellId = null
        ui.groupNodes = null
        ui.whoHearsOpen = false
        setActiveSurveyTool(SurveyToolState(view = SurveyView.RUN, id = id))
        if (fromHold) {
            ui.showToast(
                msg = OmmeshI18n.t("tools.survey.started", lang = lang),
                detail = OmmeshI18n.t("tools.survey.startedDetail", lang = lang),
                actionLabel = OmmeshI18n.t("common.cancel", lang = lang),
                action = {
                    val stopped = SurveyStore.stopSurvey(context, ctrl)
                    if (stopped != null) SurveyStore.deleteSurvey(context, stopped.id)
                    setActiveSurveyTool(null)
                    ui.clearToast()
                }
            )
        }
    }

    fun endSurveyNow() {
        val prevPhase = surveyState.run?.phase
        val saved = SurveyStore.stopSurvey(context, controller)
        if (saved != null) {
            setActiveSurveyTool(SurveyToolState(view = SurveyView.SUMMARY, id = saved.id))
        } else {
            setActiveSurveyTool(null)
            val reason = when (prevPhase) {
                SurveyPhase.GPS -> OmmeshI18n.t("tools.survey.emptyGps", lang = lang)
                SurveyPhase.OFFLINE -> OmmeshI18n.t("tools.survey.emptyOffline", lang = lang)
                else -> null
            }
            ui.showToast(OmmeshI18n.t("tools.survey.empty", lang = lang), reason)
        }
    }

    fun deleteSurveyNow(rec: SurveyRecord) {
        val gone = SurveyStore.deleteSurvey(context, rec.id) ?: return
        setActiveSurveyTool(null)
        ui.showToast(
            msg = OmmeshI18n.t("tools.survey.deleted", lang = lang),
            actionLabel = OmmeshI18n.t("common.undo", lang = lang),
            action = {
                SurveyStore.restoreSurvey(context, gone)
                ui.clearToast()
            }
        )
    }

    fun stepBackSurveyTool() {
        val tool = activeSurveyTool ?: return
        when {
            tool.point != null -> setActiveSurveyTool(tool.copy(point = null))
            tool.view == SurveyView.EXPORT -> setActiveSurveyTool(tool.copy(view = SurveyView.SUMMARY, point = null))
            tool.view == SurveyView.SUMMARY -> {
                if (surveyState.list.isNotEmpty()) {
                    setActiveSurveyTool(SurveyToolState(view = SurveyView.LIST))
                } else {
                    setActiveSurveyTool(null)
                }
            }
            tool.view == SurveyView.LIST -> {
                setActiveSurveyTool(null)
                ui.whoHearsOpen = true
            }
            tool.view == SurveyView.RUN -> {
                // Collapse the card; the survey keeps running under SurveyStrip.
                setActiveSurveyTool(null)
            }
        }
    }

    val locPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val surveyFromHold = ui.pendingSurveyStart
        ui.pendingSurveyStart = null
        if (granted.values.any { it }) {
            if (surveyFromHold != null) {
                launchSurveyNow(surveyFromHold)
            } else {
                locatePhone(ui.pendingLocateSize.first.coerceAtLeast(400f), ui.pendingLocateSize.second.coerceAtLeast(800f))
            }
        } else {
            ui.showToast(
                msg = OmmeshI18n.t("radio.locate.denied", lang = lang),
                actionLabel = OmmeshI18n.t("node.page.settings", lang = lang),
                action = {
                    runCatching {
                        val intent = android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package", context.packageName, null)
                        )
                        context.startActivity(intent)
                    }
                }
            )
        }
    }

    fun requestAndStartSurvey(fromHold: Boolean) {
        if (snapshot.status != SessionStatus.READY) {
            ui.showSimpleToast(OmmeshI18n.t("tools.survey.needRadio", lang = lang))
            return
        }
        if (PhoneLocationStore.hasPermission(context)) {
            launchSurveyNow(fromHold)
        } else {
            ui.pendingSurveyStart = fromHold
            locPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    fun fitAllNodes(viewW: Float, viewH: Float, coverFrac: Float = if (activeProfileContact != null) profileSheetFracAnim.value else sheetFracAnim.value) {
        val pts = buildList {
            if (selfHasPos) add(LatLon(self!!.lat, self.lon))
            filteredNodes.filter { hasValidPosition(it.lat, it.lon) }.forEach { add(LatLon(it.lat, it.lon)) }
        }
        camera.fitPoints(
            pts = pts,
            fallbackLat = baseLat,
            fallbackLon = baseLon,
            viewW = viewW,
            viewH = viewH,
            density = density.density,
            coverBottomFrac = coverFrac,
            scope = scope,
            padTopPx = mapPadTopPx,
            padRightPx = mapPadRightPx
        )
    }

    fun startWhoHearsAsk() {
        if (snapshot.whoHears.listening || snapshot.status != SessionStatus.READY) return
        if (snapshot.whoHears.asksLeft().first <= 0) return
        // Repeaters only (`1 << ADV_TYPE_REPEATER = 0x04`), zero-hop control packet — never sends an advert.
        onSendNodeDiscover(0x04)
    }

    // Isolate threshold read via derivedStateOf so dragging/flinging sheetFracAnim NEVER recomposes NodesScreen!
    val sheetExpandedForBack by remember {
        androidx.compose.runtime.derivedStateOf { sheetFracAnim.value > 0.75f }
    }
    // Back button steps: close active routing tool -> dismiss profile sheet -> exit picking -> close map tool/group -> fold full sheet to half
    BackHandler(enabled = activeRoutingTool != null || activeProfileContact != null || ui.picking || ui.groupNodes != null || ui.pickedCoverageCellId != null || activeSurveyTool != null || ui.whoHearsOpen || sheetExpandedForBack) {
        when {
            activeRoutingTool != null -> {
                if (activeRoutingTool is MeshRoutingTool.Route && activeRoutingTool.draft != null) {
                    routingEngine?.cancelRouteEdit()
                } else {
                    onStepBackRoutingTool()
                }
            }
            activeProfileContact != null -> dismissProfileSheet()
            ui.picking -> {
                ui.picking = false
                ui.pickedKeys = emptySet()
            }
            ui.pickedCoverageCellId != null -> ui.pickedCoverageCellId = null
            activeSurveyTool != null -> stepBackSurveyTool()
            ui.whoHearsOpen -> ui.whoHearsOpen = false
            ui.groupNodes != null -> ui.groupNodes = null
            else -> {
                if (ui.searchFocused) focusManager.clearFocus()
                scope.launch { sheetFracAnim.animateTo(0.46f, tween(210)) }
            }
        }
    }

    val sheetActions = MeshSheetBodyActions(
        onStepBackRoutingTool = onStepBackRoutingTool,
        onCloseAllRoutingToolsAndReturn = onCloseAllRoutingToolsAndReturn,
        onDismissRoutingTools = onDismissRoutingTools,
        onSendLogin = onSendLogin,
        onRelearnReturnPath = onRelearnReturnPath,
        onSelectProfile = setActiveProfileKey,
        onSetActiveSurveyTool = setActiveSurveyTool,
        onStepBackSurveyTool = ::stepBackSurveyTool,
        onEndSurveyNow = ::endSurveyNow,
        onDeleteSurveyNow = ::deleteSurveyNow,
        onStartWhoHearsAsk = ::startWhoHearsAsk,
        onAddHeard = { reply ->
            if (reply.keyHex.length == 64 && ui.addingHeardKey == null) {
                ui.addingHeardKey = reply.keyHex
                onAddHeardContact(reply.keyHex, reply.nodeType.coerceAtLeast(1))
            }
        },
        onStartSurvey = { requestAndStartSurvey(fromHold = false) },
        onStopRemove = ::stopSequentialRemove
    )

    val profileActions = NodeProfileActions(
        mutedIds = mutedIds,
        onToggleMute = onToggleMute,
        onOpenConversation = onOpenConversation,
        onOpenNodePage = onOpenNodePage,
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
        onSendCli = onSendCli,
        onOpenConsole = onOpenConsole,
        onResetContactPath = onResetContactPath,
        onRemoveContact = onRemoveContact,
        onCaptureToolReturnProfile = onCaptureToolReturnProfile
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(if (c.isDark) Color(0xFF14181C) else Color(0xFFE7ECEF))
    ) {
        val totalHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val totalWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        // Side-by-side split screen in landscape (matches apps/web/src/styles/sideways.css: map left, 340dp panel right).
        val isSplitLandscape = maxWidth >= 560.dp && maxWidth > maxHeight
        val sidePanelWidthDp = minOf(340.dp, maxWidth * 0.44f)
        val sidePanelTotalPx = if (isSplitLandscape) with(density) { (sidePanelWidthDp + 1.dp).toPx() } else 0f
        val mapViewWidthPx = (totalWidthPx - sidePanelTotalPx).coerceAtLeast(1f)
        val mapViewHeightPx = totalHeightPx
        val showDefaultListChrome = !ui.picking && activeRoutingTool == null && ui.groupNodes == null &&
            ui.pickedCoverageCellId == null && !ui.whoHearsOpen && activeSurveyTool == null
        val listHiddenForProfile = activeProfileContact != null && activeRoutingTool == null
        // Clamp full sheet cleanly right below the status-bar inset (matching Mesh.tsx:1097)
        val fullSheetHPx = (totalHeightPx - statusBarTopPx - 8f * density.density).coerceAtLeast(totalHeightPx * 0.65f)
        val fullSheetH = with(density) { fullSheetHPx.toDp() }
        val fullFrac = (fullSheetHPx / totalHeightPx).coerceIn(0.65f, 0.98f)
        val halfFrac = 0.46f.coerceAtMost(fullFrac - 0.12f)
        val profileHalfFrac = 0.56f.coerceAtMost(fullFrac - 0.12f)
        val peekHeightDp = if (showDefaultListChrome && filterChanged) 108.dp else 72.dp
        val peekFrac = (with(density) { peekHeightDp.toPx() } / totalHeightPx).coerceIn(0.08f, halfFrac - 0.08f)
        val currentMapCoverFrac: () -> Float = remember(isSplitLandscape, listHiddenForProfile) {
            {
                if (isSplitLandscape) 0f
                else if (listHiddenForProfile) profileSheetFracAnim.value
                else sheetFracAnim.value
            }
        }
        val currentSheetCoverFrac: () -> Float = remember(isSplitLandscape) {
            { if (isSplitLandscape) 0f else sheetFracAnim.value }
        }

        // Center initial view on radio in the visible safe area above the half-open list sheet (once measured)
        LaunchedEffect(mapViewWidthPx, mapViewHeightPx) {
            if (!ui.camInitialized && mapViewHeightPx > 100f) {
                ui.camInitialized = true
                val center = visibleCenterFor(mapViewWidthPx, mapViewHeightPx, currentSheetCoverFrac())
                camera.snapPointTo(baseLat, baseLon, camera.zoom, mapViewWidthPx, mapViewHeightPx, density.density, center.x, center.y)
            }
        }

        // Fly camera when opened from a chat place message ("На карте сети")
        LaunchedEffect(focusTarget?.first, mapViewWidthPx, mapViewHeightPx) {
            val pt = focusTarget?.second ?: return@LaunchedEffect
            if (mapViewHeightPx > 100f && hasValidPosition(pt.lat, pt.lon)) {
                ui.camInitialized = true
                val center = visibleCenterFor(mapViewWidthPx, mapViewHeightPx, currentSheetCoverFrac())
                camera.easeTo(pt.lat, pt.lon, max(camera.zoom, 14.5), mapViewWidthPx, mapViewHeightPx, density.density, scope, center.x, center.y)
            }
        }

        // "Who hears me" asked: go to this radio, then fit every answering repeater once listening finishes (Mesh.tsx:900-914).
        val hearsAt = snapshot.whoHears.atMs
        val hearsListening = snapshot.whoHears.listening
        LaunchedEffect(ui.whoHearsOpen, hearsAt, hearsListening, isSurveying, mapViewWidthPx, mapViewHeightPx) {
            if (!ui.whoHearsOpen || isSurveying || hearsAt == null || mapViewHeightPx <= 100f) return@LaunchedEffect
            val fitId = "hears:$hearsAt:${if (hearsListening) "asked" else "answered"}"
            if (fitId == ui.lastHearsFitId) return@LaunchedEffect
            ui.lastHearsFitId = fitId
            val pts = buildList {
                if (selfHasPos) add(LatLon(self!!.lat, self.lon))
                if (!hearsListening) {
                    val byKey = snapshot.contacts.associateBy { it.lowerKey }
                    for (r in snapshot.discoveredNodes) {
                        val ct = byKey[r.keyHex.lowercase(Locale.US)]
                        if (ct != null && hasValidPosition(ct.lat, ct.lon)) {
                            add(LatLon(ct.lat, ct.lon))
                        }
                    }
                }
            }
            val cover = currentSheetCoverFrac()
            if (pts.size == 1) {
                val center = visibleCenterFor(mapViewWidthPx, mapViewHeightPx, cover)
                camera.easeTo(pts[0].lat, pts[0].lon, max(camera.zoom, 12.0), mapViewWidthPx, mapViewHeightPx, density.density, scope, center.x, center.y)
            } else if (pts.size >= 2) {
                camera.fitPoints(
                    pts = pts,
                    fallbackLat = baseLat,
                    fallbackLon = baseLon,
                    viewW = mapViewWidthPx,
                    viewH = mapViewHeightPx,
                    density = density.density,
                    coverBottomFrac = cover,
                    scope = scope,
                    padTopPx = mapPadTopPx,
                    padRightPx = mapPadRightPx
                )
            }
        }

        // Live survey follow camera (COURSE / NORTH / ALL) matching MapView.tsx:
        // Only updates course on genuinely new fixes, glides linearly between fixes, and keeps answering repeaters in ALL mode.
        val latestFix = phoneState.fix
        LaunchedEffect(isSurveying, ui.followMode, latestFix?.atMs, runningSurvey?.points?.size, mapViewWidthPx, mapViewHeightPx) {
            if (!isSurveying || mapViewHeightPx <= 100f) return@LaunchedEffect
            val prevFix = ui.lastFollowedFix
            val fresh = latestFix != null && latestFix != prevFix
            if (fresh) {
                ui.lastFollowedFix = latestFix
                val step = geoCourseStep(ui.courseAnchor, latestFix!!, ui.courseDeg)
                ui.courseAnchor = step.from
                ui.courseDeg = step.course
                ui.phoneMoving = step.moving
            }
            val modeChanged = ui.lastFollowMode != ui.followMode
            ui.lastFollowMode = ui.followMode
            val sizeChanged = abs(ui.lastFollowViewSize.first - mapViewWidthPx) > 4f ||
                abs(ui.lastFollowViewSize.second - mapViewHeightPx) > 4f
            ui.lastFollowViewSize = mapViewWidthPx to mapViewHeightPx

            val coverForSurvey = currentMapCoverFrac()
            val visibleH = max(140f, (1f - coverForSurvey) * mapViewHeightPx)
            val safeTop = (statusBarTopPx + 28f * density.density + badgeExtraTopPx).coerceIn(0f, visibleH * 0.42f)
            when (ui.followMode) {
                SurveyFollowMode.COURSE, SurveyFollowMode.NORTH -> {
                    val fix = latestFix ?: return@LaunchedEffect
                    if (!modeChanged && !sizeChanged) {
                        if (!fresh) return@LaunchedEffect
                        if (System.currentTimeMillis() - ui.lastPinchZoomAtMs < 1_000L) return@LaunchedEffect
                        // Suppress sub-3m stationary GPS drift so the map stays rock-steady at traffic lights.
                        if (!ui.phoneMoving && prevFix != null &&
                            geoDistanceMeters(prevFix.lat, prevFix.lon, fix.lat, fix.lon) < 3.0
                        ) {
                            return@LaunchedEffect
                        }
                    }
                    val wantBearing = if (ui.followMode == SurveyFollowMode.COURSE && ui.courseDeg != null) ui.courseDeg!! else 0.0
                    val targetY = safeTop + (visibleH - safeTop) * (if (ui.followMode == SurveyFollowMode.COURSE) 0.62f else 0.50f)
                    val immediate = modeChanged || sizeChanged || prevFix == null
                    val durationMs = if (immediate) 280 else (fix.atMs - prevFix!!.atMs).coerceIn(300L, 2_500L).toInt()
                    val easing = if (immediate) FastOutSlowInEasing else LinearEasing
                    camera.easeTo(
                        targetLat = fix.lat,
                        targetLon = fix.lon,
                        targetZoom = ui.followZoom,
                        viewW = mapViewWidthPx,
                        viewH = mapViewHeightPx,
                        density = density.density,
                        scope = scope,
                        targetScreenX = mapViewWidthPx / 2f,
                        targetScreenY = targetY,
                        durationMs = durationMs,
                        targetBearing = wantBearing,
                        easing = easing
                    )
                }
                SurveyFollowMode.ALL -> {
                    val contactsByKey = snapshot.contacts.associateBy { it.publicKey.lowercase(Locale.US) }
                    val pts = buildList {
                        runningSurvey?.points?.forEach { add(LatLon(it.lat, it.lon)) }
                        runningSurvey?.nodes?.forEach { (k, node) ->
                            val ct = contactsByKey[k.lowercase(Locale.US)]
                            if (ct != null && hasValidPosition(ct.lat, ct.lon)) {
                                add(LatLon(ct.lat, ct.lon))
                            } else if (node.lat != null && node.lon != null && hasValidPosition(node.lat, node.lon)) {
                                add(LatLon(node.lat, node.lon))
                            }
                        }
                        latestFix?.let { add(LatLon(it.lat, it.lon)) }
                    }
                    if (pts.isNotEmpty()) {
                        camera.fitPoints(
                            pts = pts,
                            fallbackLat = baseLat,
                            fallbackLon = baseLon,
                            viewW = mapViewWidthPx,
                            viewH = mapViewHeightPx,
                            density = density.density,
                            coverBottomFrac = coverForSurvey,
                            scope = scope,
                            maxZoom = SURVEY_FOLLOW_ZOOM,
                            targetBearing = 0.0,
                            padTopPx = mapPadTopPx,
                            padRightPx = mapPadRightPx
                        )
                    }
                }
                SurveyFollowMode.LOOSE -> {}
            }
        }

        // Auto-fit a saved survey's points once when opening SummaryView
        LaunchedEffect(activeSurveyTool?.view, activeSurveyTool?.id, mapViewWidthPx, mapViewHeightPx) {
            val tool = activeSurveyTool
            if (tool == null || tool.view != SurveyView.SUMMARY || tool.id == null || mapViewHeightPx <= 100f) return@LaunchedEffect
            if (tool.id == ui.lastFittedSurveyId) return@LaunchedEffect
            val s = surveyState.list.firstOrNull { it.id == tool.id } ?: return@LaunchedEffect
            ui.lastFittedSurveyId = tool.id
            if (s.points.isNotEmpty()) {
                camera.fitPoints(
                    pts = s.points.map { LatLon(it.lat, it.lon) },
                    fallbackLat = baseLat,
                    fallbackLon = baseLon,
                    viewW = mapViewWidthPx,
                    viewH = mapViewHeightPx,
                    density = density.density,
                    coverBottomFrac = currentSheetCoverFrac(),
                    scope = scope,
                    maxZoom = SURVEY_FOLLOW_ZOOM,
                    targetBearing = 0.0,
                    padTopPx = mapPadTopPx,
                    padRightPx = mapPadRightPx
                )
            }
        }

        // Center picked survey point above sheet when inspecting PointView
        LaunchedEffect(pickedSurveyPointIdx, displayedSurvey?.id, mapViewWidthPx, mapViewHeightPx) {
            val idx = pickedSurveyPointIdx ?: return@LaunchedEffect
            val pt = displayedSurvey?.points?.getOrNull(idx) ?: return@LaunchedEffect
            if (mapViewHeightPx <= 100f) return@LaunchedEffect
            val center = visibleCenterFor(mapViewWidthPx, mapViewHeightPx, currentSheetCoverFrac())
            camera.easeTo(
                targetLat = pt.lat,
                targetLon = pt.lon,
                targetZoom = max(camera.zoom, 14.0),
                viewW = mapViewWidthPx,
                viewH = mapViewHeightPx,
                density = density.density,
                scope = scope,
                targetScreenX = center.x,
                targetScreenY = center.y
            )
        }

        // When a node profile is opened or swapped: slide Profile PullSheet to half (placed) or full (unplaced),
        // scroll to top, and smoothly ease the map camera so the selected node sits centered in the visible safe area!
        LaunchedEffect(activeProfileContact?.publicKey) {
            val contact = activeProfileContact
            if (contact != null) {
                profileScrollState.scrollTo(0)
                val placed = hasValidPosition(contact.lat, contact.lon)
                val targetDetent = if (placed) profileHalfFrac else fullFrac
                if (placed) {
                    val center = visibleCenterFor(mapViewWidthPx, mapViewHeightPx, if (isSplitLandscape) 0f else profileHalfFrac)
                    camera.easeTo(contact.lat, contact.lon, max(camera.zoom, 12.2), mapViewWidthPx, mapViewHeightPx, density.density, scope, center.x, center.y)
                }
                profileSheetFracAnim.animateTo(targetDetent, tween(230, easing = FastOutSlowInEasing))
            } else {
                profileSheetFracAnim.snapTo(0f)
            }
        }

        // NestedScrollConnection: dragging the list pulls the sheet up from peek/half,
        // and pulls it down from full when scrolled to the top!
        val sheetNestedScroll = remember(totalHeightPx, peekFrac, halfFrac, fullFrac) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    val dy = available.y
                    val cur = sheetFracAnim.value
                    // Pulling UP while sheet is below full -> expand sheet instead of scrolling list
                    if (dy < 0f && cur < fullFrac - 0.005f) {
                        val deltaFrac = -dy / totalHeightPx
                        val next = (cur + deltaFrac).coerceIn(peekFrac, fullFrac)
                        scope.launch { sheetFracAnim.snapTo(next) }
                        return Offset(0f, dy)
                    }
                    // Pulling DOWN while sheet is below full -> collapse sheet
                    if (dy > 0f && cur < fullFrac - 0.005f) {
                        val deltaFrac = -dy / totalHeightPx
                        val next = (cur + deltaFrac).coerceIn(peekFrac, fullFrac)
                        scope.launch { sheetFracAnim.snapTo(next) }
                        return Offset(0f, dy)
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    // At top of list in full detent, pulling DOWN collapses sheet!
                    if (available.y > 0f) {
                        if (ui.searchFocused) focusManager.clearFocus()
                        val cur = sheetFracAnim.value
                        val deltaFrac = -available.y / totalHeightPx
                        val next = (cur + deltaFrac).coerceIn(peekFrac, fullFrac)
                        scope.launch { sheetFracAnim.snapTo(next) }
                        return Offset(0f, available.y)
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    val cur = sheetFracAnim.value
                    if (cur < fullFrac - 0.01f) {
                        settleSheet(available.y, peekFrac, halfFrac, fullFrac)
                        return available
                    }
                    return Velocity.Zero
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    val cur = sheetFracAnim.value
                    if (cur < fullFrac - 0.01f && cur > peekFrac + 0.01f) {
                        settleSheet(available.y, peekFrac, halfFrac, fullFrac)
                    }
                    return Velocity.Zero
                }
            }
        }

        // Full-bleed Mesh Map Canvas behind the GPU-translated sheets (strictly clipped, 0 recompositions on pan/pinch/fling!)
        val heardMapKeys = remember(ui.whoHearsOpen, snapshot.discoveredNodes, activeOverlay.heard) {
            buildSet {
                if (ui.whoHearsOpen) {
                    snapshot.discoveredNodes.forEach { add(it.keyHex.lowercase(Locale.US)) }
                }
                addAll(activeOverlay.heard)
            }
        }
        val communityOnlyKey = remember(activeProfileContact, activeRoutingTool, activeSurveyTool, ui.whoHearsOpen) {
            if (activeRoutingTool == null && activeSurveyTool == null && !ui.whoHearsOpen && activeProfileContact?.type == 2) {
                activeProfileContact.publicKey.lowercase(Locale.US)
            } else null
        }
        val canTapCoverageCell = activeRoutingTool == null && activeSurveyTool == null && !ui.whoHearsOpen
        val pauseSelfPulseProvider = remember(listState, profileScrollState, isSplitLandscape) {
            {
                (!isSplitLandscape && (sheetFracAnim.value > 0.80f || profileSheetFracAnim.value > 0.80f)) ||
                    listState.isScrollInProgress ||
                    profileScrollState.isScrollInProgress
            }
        }
        val visibleBottomPxProvider = remember(mapViewHeightPx, density.density, activeProfileContact, activeRoutingTool, isSplitLandscape) {
            {
                if (isSplitLandscape) {
                    mapViewHeightPx
                } else {
                    val coverFrac = if (activeProfileContact != null && activeRoutingTool == null) {
                        profileSheetFracAnim.value
                    } else {
                        sheetFracAnim.value
                    }
                    ((1f - coverFrac) * mapViewHeightPx + 20f * density.density).coerceIn(0f, mapViewHeightPx)
                }
            }
        }
        val activeNestedScroll = remember(isSplitLandscape, sheetNestedScroll) {
            if (isSplitLandscape) object : NestedScrollConnection {} else sheetNestedScroll
        }
        val sheetShape = c.sheetShape()
        val sheetCornerDp = if (c.look != null) 0.dp else 16.dp
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                // Slot 0: Map pane (kept mounted across portrait <-> landscape rotation!)
                Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
                    MeshMapCanvas(
                        snapshot = snapshot,
                        nodes = filteredNodes,
                        selectedNodeKey = when (activeRoutingTool) {
                            is MeshRoutingTool.Route -> activeRoutingTool.key
                            is MeshRoutingTool.Span -> activeRoutingTool.to ?: activeRoutingTool.from
                            is MeshRoutingTool.Neighbours -> activeRoutingTool.link ?: activeRoutingTool.key
                            null -> activeProfileContact?.publicKey
                        },
                        overlay = activeOverlay,
                        heardKeys = heardMapKeys,
                        communityCoverage = if (coverageLayer.on) coverageLayer.data else null,
                        communityOnlyKey = communityOnlyKey,
                        canTapCoverageCell = canTapCoverageCell,
                        pickedCoverageCellId = ui.pickedCoverageCellId,
                        displayedSurvey = displayedSurvey,
                        surveyOnlyKey = surveyOnlyKey,
                        pickedSurveyPointIdx = pickedSurveyPointIdx,
                        isSurveying = isSurveying,
                        grouping = ui.grouping,
                        phoneFix = if (ui.showPhoneDot || isSurveying) phoneState.fix?.let { LatLon(it.lat, it.lon) } else null,
                        phoneAccuracyM = if (ui.showPhoneDot || isSurveying) phoneState.fix?.accuracy else null,
                        phoneCourseDeg = if (isSurveying) ui.courseDeg else null,
                        phoneMoving = isSurveying && ui.phoneMoving,
                        topSafePx = statusBarTopPx,
                        visibleBottomPxProvider = visibleBottomPxProvider,
                        pauseSelfPulseProvider = pauseSelfPulseProvider,
                        camera = camera,
                        scope = scope,
                        onUserMove = {
                            if (ui.followMode != SurveyFollowMode.LOOSE) {
                                ui.followMode = SurveyFollowMode.LOOSE
                            }
                        },
                        onUserPinchZoom = if (isSurveying && (ui.followMode == SurveyFollowMode.COURSE || ui.followMode == SurveyFollowMode.NORTH)) {
                            { nextZoom ->
                                ui.followZoom = nextZoom
                                ui.lastPinchZoomAtMs = System.currentTimeMillis()
                            }
                        } else null,
                        onTapEmpty = {
                            val tool = activeRoutingTool
                            when {
                                tool is MeshRoutingTool.Neighbours && tool.link != null ->
                                    routingEngine?.setNeighbourLink(null)
                                tool != null -> {}
                                activeProfileContact != null -> dismissProfileSheet()
                                ui.pickedCoverageCellId != null -> ui.pickedCoverageCellId = null
                                ui.groupNodes != null -> ui.groupNodes = null
                            }
                        },
                        onSelectSurveyPoint = { pointIdx ->
                            val s = displayedSurvey ?: return@MeshMapCanvas
                            if (activeProfileContact != null) setActiveProfileKey(null)
                            ui.groupNodes = null
                            ui.pickedCoverageCellId = null
                            ui.whoHearsOpen = false
                            val isRun = surveyState.run?.id == s.id
                            setActiveSurveyTool(
                                SurveyToolState(
                                    view = if (isRun) SurveyView.RUN else SurveyView.SUMMARY,
                                    id = s.id,
                                    point = pointIdx,
                                    only = activeSurveyTool?.only
                                )
                            )
                        },
                        onSelectNode = { node ->
                            val tool = activeRoutingTool
                            when {
                                tool is MeshRoutingTool.Route -> {
                                    val nk = node.publicKey.lowercase()
                                    if (nk == tool.key) {
                                        // Destination node itself — tapping it is a no-op
                                    } else if (node.type != 2) {
                                        ui.toastMsg = OmmeshI18n.t("tools.onlyRepeaters", lang = lang)
                                    } else {
                                        val base = tool.draft ?: snapshot.contacts
                                            .find { it.publicKey.equals(tool.key, ignoreCase = true) }
                                            ?.let { contactRoute(it) }
                                            .orEmpty()
                                        val resolvedDraft = base.map { h ->
                                            snapshot.contacts.find { it.publicKey.equals(h, ignoreCase = true) }?.publicKey?.lowercase()
                                                ?: relayOf(h, snapshot.contacts, tool.key)?.publicKey?.lowercase()
                                                ?: h.lowercase()
                                        }
                                        val next = if (nk in resolvedDraft) {
                                            resolvedDraft.filter { it != nk }
                                        } else {
                                            resolvedDraft + nk
                                        }
                                        routingEngine?.editRoute(tool.key, next)
                                    }
                                }
                                tool is MeshRoutingTool.Span -> {
                                    val nk = node.publicKey.lowercase()
                                    if (node.type != 2) {
                                        ui.toastMsg = OmmeshI18n.t("tools.pickRepeater", lang = lang)
                                    } else if (nk != tool.from) {
                                        routingEngine?.openSpan(tool.from, nk)
                                    }
                                }
                                tool is MeshRoutingTool.Neighbours -> {
                                    val nk = node.publicKey.lowercase()
                                    val engine = routingEngine
                                    if (nk == tool.key) {
                                        if (tool.link != null) engine.setNeighbourLink(null)
                                    } else {
                                        val contactsNow = snapshot.contacts
                                        val sortNow = engine.state.value.neighbourSort
                                        scope.launch {
                                            val isVisibleNeighbour = withContext(Dispatchers.Default) {
                                                engine.neighbourRows(tool.key, sortNow, contactsNow)
                                                    .any { r ->
                                                        r.contact?.publicKey.equals(nk, ignoreCase = true) &&
                                                            passesNeighbourFilter(r, tool.filter)
                                                    }
                                            }
                                            if (isVisibleNeighbour) {
                                                engine.setNeighbourLink(nk)
                                            } else if (tool.link != null) {
                                                engine.setNeighbourLink(null)
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    ui.groupNodes = null
                                    ui.pickedCoverageCellId = null
                                    ui.whoHearsOpen = false
                                    setActiveProfileKey(node.publicKey)
                                }
                            }
                        },
                        onSelectOverlayLine = { line ->
                            val tool = activeRoutingTool
                            if (tool is MeshRoutingTool.Neighbours && line.neighbourKey != null) {
                                routingEngine?.setNeighbourLink(line.neighbourKey)
                            } else if (line.tappable) {
                                ui.overlayLosPair = Triple(line.from, line.to, line.measured)
                            }
                        },
                        onDropHandle = { handle, targetRepeater ->
                            val engine = routingEngine ?: return@MeshMapCanvas
                            val routeKey = when (val t = activeRoutingTool) {
                                is MeshRoutingTool.Route -> t.key
                                else -> activeProfileContact?.publicKey?.lowercase()
                            } ?: return@MeshMapCanvas
                            val baseRelays = handle.relays.map { h ->
                                snapshot.contacts.find { it.publicKey.equals(h, ignoreCase = true) }?.publicKey?.lowercase()
                                    ?: relayOf(h, snapshot.contacts, routeKey)?.publicKey?.lowercase()
                                    ?: h.lowercase()
                            }.toMutableList()
                            if (targetRepeater != null) {
                                val rk = targetRepeater.publicKey.lowercase()
                                if (rk == routeKey) return@MeshMapCanvas
                                if (targetRepeater.type != 2) {
                                    ui.toastMsg = OmmeshI18n.t("tools.onlyRepeaters", lang = lang)
                                    return@MeshMapCanvas
                                }
                                if (handle.kind == HandleKind.HOP) {
                                    if (handle.index in baseRelays.indices) {
                                        baseRelays.removeAll { it == rk && it != baseRelays[handle.index] }
                                        val idx = handle.index.coerceIn(0, baseRelays.lastIndex)
                                        baseRelays[idx] = rk
                                    }
                                } else {
                                    if (rk !in baseRelays) {
                                        baseRelays.add(handle.index.coerceIn(0, baseRelays.size), rk)
                                    }
                                }
                                if (activeRoutingTool == null && activeProfileContact != null) {
                                    profileActions.onCaptureToolReturnProfile(activeProfileContact.publicKey)
                                }
                                setActiveProfileKey(null)
                                engine.editRoute(routeKey, baseRelays)
                            } else if (handle.kind == HandleKind.HOP && handle.index in baseRelays.indices) {
                                // Dragging a hop handle off onto empty space removes it from the route!
                                baseRelays.removeAt(handle.index)
                                if (activeRoutingTool == null && activeProfileContact != null) {
                                    profileActions.onCaptureToolReturnProfile(activeProfileContact.publicKey)
                                }
                                setActiveProfileKey(null)
                                engine.editRoute(routeKey, baseRelays)
                            }
                        },
                        onSelectGroup = { members ->
                            // Exact web MapView.tsx:43 SAME_SPOT_M = 25m: zoom in if spread > 25m, else show "В одном месте"
                            val placedMembers = members.filter { hasValidPosition(it.lat, it.lon) }
                            val spreadM = if (placedMembers.size >= 2) {
                                var maxKm = 0.0
                                for (i in placedMembers.indices) {
                                    for (j in i + 1 until placedMembers.size) {
                                        val d = distanceKm(placedMembers[i].lat, placedMembers[i].lon, placedMembers[j].lat, placedMembers[j].lon)
                                        if (d > maxKm) maxKm = d
                                    }
                                }
                                maxKm * 1000.0
                            } else 0.0
                            if (spreadM > 25.0 && camera.zoom < 17.5) {
                                camera.fitPoints(
                                    pts = placedMembers.map { LatLon(it.lat, it.lon) },
                                    fallbackLat = baseLat,
                                    fallbackLon = baseLon,
                                    viewW = mapViewWidthPx,
                                    viewH = mapViewHeightPx,
                                    density = density.density,
                                    coverBottomFrac = currentMapCoverFrac(),
                                    scope = scope,
                                    minZoom = max(camera.zoom + 1.5, 11.5),
                                    maxZoom = 17.5,
                                    padTopPx = mapPadTopPx,
                                    padRightPx = mapPadRightPx
                                )
                            } else if (activeRoutingTool == null) {
                                if (activeProfileContact != null) setActiveProfileKey(null)
                                ui.pickedCoverageCellId = null
                                ui.whoHearsOpen = false
                                ui.groupNodes = members
                                if (!isSplitLandscape) scope.launch { sheetFracAnim.animateTo(halfFrac, tween(210)) }
                            }
                        },
                        onSelectCoverageCell = { cell ->
                            if (activeProfileContact != null) setActiveProfileKey(null)
                            ui.groupNodes = null
                            ui.whoHearsOpen = false
                            ui.pickedCoverageCellId = cell.id
                            if (!isSplitLandscape) scope.launch { sheetFracAnim.animateTo(0.50f.coerceAtMost(fullFrac - 0.10f), tween(210)) }
                        },
                        onLongPressMap = { pt ->
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            ui.spotMenu = pt
                        },
                        modifier = Modifier.fillMaxSize().clipToBounds()
                    )

                    // Top status-bar readability gradient scrim over the map (matching map.css:138-146)
                    if (!topBannerPresent && statusBarTopDp > 0.dp) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(statusBarTopDp + 24.dp)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(c.bg.copy(alpha = 0.72f), Color.Transparent)
                                    )
                                )
                        )
                    }

                    // OSM attribution (flush top-left inside dark translucent pill; fades/hides at full sheet detent in portrait)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .let { if (!topBannerPresent) it.statusBarsPadding() else it }
                            .graphicsLayer {
                                alpha = if (isSplitLandscape) {
                                    1f
                                } else {
                                    val activeMaxFrac = max(
                                        if (listHiddenForProfile) 0f else sheetFracAnim.value,
                                        if (listHiddenForProfile) profileSheetFracAnim.value else 0f
                                    )
                                    ((fullFrac - 0.02f - activeMaxFrac) / 0.08f).coerceIn(0f, 1f)
                                }
                            }
                            .clip(c.shape(4.dp))
                            .background(c.bg.copy(alpha = 0.80f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = i18n("mesh.map.attribution", "osm" to "OpenStreetMap").replace("&copy;", "©"),
                            color = c.textMuted,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            maxLines = 1
                        )
                    }

                    // Floating SurveyBadge HUD while surveying (hidden when another routing tool is open, matching Mesh.tsx:928),
                    // or "Put radio here" pill anchored under phone pin when phone fix is shown and far from radio (> 50m).
                    if (showSurveyBadge) {
                        SurveyBadge(
                            survey = runningSurvey!!,
                            run = activeRun!!,
                            phoneFix = phoneState.fix,
                            onClick = {
                                onDismissRoutingTools()
                                ui.pickedCoverageCellId = null
                                ui.groupNodes = null
                                ui.whoHearsOpen = false
                                val idx = lastAskIndex(runningSurvey.points)
                                setActiveSurveyTool(
                                    SurveyToolState(
                                        view = SurveyView.RUN,
                                        id = runningSurvey.id,
                                        point = idx.takeIf { it >= 0 }
                                    )
                                )
                            },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .let { if (!topBannerPresent) it.statusBarsPadding() else it }
                                .padding(top = if (isSplitLandscape) 8.dp else 10.dp)
                        )
                    } else if (!isSurveying) {
                        val pFix = if (ui.showPhoneDot) phoneState.fix else null
                        val followingPhone = appPrefs.followPhone(self?.publicKey.orEmpty())
                        val canMoveRadio = snapshot.status == SessionStatus.READY && !followingPhone
                        val distKm = if (pFix != null && selfHasPos) distanceKm(pFix.lat, pFix.lon, self!!.lat, self.lon) else null
                        if (pFix != null && canMoveRadio && (distKm == null || distKm * 1000.0 > 50.0)) {
                            val distLabel = distKm?.let { formatDistanceRu(kotlin.math.round(it * 100.0) / 100.0) }
                            var pillWidthPx by remember { mutableIntStateOf(0) }
                            Surface(
                                color = c.bg.copy(alpha = 0.96f),
                                shape = c.shape(999.dp),
                                border = BorderStroke(1.dp, c.borderStrong),
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .onSizeChanged { pillWidthPx = it.width }
                                    .graphicsLayer {
                                        val pos = camera.project(pFix.lat, pFix.lon, mapViewWidthPx, mapViewHeightPx, density.density)
                                        val visBot = visibleBottomPxProvider().coerceIn(0f, mapViewHeightPx)
                                        val sheetAlpha = if (isSplitLandscape) {
                                            1f
                                        } else {
                                            val activeMaxFrac = max(
                                                if (listHiddenForProfile) 0f else sheetFracAnim.value,
                                                if (listHiddenForProfile) profileSheetFracAnim.value else 0f
                                            )
                                            ((fullFrac - 0.04f - activeMaxFrac) / 0.08f).coerceIn(0f, 1f)
                                        }
                                        val padX = 10f * density.density
                                        val pw = pillWidthPx.toFloat().coerceAtLeast(120f * density.density)
                                        val onMap = pos.x in -40f..(mapViewWidthPx + 40f) && pos.y in (statusBarTopPx - 10f)..(visBot - 24f * density.density)
                                        if (onMap) {
                                            translationX = (pos.x - pw / 2f).coerceIn(padX, (mapViewWidthPx - pw - padX).coerceAtLeast(padX))
                                            translationY = (pos.y + 16f * density.density).coerceIn(
                                                statusBarTopPx + 10f * density.density,
                                                (visBot - 44f * density.density).coerceAtLeast(statusBarTopPx + 10f * density.density)
                                            )
                                        } else {
                                            translationX = ((mapViewWidthPx - pw) / 2f).coerceAtLeast(padX)
                                            translationY = statusBarTopPx + 10f * density.density
                                        }
                                        alpha = sheetAlpha
                                    }
                                    .clickable {
                                        val prevLat = if (selfHasPos) self!!.lat else null
                                        val prevLon = if (selfHasPos) self!!.lon else null
                                        onSetPosition(pFix.lat, pFix.lon)
                                        val detail = if (self?.advertLocPolicy == 0) {
                                            OmmeshI18n.t("mesh.spot.notShared", lang = lang)
                                        } else {
                                            OmmeshI18n.t("mesh.spot.othersSee", lang = lang)
                                        }
                                        ui.showToast(
                                            msg = OmmeshI18n.t("mesh.spot.movedHere", lang = lang),
                                            detail = detail,
                                            actionLabel = if (prevLat != null && prevLon != null) OmmeshI18n.t("common.undo", lang = lang) else null,
                                            action = if (prevLat != null && prevLon != null) {
                                                {
                                                    onSetPosition(prevLat, prevLon)
                                                    ui.showSimpleToast(OmmeshI18n.t("mesh.spot.movedBack", lang = lang))
                                                }
                                            } else null
                                        )
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 9.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    OmmeshIcon(OmmeshIcons.Location, tint = c.accent, size = 15.dp)
                                    Text(i18n("mesh.map.putHere"), color = c.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    if (distLabel != null) {
                                        Text(distLabel, color = c.textFaint, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    // Bottom-left scale bar ONLY while a survey is actively running (hides at full detent in portrait, translucent backing)
                    if (isSurveying) {
                        val scaleBottomPxProvider = remember(mapViewHeightPx, density.density, listHiddenForProfile, isSplitLandscape) {
                            {
                                if (isSplitLandscape) {
                                    10f * density.density
                                } else {
                                    val frac = if (listHiddenForProfile) profileSheetFracAnim.value else sheetFracAnim.value
                                    frac * mapViewHeightPx + 10f * density.density
                                }
                            }
                        }
                        val scaleAlphaProvider = remember(fullFrac, listHiddenForProfile, isSplitLandscape) {
                            {
                                if (isSplitLandscape) {
                                    1f
                                } else {
                                    val frac = if (listHiddenForProfile) profileSheetFracAnim.value else sheetFracAnim.value
                                    ((fullFrac - 0.06f - frac) / 0.10f).coerceIn(0f, 1f)
                                }
                            }
                        }
                        SurveyScaleBar(
                            camera = camera,
                            bottomOffsetPxProvider = scaleBottomPxProvider,
                            alphaProvider = scaleAlphaProvider,
                            modifier = Modifier.align(Alignment.BottomStart)
                        )
                    }

                    // Top-right floating map controls (1-to-1 with MapView.tsx:1475-1534 & map.css:62-93)
                    MeshMapControlsColumn(
                        ui = ui,
                        camera = camera,
                        coverageLayer = coverageLayer,
                        activeSurveyTool = activeSurveyTool,
                        isSurveying = isSurveying,
                        online = snapshot.status == SessionStatus.READY,
                        runningSurvey = runningSurvey,
                        displayedSurvey = displayedSurvey,
                        topBannerPresent = topBannerPresent,
                        totalWidthPx = mapViewWidthPx,
                        totalHeightPx = mapViewHeightPx,
                        mapPadTopPx = mapPadTopPx,
                        mapPadRightPx = mapPadRightPx,
                        baseLat = baseLat,
                        baseLon = baseLon,
                        coverFracProvider = currentMapCoverFrac,
                        halfFrac = halfFrac,
                        sheetFracAnim = sheetFracAnim,
                        mapPrefs = mapPrefs,
                        lang = lang,
                        scope = scope,
                        onDismissRoutingTools = onDismissRoutingTools,
                        onSetActiveSurveyTool = setActiveSurveyTool,
                        onRequestAndStartSurvey = { requestAndStartSurvey(fromHold = true) },
                        onFitAllNodes = { fitAllNodes(mapViewWidthPx, mapViewHeightPx, currentMapCoverFrac()) },
                        onLocatePhone = { locatePhone(mapViewWidthPx, mapViewHeightPx, currentMapCoverFrac()) },
                        onRequestLocationPerm = {
                            ui.pendingLocateSize = mapViewWidthPx to mapViewHeightPx
                            locPermLauncher.launch(
                                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                            )
                        },
                        modifier = Modifier.align(Alignment.TopEnd)
                    )

                    if (isSplitLandscape) {
                        OmmeshToastBanner(
                            text = ui.toastMsg,
                            detail = ui.toastDetail,
                            actionLabel = ui.toastActionLabel,
                            onAction = ui.toastAction,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        )
                    }
                }

                // Slot 1: Landscape side column (right of map) OR Portrait bottom pull-sheets
                Box(modifier = Modifier.fillMaxSize()) {
                    val sheetColumnMod = if (isSplitLandscape) {
                        Modifier
                            .fillMaxSize()
                            .padding(start = 1.dp)
                            .background(c.bg)
                            .let { if (!topBannerPresent) it.statusBarsPadding() else it }
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .height(fullSheetH)
                            .align(Alignment.BottomCenter)
                            .graphicsLayer {
                                val visPx = if (listHiddenForProfile) 0f else sheetFracAnim.value * totalHeightPx
                                translationY = if (listHiddenForProfile) fullSheetHPx + 48f else (fullSheetHPx - visPx).coerceAtLeast(0f)
                            }
                            .sheetTopScrim(isDark = c.isDark)
                    }

                    if (isSplitLandscape) {
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .align(Alignment.CenterStart)
                                .background(c.border)
                        )
                    }

                    if (!isSplitLandscape || !listHiddenForProfile) {
                        Column(modifier = sheetColumnMod) {
                            // Sheet header (draggable with grab pill in portrait; flat fixed top bar in landscape)
                            val headerMod = if (isSplitLandscape) {
                                Modifier
                                    .fillMaxWidth()
                                    .background(c.bg)
                                    .padding(top = 8.dp)
                            } else {
                                Modifier
                                    .fillMaxWidth()
                                    .background(c.bg, sheetShape)
                                    .sheetTopBorder(c.border, sheetCornerDp)
                                    .pointerInput(totalHeightPx, peekFrac, halfFrac, fullFrac) {
                                        var lastDy = 0f
                                        detectVerticalDragGestures(
                                            onVerticalDrag = { _, dragAmount ->
                                                if (dragAmount > 0f && ui.searchFocused) {
                                                    focusManager.clearFocus()
                                                }
                                                lastDy = dragAmount
                                                val deltaFrac = -dragAmount / totalHeightPx
                                                scope.launch {
                                                    sheetFracAnim.snapTo((sheetFracAnim.value + deltaFrac).coerceIn(peekFrac, fullFrac))
                                                }
                                            },
                                            onDragEnd = {
                                                settleSheet(lastDy * 60f, peekFrac, halfFrac, fullFrac)
                                            }
                                        )
                                    }
                            }
                            Column(modifier = headerMod) {
                                if (!isSplitLandscape) {
                                    // Grab handle pill (tap cycles peek -> half -> full -> peek, matching Mesh.tsx:1150)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                val next = when {
                                                    sheetFracAnim.value < (peekFrac + halfFrac) / 2f -> halfFrac
                                                    sheetFracAnim.value < (halfFrac + fullFrac) / 2f -> fullFrac
                                                    else -> peekFrac
                                                }
                                                if (next < fullFrac - 0.05f && ui.searchFocused) {
                                                    focusManager.clearFocus()
                                                }
                                                scope.launch { sheetFracAnim.animateTo(next, tween(210)) }
                                            }
                                            .padding(top = 10.dp, bottom = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = 36.dp, height = 4.dp)
                                                .clip(c.shape(999.dp))
                                                .background(c.borderStrong)
                                        )
                                    }
                                }

                                if (ui.picking) {
                                    // Multi-select header (`MeshPickHead` in Mesh.tsx)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OmmeshIconButton(onClick = {
                                            ui.picking = false
                                            ui.pickedKeys = emptySet()
                                        }) {
                                            OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                                        }
                                        Text(
                                            text = i18n("mesh.pick.count", "count" to visiblePickedKeys.size),
                                            color = c.text,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f)
                                        )
                                        val allPicked = filteredNodes.isNotEmpty() && visiblePickedKeys.size >= filteredNodes.size
                                        Text(
                                            text = i18n(if (allPicked) "mesh.pick.none" else "mesh.pick.all"),
                                            color = c.accent,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(c.shape(6.dp))
                                                .clickable {
                                                    ui.pickedKeys = if (allPicked) emptySet() else filteredNodes.map { it.publicKey }.toSet()
                                                }
                                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                        )
                                    }
                                } else if (activeRoutingTool != null || ui.pickedCoverageCellId != null || ui.whoHearsOpen || activeSurveyTool != null) {
                                    // Tool panels render their own header inside the sheet body
                                } else if (ui.groupNodes != null) {
                                    val members = ui.groupNodes!!
                                    val spotWhere = remember(members, self, selfHasPos, lang) {
                                        val first = members.firstOrNull { hasValidPosition(it.lat, it.lon) }
                                        if (first != null && selfHasPos) {
                                            val km = distanceKm(self!!.lat, self.lon, first.lat, first.lon)
                                            val dir = bearingCompassRu(self.lat, self.lon, first.lat, first.lon)
                                            OmmeshI18n.t("mesh.whereFrom", "distance" to formatDistanceRu(km), "direction" to dir, lang = lang)
                                        } else null
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 8.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = i18n("mesh.atOneSpot", count = members.size),
                                                color = c.text,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (!spotWhere.isNullOrBlank()) {
                                                Text(
                                                    text = spotWhere,
                                                    color = c.textMuted,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        OmmeshIconButton(onClick = { ui.groupNodes = null }) {
                                            OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                                        }
                                    }
                                } else {
                                    // Search + Filter button row (34dp search + 34dp filter; count accent-tinted ONLY when items filtered out!)
                                    val itemsFilteredOut = kindFilter != NodeKindFilter.ALL ||
                                        query.isNotBlank() ||
                                        filteredNodes.size < snapshot.contacts.size
                                    val countNote = when {
                                        snapshot.contacts.isEmpty() -> null
                                        itemsFilteredOut -> i18n("mesh.list.shown", "shown" to filteredNodes.size, "count" to snapshot.contacts.size)
                                        else -> i18n("mesh.list.count", count = snapshot.contacts.size)
                                    }
                                    if (!isSplitLandscape) {
                                        MeshSearchImeObserver(
                                            searchFocused = ui.searchFocused,
                                            fullFrac = fullFrac,
                                            sheetFracAnim = sheetFracAnim
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        OmmeshSearchField(
                                            value = query,
                                            onValueChange = { next ->
                                                query = next
                                                if (!isSplitLandscape && next.isNotEmpty() && sheetFracAnim.value < fullFrac - 0.05f) {
                                                    scope.launch { sheetFracAnim.animateTo(fullFrac, tween(220)) }
                                                }
                                            },
                                            placeholder = i18n("mesh.find"),
                                            trailingNote = countNote,
                                            noteHighlighted = itemsFilteredOut,
                                            onFocusChange = { focused ->
                                                ui.searchFocused = focused
                                                if (!isSplitLandscape && focused && sheetFracAnim.value < fullFrac - 0.05f) {
                                                    scope.launch { sheetFracAnim.animateTo(fullFrac, tween(220)) }
                                                }
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                        Box {
                                            OmmeshIconButton(
                                                onClick = {
                                                    if (ui.searchFocused) focusManager.clearFocus()
                                                    ui.filterOpen = true
                                                },
                                                active = filterChanged,
                                                size = 34.dp,
                                                modifier = Modifier
                                                    .clip(c.shape(8.dp))
                                                    .background(if (filterChanged) c.accentSubtle else c.hover)
                                            ) {
                                                OmmeshIcon(
                                                    OmmeshIcons.Sliders,
                                                    tint = if (filterChanged) c.accent else c.textMuted,
                                                    size = 17.dp
                                                )
                                            }
                                            if (filterChanged) {
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .offset(x = (-4).dp, y = 4.dp)
                                                        .size(7.dp)
                                                        .clip(CircleShape)
                                                        .background(c.accent)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Active filter chips strip (1-to-1 with `ActiveFilters` in Mesh.tsx: only kind & sort order;
                            // persistent preferences like "Favourites on top" and "Hide silent" are indicated by the filter button dot).
                            val hasActiveChips = kindFilter != NodeKindFilter.ALL || effectiveSort != NodeSortOrder.RECENT
                            if (showDefaultListChrome && hasActiveChips) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(c.bg)
                                        .horizontalScroll(rememberScrollState())
                                        .padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (kindFilter != NodeKindFilter.ALL) {
                                        ActiveFilterClearChip(label = i18n(kindFilter.labelKey)) { updateKindFilter(NodeKindFilter.ALL) }
                                    }
                                    if (effectiveSort != NodeSortOrder.RECENT) {
                                        ActiveFilterClearChip(label = i18n(effectiveSort.labelKey)) { updateSortOrder(NodeSortOrder.RECENT) }
                                    }
                                }
                            }

                            val memUse = remember(snapshot.contacts.size, snapshot.deviceInfo?.maxContacts) {
                                TidyRuleManager.memoryUse(snapshot)
                            }
                            val memoryTight = remember(snapshot.contacts.size, snapshot.deviceInfo?.maxContacts, contactsFull) {
                                TidyRuleManager.isMemoryTight(snapshot, contactsFull)
                            }

                            // Sheet body: plain rectangular c.bg (no rounded-rect clip mask over LazyColumn/ScrollView!)
                            MeshSheetBody(
                                ui = ui,
                                actions = sheetActions,
                                snapshot = snapshot,
                                controller = controller,
                                routingEngine = routingEngine,
                                activeRoutingTool = activeRoutingTool,
                                pickedCell = pickedCell,
                                coverageLayer = coverageLayer,
                                activeSurveyTool = activeSurveyTool,
                                surveyState = surveyState,
                                runningSurvey = runningSurvey,
                                filteredNodes = filteredNodes,
                                query = query,
                                kindFilter = kindFilter,
                                pinnedFirst = pinnedFirst,
                                silentDays = silentDays,
                                hiddenSilentCount = hiddenSilentCount,
                                showDefaultListChrome = showDefaultListChrome,
                                memoryTight = memoryTight,
                                memUse = memUse,
                                contactsFull = contactsFull,
                                activeProfileKey = activeProfileKey,
                                yoursKeys = yoursKeys,
                                appSharedPrefs = appSharedPrefs,
                                phoneFix = phoneState.fix,
                                self = self,
                                selfHasPos = selfHasPos,
                                listState = listState,
                                sheetNestedScroll = activeNestedScroll,
                                camera = camera,
                                baseLat = baseLat,
                                baseLon = baseLon,
                                totalWidthPx = mapViewWidthPx,
                                totalHeightPx = mapViewHeightPx,
                                mapPadTopPx = mapPadTopPx,
                                mapPadRightPx = mapPadRightPx,
                                coverBottomFracProvider = currentSheetCoverFrac,
                                scope = scope,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )

                            // Multi-select bottom action bar (`MeshPickBar`)
                            if (ui.picking) {
                                HorizontalDivider(color = c.border, thickness = 1.dp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(c.bg)
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = i18n("mesh.list.count", count = visiblePickedKeys.size),
                                        color = c.textMuted,
                                        fontSize = 13.sp
                                    )
                                    OmmeshButton(
                                        onClick = { if (visiblePickedKeys.isNotEmpty()) ui.confirmBatchDelete = true },
                                        variant = OmmeshButtonVariant.DANGER,
                                        enabled = visiblePickedKeys.isNotEmpty() && snapshot.status == SessionStatus.READY && ui.removingTotal == 0
                                    ) {
                                        Text(
                                            text = i18n("mesh.pick.remove", "count" to visiblePickedKeys.size),
                                            color = c.danger,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Web-style Node Profile: right side column in landscape, PullSheet over the map in portrait!
                    val profileContact = activeProfileContact
                    if (profileContact != null && activeRoutingTool == null) {
                        MeshProfilePullSheet(
                            profileContact = profileContact,
                            snapshot = snapshot,
                            controller = controller,
                            routingEngine = routingEngine,
                            actions = profileActions,
                            profileSheetFracAnim = profileSheetFracAnim,
                            profileScrollState = profileScrollState,
                            fullSheetH = fullSheetH,
                            fullSheetHPx = fullSheetHPx,
                            totalHeightPx = totalHeightPx,
                            profileHalfFrac = profileHalfFrac,
                            fullFrac = fullFrac,
                            sheetCornerDp = sheetCornerDp,
                            scope = scope,
                            onDismiss = ::dismissProfileSheet,
                            onSettle = ::settleProfileSheet,
                            onSetActiveProfileKey = setActiveProfileKey,
                            sidePanelMode = isSplitLandscape
                        )
                    }

                    if (!isSplitLandscape) {
                        OmmeshToastBanner(
                            text = ui.toastMsg,
                            detail = ui.toastDetail,
                            actionLabel = ui.toastActionLabel,
                            onAction = ui.toastAction,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 16.dp, vertical = 20.dp)
                        )
                    }
                }
            }
        ) { measurables, constraints ->
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            if (isSplitLandscape) {
                val sideW = sidePanelTotalPx.toInt().coerceIn(0, w)
                val mapW = (w - sideW).coerceAtLeast(0)
                val mapPlaceable = measurables[0].measure(Constraints.fixed(mapW, h))
                val sidePlaceable = measurables[1].measure(Constraints.fixed(sideW, h))
                layout(w, h) {
                    mapPlaceable.placeRelative(0, 0)
                    sidePlaceable.placeRelative(mapW, 0)
                }
            } else {
                val mapPlaceable = measurables[0].measure(Constraints.fixed(w, h))
                val overlayPlaceable = measurables[1].measure(Constraints.fixed(w, h))
                layout(w, h) {
                    mapPlaceable.placeRelative(0, 0)
                    overlayPlaceable.placeRelative(0, 0)
                }
            }
        }
    }

    // Long-press on map spot menu (`openSpotMenu` in Mesh.tsx:717-743)
    var spotLosTarget by remember { mutableStateOf<LatLon?>(null) }
    val spot = ui.spotMenu
    if (spot != null) {
        val selfInfo = snapshot.selfInfo
        val selfHasPosHere = selfInfo != null && hasValidPosition(selfInfo.lat, selfInfo.lon)
        MeshSpotMenuSheet(
            spot = spot,
            selfInfo = selfInfo,
            selfHasPos = selfHasPosHere,
            online = snapshot.status == SessionStatus.READY,
            followingPhone = appPrefs.followPhone(selfInfo?.publicKey.orEmpty()),
            onOpenLos = {
                spotLosTarget = spot
                ui.spotMenu = null
            },
            onSetPosition = { lat, lon ->
                val prevLat = if (selfHasPosHere) selfInfo!!.lat else null
                val prevLon = if (selfHasPosHere) selfInfo!!.lon else null
                onSetPosition(lat, lon)
                val detail = if (selfInfo?.advertLocPolicy == 0) {
                    OmmeshI18n.t("mesh.spot.notShared", lang = lang)
                } else {
                    OmmeshI18n.t("mesh.spot.othersSee", lang = lang)
                }
                ui.showToast(
                    msg = OmmeshI18n.t("mesh.spot.movedHere", lang = lang),
                    detail = detail,
                    actionLabel = if (prevLat != null && prevLon != null) OmmeshI18n.t("common.undo", lang = lang) else null,
                    action = if (prevLat != null && prevLon != null) {
                        {
                            onSetPosition(prevLat, prevLon)
                            ui.showSimpleToast(OmmeshI18n.t("mesh.spot.movedBack", lang = lang))
                        }
                    } else null
                )
                ui.spotMenu = null
            },
            onCopied = {
                ui.showSimpleToast(OmmeshI18n.t("common.copied", lang = lang))
                ui.spotMenu = null
            },
            onDismiss = { ui.spotMenu = null }
        )
    }

    val activeOverlayLos = ui.overlayLosPair
    val ovSelf = snapshot.selfInfo
    if (activeOverlayLos != null && ovSelf != null) {
        dev.cm4ker.meshnet.app.ui.components.LosViewSheet(
            from = activeOverlayLos.first,
            to = activeOverlayLos.second,
            radio = ovSelf.toLinkRadio(),
            heard = activeOverlayLos.third,
            onDismiss = { ui.overlayLosPair = null }
        )
    }

    val losSpot = spotLosTarget
    val losSelf = snapshot.selfInfo
    if (losSpot != null && losSelf != null && hasValidPosition(losSelf.lat, losSelf.lon)) {
        dev.cm4ker.meshnet.app.ui.components.LosViewSheet(
            from = dev.cm4ker.meshnet.app.ui.components.LosEnd(
                name = losSelf.name.ifBlank { i18n("mesh.you") },
                lat = losSelf.lat,
                lon = losSelf.lon,
                key = "self",
                defaultHeightM = 1.5
            ),
            to = dev.cm4ker.meshnet.app.ui.components.LosEnd(
                name = i18n("tools.thisSpot"),
                lat = losSpot.lat,
                lon = losSpot.lon,
                key = null,
                defaultHeightM = 10.0
            ),
            radio = losSelf.toLinkRadio(),
            onDismiss = { spotLosTarget = null }
        )
    }

    // Batch delete confirmation (intersects `pickedKeys` with `filteredNodes`, runs sequential removal with Undo!)
    if (ui.confirmBatchDelete) {
        OmmeshConfirmDialog(
            title = i18n("contacts.cleanUp.removeNodes", count = visiblePickedKeys.size),
            body = i18n("mesh.profile.removeBody"),
            confirmLabel = i18n("common.remove"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                val toRemove = visiblePickedKeys.toList()
                ui.confirmBatchDelete = false
                ui.picking = false
                ui.pickedKeys = emptySet()
                runSequentialRemove(toRemove)
            },
            onDismiss = { ui.confirmBatchDelete = false }
        )
    }

    // Filter & Sort Bottom Sheet (1-to-1 with FilterSheetHost in Mesh.tsx)
    if (ui.filterOpen) {
        MeshFilterBottomSheet(
            contacts = snapshot.contacts,
            online = snapshot.status == SessionStatus.READY,
            selfHasPos = selfHasPos,
            kindFilter = kindFilter,
            silentDays = silentDays,
            effectiveSort = effectiveSort,
            pinnedFirst = pinnedFirst,
            filterChanged = filterChanged,
            canFetchContacts = controller != null,
            onKindFilter = ::updateKindFilter,
            onSilentDays = ::updateSilentDays,
            onSortOrder = ::updateSortOrder,
            onPinnedFirst = ::updatePinnedFirst,
            onFetchContacts = {
                controller?.refreshContacts(force = true)
                ui.filterOpen = false
                ui.showSimpleToast(OmmeshI18n.t("mesh.fetched", lang = lang))
            },
            onReset = {
                updateKindFilter(NodeKindFilter.ALL)
                updateSortOrder(NodeSortOrder.RECENT)
                updatePinnedFirst(false)
                updateSilentDays(null)
                ui.filterOpen = false
            },
            onDismiss = { ui.filterOpen = false }
        )
    }

    // Full CleanUp Sheet (1-to-1 port of `apps/web/src/components/CleanUp.tsx`)
    if (ui.cleanUpOpen) {
        MeshCleanUpSheet(
            snapshot = snapshot,
            savedPasswordKeys = savedPasswordKeys,
            busy = ui.removingTotal > 0,
            onRemoveKeys = { keys ->
                ui.cleanUpOpen = false
                runSequentialRemove(keys)
            },
            onDismiss = { ui.cleanUpOpen = false }
        )
    }
}

@Composable
private fun MeshMapControlsColumn(
    ui: NodesScreenUiState,
    camera: MapCameraState,
    coverageLayer: dev.cm4ker.meshnet.app.location.CoverageLayerState,
    activeSurveyTool: SurveyToolState?,
    isSurveying: Boolean,
    online: Boolean,
    runningSurvey: SurveyRecord?,
    displayedSurvey: SurveyRecord?,
    topBannerPresent: Boolean,
    totalWidthPx: Float,
    totalHeightPx: Float,
    mapPadTopPx: Float,
    mapPadRightPx: Float,
    baseLat: Double,
    baseLon: Double,
    coverFracProvider: () -> Float,
    halfFrac: Float,
    sheetFracAnim: Animatable<Float, *>,
    mapPrefs: SharedPreferences,
    lang: String,
    scope: kotlinx.coroutines.CoroutineScope,
    onDismissRoutingTools: () -> Unit,
    onSetActiveSurveyTool: (SurveyToolState?) -> Unit,
    onRequestAndStartSurvey: () -> Unit,
    onFitAllNodes: () -> Unit,
    onLocatePhone: () -> Unit,
    onRequestLocationPerm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current

    val compactHeight = totalHeightPx < 440f * density.density
    Column(
        modifier = modifier
            .let { if (!topBannerPresent) it.statusBarsPadding() else it }
            .verticalScroll(rememberScrollState())
            .padding(
                top = if (compactHeight) 8.dp else 12.dp,
                end = if (compactHeight) 10.dp else 12.dp,
                bottom = if (compactHeight) 8.dp else 0.dp
            ),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(if (compactHeight) 4.dp else 6.dp)
    ) {
        // 0. Compass reset button when map is rotated (red danger needle, isolated leaf composable)
        CompassMapControlButton(
            camera = camera,
            onResetNorth = {
                if (ui.followMode == SurveyFollowMode.COURSE) {
                    ui.followMode = SurveyFollowMode.NORTH
                    ui.followPrefCourse = false
                    mapPrefs.edit().putBoolean("survey_follow_course", false).apply()
                    ui.showFollowPill(OmmeshI18n.t("mesh.map.north", lang = lang), FollowPillAnchor.LOCATE)
                }
                camera.resetBearingNorth(scope)
            }
        )
        // 1. Group / Ungroup markers (GroupIcon)
        MapControlButton(
            icon = OmmeshIcons.Group,
            active = ui.grouping,
            onClick = {
                ui.grouping = !ui.grouping
                mapPrefs.edit().putBoolean("grouping_on", ui.grouping).apply()
            }
        )
        // 2. Community coverage honeycomb layer (CoverageIcon — nw.ommesh.ru/api/coverage)
        MapControlButton(
            icon = OmmeshIcons.Coverage,
            active = coverageLayer.on,
            loading = coverageLayer.loading,
            onClick = {
                scope.launch {
                    val msg = CommunityCoverageStore.toggle(context)
                    if (msg != null) {
                        ui.showSimpleToast(msg)
                    } else {
                        val st = CommunityCoverageStore.state.value
                        val data = st.data
                        if (st.on && data != null && totalWidthPx > 0f && totalHeightPx > 0f) {
                            val lvl = CommunityCoverageStore.pickLevel(data, camera.zoom, camera.lat)
                            if (lvl != null) {
                                val tl = camera.unproject(0f, 0f, totalWidthPx, totalHeightPx, density.density)
                                val br = camera.unproject(totalWidthPx, totalHeightPx, totalWidthPx, totalHeightPx, density.density)
                                val south = minOf(tl.lat, br.lat)
                                val north = maxOf(tl.lat, br.lat)
                                val west = minOf(tl.lon, br.lon)
                                val east = maxOf(tl.lon, br.lon)
                                if (!CommunityCoverageStore.hasCellsInBounds(lvl, south, north, west, east)) {
                                    ui.showSimpleToast(OmmeshI18n.t("tools.coverage.noneHere", lang = lang))
                                }
                            }
                        }
                    }
                }
            }
        )
        // 3. Who hears me (WavesIcon — tap opens/closes WhoHears or running survey; hold starts a survey!)
        val hearsBtnActive = ui.whoHearsOpen || activeSurveyTool != null
        HearsMapControlButton(
            active = hearsBtnActive,
            recording = isSurveying,
            canHoldStartSurvey = online && !isSurveying,
            onTap = {
                if (hearsBtnActive) {
                    ui.whoHearsOpen = false
                    onSetActiveSurveyTool(null)
                } else if (runningSurvey != null) {
                    onDismissRoutingTools()
                    ui.pickedCoverageCellId = null
                    ui.groupNodes = null
                    ui.whoHearsOpen = false
                    onSetActiveSurveyTool(SurveyToolState(view = SurveyView.RUN, id = runningSurvey.id))
                } else {
                    onDismissRoutingTools()
                    ui.pickedCoverageCellId = null
                    ui.groupNodes = null
                    onSetActiveSurveyTool(null)
                    ui.whoHearsOpen = true
                    scope.launch { sheetFracAnim.animateTo(halfFrac, tween(210)) }
                }
            },
            onHoldDone = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onRequestAndStartSurvey()
            }
        )
        // 4. Fit all nodes (or fit entire survey when surveying)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (ui.followPillText != null && ui.followPillAnchor == FollowPillAnchor.FIT) {
                MapHoldWordPill(text = ui.followPillText!!)
            }
            MapControlButton(
                icon = OmmeshIcons.Fit,
                active = isSurveying && ui.followMode == SurveyFollowMode.ALL,
                onClick = {
                    if (isSurveying) {
                        ui.followMode = SurveyFollowMode.ALL
                        ui.showFollowPill(OmmeshI18n.t("mesh.map.wholeSurvey", lang = lang), FollowPillAnchor.FIT)
                    } else if (displayedSurvey != null && displayedSurvey.points.isNotEmpty()) {
                        camera.fitPoints(
                            pts = displayedSurvey.points.map { LatLon(it.lat, it.lon) },
                            fallbackLat = baseLat,
                            fallbackLon = baseLon,
                            viewW = totalWidthPx,
                            viewH = totalHeightPx,
                            density = density.density,
                            coverBottomFrac = coverFracProvider(),
                            scope = scope,
                            maxZoom = SURVEY_FOLLOW_ZOOM,
                            padTopPx = mapPadTopPx,
                            padRightPx = mapPadRightPx
                        )
                    } else {
                        onFitAllNodes()
                    }
                }
            )
        }
        // 5. Where am I / Survey follow toggle (Heading / LocateOn / Locate)
        val locateIcon = when {
            isSurveying && ui.followMode == SurveyFollowMode.COURSE -> OmmeshIcons.Heading
            isSurveying && ui.followMode == SurveyFollowMode.NORTH -> OmmeshIcons.LocateOn
            else -> OmmeshIcons.Locate
        }
        val locateActive = if (isSurveying) {
            ui.followMode == SurveyFollowMode.COURSE || ui.followMode == SurveyFollowMode.NORTH
        } else ui.showPhoneDot
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (ui.followPillText != null && ui.followPillAnchor == FollowPillAnchor.LOCATE) {
                MapHoldWordPill(text = ui.followPillText!!)
            }
            MapControlButton(
                icon = locateIcon,
                active = locateActive,
                loading = ui.locating,
                onClick = {
                    if (isSurveying) {
                        val next = when (ui.followMode) {
                            SurveyFollowMode.COURSE -> {
                                ui.followPrefCourse = false
                                mapPrefs.edit().putBoolean("survey_follow_course", false).apply()
                                ui.showFollowPill(OmmeshI18n.t("mesh.map.north", lang = lang), FollowPillAnchor.LOCATE)
                                SurveyFollowMode.NORTH
                            }
                            SurveyFollowMode.NORTH -> {
                                ui.followPrefCourse = true
                                mapPrefs.edit().putBoolean("survey_follow_course", true).apply()
                                ui.showFollowPill(OmmeshI18n.t("mesh.map.course", lang = lang), FollowPillAnchor.LOCATE)
                                SurveyFollowMode.COURSE
                            }
                            else -> {
                                val pref = if (ui.followPrefCourse) SurveyFollowMode.COURSE else SurveyFollowMode.NORTH
                                ui.showFollowPill(
                                    OmmeshI18n.t(
                                        if (pref == SurveyFollowMode.COURSE) "mesh.map.course" else "mesh.map.north",
                                        lang = lang
                                    ),
                                    FollowPillAnchor.LOCATE
                                )
                                pref
                            }
                        }
                        ui.followMode = next
                    } else if (PhoneLocationStore.hasPermission(context)) {
                        onLocatePhone()
                    } else {
                        onRequestLocationPerm()
                    }
                }
            )
        }
    }
}

/**
 * Watches the IME visibility in an isolated composition scope so keyboard animations never recompose
 * the full map BoxWithConstraints, while still expanding the sheet if the keyboard reopens on an
 * already-focused search field.
 */
@Composable
private fun MeshSearchImeObserver(
    searchFocused: Boolean,
    fullFrac: Float,
    sheetFracAnim: Animatable<Float, *>
) {
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    LaunchedEffect(searchFocused, imeVisible) {
        if (searchFocused && imeVisible && sheetFracAnim.value < fullFrac - 0.05f) {
            sheetFracAnim.animateTo(fullFrac, tween(220))
        }
    }
}

@Composable
private fun MeshSheetBody(
    ui: NodesScreenUiState,
    actions: MeshSheetBodyActions,
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    routingEngine: RoutingEngine?,
    activeRoutingTool: MeshRoutingTool?,
    pickedCell: CommunityCell?,
    coverageLayer: dev.cm4ker.meshnet.app.location.CoverageLayerState,
    activeSurveyTool: SurveyToolState?,
    surveyState: dev.cm4ker.meshnet.app.location.SurveyState,
    runningSurvey: SurveyRecord?,
    filteredNodes: List<ContactRecord>,
    query: String,
    kindFilter: NodeKindFilter,
    pinnedFirst: Boolean,
    silentDays: Int?,
    hiddenSilentCount: Int,
    showDefaultListChrome: Boolean,
    memoryTight: Boolean,
    memUse: dev.cm4ker.meshnet.app.session.RadioMemoryUse?,
    contactsFull: Boolean,
    activeProfileKey: String?,
    yoursKeys: Set<String>,
    appSharedPrefs: SharedPreferences,
    phoneFix: dev.cm4ker.meshnet.app.location.PhoneFix?,
    self: dev.cm4ker.meshnet.app.model.SelfInfo?,
    selfHasPos: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    sheetNestedScroll: NestedScrollConnection,
    camera: MapCameraState,
    baseLat: Double,
    baseLon: Double,
    totalWidthPx: Float,
    totalHeightPx: Float,
    mapPadTopPx: Float,
    mapPadRightPx: Float,
    coverBottomFracProvider: () -> Float,
    scope: kotlinx.coroutines.CoroutineScope,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val imeOverlapDp = rememberWorkspaceImeOverlapDp()

    Column(
        modifier = modifier.background(c.bg)
    ) {
        if (activeRoutingTool != null && routingEngine != null) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(sheetNestedScroll)
                    .verticalScroll(rememberScrollState())
            ) {
                when (activeRoutingTool) {
                    is MeshRoutingTool.Route -> RouteSheetPanel(
                        tool = activeRoutingTool,
                        snapshot = snapshot,
                        routingEngine = routingEngine,
                        onOpenLos = { a, b, measured -> ui.overlayLosPair = Triple(a, b, measured) },
                        onToast = { ui.showSimpleToast(it) },
                        onUndoToast = { msg, detail, label, act ->
                            ui.showToast(msg, detail, label) {
                                ui.toastMsg = null
                                act?.invoke()
                            }
                        },
                        onClose = actions.onStepBackRoutingTool,
                        onSendLogin = actions.onSendLogin,
                        onRelearnReturnPath = actions.onRelearnReturnPath
                    )
                    is MeshRoutingTool.Span -> SpanSheetPanel(
                        tool = activeRoutingTool,
                        snapshot = snapshot,
                        routingEngine = routingEngine,
                        onOpenLos = { a, b, measured -> ui.overlayLosPair = Triple(a, b, measured) },
                        onClose = actions.onStepBackRoutingTool
                    )
                    is MeshRoutingTool.Neighbours -> NeighboursSheetPanel(
                        tool = activeRoutingTool,
                        snapshot = snapshot,
                        routingEngine = routingEngine,
                        onOpenProfile = { key ->
                            actions.onDismissRoutingTools()
                            actions.onSelectProfile(key)
                        },
                        onOpenLos = { a, b, measured -> ui.overlayLosPair = Triple(a, b, measured) },
                        onFitNeighbours = {
                            val nbTool = routingEngine.state.value.activeTool as? MeshRoutingTool.Neighbours
                            if (nbTool != null && totalHeightPx > 100f) {
                                val contactsNow = snapshot.contacts
                                val sortNow = routingEngine.state.value.neighbourSort
                                scope.launch {
                                    val rows = withContext(Dispatchers.Default) {
                                        routingEngine.neighbourRows(nbTool.key, sortNow, contactsNow)
                                    }
                                    val pts = buildList {
                                        val hub = contactsNow.find { it.publicKey.equals(nbTool.key, ignoreCase = true) }
                                        if (hub != null && hasValidPosition(hub.lat, hub.lon)) {
                                            add(LatLon(hub.lat, hub.lon))
                                        }
                                        for (r in rows) {
                                            val cNb = r.contact
                                            if (r.placed && cNb != null && passesNeighbourFilter(r, nbTool.filter)) {
                                                add(LatLon(cNb.lat, cNb.lon))
                                            }
                                        }
                                    }
                                    if (pts.isNotEmpty()) {
                                        camera.fitPoints(
                                            pts = pts,
                                            fallbackLat = baseLat,
                                            fallbackLon = baseLon,
                                            viewW = totalWidthPx,
                                            viewH = totalHeightPx,
                                            density = density.density,
                                            coverBottomFrac = coverBottomFracProvider(),
                                            scope = scope,
                                            padTopPx = mapPadTopPx,
                                            padRightPx = mapPadRightPx
                                        )
                                    }
                                }
                            }
                        },
                        onCloseAll = actions.onCloseAllRoutingToolsAndReturn,
                        onClose = actions.onStepBackRoutingTool,
                        onSendLogin = actions.onSendLogin,
                        onRelearnReturnPath = actions.onRelearnReturnPath,
                        onToast = { ui.showSimpleToast(it) }
                    )
                }
            }
        } else if (pickedCell != null) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(sheetNestedScroll)
                    .verticalScroll(rememberScrollState())
            ) {
                CoverageCellPanel(
                    cell = pickedCell,
                    layer = coverageLayer,
                    contacts = snapshot.contacts,
                    onRefresh = {
                        scope.launch {
                            val msg = CommunityCoverageStore.refresh(context)
                            if (msg != null) ui.showSimpleToast(msg)
                        }
                    },
                    onSelectContact = { key ->
                        ui.pickedCoverageCellId = null
                        actions.onSelectProfile(key)
                    },
                    onClose = { ui.pickedCoverageCellId = null }
                )
            }
        } else if (activeSurveyTool != null) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(sheetNestedScroll)
                    .verticalScroll(rememberScrollState())
            ) {
                SurveySheetPanel(
                    tool = activeSurveyTool,
                    surveyState = surveyState,
                    snapshot = snapshot,
                    controller = controller,
                    phoneFix = phoneFix,
                    onToolChange = actions.onSetActiveSurveyTool,
                    onBack = actions.onStepBackSurveyTool,
                    onCloseAll = { actions.onSetActiveSurveyTool(null) },
                    onStopSurvey = actions.onEndSurveyNow,
                    onDeleteSurvey = actions.onDeleteSurveyNow,
                    onToast = { title, detail, actionLabel, action ->
                        ui.showToast(title, detail, actionLabel, action)
                    }
                )
            }
        } else if (ui.whoHearsOpen) {
            val keptSurveys = remember(surveyState.list, surveyState.run?.id) {
                val runId = surveyState.run?.id
                surveyState.list.count { it.id != runId }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(sheetNestedScroll)
                    .verticalScroll(rememberScrollState())
            ) {
                WhoHearsPanel(
                    online = snapshot.status == SessionStatus.READY,
                    hears = snapshot.whoHears,
                    replies = snapshot.discoveredNodes,
                    contacts = snapshot.contacts,
                    runningSurvey = runningSurvey,
                    keptSurveysCount = keptSurveys,
                    surveyHoldUsed = surveyState.holdUsed,
                    addingKey = ui.addingHeardKey,
                    onAskNow = actions.onStartWhoHearsAsk,
                    onAddHeard = actions.onAddHeard,
                    onStartSurvey = actions.onStartSurvey,
                    onOpenRunningSurvey = {
                        val run = surveyState.run
                        if (run != null) {
                            ui.whoHearsOpen = false
                            actions.onSetActiveSurveyTool(SurveyToolState(view = SurveyView.RUN, id = run.id))
                        }
                    },
                    onOpenSurveyList = {
                        ui.whoHearsOpen = false
                        actions.onSetActiveSurveyTool(SurveyToolState(view = SurveyView.LIST))
                    },
                    onSelectContact = { key ->
                        ui.whoHearsOpen = false
                        actions.onSelectProfile(key)
                    },
                    onClose = { ui.whoHearsOpen = false }
                )
            }
        } else {
            val shownList = ui.groupNodes ?: filteredNodes
            if (shownList.isEmpty()) {
                if (ui.removingTotal > 0 || (showDefaultListChrome && memoryTight)) {
                    MeshMemoryStrip(
                        removingDone = ui.removingDone,
                        removingTotal = ui.removingTotal,
                        contactsFull = contactsFull,
                        memUsed = memUse?.used ?: snapshot.contacts.size,
                        memMax = memUse?.max ?: snapshot.contacts.size,
                        online = snapshot.status == SessionStatus.READY,
                        onStopRemove = actions.onStopRemove,
                        onOpenCleanUp = { ui.cleanUpOpen = true }
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, bottom = imeOverlapDp),
                    contentAlignment = Alignment.Center
                ) {
                    val emptyKey = when {
                        snapshot.contacts.isEmpty() -> "mesh.list.empty"
                        kindFilter == NodeKindFilter.YOURS && query.isBlank() -> "mesh.list.emptyYours"
                        kindFilter == NodeKindFilter.FAVOURITES && query.isBlank() -> "mesh.list.emptyFavourites"
                        else -> "mesh.list.noMatch"
                    }
                    Text(
                        text = i18n(emptyKey),
                        color = c.textMuted,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                val listNowMs = remember(shownList) { System.currentTimeMillis() }
                // Reactive battery types map backed by ommesh_prefs (zero SharedPreferences reads per row!)
                val batteryTypesByKey = rememberBatteryTypesMap(appSharedPrefs)
                val currentSelectProfile by rememberUpdatedState(actions.onSelectProfile)
                val onRowClick = remember(ui, focusManager) {
                    { pk: String ->
                        if (ui.searchFocused) focusManager.clearFocus()
                        if (ui.picking) {
                            ui.pickedKeys = if (pk in ui.pickedKeys) ui.pickedKeys - pk else ui.pickedKeys + pk
                            if (ui.pickedKeys.isEmpty()) ui.picking = false
                        } else {
                            ui.groupNodes = null
                            currentSelectProfile(pk)
                        }
                    }
                }
                val onRowLongClick = remember(ui) {
                    { pk: String ->
                        if (ui.groupNodes == null) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            ui.picking = true
                            ui.pickedKeys = ui.pickedKeys + pk
                        }
                    }
                }
                val isGroupMode = ui.groupNodes != null
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = imeOverlapDp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .nestedScroll(sheetNestedScroll)
                ) {
                    if (!isGroupMode && (ui.removingTotal > 0 || (showDefaultListChrome && memoryTight))) {
                        item(key = "__memory_strip__") {
                            MeshMemoryStrip(
                                removingDone = ui.removingDone,
                                removingTotal = ui.removingTotal,
                                contactsFull = contactsFull,
                                memUsed = memUse?.used ?: snapshot.contacts.size,
                                memMax = memUse?.max ?: snapshot.contacts.size,
                                online = snapshot.status == SessionStatus.READY,
                                onStopRemove = actions.onStopRemove,
                                onOpenCleanUp = { ui.cleanUpOpen = true }
                            )
                        }
                    }
                    if (isGroupMode) {
                        items(shownList, key = { it.publicKey }, contentType = { "group_node" }) { node ->
                            GroupNodeRow(
                                node = node,
                                onClickKey = onRowClick
                            )
                        }
                    } else {
                        items(shownList, key = { it.publicKey }, contentType = { "node" }) { node ->
                            val lowKey = node.lowerKey
                            val isYours = lowKey in yoursKeys
                            val isSignedIn = snapshot.logins[lowKey]?.ok == true
                            val isNotOnRadio = lowKey in snapshot.removedContacts
                            val batType = batteryTypesByKey[lowKey]
                            val batMv: Int? = if (isYours) {
                                snapshot.nodeStats[lowKey]?.stats?.batteryMv?.takeIf { it > 0 }
                                    ?: snapshot.telemetry[lowKey]?.readings
                                        ?.firstOrNull { it.channel == 1 && it.type == "voltage" }
                                        ?.value?.let { (it * 1000.0).toInt() }
                                        ?.takeIf { it > 0 }
                            } else null
                            val batPct = if (isYours && batMv != null && batType != "none") {
                                DomainHelpers.batteryPercent(batType ?: "liion", batMv)
                            } else null
                            val batLow = isYours && batMv != null && batType != "none" &&
                                NodeReadingsMath.lowCharge(batMv, batType ?: "liion")
                            val batApprox = batType == null
                            val isPinnedHighlight = pinnedFirst && ((node.flags and 1) != 0)
                            val isSpooler = dev.cm4ker.meshnet.app.model.SpoolerParsers.isNodeSpooler(snapshot, node)
                            val roleLbl = dev.cm4ker.meshnet.app.ui.components.nodeRoleLabel(snapshot, node, LocalOmmeshLang.current)
                            NodeListRow(
                                node = node,
                                selfLat = self?.lat ?: 0.0,
                                selfLon = self?.lon ?: 0.0,
                                selfHasPos = selfHasPos,
                                nowMs = listNowMs,
                                selected = activeProfileKey != null && activeProfileKey.equals(node.publicKey, ignoreCase = true),
                                pinnedHighlight = isPinnedHighlight,
                                picking = ui.picking,
                                picked = node.publicKey in ui.pickedKeys,
                                isYours = isYours,
                                isSpooler = isSpooler,
                                roleLabel = roleLbl,
                                signedIn = isSignedIn,
                                notOnRadio = isNotOnRadio,
                                batteryPct = batPct,
                                batteryLow = batLow,
                                batteryApprox = batApprox,
                                onClickKey = onRowClick,
                                onLongClickKey = onRowLongClick
                            )
                        }
                    }
                    if (!isGroupMode && silentDays != null && hiddenSilentCount > 0) {
                        item(key = "__hidden_silent__") {
                            val spanText = i18n(silentSpanKey(silentDays))
                            val summaryText = if (ui.showSilentTemp) {
                                i18n("mesh.silent.shown", "span" to spanText, count = hiddenSilentCount)
                            } else {
                                i18n("mesh.silent.hidden", "span" to spanText, count = hiddenSilentCount)
                            }
                            val actionText = i18n(if (ui.showSilentTemp) "mesh.silent.hide" else "mesh.silent.show")
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                HorizontalDivider(color = c.border, thickness = 1.dp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = summaryText,
                                        color = c.textMuted,
                                        fontSize = 12.5.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OmmeshButton(
                                        onClick = { ui.showSilentTemp = !ui.showSilentTemp },
                                        size = OmmeshButtonSize.SM
                                    ) {
                                        Text(text = actionText)
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.MeshProfilePullSheet(
    profileContact: ContactRecord,
    snapshot: SessionSnapshot,
    controller: OmmeshController?,
    routingEngine: RoutingEngine?,
    actions: NodeProfileActions,
    profileSheetFracAnim: Animatable<Float, *>,
    profileScrollState: androidx.compose.foundation.ScrollState,
    fullSheetH: Dp,
    fullSheetHPx: Float,
    totalHeightPx: Float,
    profileHalfFrac: Float,
    fullFrac: Float,
    sheetCornerDp: Dp,
    scope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
    onSettle: (Float, Float, Float) -> Unit,
    onSetActiveProfileKey: (String?) -> Unit,
    sidePanelMode: Boolean = false
) {
    val c = LocalOmmeshColors.current
    val profilePlaced = hasValidPosition(profileContact.lat, profileContact.lon)
    if (!sidePanelMode && !profilePlaced) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = (profileSheetFracAnim.value / fullFrac).coerceIn(0f, 1f) * 0.42f
                }
                .background(Color.Black)
                .clickable { onDismiss() }
        )
    }
    val profileNestedScroll = remember(totalHeightPx, profileHalfFrac, fullFrac) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val dy = available.y
                val cur = profileSheetFracAnim.value
                if (dy < 0f && cur < fullFrac - 0.005f) {
                    val next = (cur - dy / totalHeightPx).coerceIn(0f, fullFrac)
                    scope.launch { profileSheetFracAnim.snapTo(next) }
                    return Offset(0f, dy)
                }
                if (dy > 0f && cur < fullFrac - 0.005f) {
                    val next = (cur - dy / totalHeightPx).coerceIn(0f, fullFrac)
                    scope.launch { profileSheetFracAnim.snapTo(next) }
                    return Offset(0f, dy)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f) {
                    val next = (profileSheetFracAnim.value - available.y / totalHeightPx).coerceIn(0f, fullFrac)
                    scope.launch { profileSheetFracAnim.snapTo(next) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val cur = profileSheetFracAnim.value
                if (cur < fullFrac - 0.01f) {
                    onSettle(available.y, profileHalfFrac, fullFrac)
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val cur = profileSheetFracAnim.value
                if (cur < fullFrac - 0.01f) {
                    onSettle(available.y, profileHalfFrac, fullFrac)
                }
                return Velocity.Zero
            }
        }
    }

    val profileSheetShape = c.sheetShape()
    val containerMod = if (sidePanelMode) {
        Modifier
            .fillMaxSize()
            .padding(start = 1.dp)
            .background(c.bg)
    } else {
        Modifier
            .fillMaxWidth()
            .height(fullSheetH)
            .align(Alignment.BottomCenter)
            .graphicsLayer {
                val visPx = profileSheetFracAnim.value * totalHeightPx
                translationY = (fullSheetHPx - visPx).coerceAtLeast(0f)
            }
            .sheetTopScrim(isDark = c.isDark)
    }
    Column(modifier = containerMod) {
        if (!sidePanelMode) {
            // Grab handle pill (tap toggles half <-> full; drag pulls up/down/dismisses!)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.bg, profileSheetShape)
                    .sheetTopBorder(c.border, sheetCornerDp)
                    .pointerInput(totalHeightPx, profileHalfFrac, fullFrac) {
                        var lastDy = 0f
                        detectVerticalDragGestures(
                            onVerticalDrag = { _, dragAmount ->
                                lastDy = dragAmount
                                val next = (profileSheetFracAnim.value - dragAmount / totalHeightPx).coerceIn(0f, fullFrac)
                                scope.launch { profileSheetFracAnim.snapTo(next) }
                            },
                            onDragEnd = { onSettle(lastDy * 60f, profileHalfFrac, fullFrac) }
                        )
                    }
                    .clickable {
                        val next = if (profileSheetFracAnim.value < (profileHalfFrac + fullFrac) / 2f) fullFrac else profileHalfFrac
                        scope.launch { profileSheetFracAnim.animateTo(next, tween(210, easing = FastOutSlowInEasing)) }
                    }
                    .padding(top = 10.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(c.shape(999.dp))
                        .background(c.borderStrong)
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth().background(c.bg)) {
            NodeProfileScreen(
                contact = profileContact,
                selfInfo = snapshot.selfInfo,
                snapshot = snapshot,
                routingEngine = routingEngine,
                login = snapshot.logins[profileContact.publicKey.lowercase()],
                online = snapshot.status == SessionStatus.READY,
                muted = profileContact.conversationId in actions.mutedIds,
                sheetMode = !sidePanelMode,
                mapBeside = true,
                scrollState = profileScrollState,
                scrollModifier = if (sidePanelMode) Modifier else Modifier.nestedScroll(profileNestedScroll),
                onToggleMute = { actions.onToggleMute(profileContact.conversationId) },
                onOpenChat = {
                    val convId = profileContact.conversationId
                    onSetActiveProfileKey(null)
                    actions.onOpenConversation(convId)
                },
                onShowOnMap = null,
                onOpenRoute = routingEngine?.let { engine ->
                    {
                        val pk = profileContact.publicKey
                        actions.onCaptureToolReturnProfile(pk)
                        onSetActiveProfileKey(null)
                        engine.openRoute(pk)
                    }
                },
                onOpenSpan = routingEngine?.let { engine ->
                    {
                        val pk = profileContact.publicKey
                        actions.onCaptureToolReturnProfile(pk)
                        onSetActiveProfileKey(null)
                        engine.openSpan(pk)
                    }
                },
                onOpenNeighbours = {
                    actions.onOpenNodePage(profileContact.publicKey, NodeSubPageKind.NEIGHBOURS)
                },
                onOpenSettings = {
                    actions.onOpenNodePage(profileContact.publicKey, NodeSubPageKind.SETTINGS)
                },
                onOpenAccess = {
                    actions.onOpenNodePage(profileContact.publicKey, NodeSubPageKind.ACCESS)
                },
                onOpenHistory = {
                    actions.onOpenNodePage(profileContact.publicKey, NodeSubPageKind.HISTORY)
                },
                onOpenSensorPush = {
                    actions.onOpenNodePage(profileContact.publicKey, NodeSubPageKind.SENSOR_PUSH)
                },
                onSendLogin = { pwd -> actions.onSendLogin(profileContact.publicKey, pwd) },
                onRelearnReturnPath = { pwd -> actions.onRelearnReturnPath(profileContact.publicKey, pwd) },
                onLogout = { actions.onLogout(profileContact.publicKey) },
                onSendTelemetryReq = { actions.onSendTelemetryReq(profileContact.publicKey) },
                onSendStatusReq = { actions.onSendStatusReq(profileContact.publicKey) },
                onRequestOwnerInfo = { actions.onRequestOwnerInfo(profileContact.publicKey) },
                onRequestNodeMcrs = { actions.onRequestNodeMcrs(profileContact.publicKey) },
                onResetNodeClock = { actions.onResetNodeClock(profileContact.publicKey) },
                onForgetNode = { actions.onForgetNode(profileContact.publicKey) },
                onRestartReadingLine = { line, cb ->
                    actions.onRestartReadingLine(profileContact.publicKey, line, cb)
                },
                onClearNodeReadings = { cb ->
                    actions.onClearNodeReadings(profileContact.publicKey, cb)
                },
                onRestoreNodeReadings = actions.onRestoreNodeReadings,
                onSetFavourite = { fav -> actions.onSetContactFavourite(profileContact.publicKey, fav) },
                onRenameContact = { name -> actions.onRenameContact(profileContact.publicKey, name) },
                onShareContactOverRadio = { actions.onShareContactOverRadio(profileContact.publicKey) },
                onSendCli = { cmd -> actions.onSendCli(profileContact.publicKey, cmd) },
                onOpenConsole = { actions.onOpenConsole(profileContact.publicKey) },
                onResetPath = { actions.onResetContactPath(profileContact.publicKey) },
                onRemoveContact = {
                    actions.onRemoveContact(profileContact.publicKey)
                    onSetActiveProfileKey(null)
                },
                onBack = onDismiss,
                onRequestSensorSeries = controller?.let { ctrl ->
                    { secs -> ctrl.requestSensorSeries(profileContact.publicKey, secs) }
                },
                onWatchSensor = controller?.let { ctrl ->
                    { json -> ctrl.watchSensor(profileContact.publicKey, json) }
                },
                onUnwatchSensor = controller?.let { ctrl ->
                    { ctrl.unwatchSensor(profileContact.publicKey) }
                },
                onRestoreContact = {
                    controller?.restoreContact(profileContact.publicKey)
                },
                onRunOwnCli = controller?.let { ctrl ->
                    { cmd -> ctrl.runOwnCli(cmd) }
                },
                onStartMcspSync = controller?.let { ctrl ->
                    { pk, mode, age -> ctrl.startMcspSync(pk, mode, age) }
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeshSpotMenuSheet(
    spot: LatLon,
    selfInfo: dev.cm4ker.meshnet.app.model.SelfInfo?,
    selfHasPos: Boolean,
    online: Boolean,
    followingPhone: Boolean,
    onOpenLos: () -> Unit,
    onSetPosition: (Double, Double) -> Unit,
    onCopied: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val coordsText = PlaceFormat.coordsText(spot.lat, spot.lon)
    val canMoveRadio = online && !followingPhone
    val moveHint = when {
        !online -> i18n("mesh.spot.connectToMove")
        followingPhone -> i18n("mesh.spot.following")
        else -> null
    }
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
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OmmeshSheetGrab()
            Text(
                text = coordsText,
                color = c.textMuted,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            OmmeshGroup(onSheet = true) {
                OmmeshLinkRow(
                    icon = OmmeshIcons.Chart,
                    label = i18n("mesh.spot.lineOfSight"),
                    hint = if (!selfHasPos) i18n("mesh.spot.noPosition") else null,
                    disabled = !selfHasPos,
                    showChevron = false,
                    onClick = onOpenLos
                )
                OmmeshRowDivider()
                OmmeshLinkRow(
                    icon = OmmeshIcons.Location,
                    label = i18n("mesh.spot.putHere"),
                    hint = moveHint,
                    disabled = !canMoveRadio,
                    showChevron = false,
                    onClick = { onSetPosition(spot.lat, spot.lon) }
                )
            }
            OmmeshGroup(onSheet = true) {
                OmmeshLinkRow(
                    icon = OmmeshIcons.Copy,
                    label = i18n("mesh.spot.copy"),
                    showChevron = false,
                    onClick = {
                        copyToClipboard(context, "coords", coordsText)
                        onCopied()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeshFilterBottomSheet(
    contacts: List<ContactRecord>,
    online: Boolean,
    selfHasPos: Boolean,
    kindFilter: NodeKindFilter,
    silentDays: Int?,
    effectiveSort: NodeSortOrder,
    pinnedFirst: Boolean,
    filterChanged: Boolean,
    canFetchContacts: Boolean,
    onKindFilter: (NodeKindFilter) -> Unit,
    onSilentDays: (Int?) -> Unit,
    onSortOrder: (NodeSortOrder) -> Unit,
    onPinnedFirst: (Boolean) -> Unit,
    onFetchContacts: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val unplaced = remember(contacts) { contacts.count { !hasValidPosition(it.lat, it.lon) } }
    val countNote = i18n("mesh.list.count", count = contacts.size) +
        if (unplaced > 0) " · ${i18n("mesh.list.unplaced", count = unplaced)}" else ""
    val silentOptions = remember(lang) {
        SILENT_DAY_OPTIONS.map { (days, key) ->
            OmmeshSelectOption(
                value = days?.toString() ?: "none",
                label = OmmeshI18n.t(key, lang = lang)
            )
        }
    }
    val silentValue = silentDays?.toString() ?: "none"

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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OmmeshSheetGrab()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = i18n("mesh.filter.title"),
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                OmmeshIconButton(onClick = onDismiss) {
                    OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                }
            }

            // Show: 3-up (whose) over 4-up (node kinds) crisp 32dp tile grid + OmmeshSelectRow for silent duration
            OmmeshGroup(title = i18n("mesh.filter.show"), onSheet = true) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(NodeKindFilter.ALL, NodeKindFilter.FAVOURITES, NodeKindFilter.YOURS).forEach { k ->
                            FilterGridTile(
                                label = i18n(k.labelKey),
                                selected = kindFilter == k,
                                onClick = { onKindFilter(k) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            NodeKindFilter.PEOPLE,
                            NodeKindFilter.REPEATERS,
                            NodeKindFilter.SPOOLERS,
                            NodeKindFilter.ROOMS,
                            NodeKindFilter.SENSORS
                        ).forEach { k ->
                            FilterGridTile(
                                label = i18n(k.labelKey),
                                selected = kindFilter == k,
                                onClick = { onKindFilter(k) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                OmmeshRowDivider()
                OmmeshSelectRow(
                    label = i18n("mesh.silent.label"),
                    hint = i18n("mesh.silent.hint"),
                    value = silentValue,
                    options = silentOptions,
                    onSelect = { picked ->
                        onSilentDays(if (picked == "none") null else picked.toIntOrNull())
                    }
                )
            }

            // Order: crisp 2x2 tile grid (matching .filter-grid.pairs in neighbours.css:494-496)
            OmmeshGroup(
                title = i18n("mesh.filter.order"),
                note = if (!selfHasPos) i18n("mesh.sort.noPosition") else null,
                onSheet = true
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val orderRows = remember {
                        listOf(
                            listOf(NodeSortOrder.RECENT, NodeSortOrder.NEAR),
                            listOf(NodeSortOrder.RELAYS, NodeSortOrder.NAME)
                        )
                    }
                    orderRows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowItems.forEach { o ->
                                val disabled = o == NodeSortOrder.NEAR && !selfHasPos
                                FilterGridTile(
                                    label = i18n(o.labelKey),
                                    selected = effectiveSort == o,
                                    enabled = !disabled,
                                    onClick = { onSortOrder(o) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // Group 3: Pinned switch (separate group matching Mesh.tsx:270-272)
            OmmeshGroup(onSheet = true) {
                OmmeshSwitchRow(
                    label = i18n("mesh.sort.pinned"),
                    hint = i18n(if (pinnedFirst) "mesh.sort.pinnedOn" else "mesh.sort.pinnedOff"),
                    checked = pinnedFirst,
                    onCheckedChange = onPinnedFirst
                )
            }

            // Group 4: Fetch contacts & Reset (separate group with countNote matching Mesh.tsx:273-285)
            if (canFetchContacts || filterChanged) {
                OmmeshGroup(note = countNote, onSheet = true) {
                    if (canFetchContacts) {
                        OmmeshActionRow(
                            label = i18n("mesh.fetch"),
                            icon = OmmeshIcons.Refresh,
                            disabled = !online,
                            onClick = onFetchContacts
                        )
                    }
                    if (filterChanged) {
                        if (canFetchContacts) OmmeshRowDivider()
                        OmmeshActionRow(
                            label = i18n("mesh.filter.reset"),
                            onClick = onReset
                        )
                    }
                }
            } else {
                Text(
                    text = countNote,
                    color = c.textFaint,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
            }
        }
    }
}

@Composable
private fun MeshMemoryStrip(
    removingDone: Int,
    removingTotal: Int,
    contactsFull: Boolean,
    memUsed: Int,
    memMax: Int,
    online: Boolean,
    onStopRemove: () -> Unit,
    onOpenCleanUp: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(10.dp)
    if (removingTotal > 0) {
        val frac = (removingDone.toFloat() / removingTotal.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)
                .clip(shape)
                .background(c.panel)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = i18n("mesh.memory.removing", "done" to removingDone, "total" to removingTotal),
                    color = c.text,
                    fontSize = 12.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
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
                            .fillMaxHeight()
                            .background(c.accent)
                    )
                }
            }
            Text(
                text = i18n("mesh.memory.stop"),
                color = c.accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(c.shape(4.dp))
                    .clickable(onClick = onStopRemove)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
    } else {
        val isFull = contactsFull || memUsed >= memMax.coerceAtLeast(1)
        val stripBg = if (isFull) c.dangerSubtle else c.warningSubtle
        val barColor = if (isFull) c.danger else c.warning
        val frac = if (memMax > 0) (memUsed.toFloat() / memMax.toFloat()).coerceIn(0f, 1f) else 1f
        val stripText = if (isFull) {
            i18n("mesh.memory.full")
        } else {
            i18n("mesh.memory.use", "used" to memUsed, "max" to memMax)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)
                .clip(shape)
                .background(stripBg)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = stripText,
                    color = c.text,
                    fontSize = 12.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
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
                            .fillMaxHeight()
                            .background(barColor)
                    )
                }
            }
            Text(
                text = i18n("mesh.memory.cleanUp"),
                color = c.accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .alpha(if (online) 1f else 0.5f)
                    .clip(c.shape(4.dp))
                    .clickable(enabled = online, onClick = onOpenCleanUp)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeshCleanUpSheet(
    snapshot: SessionSnapshot,
    savedPasswordKeys: Set<String>,
    busy: Boolean,
    onRemoveKeys: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val online = snapshot.status == SessionStatus.READY
    val radioKey = snapshot.selfInfo?.publicKey
    val defaultDays = remember(radioKey) { TidyRuleManager.getTidyDays(radioKey) ?: 30 }

    var days by remember { mutableIntStateOf(defaultDays) }
    var reviewOpen by remember { mutableStateOf(false) }
    var dayPickerOpen by remember { mutableStateOf(false) }

    // Freeze plan when sheet opens or days changes so rows do not jump under a finger (exact CleanUp.tsx:56)
    val plan = remember(days, radioKey) {
        TidyRuleManager.computePlan(snapshot, savedPasswordKeys, days, System.currentTimeMillis())
    }
    var picked by remember(plan) { mutableStateOf(plan.remove.map { it.publicKey }.toSet()) }

    fun toggleKey(pk: String) {
        picked = if (pk in picked) picked - pk else picked + pk
    }

    val pickedChats = remember(plan, picked) {
        plan.kept.filter { it.reason == KeepReason.CHAT && it.contact.publicKey in picked }
    }
    val totalCount = plan.remove.size + plan.kept.size
    val n = picked.size

    val byKindSummary = remember(plan.remove, lang) {
        listOf(
            1 to "contacts.count.people",
            2 to "contacts.count.repeaters",
            3 to "contacts.count.rooms",
            4 to "contacts.count.sensors"
        ).mapNotNull { (type, key) ->
            val cnt = plan.remove.count { it.type == type }
            if (cnt > 0) OmmeshI18n.t(key, count = cnt, lang = lang) else null
        }.joinToString(" · ")
    }
    val keptWhyText = remember(plan.kept, lang) {
        plan.kept.map {
            when (it.reason) {
                KeepReason.FAVOURITE -> OmmeshI18n.t("contacts.keepWhy.favourite", lang = lang)
                KeepReason.YOURS -> OmmeshI18n.t("contacts.keepWhy.yours", lang = lang)
                KeepReason.CHAT -> OmmeshI18n.t("contacts.keepWhy.chat", lang = lang)
            }
        }.distinct().joinToString(", ")
    }

    val title = if (n > 0) {
        i18n("contacts.cleanUp.removeNodes", count = n)
    } else {
        i18n("contacts.cleanUp.title")
    }
    val leadNote = when {
        days == 0 && totalCount > 0 -> i18n("contacts.cleanUp.allKept")
        days == 0 -> i18n("contacts.cleanUp.noneKept")
        totalCount > 0 -> i18n("contacts.cleanUp.notHeardOver", count = days)
        else -> i18n("contacts.cleanUp.allHeard", count = days)
    }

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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OmmeshSheetGrab()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                OmmeshIconButton(onClick = onDismiss) {
                    OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                }
            }

            Text(
                text = leadNote,
                color = c.textMuted,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            if (byKindSummary.isNotBlank()) {
                Text(
                    text = byKindSummary,
                    color = c.text,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            OmmeshGroup(onSheet = true) {
                OmmeshLinkRow(
                    label = i18n("contacts.cleanUp.notHeardFor"),
                    value = if (days == 0) i18n("contacts.cleanUp.everyone") else i18n("contacts.days", count = days),
                    onClick = { dayPickerOpen = true }
                )
                if (totalCount > 0) {
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        label = i18n(if (reviewOpen) "contacts.cleanUp.hide" else "contacts.cleanUp.review"),
                        value = totalCount.toString(),
                        onClick = { reviewOpen = !reviewOpen }
                    )
                }
            }

            // Full scrollable review list (NO .take(25) truncation — LazyColumn renders all candidates smoothly!)
            if (reviewOpen && totalCount > 0) {
                val nowMs = remember(plan) { System.currentTimeMillis() }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .padding(horizontal = 12.dp)
                        .clip(c.shape(10.dp))
                        .background(c.bg)
                ) {
                    if (plan.remove.isNotEmpty()) {
                        item(key = "__hdr_remove__") {
                            Text(
                                text = (if (days == 0) i18n("contacts.cleanUp.allNodes") else i18n("contacts.cleanUp.notHeardDays", count = days)).uppercase(),
                                color = c.textFaint,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                        items(plan.remove, key = { "rm:${it.publicKey}" }) { ct ->
                            CleanUpPickRow(
                                contact = ct,
                                reason = null,
                                checked = ct.publicKey in picked,
                                nowMs = nowMs,
                                onToggle = { toggleKey(ct.publicKey) }
                            )
                            OmmeshRowDivider()
                        }
                    }
                    if (plan.kept.isNotEmpty()) {
                        item(key = "__hdr_kept__") {
                            Text(
                                text = i18n("contacts.cleanUp.kept").uppercase(),
                                color = c.textFaint,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                        items(plan.kept, key = { "kp:${it.contact.publicKey}" }) { kc ->
                            CleanUpPickRow(
                                contact = kc.contact,
                                reason = kc.reason,
                                checked = kc.contact.publicKey in picked,
                                nowMs = nowMs,
                                onToggle = { toggleKey(kc.contact.publicKey) }
                            )
                            OmmeshRowDivider()
                        }
                    }
                }
            }

            if (plan.kept.isNotEmpty()) {
                val keptCountStr = i18n("contacts.cleanUp.keptCount", "count" to plan.kept.size)
                Text(
                    text = i18n("contacts.cleanUp.keptWhy", "kept" to keptCountStr, "why" to keptWhyText),
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            if (pickedChats.isNotEmpty()) {
                val warnText = if (pickedChats.size == 1) {
                    val ct = pickedChats[0].contact
                    i18n("contacts.cleanUp.chatWarnOne", "name" to ct.name.ifBlank { ct.publicKey.take(12) })
                } else {
                    i18n("contacts.cleanUp.chatWarnMany")
                }
                Text(
                    text = warnText,
                    color = c.danger,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                OmmeshButton(
                    onClick = {
                        val orderedKeys = (plan.remove + plan.kept.map { it.contact })
                            .map { it.publicKey }
                            .filter { it in picked }
                        onRemoveKeys(orderedKeys)
                    },
                    variant = OmmeshButtonVariant.DANGER,
                    size = OmmeshButtonSize.LG,
                    enabled = n > 0 && online && !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (n > 0) i18n("contacts.cleanUp.removeCount", "count" to n) else i18n("contacts.cleanUp.nothing"),
                        color = if (n > 0 && online && !busy) c.danger else c.textFaint,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }

    if (dayPickerOpen) {
        ModalBottomSheet(
            onDismissRequest = { dayPickerOpen = false },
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
                    text = i18n("contacts.cleanUp.notHeardFor"),
                    color = c.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
                Spacer(Modifier.height(8.dp))
                OmmeshGroup(onSheet = true) {
                    val options = TidyRuleManager.TIDY_DAY_OPTIONS + 0
                    options.forEachIndexed { idx, d ->
                        if (idx > 0) OmmeshRowDivider()
                        OmmeshChoiceRow(
                            label = if (d == 0) i18n("contacts.cleanUp.everyone") else i18n("contacts.days", count = d),
                            checked = days == d,
                            onSelect = {
                                days = d
                                dayPickerOpen = false
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CleanUpPickRow(
    contact: ContactRecord,
    reason: KeepReason?,
    checked: Boolean,
    nowMs: Long,
    onToggle: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val name = contact.name.ifBlank { contact.publicKey.take(12) }
    val heardSec = TidyRuleManager.lastWordMs(contact, nowMs) / 1000L
    val whenStr = if (heardSec > 0L) formatAgo(heardSec, nowMs) else ""
    val sub = if (reason != null) "${nodeKindRu(contact.type)} · ${i18n(reason.i18nKey)}" else nodeKindRu(contact.type)
    val checkShape = c.shape(4.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Compact 18dp custom checkbox matching `.cleanup-row > input` in contacts.css:94-99
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(checkShape)
                .background(if (checked) c.accent else Color.Transparent)
                .border(1.5.dp, if (checked) c.accent else c.textMuted, checkShape),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                OmmeshIcon(OmmeshIcons.Check, tint = c.accentContrast, size = 12.dp)
            }
        }
        OmmeshAvatar(name = name, size = 32.dp, nodeType = contact.type)
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = name,
                    color = c.text,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (whenStr.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(whenStr, color = c.textFaint, fontSize = 11.sp)
                }
            }
            Text(sub, color = c.textMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SurveyScaleBar(
    camera: MapCameraState,
    bottomOffsetPxProvider: () -> Float,
    alphaProvider: () -> Float = { 1f },
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val mPerDp = (156_543.03392 * abs(cos(Math.toRadians(camera.lat))).coerceAtLeast(0.05)) / 2.0.pow(camera.zoom)
    val barSpec = geoScaleBar(mPerDp, 96.0)
    val barLabel = formatRoundDistanceRu(barSpec.metres / 1000.0)
    Column(
        modifier = modifier
            .graphicsLayer {
                translationY = -bottomOffsetPxProvider()
                alpha = alphaProvider()
            }
            .padding(start = 12.dp)
            .clip(c.shape(4.dp))
            .background(c.bg.copy(alpha = 0.80f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = barLabel,
            color = c.text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        )
        Box(
            modifier = Modifier
                .width(barSpec.px.dp)
                .height(4.dp)
                .background(c.bg.copy(alpha = 0.75f), c.shape(2.dp))
                .border(1.dp, c.text, c.shape(2.dp))
        )
    }
}

@Composable
private fun MapHoldWordPill(text: String) {
    val c = LocalOmmeshColors.current
    Surface(
        color = OmmeshSharedTokens.toastBg,
        shape = c.shape(8.dp),
        shadowElevation = 6.dp
    ) {
        Text(
            text = text,
            color = OmmeshSharedTokens.toastText,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun CompassMapControlButton(
    camera: MapCameraState,
    onResetNorth: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val b = camera.bearing
    if (abs(b) >= 0.5) {
        MapControlButton(
            icon = OmmeshIcons.Compass,
            active = false,
            iconTintOverride = c.danger,
            iconRotationDeg = (-b).toFloat(),
            onClick = onResetNorth
        )
    }
}

@Composable
private fun MapControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    loading: Boolean = false,
    iconTintOverride: Color? = null,
    iconRotationDeg: Float = 0f,
    onClick: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(10.dp)
    Box(
        modifier = Modifier
            .size(38.dp)
            .shadow(3.dp, shape, clip = false)
            .clip(shape)
            .background(c.bg.copy(alpha = 0.92f))
            .border(1.dp, c.borderStrong, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = if (active) c.accent else c.textMuted
            )
        } else {
            OmmeshIcon(
                icon,
                tint = iconTintOverride ?: if (active) c.accent else c.text,
                size = 18.dp,
                modifier = if (iconRotationDeg != 0f) Modifier.graphicsLayer { rotationZ = iconRotationDeg } else Modifier
            )
        }
    }
}

/**
 * 1-to-1 port of `HearsButton` in `apps/web/src/components/MapView.tsx:393-457`:
 * Tap opens/closes the "Who hears me" sheet (sends nothing on its own).
 * Holding for 250 ms reveals a red ring closing over 700 ms and a dark pill beside it;
 * holding until the ring closes immediately starts a coverage survey.
 */
@Composable
private fun HearsMapControlButton(
    active: Boolean,
    recording: Boolean,
    canHoldStartSurvey: Boolean,
    onTap: () -> Unit,
    onHoldDone: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val scope = rememberCoroutineScope()
    var holding by remember { mutableStateOf(false) }
    val ringProgress = remember { Animatable(0f) }
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnHoldDone by rememberUpdatedState(onHoldDone)
    val latestCanHold by rememberUpdatedState(canHoldStartSurvey)

    val recAlpha = if (recording) {
        rememberInfiniteTransition(label = "mapRec").animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(tween(1_000), RepeatMode.Reverse),
            label = "mapRecAlpha"
        ).value
    } else 1f

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (holding) {
            MapHoldWordPill(text = i18n("tools.survey.holdWord"))
        }
        Box(
            modifier = Modifier
                .size(38.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        var fired = false
                        val holdJob = if (latestCanHold) {
                            scope.launch {
                                delay(250L)
                                holding = true
                                ringProgress.snapTo(0f)
                                ringProgress.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(durationMillis = 700, easing = LinearEasing)
                                )
                                fired = true
                                holding = false
                                ringProgress.snapTo(0f)
                                latestOnHoldDone()
                            }
                        } else null
                        val up = waitForUpOrCancellation()
                        holdJob?.cancel()
                        holding = false
                        scope.launch { ringProgress.snapTo(0f) }
                        if (up != null && !fired) {
                            latestOnTap()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val btnShape = c.shape(10.dp)
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .shadow(3.dp, btnShape, clip = false)
                    .clip(btnShape)
                    .background(c.bg.copy(alpha = 0.92f))
                    .border(1.dp, c.borderStrong, btnShape),
                contentAlignment = Alignment.Center
            ) {
                OmmeshIcon(OmmeshIcons.Waves, tint = if (active) c.accent else c.text, size = 18.dp)
                if (recording) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 5.dp, end = 5.dp)
                            .size(9.dp)
                            .alpha(recAlpha)
                            .clip(CircleShape)
                            .background(c.bg)
                            .padding(1.5.dp)
                            .clip(CircleShape)
                            .background(c.danger)
                    )
                }
            }
            if (holding) {
                Canvas(modifier = Modifier.requiredSize(50.dp)) {
                    val strokeW = 3.dp.toPx()
                    val pad = strokeW / 2f
                    drawArc(
                        color = c.danger,
                        startAngle = -90f,
                        sweepAngle = 360f * ringProgress.value.coerceIn(0f, 1f),
                        useCenter = false,
                        topLeft = Offset(pad, pad),
                        size = androidx.compose.ui.geometry.Size(size.width - strokeW, size.height - strokeW),
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveFilterClearChip(
    label: String,
    onClear: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(999.dp)
    Row(
        modifier = Modifier
            .heightIn(min = 28.dp)
            .clip(shape)
            .background(c.accentSubtle)
            .clickable(onClick = onClear)
            .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            color = c.accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        OmmeshIcon(OmmeshIcons.Close, tint = c.accent, size = 12.dp)
    }
}

@Composable
private fun FilterGridTile(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val shape = c.shape(8.dp)
    Box(
        modifier = modifier
            .heightIn(min = 32.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(if (selected) c.accentSubtle else Color.Transparent)
            .border(1.dp, if (selected) c.accent else c.borderStrong, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) c.accent else c.textMuted,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun GroupNodeRow(
    node: ContactRecord,
    onClickKey: (String) -> Unit
) {
    val c = LocalOmmeshColors.current
    val pk = node.publicKey
    val displayName = remember(node.name, pk) { node.name.ifBlank { pk.take(10) } }
    val avatarName = remember(node.name, pk) { node.name.ifBlank { pk.take(8) } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onClickKey(pk) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OmmeshAvatar(name = avatarName, size = 32.dp, nodeType = node.type)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = displayName,
                color = c.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = nodeKindRu(node.type),
                color = c.textMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NodeListRow(
    node: ContactRecord,
    selfLat: Double,
    selfLon: Double,
    selfHasPos: Boolean,
    nowMs: Long,
    selected: Boolean = false,
    pinnedHighlight: Boolean = false,
    picking: Boolean = false,
    picked: Boolean = false,
    isYours: Boolean = false,
    isSpooler: Boolean = false,
    roleLabel: String? = null,
    signedIn: Boolean = false,
    notOnRadio: Boolean = false,
    batteryPct: Int? = null,
    batteryLow: Boolean = false,
    batteryApprox: Boolean = false,
    onClickKey: (String) -> Unit,
    onLongClickKey: (String) -> Unit = {}
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val density = LocalDensity.current
    val isFav = (node.flags and 1) != 0
    val pk = node.publicKey
    val displayName = remember(node.name, pk) { node.name.ifBlank { pk.take(10) } }
    val avatarName = remember(node.name, pk) { node.name.ifBlank { pk.take(8) } }
    val heardMs = remember(node.lastAdvert, node.lastMod, node.lastHeardAt) { computeHeardAtMs(node) }
    val agoStr = remember(heardMs, nowMs) {
        if (heardMs != null && heardMs > 0L) formatAgo(heardMs / 1000L, nowMs) else ""
    }
    val routeHops = remember(isYours, node.outPathLen) {
        if (isYours) null else routeHopsCount(node.outPathLen)
    }
    val routeA11y = remember(routeHops, lang) {
        when (routeHops) {
            null -> null
            0 -> OmmeshI18n.t("mesh.hops.direct", lang = lang)
            else -> OmmeshI18n.t("tools.viaRelays", count = routeHops, lang = lang)
        }
    }
    val subtitle = remember(
        node.type, roleLabel, node.lat, node.lon,
        selfLat, selfLon, selfHasPos,
        notOnRadio, isYours, signedIn,
        batteryPct, batteryLow, batteryApprox,
        c.textMuted, c.warning, lang
    ) {
        val kindText = roleLabel ?: nodeKindRu(node.type)
        buildAnnotatedString {
            if (isYours) {
                withStyle(SpanStyle(color = c.textMuted)) {
                    append(kindText)
                    append(" · ")
                    append(OmmeshI18n.t(if (signedIn) "mesh.row.signedIn" else "mesh.row.notSignedIn", lang = lang))
                }
                if (batteryPct != null) {
                    withStyle(SpanStyle(color = c.textMuted)) { append(" · ") }
                    if (batteryLow) {
                        appendInlineContent("batAlert", "!")
                    }
                    val pctVal = if (batteryApprox) {
                        OmmeshI18n.t("radio.readings.about", "value" to batteryPct, lang = lang)
                    } else {
                        batteryPct.toString()
                    }
                    withStyle(
                        SpanStyle(
                            color = if (batteryLow) c.warning else c.textMuted,
                            fontWeight = if (batteryLow) FontWeight.Medium else FontWeight.Normal
                        )
                    ) {
                        append(OmmeshI18n.t("mesh.row.charge", "value" to pctVal, lang = lang))
                    }
                }
            } else {
                val distStr = if (!notOnRadio && selfHasPos && hasValidPosition(node.lat, node.lon)) {
                    val km = distanceKm(selfLat, selfLon, node.lat, node.lon)
                    val dir = bearingCompassRu(selfLat, selfLon, node.lat, node.lon)
                    OmmeshI18n.t("mesh.whereFrom", "distance" to formatDistanceRu(km), "direction" to dir, lang = lang)
                } else null
                withStyle(SpanStyle(color = c.textMuted)) {
                    append(kindText)
                }
                if (notOnRadio) {
                    withStyle(SpanStyle(color = c.textMuted)) { append(" · ") }
                    withStyle(SpanStyle(color = c.warning)) { append(OmmeshI18n.t("mesh.row.notOnRadio", lang = lang)) }
                } else if (distStr != null) {
                    withStyle(SpanStyle(color = c.textMuted)) {
                        append(" · ")
                        append(distStr)
                    }
                }
            }
        }
    }
    val inlineAlertContent = remember(c.warning, density) {
        val iconW = with(density) { 14.dp.toSp() }
        val iconH = with(density) { 12.dp.toSp() }
        mapOf(
            "batAlert" to InlineTextContent(
                Placeholder(width = iconW, height = iconH, placeholderVerticalAlign = PlaceholderVerticalAlign.Center)
            ) {
                Box(modifier = Modifier.padding(end = 2.dp), contentAlignment = Alignment.CenterStart) {
                    OmmeshIcon(OmmeshIcons.Alert, tint = c.warning, size = 11.dp)
                }
            }
        )
    }

    val rowBg = when {
        picked -> c.accentSubtle
        selected && !picking -> c.selected
        pinnedHighlight -> c.panel.copy(alpha = 0.72f)
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .background(rowBg)
            .combinedClickable(
                onClick = { onClickKey(pk) },
                onLongClick = { onLongClickKey(pk) }
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (picking) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (picked) c.accent else Color.Transparent)
                    .border(1.5.dp, if (picked) c.accent else c.textMuted, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (picked) {
                    OmmeshIcon(OmmeshIcons.Check, tint = c.accentContrast, size = 13.dp)
                }
            }
        }
        OmmeshAvatar(
            name = avatarName,
            size = 40.dp,
            nodeType = node.type,
            spooler = isSpooler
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
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = displayName,
                        color = c.text,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isFav) {
                        OmmeshIcon(OmmeshIcons.StarFilled, tint = c.warning, size = 11.dp)
                    }
                }
                if (agoStr.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = agoStr,
                        color = c.textMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = subtitle,
                    inlineContent = inlineAlertContent,
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (routeHops != null) {
                    val isDirect = routeHops == 0
                    val routeTint = if (isDirect) c.success else c.accent
                    Row(
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            if (routeA11y != null) contentDescription = routeA11y
                        },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.5.dp)
                    ) {
                        OmmeshIcon(
                            imageVector = if (isDirect) OmmeshIcons.Direct else OmmeshIcons.RelayMini,
                            tint = routeTint,
                            size = 13.dp
                        )
                        Text(
                            text = if (isDirect) OmmeshI18n.t("mesh.hops.direct", lang = lang) else routeHops.toString(),
                            color = routeTint,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                            style = if (isDirect) LocalTextStyle.current else LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

private enum class MapNodeFreshness { FRESH, AGING, STALE }

private fun mapNodeFreshness(type: Int, heardAgeSec: Long): MapNodeFreshness {
    val freshSec = if (type == 2) 6L * 3600L else 3600L
    val daySec = if (type == 2) 48L * 3600L else 24L * 3600L
    return when {
        heardAgeSec <= freshSec -> MapNodeFreshness.FRESH
        heardAgeSec <= daySec -> MapNodeFreshness.AGING
        else -> MapNodeFreshness.STALE
    }
}

private fun mapGroupSizeDp(count: Int): Float = when {
    count < 10 -> 32f
    count < 100 -> 38f
    else -> 44f
}

/**
 * Exact equivalent of `apps/web/src/lib/nodeCanvas.ts#pinScale`:
 * Web MapLibre uses 512px world tiles while Android uses 256dp tiles (`zoom_web = zoom_android - 1`),
 * so pins shrink to 50% at city level (`zoom <= 11`) and scale smoothly up to 100% by `zoom >= 14`.
 */
private fun mapPinScale(androidZoom: Double): Float =
    (0.5 + ((androidZoom - 1.0) - 10.0) / 6.0).toFloat().coerceIn(0.5f, 1.0f)

private class PlacedMapNode(
    val contact: ContactRecord,
    val lowerKey: String,
    val name: String,
    val mercatorY: Double,
    val labelOrder: Int
)

private class MapDrawnItem(
    val x: Float,
    val y: Float,
    val r: Float,
    val isSelected: Boolean,
    val single: PlacedMapNode?,
    val group: List<ContactRecord>?
) {
    val isGroup: Boolean get() = group != null && group.size > 1
    val labelOrder: Int get() = single?.labelOrder ?: Int.MAX_VALUE
}

/**
 * Allocation-free flat spatial grid for O(1) map label collision checks (`Boxes` in `nodeCanvas.ts`).
 * Stores box bounds in parallel primitive `FloatArray`s and cell lists as a flat linked list over a
 * small `(cols * rows)` viewport grid (zero `MapLabelBox` / `Long` / `HashMap` allocations per frame).
 */
private class MapLabelGrid(private val cellSize: Float) {
    private val invCell = 1f / cellSize
    private var cols = 1
    private var rows = 1
    private var heads = IntArray(1) { -1 }

    private var bx0 = FloatArray(256)
    private var by0 = FloatArray(256)
    private var bx1 = FloatArray(256)
    private var by1 = FloatArray(256)
    private var boxCount = 0

    private var entryBox = IntArray(512)
    private var entryNext = IntArray(512)
    private var entryCount = 0

    fun reset(viewW: Float, viewH: Float) {
        val wantCols = (kotlin.math.ceil((viewW * invCell).toDouble()).toInt() + 2).coerceAtLeast(2)
        val wantRows = (kotlin.math.ceil((viewH * invCell).toDouble()).toInt() + 2).coerceAtLeast(2)
        val total = wantCols * wantRows
        if (heads.size < total) {
            heads = IntArray(total) { -1 }
        } else {
            heads.fill(-1, 0, total)
        }
        cols = wantCols
        rows = wantRows
        boxCount = 0
        entryCount = 0
    }

    private fun clampCol(v: Float): Int {
        val c = kotlin.math.floor((v * invCell).toDouble()).toInt() + 1
        return c.coerceIn(0, cols - 1)
    }

    private fun clampRow(v: Float): Int {
        val r = kotlin.math.floor((v * invCell).toDouble()).toInt() + 1
        return r.coerceIn(0, rows - 1)
    }

    fun add(x0: Float, y0: Float, x1: Float, y1: Float) {
        val id = boxCount
        if (id >= bx0.size) {
            val next = bx0.size * 2
            bx0 = bx0.copyOf(next)
            by0 = by0.copyOf(next)
            bx1 = bx1.copyOf(next)
            by1 = by1.copyOf(next)
        }
        bx0[id] = x0
        by0[id] = y0
        bx1[id] = x1
        by1[id] = y1
        boxCount = id + 1

        val c0 = clampCol(x0)
        val c1 = clampCol(x1)
        val r0 = clampRow(y0)
        val r1 = clampRow(y1)
        for (ry in r0..r1) {
            val rowOff = ry * cols
            for (cx in c0..c1) {
                val cell = rowOff + cx
                val e = entryCount
                if (e >= entryBox.size) {
                    val next = entryBox.size * 2
                    entryBox = entryBox.copyOf(next)
                    entryNext = entryNext.copyOf(next)
                }
                entryBox[e] = id
                entryNext[e] = heads[cell]
                heads[cell] = e
                entryCount = e + 1
            }
        }
    }

    fun hits(x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        val c0 = clampCol(x0)
        val c1 = clampCol(x1)
        val r0 = clampRow(y0)
        val r1 = clampRow(y1)
        for (ry in r0..r1) {
            val rowOff = ry * cols
            for (cx in c0..c1) {
                var e = heads[rowOff + cx]
                while (e >= 0) {
                    val id = entryBox[e]
                    if (x0 < bx1[id] && x1 > bx0[id] && y0 < by1[id] && y1 > by0[id]) return true
                    e = entryNext[e]
                }
            }
        }
        return false
    }
}

private val DRAWN_ITEM_Z_COMPARATOR = Comparator<MapDrawnItem> { a, b ->
    if (a.isSelected != b.isSelected) {
        if (a.isSelected) 1 else -1
    } else {
        a.y.compareTo(b.y)
    }
}

private val LABEL_ORDER_COMPARATOR = Comparator<MapDrawnItem> { a, b ->
    a.labelOrder.compareTo(b.labelOrder)
}

private data class MapPinGlyph(val text: String, val isEmoji: Boolean)

private data class MapPinLabel(
    val item: MapDrawnItem,
    val contact: ContactRecord,
    val name: String,
    val whenText: String,
    val freshness: MapNodeFreshness,
    val left: Float,
    val nameWidth: Float
)

private class SurveyHexDrawCache {
    var surveyId: String? = null
    var pointCount: Int = -1
    var onlyKey: String? = null
    var sizeM: Double = -1.0
    var tiles: List<dev.cm4ker.meshnet.app.location.SurveyHexTile> = emptyList()

    var cellLat: Double = Double.NaN
    var cellLon: Double = Double.NaN
    var cellSizeM: Double = -1.0
    var curCell: dev.cm4ker.meshnet.app.location.SurveyHexCell? = null

    var commLevel: dev.cm4ker.meshnet.app.location.CommunityLevel? = null
    var commOnlyReq: String? = null
    var commOnlyEffective: String? = null
}

/**
 * Async pre-rasterized 256x256 Mercator tile cache for honeycomb coverage overlays.
 *
 * Rasterizes each visible 256dp Mercator tile off the UI thread (`Dispatchers.Default`) into a
 * compact `256x256` `ARGB_8888` bitmap (256 KB, 4x less GPU texture bandwidth than 512px) and
 * crops cached ancestor tiles during zoom transitions, eliminating UI-thread stalls on mid-range
 * GPUs (e.g., Mali-G71) while keeping crisp anti-aliased fills and borders.
 */
private class HexTileLayerCache(private val scope: kotlinx.coroutines.CoroutineScope) {
    companion object {
        private const val TILE_PX = 256
        private const val MAX_TILES = 36
        private val HEX_DX = FloatArray(6) { k -> cos(k * (PI / 3.0)).toFloat() }
        private val HEX_DY = FloatArray(6) { k -> (-sin(k * (PI / 3.0))).toFloat() }
    }

    /** Coalesced redraw counter read ONLY inside Canvas draw scope (zero recompositions). */
    val tileVersion = mutableIntStateOf(0)
    private val bumpPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)

    private var sigIdentity: Any? = null
    private var sigInt: Int = 0
    private var sigOnly: String? = null
    private var sigDimBits: Int = 0
    private var sigThemeHash: Int = 0

    private val tiles = android.util.LruCache<Long, android.graphics.Bitmap>(MAX_TILES)
    private val emptyTiles = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val inFlight = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()

    private val blitPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val tileDst = android.graphics.RectF()
    private val tileSrc = android.graphics.Rect()

    fun clear() {
        generation.incrementAndGet()
        tiles.evictAll()
        emptyTiles.clear()
        inFlight.clear()
        sigIdentity = null
    }

    private fun scheduleRedraw() {
        if (bumpPending.compareAndSet(false, true)) {
            scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                delay(16L)
                bumpPending.set(false)
                tileVersion.intValue += 1
            }
        }
    }

    private fun ensureSignature(identity: Any, sigCount: Int, onlyKey: String?, dim: Float, toneArgbs: IntArray): Int {
        val dimBits = dim.toBits()
        var th = 17
        for (t in 0 until 4) th = th * 31 + toneArgbs[t]
        if (sigIdentity !== identity || sigInt != sigCount || sigOnly != onlyKey || sigDimBits != dimBits || sigThemeHash != th) {
            generation.incrementAndGet()
            tiles.evictAll()
            emptyTiles.clear()
            inFlight.clear()
            sigIdentity = identity
            sigInt = sigCount
            sigOnly = onlyKey
            sigDimBits = dimBits
            sigThemeHash = th
        }
        return generation.get()
    }

    private fun packKey(cellM: Int, tileZ: Int, tx: Int, ty: Int): Long =
        ((cellM.toLong() and 0xFFFFL) shl 44) or
            ((tileZ.toLong() and 0x1FL) shl 38) or
            ((tx.toLong() and 0x7FFFFL) shl 19) or
            (ty.toLong() and 0x7FFFFL)

    fun drawCommunityTiles(
        canvas: android.graphics.Canvas,
        coverage: CommunityCoverage,
        lvl: dev.cm4ker.meshnet.app.location.CommunityLevel,
        onlyKey: String?,
        dim: Float,
        toneArgbs: IntArray,
        w: Float,
        h: Float,
        visibleBottomPx: Float,
        camMx: Double,
        camMy: Double,
        mapZoom: Double,
        density: Float,
        bearingDeg: Double
    ) {
        val gen = ensureSignature(coverage, 0, onlyKey, dim, toneArgbs)
        val tonesCopy = toneArgbs.copyOf()
        val cells = lvl.cells
        drawTiled(
            canvas = canvas,
            gen = gen,
            cellM = lvl.cellM.toDouble(),
            cellMKey = lvl.cellM,
            w = w,
            h = h,
            visibleBottomPx = visibleBottomPx,
            camMx = camMx,
            camMy = camMy,
            mapZoom = mapZoom,
            density = density,
            bearingDeg = bearingDeg
        ) { tileZ, wrapTx, ty, rTileAtEquator ->
            rasterizeCommunityTile(
                cells = cells,
                onlyKey = onlyKey,
                tileZ = tileZ,
                wrapTx = wrapTx,
                ty = ty,
                rTileAtEquator = rTileAtEquator,
                toneArgbs = tonesCopy,
                fillAlpha = 0.24f * dim,
                strokeAlpha = 0.65f * dim,
                strokeWidthPx = 1.0f * (TILE_PX / 256f)
            )
        }
    }

    fun drawSurveyTiles(
        canvas: android.graphics.Canvas,
        surveyId: String,
        tilesList: List<dev.cm4ker.meshnet.app.location.SurveyHexTile>,
        cellSizeM: Double,
        onlyKey: String?,
        toneArgbs: IntArray,
        w: Float,
        h: Float,
        visibleBottomPx: Float,
        camMx: Double,
        camMy: Double,
        mapZoom: Double,
        density: Float,
        bearingDeg: Double
    ) {
        val gen = ensureSignature(tilesList, surveyId.hashCode() * 31 + tilesList.size, onlyKey, 1f, toneArgbs)
        val tonesCopy = toneArgbs.copyOf()
        drawTiled(
            canvas = canvas,
            gen = gen,
            cellM = cellSizeM,
            cellMKey = cellSizeM.toInt(),
            w = w,
            h = h,
            visibleBottomPx = visibleBottomPx,
            camMx = camMx,
            camMy = camMy,
            mapZoom = mapZoom,
            density = density,
            bearingDeg = bearingDeg
        ) { tileZ, wrapTx, ty, rTileAtEquator ->
            rasterizeSurveyTile(
                tilesList = tilesList,
                tileZ = tileZ,
                wrapTx = wrapTx,
                ty = ty,
                rTileAtEquator = rTileAtEquator,
                toneArgbs = tonesCopy,
                fillAlpha = 0.30f,
                strokeAlpha = 0.72f,
                strokeWidthPx = 1.2f * (TILE_PX / 256f)
            )
        }
    }

    private fun drawTiled(
        canvas: android.graphics.Canvas,
        gen: Int,
        cellM: Double,
        cellMKey: Int,
        w: Float,
        h: Float,
        visibleBottomPx: Float,
        camMx: Double,
        camMy: Double,
        mapZoom: Double,
        density: Float,
        bearingDeg: Double,
        bakeTile: (tileZ: Int, wrapTx: Int, ty: Int, rTileAtEquator: Float) -> android.graphics.Bitmap?
    ) {
        val effBottom = visibleBottomPx.coerceIn(0f, h)
        if (effBottom <= 1f) return
        val tileZ = floor(mapZoom).toInt().coerceIn(3, 18)
        val nInt = 1 shl tileZ
        val n = nInt.toDouble()
        val tileScale = 2.0.pow(mapZoom - tileZ)
        val drawTileSize = (256.0 * density * tileScale).toFloat()
        val cTx = camMx * n
        val cTy = camMy * n
        val halfW = w / 2f
        val halfH = h / 2f
        val rotated = abs(bearingDeg) >= 0.05
        val spanX = if (rotated) hypot(w, h) / 2f else halfW
        val minTx = floor(cTx - spanX / drawTileSize).toInt()
        val maxTx = floor(cTx + spanX / drawTileSize).toInt()
        val minTy = if (rotated) floor(cTy - hypot(w, h) / 2f / drawTileSize).toInt()
            else floor(cTy - halfH / drawTileSize).toInt()
        val maxTy = if (rotated) floor(cTy + hypot(w, h) / 2f / drawTileSize).toInt()
            else floor(cTy + (effBottom - halfH) / drawTileSize).toInt()

        val rTileAtEquator = ((cellM / 1.7320508075688772) * (TILE_PX / 256.0) * n / 156_543.03392).toFloat()

        if (rotated) {
            canvas.save()
            canvas.rotate((-bearingDeg).toFloat(), halfW, halfH)
        }
        try {
            for (ty in minTy..maxTy) {
                if (ty < 0 || ty >= nInt) continue
                for (tx in minTx..maxTx) {
                    val wrapTx = ((tx % nInt) + nInt) % nInt
                    val key = packKey(cellMKey, tileZ, wrapTx, ty)
                    if (emptyTiles.contains(key)) continue
                    val left = halfW + ((tx - cTx) * drawTileSize).toFloat()
                    val top = halfH + ((ty - cTy) * drawTileSize).toFloat()
                    tileDst.set(left, top, left + drawTileSize, top + drawTileSize)
                    val bmp = tiles.get(key)
                    if (bmp != null) {
                        canvas.drawBitmap(bmp, null, tileDst, blitPaint)
                    } else {
                        // Draw cached ancestor tile crop immediately while background rasterization runs.
                        for (delta in 1..2) {
                            val az = tileZ - delta
                            if (az < 3) break
                            val shift = 1 shl delta
                            val ancKey = packKey(cellMKey, az, wrapTx shr delta, ty shr delta)
                            val anc = tiles.get(ancKey)
                            if (anc != null) {
                                val sub = TILE_PX / shift
                                val mask = shift - 1
                                val qx = (wrapTx and mask) * sub
                                val qy = (ty and mask) * sub
                                tileSrc.set(qx, qy, qx + sub, qy + sub)
                                canvas.drawBitmap(anc, tileSrc, tileDst, blitPaint)
                                break
                            }
                        }
                        if (inFlight.putIfAbsent(key, true) == null) {
                            scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                                try {
                                    if (generation.get() != gen) return@launch
                                    val rendered = bakeTile(tileZ, wrapTx, ty, rTileAtEquator)
                                    if (generation.get() != gen) return@launch
                                    if (rendered == null) {
                                        emptyTiles.add(key)
                                    } else {
                                        tiles.put(key, rendered)
                                        scheduleRedraw()
                                    }
                                } finally {
                                    inFlight.remove(key)
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            if (rotated) canvas.restore()
        }
    }

    private fun appendHex(path: android.graphics.Path, cx: Float, cy: Float, rPx: Float) {
        path.moveTo(cx + rPx * HEX_DX[0], cy + rPx * HEX_DY[0])
        path.lineTo(cx + rPx * HEX_DX[1], cy + rPx * HEX_DY[1])
        path.lineTo(cx + rPx * HEX_DX[2], cy + rPx * HEX_DY[2])
        path.lineTo(cx + rPx * HEX_DX[3], cy + rPx * HEX_DY[3])
        path.lineTo(cx + rPx * HEX_DX[4], cy + rPx * HEX_DY[4])
        path.lineTo(cx + rPx * HEX_DX[5], cy + rPx * HEX_DY[5])
        path.close()
    }

    private fun rasterizeCommunityTile(
        cells: List<CommunityCell>,
        onlyKey: String?,
        tileZ: Int,
        wrapTx: Int,
        ty: Int,
        rTileAtEquator: Float,
        toneArgbs: IntArray,
        fillAlpha: Float,
        strokeAlpha: Float,
        strokeWidthPx: Float
    ): android.graphics.Bitmap? {
        val n = (1 shl tileZ).toDouble()
        var paths: Array<android.graphics.Path>? = null
        var dimPaths: Array<android.graphics.Path>? = null
        for (i in 0 until cells.size) {
            val cell = cells[i]
            val u = cell.mx * n - wrapTx
            val v = cell.my * n - ty
            val rPx = rTileAtEquator * cell.invCosLat
            val pad = rPx / TILE_PX + 0.01f
            if (u < -pad || u > 1.0 + pad || v < -pad || v > 1.0 + pad) continue
            val matchedTone = CommunityCoverageStore.cellToneFor(cell, onlyKey)
            if (matchedTone != null) {
                val pArr = paths ?: Array(4) { android.graphics.Path() }.also { paths = it }
                appendHex(pArr[matchedTone.ordinal], (u * TILE_PX).toFloat(), (v * TILE_PX).toFloat(), rPx)
            } else if (onlyKey != null) {
                // Dim non-matching community hexes (`alpha = 0.1f`) instead of omitting them!
                val baseTone = CommunityCoverageStore.cellToneFor(cell, null) ?: continue
                val dArr = dimPaths ?: Array(4) { android.graphics.Path() }.also { dimPaths = it }
                appendHex(dArr[baseTone.ordinal], (u * TILE_PX).toFloat(), (v * TILE_PX).toFloat(), rPx)
            }
        }
        if (paths == null && dimPaths == null) return null
        return finishTileBitmap(
            paths = paths,
            dimPaths = dimPaths,
            toneArgbs = toneArgbs,
            fillAlpha = fillAlpha,
            strokeAlpha = strokeAlpha,
            strokeWidthPx = strokeWidthPx
        )
    }

    private fun rasterizeSurveyTile(
        tilesList: List<dev.cm4ker.meshnet.app.location.SurveyHexTile>,
        tileZ: Int,
        wrapTx: Int,
        ty: Int,
        rTileAtEquator: Float,
        toneArgbs: IntArray,
        fillAlpha: Float,
        strokeAlpha: Float,
        strokeWidthPx: Float
    ): android.graphics.Bitmap? {
        val n = (1 shl tileZ).toDouble()
        var paths: Array<android.graphics.Path>? = null
        for (i in 0 until tilesList.size) {
            val tile = tilesList[i]
            val u = tile.mx * n - wrapTx
            val v = tile.my * n - ty
            val rPx = rTileAtEquator * tile.invCosLat
            val pad = rPx / TILE_PX + 0.01f
            if (u < -pad || u > 1.0 + pad || v < -pad || v > 1.0 + pad) continue
            val pArr = paths ?: Array(4) { android.graphics.Path() }.also { paths = it }
            appendHex(pArr[tile.tone.ordinal], (u * TILE_PX).toFloat(), (v * TILE_PX).toFloat(), rPx)
        }
        val readyPaths = paths ?: return null
        return finishTileBitmap(
            paths = readyPaths,
            dimPaths = null,
            toneArgbs = toneArgbs,
            fillAlpha = fillAlpha,
            strokeAlpha = strokeAlpha,
            strokeWidthPx = strokeWidthPx
        )
    }

    private fun finishTileBitmap(
        paths: Array<android.graphics.Path>?,
        dimPaths: Array<android.graphics.Path>?,
        toneArgbs: IntArray,
        fillAlpha: Float,
        strokeAlpha: Float,
        strokeWidthPx: Float
    ): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(TILE_PX, TILE_PX, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val fillPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        }
        val strokePaint = android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE
            strokeJoin = android.graphics.Paint.Join.MITER
            strokeWidth = strokeWidthPx
        }
        if (dimPaths != null) {
            val dimFillA = (fillAlpha * 0.1f * 255f).toInt().coerceIn(0, 255)
            val dimStrokeA = (strokeAlpha * 0.1f * 255f).toInt().coerceIn(0, 255)
            for (t in 0 until 4) {
                val p = dimPaths[t]
                if (p.isEmpty) continue
                val rgb = toneArgbs[t] and 0x00FFFFFF
                fillPaint.color = (dimFillA shl 24) or rgb
                c.drawPath(p, fillPaint)
                strokePaint.color = (dimStrokeA shl 24) or rgb
                c.drawPath(p, strokePaint)
            }
        }
        if (paths != null) {
            val fillA = (fillAlpha * 255f).toInt().coerceIn(0, 255)
            val strokeA = (strokeAlpha * 255f).toInt().coerceIn(0, 255)
            for (t in 0 until 4) {
                val p = paths[t]
                if (p.isEmpty) continue
                val rgb = toneArgbs[t] and 0x00FFFFFF
                fillPaint.color = (fillA shl 24) or rgb
                c.drawPath(p, fillPaint)
                strokePaint.color = (strokeA shl 24) or rgb
                c.drawPath(p, strokePaint)
            }
        }
        bmp.prepareToDraw()
        return bmp
    }
}

/**
 * Pre-baked hardware-ready sprites for the 3 Repeater diamond freshness states (`FRESH`, `AGING`, `STALE`).
 * Eliminates ~300 per-frame `drawPath` calls on maps with 100+ repeaters (huge win on Mali-G71 GPUs).
 */
private class RepeaterPinSprites(
    val halfSizePx: Float,
    val fresh: android.graphics.Bitmap,
    val aging: android.graphics.Bitmap,
    val stale: android.graphics.Bitmap
) {
    companion object {
        fun bake(bgArgb: Int, textArgb: Int, density: Float): RepeaterPinSprites {
            val rOuter = 9f * 1.41421356f * density
            val pad = 4f * density
            val half = kotlin.math.ceil((rOuter + pad).toDouble()).toFloat()
            val dim = (half * 2f).toInt().coerceAtLeast(8)
            fun make(alphaFactor: Float, stale: Boolean): android.graphics.Bitmap {
                val bmp = android.graphics.Bitmap.createBitmap(dim, dim, android.graphics.Bitmap.Config.ARGB_8888)
                val cv = android.graphics.Canvas(bmp)
                val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.FILL
                }
                val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeJoin = android.graphics.Paint.Join.ROUND
                    strokeWidth = 2f * density
                }
                val path = android.graphics.Path()
                fun diamond(cx: Float, cy: Float, grow: Float) {
                    val r = rOuter + grow
                    path.reset()
                    path.moveTo(cx, cy - r)
                    path.lineTo(cx + r, cy)
                    path.lineTo(cx, cy + r)
                    path.lineTo(cx - r, cy)
                    path.close()
                }
                val alphaInt = (alphaFactor * 255f).toInt()
                // Drop shadow
                diamond(half, half + 1f * density, 0.5f * density)
                fill.color = android.graphics.Color.argb((56f * alphaFactor).toInt(), 0, 0, 0)
                cv.drawPath(path, fill)
                // Background rim
                diamond(half, half, 0f)
                fill.color = bgArgb
                fill.alpha = alphaInt
                cv.drawPath(path, fill)
                // Inner fill
                diamond(half, half, -2f * density)
                fill.color = if (stale) bgArgb else textArgb
                fill.alpha = alphaInt
                cv.drawPath(path, fill)
                if (stale) {
                    diamond(half, half, -1f * density)
                    stroke.color = textArgb
                    stroke.alpha = alphaInt
                    cv.drawPath(path, stroke)
                } else {
                    fill.color = bgArgb
                    fill.alpha = alphaInt
                    cv.drawCircle(half, half, 2.5f * density, fill)
                }
                bmp.prepareToDraw()
                return bmp
            }
            return RepeaterPinSprites(
                halfSizePx = half,
                fresh = make(1f, stale = false),
                aging = make(0.6f, stale = false),
                stale = make(1f, stale = true)
            )
        }
    }
}

@Composable
private fun MeshMapCanvas(
    snapshot: SessionSnapshot,
    nodes: List<ContactRecord>,
    selectedNodeKey: String?,
    overlay: MapOverlay = EMPTY_OVERLAY,
    heardKeys: Set<String> = emptySet(),
    communityCoverage: CommunityCoverage?,
    communityOnlyKey: String? = null,
    canTapCoverageCell: Boolean = true,
    pickedCoverageCellId: String?,
    displayedSurvey: SurveyRecord? = null,
    surveyOnlyKey: String? = null,
    pickedSurveyPointIdx: Int? = null,
    isSurveying: Boolean = false,
    grouping: Boolean,
    phoneFix: LatLon?,
    phoneAccuracyM: Float? = null,
    phoneCourseDeg: Double? = null,
    phoneMoving: Boolean = false,
    topSafePx: Float = 0f,
    visibleBottomPxProvider: () -> Float = { Float.POSITIVE_INFINITY },
    pauseSelfPulseProvider: () -> Boolean = { false },
    camera: MapCameraState,
    scope: kotlinx.coroutines.CoroutineScope,
    onUserMove: () -> Unit = {},
    onUserPinchZoom: ((Double) -> Unit)? = null,
    onTapEmpty: () -> Unit,
    onSelectNode: (ContactRecord) -> Unit,
    onSelectGroup: (List<ContactRecord>) -> Unit,
    onSelectCoverageCell: (CommunityCell) -> Unit,
    onSelectSurveyPoint: (Int) -> Unit = {},
    onSelectOverlayLine: (OverlayLine) -> Unit = {},
    onDropHandle: (MapHandle, ContactRecord?) -> Unit = { _, _ -> },
    onLongPressMap: (LatLon) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val self = snapshot.selfInfo
    val selfHasPos = self != null && hasValidPosition(self.lat, self.lon)

    val mapBg = if (c.isDark) Color(0xFF161A1E) else Color(0xFFE7ECEF)
    val groupFillArgb = remember(c.accent, c.bg) { lerp(c.bg, c.accent, 0.88f).toArgb() }
    val groupGlowArgb = remember(c.accent) { c.accent.copy(alpha = 0.28f).toArgb() }
    val bgArgb = c.bg.toArgb()
    val elevatedArgb = c.elevated.toArgb()
    val borderStrongArgb = c.borderStrong.toArgb()
    val textArgb = c.text.toArgb()
    val mutedArgb = c.textMuted.toArgb()
    val faintArgb = c.textFaint.toArgb()
    val accentArgb = c.accent.toArgb()
    val accentContrastArgb = c.accentContrast.toArgb()
    val dangerArgb = c.danger.toArgb()
    val onFillArgb = c.onFill.toArgb()
    val isLcdLook = c.look == ThemeLook.LCD
    val mapLcdScale = if (isLcdLook) LCD_FONT_SIZE_ADJUST else 1f
    val mapUiTypeface = remember(context, isLcdLook) {
        if (isLcdLook) {
            androidx.core.content.res.ResourcesCompat.getFont(context, R.font.handjet_medium)
                ?: android.graphics.Typeface.DEFAULT
        } else {
            android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.NORMAL)
        }
    }
    val mapUiBoldTypeface = remember(context, isLcdLook) {
        if (isLcdLook) {
            androidx.core.content.res.ResourcesCompat.getFont(context, R.font.handjet_bold)
                ?: android.graphics.Typeface.DEFAULT_BOLD
        } else {
            android.graphics.Typeface.DEFAULT_BOLD
        }
    }
    val pillTextPaint = remember(density, mapLcdScale, mapUiBoldTypeface, isLcdLook) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 10.5f * density * mapLcdScale
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = mapUiBoldTypeface
            isFakeBoldText = !isLcdLook
        }
    }
    val toneArgbs = remember(c.success, c.warning, c.danger, c.textMuted) {
        intArrayOf(c.success.toArgb(), c.warning.toArgb(), c.danger.toArgb(), c.textMuted.toArgb())
    }
    val hexCache = remember { SurveyHexDrawCache() }
    val commHexTiles = remember(scope) { HexTileLayerCache(scope) }
    val surveyHexTiles = remember(scope) { HexTileLayerCache(scope) }
    val repeaterSprites = remember(bgArgb, textArgb, density) {
        RepeaterPinSprites.bake(bgArgb, textArgb, density)
    }
    val spritePaint = remember { android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG) }
    val pickedHexPath = remember { android.graphics.Path() }
    val hexDirX = remember { FloatArray(6) }
    val hexDirY = remember { FloatArray(6) }
    val hexFillPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        }
    }
    val hexStrokePaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE
            strokeJoin = android.graphics.Paint.Join.MITER
        }
    }

    // Nodes connected by active overlay lines or numbered in a route draft stay visible and ungrouped (`ends`/`apart` in MapView.tsx:618-620).
    val apartKeys = remember(overlay.lines, overlay.numbers) {
        HashSet<String>().apply {
            for (ln in overlay.lines) {
                ln.from.key?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() && it != "self" }?.let(::add)
                ln.to.key?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() && it != "self" }?.let(::add)
            }
            for (k in overlay.numbers.keys) add(k.lowercase(Locale.US))
        }
    }
    val selLowerStable = remember(selectedNodeKey) { selectedNodeKey?.lowercase(Locale.US) }
    val placedNodes = remember(nodes, snapshot.contacts, apartKeys, overlay.numbers, heardKeys, selLowerStable) {
        val seen = HashSet<String>(nodes.size + apartKeys.size)
        val raw = ArrayList<ContactRecord>(nodes.size + apartKeys.size)
        for (n in nodes) {
            if (hasValidPosition(n.lat, n.lon) && seen.add(n.lowerKey)) {
                raw.add(n)
            }
        }
        if (apartKeys.isNotEmpty()) {
            for (ct in snapshot.contacts) {
                val lk = ct.lowerKey
                if (lk in apartKeys && hasValidPosition(ct.lat, ct.lon) && seen.add(lk)) {
                    raw.add(ct)
                }
            }
        }
        // Pre-sort once by label priority (selected -> numbered/heard -> most recent) so panning
        // never runs boxed Comparator + HashMap/Set lookups inside `Canvas.onDraw`.
        fun priorityRank(ct: ContactRecord): Int {
            val lk = ct.lowerKey
            return when {
                selLowerStable != null && lk == selLowerStable -> 2
                overlay.numbers.containsKey(lk) || lk in heardKeys -> 1
                else -> 0
            }
        }
        raw.sortWith { a, b ->
            val ra = priorityRank(a)
            val rb = priorityRank(b)
            if (ra != rb) rb.compareTo(ra) else b.heardAtMs.compareTo(a.heardAtMs)
        }
        val out = ArrayList<PlacedMapNode>(raw.size)
        for (i in 0 until raw.size) {
            val ct = raw[i]
            out.add(
                PlacedMapNode(
                    contact = ct,
                    lowerKey = ct.lowerKey,
                    name = ct.name.ifBlank { ct.publicKey.take(8) },
                    mercatorY = unitMercatorY(ct.lat),
                    labelOrder = i
                )
            )
        }
        out
    }

    // Per-node color swatch, glyph, and measured label width caches (zero per-frame OKLCH / emoji / measureText / formatAgo churn).
    val swatchCache = remember { HashMap<String, Pair<Int, Int>>() }
    val glyphCache = remember { HashMap<String, MapPinGlyph>() }
    val nameWidthCache = remember(density, mapLcdScale, isLcdLook) { HashMap<String, Float>() }
    val answeredNameWidthCache = remember(density, mapLcdScale, isLcdLook) { HashMap<String, Float>() }
    val whenWidthCache = remember(density, mapLcdScale, isLcdLook) { HashMap<String, Float>() }
    val whenTextCache = remember { HashMap<Long, String>() }
    val whenTextBucketRef = remember { LongArray(1) { Long.MIN_VALUE } }
    val whenTextLangRef = remember { arrayOf("") }
    val labelGrid = remember(density) { MapLabelGrid(64f * density) }

    fun nodeSwatch(name: String): Pair<Int, Int> =
        swatchCache.getOrPut(name) { avatarBgColor(name).toArgb() to avatarFgColor(name).toArgb() }

    fun nodeGlyph(ct: ContactRecord): MapPinGlyph {
        if (ct.type == 2 || ct.type == 4) return MapPinGlyph("", false)
        if (ct.type == 3) return MapPinGlyph("#", false)
        val name = ct.name.ifBlank { ct.publicKey.take(8) }
        return glyphCache.getOrPut(name) {
            val emoji = trailingEmoji(name)
            if (emoji != null) MapPinGlyph(emoji, true)
            else MapPinGlyph(name.take(1).uppercase(Locale.getDefault()), false)
        }
    }

    val dstRect = remember { android.graphics.RectF() }
    val srcRect = remember { android.graphics.Rect() }
    val tempRectF = remember { android.graphics.RectF() }

    // Live handle drag state (drawn as rubber-band on canvas without recomposing outer screen)
    var draggingHandle by remember { mutableStateOf<MapHandle?>(null) }
    var dragFinger by remember { mutableStateOf<Offset?>(null) }

    val currentSelf by rememberUpdatedState(self)
    val currentNodes by rememberUpdatedState(placedNodes)
    val currentOverlay by rememberUpdatedState(overlay)
    val currentApart by rememberUpdatedState(apartKeys)
    val currentSelectedKey by rememberUpdatedState(selectedNodeKey?.lowercase(Locale.US))
    val currentGrouping by rememberUpdatedState(grouping)
    val currentCoverage by rememberUpdatedState(communityCoverage)
    val currentCanTapCoverage by rememberUpdatedState(canTapCoverageCell)
    val currentDisplayedSurvey by rememberUpdatedState(displayedSurvey)
    val currentOnUserMove by rememberUpdatedState(onUserMove)
    val currentOnUserPinchZoom by rememberUpdatedState(onUserPinchZoom)
    val currentOnTapEmpty by rememberUpdatedState(onTapEmpty)
    val currentOnSelect by rememberUpdatedState(onSelectNode)
    val currentOnSelectGroup by rememberUpdatedState(onSelectGroup)
    val currentOnSelectCell by rememberUpdatedState(onSelectCoverageCell)
    val currentOnSelectSurveyPoint by rememberUpdatedState(onSelectSurveyPoint)
    val currentOnSelectLine by rememberUpdatedState(onSelectOverlayLine)
    val currentOnDropHandle by rememberUpdatedState(onDropHandle)
    val currentOnLongPress by rememberUpdatedState(onLongPressMap)

    val dashEffect = remember(density) {
        androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f * density, 7f * density), 0f)
    }
    val shortDashEffect = remember(density) {
        androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
    }
    val badgePaint = remember(textArgb, bgArgb, density, mapLcdScale, mapUiBoldTypeface, isLcdLook) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = textArgb
            textSize = 11.5f * density * mapLcdScale
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = mapUiBoldTypeface
            isFakeBoldText = !isLcdLook
            setShadowLayer(4f, 0f, 1f, bgArgb)
        }
    }
    val shapeFillPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        }
    }
    val shapeStrokePaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE
            strokeJoin = android.graphics.Paint.Join.ROUND
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
    }
    val glyphPaint = remember(density) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }
    }
    val labelStrokePaint = remember(bgArgb, density, mapLcdScale, mapUiTypeface) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = bgArgb
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeJoin = android.graphics.Paint.Join.ROUND
            textSize = 11f * density * mapLcdScale
            typeface = mapUiTypeface
        }
    }
    val labelFillPaint = remember(textArgb, density, mapLcdScale, mapUiTypeface) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = textArgb
            style = android.graphics.Paint.Style.FILL
            textSize = 11f * density * mapLcdScale
            typeface = mapUiTypeface
        }
    }
    val clusterCountPaint = remember(accentContrastArgb, density, mapLcdScale, mapUiBoldTypeface, isLcdLook) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = accentContrastArgb
            textSize = 12f * density * mapLcdScale
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = mapUiBoldTypeface
            isFakeBoldText = !isLcdLook
        }
    }
    val numberPaint = remember(accentContrastArgb, density, mapLcdScale, mapUiBoldTypeface, isLcdLook) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            color = accentContrastArgb
            textSize = 10f * density * mapLcdScale
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = mapUiBoldTypeface
            isFakeBoldText = !isLcdLook
        }
    }
    val reusablePath = remember { Path() }
    val androidShapePath = remember { android.graphics.Path() }

    val tileSizePx = 256f * density
    val pinPx = 11f * density

    fun pointToSegmentDistSq(p: Offset, a: Offset, b: Offset): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 0.001f) {
            val ex = p.x - a.x
            val ey = p.y - a.y
            return ex * ex + ey * ey
        }
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
        val px = a.x + t * dx
        val py = a.y + t * dy
        val ex = p.x - px
        val ey = p.y - py
        return ex * ex + ey * ey
    }

    /**
     * Computes visible drawn markers/clusters for the current camera view.
     * - When [doGroup] is false: ZERO clustering — every node is drawn independently and scaled by zoom.
     * - When [doGroup] is true: clusters non-[apart] nodes within 44dp; [apart] nodes stay ungrouped.
     */
    fun buildDrawnItems(
        proj: dev.cm4ker.meshnet.app.ui.components.MapCameraProjection,
        doGroup: Boolean,
        list: List<PlacedMapNode>,
        apart: Set<String>,
        selKey: String?,
        maxY: Float = proj.viewH + 30f * density
    ): List<MapDrawnItem> {
        val w = proj.viewW
        val pinR = if (doGroup) pinPx else pinPx * mapPinScale(proj.zoom)
        val out = ArrayList<MapDrawnItem>(list.size)

        if (!doGroup) {
            for (i in 0 until list.size) {
                val node = list[i]
                val n = node.contact
                val pt = proj.projectMercator(n.lon, node.mercatorY)
                val px = pt.x
                val py = pt.y
                if (px < -240f * density || px > w + 30f * density || py < -30f * density || py > maxY) continue
                val isSel = selKey != null && node.lowerKey == selKey
                out.add(MapDrawnItem(px, py, if (isSel) pinPx else pinR, isSel, node, null))
            }
        } else {
            val threshold = 44f * density
            val grouped = ArrayList<MutableList<Pair<Offset, PlacedMapNode>>>()
            for (i in 0 until list.size) {
                val node = list[i]
                val n = node.contact
                val pt = proj.projectMercator(n.lon, node.mercatorY)
                val px = pt.x
                val py = pt.y
                if (node.lowerKey in apart) {
                    if (px >= -240f * density && px <= w + 30f * density && py >= -30f * density && py <= maxY) {
                        val isSel = selKey != null && node.lowerKey == selKey
                        out.add(MapDrawnItem(px, py, pinPx, isSel, node, null))
                    }
                    continue
                }
                val existing = grouped.firstOrNull { grp -> hypot(grp[0].first.x - px, grp[0].first.y - py) < threshold }
                if (existing != null) existing.add(Offset(px, py) to node)
                else grouped.add(mutableListOf(Offset(px, py) to node))
            }
            for (gIdx in 0 until grouped.size) {
                val grp = grouped[gIdx]
                var sumX = 0f
                var sumY = 0f
                for (i in 0 until grp.size) {
                    sumX += grp[i].first.x
                    sumY += grp[i].first.y
                }
                val avgX = sumX / grp.size
                val avgY = sumY / grp.size
                if (avgX < -240f * density || avgX > w + 30f * density || avgY < -30f * density || avgY > maxY) continue
                if (grp.size == 1) {
                    val node = grp[0].second
                    val isSel = selKey != null && node.lowerKey == selKey
                    out.add(MapDrawnItem(avgX, avgY, pinPx, isSel, node, null))
                } else {
                    val members = ArrayList<ContactRecord>(grp.size)
                    var hasSel = false
                    for (i in 0 until grp.size) {
                        val node = grp[i].second
                        if (selKey != null && node.lowerKey == selKey) hasSel = true
                        members.add(node.contact)
                    }
                    val r = mapGroupSizeDp(members.size) * density / 2f
                    out.add(MapDrawnItem(avgX, avgY, r, hasSel, null, members))
                }
            }
        }

        // South over north, selected pin/group always on top (nodeCanvas.ts:390-391)
        out.sortWith(DRAWN_ITEM_Z_COMPARATOR)
        return out
    }

    /** Builds the outline path for a pin around (0, 0) grown by [growPx] (`shape` in `nodeCanvas.ts:171-197`). */
    fun buildPinPath(path: android.graphics.Path, type: Int, x: Float, y: Float, growPx: Float) {
        path.reset()
        when (type) {
            2 -> { // Repeater: mast diamond
                val r = (9f * 1.41421356f) * density + growPx
                path.moveTo(x, y - r)
                path.lineTo(x + r, y)
                path.lineTo(x, y + r)
                path.lineTo(x - r, y)
                path.close()
            }
            3 -> { // Room: rounded square
                val half = pinPx + growPx
                val corner = (6f * density + growPx).coerceAtLeast(1f)
                tempRectF.set(x - half, y - half, x + half, y + half)
                path.addRoundRect(tempRectF, corner, corner, android.graphics.Path.Direction.CW)
            }
            4 -> { // Sensor: hexagon
                val r = pinPx + growPx
                val hw = r * 0.86f
                path.moveTo(x, y - r)
                path.lineTo(x + hw, y - r / 2f)
                path.lineTo(x + hw, y + r / 2f)
                path.lineTo(x, y + r)
                path.lineTo(x - hw, y + r / 2f)
                path.lineTo(x - hw, y - r / 2f)
                path.close()
            }
            else -> { // Person / default: circle
                path.addCircle(x, y, (pinPx + growPx).coerceAtLeast(1f), android.graphics.Path.Direction.CW)
            }
        }
    }

    // Clip strictly to the visible area above the pull-sheet at the container level so dragging the
    // sheet clips the map on GPU without invalidating or re-recording `Canvas.onDraw`.
    Box(
        modifier = modifier
            .clipToBounds()
            .drawWithContent {
                val visBottom = visibleBottomPxProvider().coerceIn(0f, size.height)
                if (visBottom > 1f) {
                    clipRect(0f, 0f, size.width, visBottom) {
                        this@drawWithContent.drawContent()
                    }
                }
            }
    ) {
    // Give the map Canvas its own HWUI RenderNode via `graphicsLayer()` so sibling overlays
    // (such as SelfRadioPulseOverlay) never invalidate or re-record the map DisplayList.
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer()
            .clipToBounds()
            .mapGestures(
                camera = camera,
                density = density,
                scope = scope,
                onUserMove = { currentOnUserMove() },
                onUserPinchZoom = if (onUserPinchZoom != null) {
                    { z -> currentOnUserPinchZoom?.invoke(z) }
                } else null,
                tryStartHandleDrag = { downOffset, w, h ->
                    val handles = currentOverlay.handles
                    if (handles.isEmpty()) {
                        false
                    } else {
                        val hitR = 26f * density
                        var bestH: MapHandle? = null
                        var bestD = hitR
                        for (hd in handles) {
                            val pt = camera.project(hd.lat, hd.lon, w, h, density)
                            val d = hypot(downOffset.x - pt.x, downOffset.y - pt.y)
                            if (d < bestD) {
                                bestD = d
                                bestH = hd
                            }
                        }
                        if (bestH != null) {
                            draggingHandle = bestH
                            dragFinger = downOffset
                            true
                        } else false
                    }
                },
                onHandleDrag = { pos, _, _ ->
                    dragFinger = pos
                },
                onHandleDragEnd = { endPos, w, h ->
                    val hd = draggingHandle
                    draggingHandle = null
                    dragFinger = null
                    if (hd != null) {
                        val snapR = 42f * density
                        var nearestRep: ContactRecord? = null
                        var bestD = snapR

                        val proj = camera.snapshotProjection(w, h, density, minZoom = 3.0, maxZoom = 18.5)

                        // 1. Check `"self"` beacon: dropping onto self snaps to self (removes a dragged hop!)
                        val curSelf = currentSelf
                        var hitSelf = false
                        if (curSelf != null && hasValidPosition(curSelf.lat, curSelf.lon)) {
                            val sp = proj.project(curSelf.lat, curSelf.lon)
                            val sd = hypot(endPos.x - sp.x, endPos.y - sp.y)
                            if (sd < bestD) {
                                bestD = sd
                                hitSelf = true
                            }
                        }

                        // 2. Check individual repeaters
                        for (node in currentNodes) {
                            val n = node.contact
                            if (n.type != 2) continue
                            val pt = proj.projectMercator(n.lon, node.mercatorY)
                            val d = hypot(endPos.x - pt.x, endPos.y - pt.y)
                            if (d < bestD) {
                                bestD = d
                                nearestRep = n
                                hitSelf = false
                            }
                        }

                        // 3. Also snap onto grouped cluster circles, picking a repeater inside if present
                        if (currentGrouping) {
                            val items = buildDrawnItems(
                                proj = proj,
                                doGroup = true,
                                list = currentNodes,
                                apart = currentApart,
                                selKey = currentSelectedKey
                            )
                            for (item in items) {
                                val members = item.group ?: continue
                                val d = hypot(endPos.x - item.x, endPos.y - item.y)
                                if (d <= item.r + 18f * density && d < bestD) {
                                    val repInCluster = members
                                        .filter { it.type == 2 }
                                        .minByOrNull { r ->
                                            val rp = proj.project(r.lat, r.lon)
                                            hypot(endPos.x - rp.x, endPos.y - rp.y)
                                        }
                                    if (repInCluster != null) {
                                        bestD = d
                                        nearestRep = repInCluster
                                        hitSelf = false
                                    }
                                }
                            }
                        }

                        currentOnDropHandle(hd, if (hitSelf) null else nearestRep)
                    }
                },
                onHandleDragCancel = {
                    draggingHandle = null
                    dragFinger = null
                },
                onTap = { tapOffset, w, h ->
                    val proj = camera.snapshotProjection(w, h, density, minZoom = 3.0, maxZoom = 18.5)
                    val items = buildDrawnItems(
                        proj = proj,
                        doGroup = currentGrouping,
                        list = currentNodes,
                        apart = currentApart,
                        selKey = currentSelectedKey
                    )
                    val slop = 16f * density
                    var best: MapDrawnItem? = null
                    var bestDist = Float.POSITIVE_INFINITY
                    val singles = ArrayList<MapDrawnItem>()
                    for (item in items) {
                        val d = hypot(tapOffset.x - item.x, tapOffset.y - item.y)
                        if (d > item.r + slop) continue
                        if (!item.isGroup) singles.add(item)
                        if (d < bestDist) {
                            bestDist = d
                            best = item
                        }
                    }
                    if (best != null) {
                        val grp = best.group
                        if (grp != null && grp.size > 1) {
                            currentOnSelectGroup(grp)
                        } else {
                            // Even with grouping off, pins stacked on the exact same spot (< 4dp) open the chooser together.
                            val stacked = singles.filter { hypot(it.x - best.x, it.y - best.y) < 4f * density }
                            if (stacked.size > 1) currentOnSelectGroup(stacked.mapNotNull { it.single?.contact })
                            else best.single?.contact?.let(currentOnSelect)
                        }
                    } else {
                        // Hit-test tappable overlay lines (route legs, hears & neighbour links)
                        val lineHitSq = (18f * density) * (18f * density)
                        var hitLine: OverlayLine? = null
                        var bestLineSq = lineHitSq
                        for (ln in currentOverlay.lines) {
                            if (!ln.tappable) continue
                            val a = camera.project(ln.from.lat, ln.from.lon, w, h, density)
                            val b = camera.project(ln.to.lat, ln.to.lon, w, h, density)
                            val dSq = pointToSegmentDistSq(tapOffset, a, b)
                            if (dSq < bestLineSq) {
                                bestLineSq = dSq
                                hitLine = ln
                            }
                        }
                        if (hitLine != null) {
                            currentOnSelectLine(hitLine)
                            return@mapGestures
                        }

                        // Hit-test survey dots before community coverage cells (matches MapView.tsx)
                        val survey = currentDisplayedSurvey
                        if (survey != null && survey.points.isNotEmpty()) {
                            val dotHitR = 18f * density
                            var bestIdx = -1
                            var bestDotD = dotHitR
                            survey.points.forEachIndexed { idx, pt ->
                                val sp = camera.project(pt.lat, pt.lon, w, h, density)
                                val d = hypot(tapOffset.x - sp.x, tapOffset.y - sp.y)
                                if (d < bestDotD) {
                                    bestDotD = d
                                    bestIdx = idx
                                }
                            }
                            if (bestIdx >= 0) {
                                currentOnSelectSurveyPoint(bestIdx)
                                return@mapGestures
                            }
                        }

                        var hitAnyCell = false
                        val cov = currentCoverage
                        if (cov != null && currentCanTapCoverage) {
                            val mapZoom = camera.zoom.coerceIn(3.0, 18.5)
                            val lvl = CommunityCoverageStore.pickLevel(cov, mapZoom, camera.lat)
                            if (lvl != null) {
                                val mPerPx = (156_543.03392 * abs(cos(Math.toRadians(camera.lat))).coerceAtLeast(0.05)) / (2.0.pow(mapZoom) * density)
                                val cellRadiusPx = (lvl.cellM / 1.7320508 / mPerPx).toFloat().coerceAtLeast(14f * density)
                                val worldPx = 256.0 * density * 2.0.pow(mapZoom)
                                val camMx = unitMercatorX(camera.lon)
                                val camMy = unitMercatorY(camera.lat)
                                val bearing = camera.bearing
                                val rot = abs(bearing) >= 0.05
                                val cosB = if (rot) cos(Math.toRadians(-bearing)).toFloat() else 1f
                                val sinB = if (rot) sin(Math.toRadians(-bearing)).toFloat() else 0f
                                val cx = w / 2f
                                val cy = h / 2f
                                var hitCell: CommunityCell? = null
                                var bestD = cellRadiusPx
                                for (cell in lvl.cells) {
                                    val dx = ((cell.mx - camMx) * worldPx).toFloat()
                                    val dy = ((cell.my - camMy) * worldPx).toFloat()
                                    val px = if (rot) cx + dx * cosB - dy * sinB else cx + dx
                                    val py = if (rot) cy + dx * sinB + dy * cosB else cy + dy
                                    val d = hypot(tapOffset.x - px, tapOffset.y - py)
                                    if (d < bestD) {
                                        bestD = d
                                        hitCell = cell
                                    }
                                }
                                if (hitCell != null) {
                                    hitAnyCell = true
                                    currentOnSelectCell(hitCell)
                                }
                            }
                        }
                        if (!hitAnyCell) {
                            currentOnTapEmpty()
                        }
                    }
                },
                onLongPress = { offset, w, h ->
                    currentOnLongPress(camera.unproject(offset.x, offset.y, w, h, density))
                }
            )
    ) {
        @Suppress("UNUSED_VARIABLE")
        val redrawVersion = OsmTileCache.tileVersion.intValue
        @Suppress("UNUSED_VARIABLE")
        val commTileVersion = commHexTiles.tileVersion.intValue
        @Suppress("UNUSED_VARIABLE")
        val surveyTileVersion = surveyHexTiles.tileVersion.intValue

        val w = size.width
        val h = size.height
        val visBottom = h
        if (w <= 1f || h <= 1f) return@Canvas

        // Snapshot all 4 camera state values once per draw frame so per-node loops perform zero Compose snapshot reads.
        val proj = camera.snapshotProjection(w, h, density, minZoom = 3.0, maxZoom = 18.5)
        val camLat = proj.camLat
        val camLon = proj.camLon
        val mapZoom = proj.zoom
        val selLower = selectedNodeKey?.lowercase(Locale.US)
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L

        fun project(lat: Double, lon: Double): Offset = proj.project(lat, lon)

        val nativeCanvas = drawContext.canvas.nativeCanvas
        nativeCanvas.save()
        try {
        drawRect(mapBg, size = androidx.compose.ui.geometry.Size(w, h))

        OsmTileCache.drawMapTiles(
            nativeCanvas = nativeCanvas,
            context = context,
            w = w,
            h = h,
            camLat = camLat,
            camLon = camLon,
            camZoom = mapZoom,
            density = density,
            isDark = c.isDark,
            dst = dstRect,
            src = srcRect,
            bearingDeg = proj.bearing,
            visibleBottomPx = h
        )
        val hasLocalSurvey = displayedSurvey != null && displayedSurvey.points.isNotEmpty()
        val camBearing = proj.bearing
        val rotated = proj.rotated
        val bearingRad = proj.bearingRad
        val rotCos = proj.cosB
        val rotSin = proj.sinB
        val worldScale = proj.worldScale
        val worldPx = proj.worldPx
        val camMx = proj.camMx
        val camMy = proj.camMy
        val halfW = proj.halfW
        val halfH = proj.halfH

        // Precompute flat-top hexagon unit corner directions for single highlighted/current hexes
        for (k in 0 until 6) {
            val a = k * (PI / 3.0) + bearingRad
            hexDirX[k] = cos(a).toFloat()
            hexDirY[k] = (-sin(a)).toFloat()
        }
        val dx0 = hexDirX[0]; val dy0 = hexDirY[0]
        val dx1 = hexDirX[1]; val dy1 = hexDirY[1]
        val dx2 = hexDirX[2]; val dy2 = hexDirY[2]
        val dx3 = hexDirX[3]; val dy3 = hexDirY[3]
        val dx4 = hexDirX[4]; val dy4 = hexDirY[4]
        val dx5 = hexDirX[5]; val dy5 = hexDirY[5]

        fun appendSingleHex(path: android.graphics.Path, cx: Float, cy: Float, radiusPx: Float) {
            path.moveTo(cx + radiusPx * dx0, cy + radiusPx * dy0)
            path.lineTo(cx + radiusPx * dx1, cy + radiusPx * dy1)
            path.lineTo(cx + radiusPx * dx2, cy + radiusPx * dy2)
            path.lineTo(cx + radiusPx * dx3, cy + radiusPx * dy3)
            path.lineTo(cx + radiusPx * dx4, cy + radiusPx * dy4)
            path.lineTo(cx + radiusPx * dx5, cy + radiusPx * dy5)
            path.close()
        }

        // Community coverage honeycomb hexagons (`nw.ommesh.ru/api/coverage`):
        // Pre-rasterized 512x512 Mercator bitmap tiles -> 4-8 plain drawBitmap blits per frame (< 0.3ms)!
        if (communityCoverage != null) {
            val lvl = CommunityCoverageStore.pickLevel(communityCoverage, mapZoom, camLat)
            val dim = if (hasLocalSurvey) 0.55f else 1f
            if (lvl != null) {
                if (hexCache.commLevel !== lvl || hexCache.commOnlyReq != communityOnlyKey) {
                    hexCache.commLevel = lvl
                    hexCache.commOnlyReq = communityOnlyKey
                    hexCache.commOnlyEffective = communityOnlyKey?.takeIf { CommunityCoverageStore.levelHasNode(lvl, it) }
                }
                val onlyKey = hexCache.commOnlyEffective
                commHexTiles.drawCommunityTiles(
                    canvas = nativeCanvas,
                    coverage = communityCoverage,
                    lvl = lvl,
                    onlyKey = onlyKey,
                    dim = dim,
                    toneArgbs = toneArgbs,
                    w = w,
                    h = h,
                    visibleBottomPx = visBottom,
                    camMx = camMx,
                    camMy = camMy,
                    mapZoom = mapZoom,
                    density = density,
                    bearingDeg = camBearing
                )
            }
            // Highlight picked community cell live on top of cached tiles (zero tile invalidation on tap!)
            if (!pickedCoverageCellId.isNullOrEmpty()) {
                val picked = CommunityCoverageStore.findCell(communityCoverage, pickedCoverageCellId)
                if (picked != null) {
                    val dx = ((picked.mx - camMx) * worldPx).toFloat()
                    val dy = ((picked.my - camMy) * worldPx).toFloat()
                    val px = if (rotated) halfW + dx * rotCos - dy * rotSin else halfW + dx
                    val py = if (rotated) halfH + dx * rotSin + dy * rotCos else halfH + dy
                    val rPx = (((picked.cellM / 1.7320508075688772) * density * worldScale / 156_543.03392).toFloat()) * picked.invCosLat
                    pickedHexPath.rewind()
                    appendSingleHex(pickedHexPath, px, py, rPx)
                    if (lvl != null && picked.cellM == lvl.cellM) {
                        val effectiveTone = CommunityCoverageStore.cellToneFor(picked, hexCache.commOnlyEffective) ?: picked.tone
                        val rgb = toneArgbs[effectiveTone.ordinal] and 0x00FFFFFF
                        // Layering 0.24f over the tile's 0.24f yields ~0.42f composite fill alpha.
                        hexFillPaint.color = (((0.24f * dim) * 255f).toInt().coerceIn(0, 255) shl 24) or rgb
                        nativeCanvas.drawPath(pickedHexPath, hexFillPaint)
                    }
                    hexStrokePaint.color = bgArgb
                    hexStrokePaint.strokeWidth = 4f * density
                    nativeCanvas.drawPath(pickedHexPath, hexStrokePaint)
                    hexStrokePaint.color = textArgb
                    hexStrokePaint.strokeWidth = 2f * density
                    nativeCanvas.drawPath(pickedHexPath, hexStrokePaint)
                }
            }
        } else {
            commHexTiles.clear()
        }

        // Local coverage survey UTM honeycomb tiles + current cell ring (cached per discrete level & tile!)
        if (displayedSurvey != null) {
            val cellSizeM = SurveyHexGrid.levelAt(mapZoom, camLat)
            if (hexCache.surveyId != displayedSurvey.id ||
                hexCache.pointCount != displayedSurvey.points.size ||
                hexCache.onlyKey != surveyOnlyKey ||
                hexCache.sizeM != cellSizeM
            ) {
                hexCache.surveyId = displayedSurvey.id
                hexCache.pointCount = displayedSurvey.points.size
                hexCache.onlyKey = surveyOnlyKey
                hexCache.sizeM = cellSizeM
                hexCache.tiles = SurveyHexGrid.tilesAt(displayedSurvey.points, surveyOnlyKey, cellSizeM)
            }
            val tiles = hexCache.tiles
            if (tiles.isNotEmpty()) {
                surveyHexTiles.drawSurveyTiles(
                    canvas = nativeCanvas,
                    surveyId = displayedSurvey.id,
                    tilesList = tiles,
                    cellSizeM = cellSizeM,
                    onlyKey = surveyOnlyKey,
                    toneArgbs = toneArgbs,
                    w = w,
                    h = h,
                    visibleBottomPx = visBottom,
                    camMx = camMx,
                    camMy = camMy,
                    mapZoom = mapZoom,
                    density = density,
                    bearingDeg = camBearing
                )
            } else {
                surveyHexTiles.clear()
            }

            if (isSurveying && phoneFix != null) {
                if (hexCache.cellLat != phoneFix.lat || hexCache.cellLon != phoneFix.lon || hexCache.cellSizeM != cellSizeM) {
                    hexCache.cellLat = phoneFix.lat
                    hexCache.cellLon = phoneFix.lon
                    hexCache.cellSizeM = cellSizeM
                    hexCache.curCell = SurveyHexGrid.cellOf(phoneFix.lat, phoneFix.lon, cellSizeM)
                }
                val curCell = hexCache.curCell
                if (curCell != null) {
                    val rAtEquator = ((cellSizeM / 1.7320508075688772) * density * worldScale / 156_543.03392).toFloat()
                    val dx = ((curCell.mx - camMx) * worldPx).toFloat()
                    val dy = ((curCell.my - camMy) * worldPx).toFloat()
                    val px = if (rotated) halfW + dx * rotCos - dy * rotSin else halfW + dx
                    val py = if (rotated) halfH + dx * rotSin + dy * rotCos else halfH + dy
                    pickedHexPath.rewind()
                    appendSingleHex(pickedHexPath, px, py, rAtEquator * curCell.invCosLat)
                    hexStrokePaint.color = (0xD9 shl 24) or (bgArgb and 0x00FFFFFF)
                    hexStrokePaint.strokeWidth = 3.5f * density
                    nativeCanvas.drawPath(pickedHexPath, hexStrokePaint)
                    hexStrokePaint.color = textArgb
                    hexStrokePaint.strokeWidth = 1.8f * density
                    nativeCanvas.drawPath(pickedHexPath, hexStrokePaint)
                }
            }
        } else {
            surveyHexTiles.clear()
        }

        val selfPos = if (selfHasPos) project(self!!.lat, self.lon) else null
        val minLabelY = topSafePx + 10f * density

        fun drawPillBadge(
            text: String,
            cx: Float,
            cy: Float,
            fillArgb: Int,
            inkArgb: Int,
            strokeArgb: Int? = null,
            cornerDp: Float = 6f,
            hPadDp: Float = 6f,
            vPadDp: Float = 2.5f
        ) {
            if (cy < minLabelY || cy > visBottom - 8f * density) return
            pillTextPaint.color = inkArgb
            val tw = pillTextPaint.measureText(text)
            val fm = pillTextPaint.fontMetrics
            val th = fm.descent - fm.ascent
            val pw = tw + hPadDp * 2f * density
            val ph = th + vPadDp * 2f * density
            val radius = if (c.look != null) 0f else cornerDp * density
            tempRectF.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f)
            shapeFillPaint.color = fillArgb
            shapeFillPaint.alpha = 255
            nativeCanvas.drawRoundRect(tempRectF, radius, radius, shapeFillPaint)
            if (strokeArgb != null) {
                shapeStrokePaint.color = strokeArgb
                shapeStrokePaint.alpha = 255
                shapeStrokePaint.strokeWidth = 1f * density
                nativeCanvas.drawRoundRect(tempRectF, radius, radius, shapeStrokePaint)
            }
            val baseY = cy - (fm.ascent + fm.descent) / 2f
            nativeCanvas.drawText(text, cx, baseY, pillTextPaint)
        }

        // Neighbour filter distance rings
        for (ring in overlay.rings) {
            val center = project(ring.lat, ring.lon)
            val metresPerPx = (156_543.03392 * abs(cos(Math.toRadians(ring.lat))).coerceAtLeast(0.05)) / (worldScale * density)
            val radiusPx = ((ring.km * 1000.0) / metresPerPx).toFloat()
            if (radiusPx > 8f && radiusPx < max(w, h) * 3f) {
                drawCircle(
                    color = c.accent.copy(alpha = 0.45f),
                    radius = radiusPx,
                    center = center,
                    style = Stroke(width = 1.5f * density, pathEffect = dashEffect)
                )
                drawPillBadge(
                    text = ring.label,
                    cx = center.x,
                    cy = center.y - radiusPx - 10f * density,
                    fillArgb = accentArgb,
                    inkArgb = accentContrastArgb,
                    cornerDp = 999f
                )
            }
        }

        // Flood discovery expanding pulse rings
        overlay.pulse?.let { pulsePt ->
            val pCenter = project(pulsePt.lat, pulsePt.lon)
            drawCircle(c.accent.copy(alpha = 0.20f), radius = 38f * density, center = pCenter, style = Stroke(width = 2.5f * density))
            drawCircle(c.accent.copy(alpha = 0.12f), radius = 64f * density, center = pCenter, style = Stroke(width = 2f * density))
            drawCircle(c.accent.copy(alpha = 0.07f), radius = 92f * density, center = pCenter, style = Stroke(width = 1.5f * density))
        }

        // Active routing / hears / neighbours overlay lines (with 8dp c.bg halo under-stroke matching map-marks.css:227-233!)
        for (ln in overlay.lines) {
            val a = project(ln.from.lat, ln.from.lon)
            val b = project(ln.to.lat, ln.to.lon)
            val baseColor = when (ln.tone) {
                LineTone.GOOD -> c.success
                LineTone.FAIR -> c.warning
                LineTone.WEAK, LineTone.FAIL -> c.danger
                LineTone.FLIGHT, LineTone.FOUND, LineTone.PLAIN, LineTone.DEST, LineTone.LOOK -> c.accent
                LineTone.BACK, LineTone.UNKNOWN, LineTone.WAS -> c.textMuted
            }
            val isDim = ln.mark == LineMark.DIM || ln.mark == LineMark.STALE_DIM
            val alpha = when {
                ln.tone == LineTone.WAS -> 0.32f
                ln.mark == LineMark.ON -> 0.96f
                ln.mark == LineMark.STALE_DIM -> 0.16f
                ln.mark == LineMark.DIM -> 0.24f
                ln.mark == LineMark.STALE -> 0.42f
                ln.tone == LineTone.BACK -> 0.72f
                else -> 0.88f
            }
            val strokeW = when {
                ln.mark == LineMark.ON -> 6.0f * density
                ln.tone == LineTone.WAS -> 2.5f * density
                ln.tone == LineTone.FOUND -> 4.0f * density
                else -> 3.8f * density
            }
            val effect = when (ln.tone) {
                LineTone.FLIGHT, LineTone.BACK, LineTone.DEST, LineTone.UNKNOWN -> dashEffect
                LineTone.WAS -> shortDashEffect
                else -> null
            }
            // `.map-leg-under`: 8dp (10dp when ON) c.bg halo under-stroke for readability over dark/light map roads
            val haloAlpha = if (isDim) 0.18f else if (ln.tone == LineTone.WAS) 0.35f else 0.80f
            val haloW = (if (ln.mark == LineMark.ON) 10f else 8f) * density
            drawLine(
                color = c.bg.copy(alpha = haloAlpha),
                start = a,
                end = b,
                strokeWidth = haloW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = baseColor.copy(alpha = alpha),
                start = a,
                end = b,
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
                pathEffect = effect
            )
            val mx = (a.x + b.x) / 2f
            val my = (a.y + b.y) / 2f - 10f * density
            when {
                !ln.label.isNullOrBlank() -> drawPillBadge(
                    text = ln.label,
                    cx = mx,
                    cy = my,
                    fillArgb = dangerArgb,
                    inkArgb = onFillArgb,
                    cornerDp = 4f
                )
                !ln.note.isNullOrBlank() -> drawPillBadge(
                    text = ln.note,
                    cx = mx,
                    cy = my,
                    fillArgb = elevatedArgb,
                    inkArgb = textArgb,
                    strokeArgb = borderStrongArgb,
                    cornerDp = 6f
                )
            }
        }

        // Off-map route continuation tail badge
        overlay.tail?.let { tail ->
            val tp = project(tail.lat, tail.lon)
            drawPillBadge(
                text = "› ${tail.text}",
                cx = tp.x + 28f * density,
                cy = tp.y + 22f * density,
                fillArgb = elevatedArgb,
                inkArgb = textArgb,
                strokeArgb = borderStrongArgb,
                cornerDp = 6f
            )
        }

        // Draggable route handles (gap midpoints & hop rings)
        for (hd in overlay.handles) {
            val hp = project(hd.lat, hd.lon)
            if (hd.kind == HandleKind.GAP) {
                drawCircle(c.elevated, radius = 8f * density, center = hp)
                drawCircle(c.accent, radius = 8f * density, center = hp, style = Stroke(width = 1.8f * density))
                val arm = 3.5f * density
                drawLine(c.accent, Offset(hp.x - arm, hp.y), Offset(hp.x + arm, hp.y), strokeWidth = 1.6f * density)
                drawLine(c.accent, Offset(hp.x, hp.y - arm), Offset(hp.x, hp.y + arm), strokeWidth = 1.6f * density)
            } else {
                drawCircle(c.accent.copy(alpha = 0.25f), radius = 15f * density, center = hp)
                drawCircle(c.accent, radius = 12f * density, center = hp, style = Stroke(width = 2.2f * density))
            }
        }

        // Rubber-band line while dragging a handle
        val activeDrag = draggingHandle
        val finger = dragFinger
        if (activeDrag != null && finger != null) {
            activeDrag.from?.let { fEnd ->
                val fp = project(fEnd.lat, fEnd.lon)
                drawLine(c.accent, fp, finger, strokeWidth = 3f * density, pathEffect = dashEffect)
            }
            activeDrag.to?.let { tEnd ->
                val tp = project(tEnd.lat, tEnd.lon)
                drawLine(c.accent, finger, tp, strokeWidth = 3f * density, pathEffect = dashEffect)
            }
            drawCircle(c.accent.copy(alpha = 0.28f), radius = 18f * density, center = finger)
            drawCircle(c.accent, radius = 8f * density, center = finger)
        }

        // Placed node markers or grouped cluster bubbles (`nodeCanvas.ts:379-572`)
        val drawn = buildDrawnItems(proj, grouping, placedNodes, apartKeys, selLower, maxY = h + 30f * density)

        // Spatial grid for non-overlapping labels (status bar + OSM attribution + top-right controls + pins + self beacon reserved first!)
        val taken = labelGrid
        taken.reset(w, h)
        if (topSafePx > 0f) {
            taken.add(0f, 0f, w, topSafePx + 4f * density)
        }
        // Reserve top-left OSM attribution pill area so labels never draw over `© участники OpenStreetMap`
        taken.add(0f, topSafePx, 200f * density, topSafePx + 24f * density)
        // Reserve top-right floating controls strip so labels never bleed under buttons
        taken.add((w - 58f * density).coerceAtLeast(0f), topSafePx, w, topSafePx + 240f * density)
        for (i in 0 until drawn.size) {
            val item = drawn[i]
            taken.add(item.x - item.r, item.y - item.r, item.x + item.r, item.y + item.r)
        }
        if (selfPos != null) {
            taken.add(selfPos.x - pinPx, selfPos.y - pinPx, selfPos.x + pinPx, selfPos.y + pinPx)
        }

        // 1. Draw all pins & cluster bubbles
        for (i in 0 until drawn.size) {
            val item = drawn[i]
            val groupMembers = item.group
            if (groupMembers != null && groupMembers.size > 1) {
                val hasSelected = item.isSelected
                val r = item.r
                // Outer glow or selection ring
                shapeStrokePaint.color = if (hasSelected) accentArgb else groupGlowArgb
                shapeStrokePaint.strokeWidth = (if (hasSelected) 2f else 4f) * density
                nativeCanvas.drawCircle(item.x, item.y, r + (if (hasSelected) 4f else 2f) * density, shapeStrokePaint)
                // Subtle drop shadow
                shapeFillPaint.color = android.graphics.Color.argb(56, 0, 0, 0)
                nativeCanvas.drawCircle(item.x, item.y + 1f * density, r + 0.5f * density, shapeFillPaint)
                // Background rim + mixed accent fill
                shapeFillPaint.color = bgArgb
                nativeCanvas.drawCircle(item.x, item.y, r, shapeFillPaint)
                shapeFillPaint.color = groupFillArgb
                nativeCanvas.drawCircle(item.x, item.y, (r - 2f * density).coerceAtLeast(1f), shapeFillPaint)
                // Count text
                val fm = clusterCountPaint.fontMetrics
                val cy = item.y - (fm.ascent + fm.descent) / 2f
                nativeCanvas.drawText(groupMembers.size.toString(), item.x, cy, clusterCountPaint)
            } else {
                val node = item.single ?: continue
                val ct = node.contact
                val lk = node.lowerKey
                val heardSec = ct.heardAtSecs
                val ageSec = if (heardSec > 0L) (nowSec - heardSec).coerceAtLeast(0L) else Long.MAX_VALUE
                val fresh = mapNodeFreshness(ct.type, ageSec)
                val stale = fresh == MapNodeFreshness.STALE
                val isSelected = item.isSelected
                val isRepeater = ct.type == 2
                val nameKey = node.name
                val (swatchFill, swatchInk) = nodeSwatch(nameKey)
                val bodyArgb = if (isRepeater) textArgb else swatchFill
                val scale = (item.r / pinPx).coerceIn(0.45f, 1.2f)
                val alphaFactor = if (fresh == MapNodeFreshness.AGING) 0.6f else 1f
                val alphaInt = (alphaFactor * 255f).toInt()

                if (isSelected) {
                    shapeStrokePaint.color = accentArgb
                    shapeStrokePaint.alpha = 255
                    shapeStrokePaint.strokeWidth = 2f * density * scale
                    nativeCanvas.drawCircle(item.x, item.y, (pinPx + (if (isRepeater) 5f else 4f) * density) * scale, shapeStrokePaint)
                }

                // Fast-path pin drawing: pre-baked sprites for repeaters + native drawCircle/drawRoundRect for people/rooms.
                when (ct.type) {
                    2 -> {
                        val sprite = when (fresh) {
                            MapNodeFreshness.FRESH -> repeaterSprites.fresh
                            MapNodeFreshness.AGING -> repeaterSprites.aging
                            MapNodeFreshness.STALE -> repeaterSprites.stale
                        }
                        val half = repeaterSprites.halfSizePx * scale
                        dstRect.set(item.x - half, item.y - half, item.x + half, item.y + half)
                        nativeCanvas.drawBitmap(sprite, null, dstRect, spritePaint)
                        if (scale >= 0.6f && dev.cm4ker.meshnet.app.model.SpoolerParsers.isNodeSpooler(snapshot, ct)) {
                            // Bottom-right accent circular down-arrow badge: keeps top-right clear for route numbers.
                            val bx = item.x + 8.4f * density * scale
                            val by = item.y + 8.4f * density * scale
                            val br = 4.9f * density * scale
                            shapeFillPaint.color = bgArgb
                            shapeFillPaint.alpha = 255
                            nativeCanvas.drawCircle(bx, by, br + 1.4f * density * scale, shapeFillPaint)
                            shapeFillPaint.color = accentArgb
                            nativeCanvas.drawCircle(bx, by, br, shapeFillPaint)
                            shapeStrokePaint.color = accentContrastArgb
                            shapeStrokePaint.alpha = 255
                            shapeStrokePaint.strokeWidth = 1.45f * density * scale
                            shapeStrokePaint.strokeCap = android.graphics.Paint.Cap.ROUND
                            val dy = 2.2f * density * scale
                            val aw = 2.0f * density * scale
                            nativeCanvas.drawLine(bx, by - dy, bx, by + dy, shapeStrokePaint)
                            nativeCanvas.drawLine(bx - aw, by + 0.1f * density * scale, bx, by + dy, shapeStrokePaint)
                            nativeCanvas.drawLine(bx + aw, by + 0.1f * density * scale, bx, by + dy, shapeStrokePaint)
                        }
                    }
                    3 -> {
                        val halfOuter = pinPx * scale
                        val halfInner = (pinPx - 2f * density) * scale
                        val cOuter = (6f * density * scale).coerceAtLeast(1f)
                        val cInner = (4f * density * scale).coerceAtLeast(1f)
                        val shadowGrow = 0.5f * density * scale
                        tempRectF.set(item.x - halfOuter - shadowGrow, item.y + 1f * density * scale - halfOuter - shadowGrow, item.x + halfOuter + shadowGrow, item.y + 1f * density * scale + halfOuter + shadowGrow)
                        shapeFillPaint.color = android.graphics.Color.argb((56f * alphaFactor).toInt(), 0, 0, 0)
                        nativeCanvas.drawRoundRect(tempRectF, cOuter + shadowGrow, cOuter + shadowGrow, shapeFillPaint)

                        tempRectF.set(item.x - halfOuter, item.y - halfOuter, item.x + halfOuter, item.y + halfOuter)
                        shapeFillPaint.color = bgArgb
                        shapeFillPaint.alpha = alphaInt
                        nativeCanvas.drawRoundRect(tempRectF, cOuter, cOuter, shapeFillPaint)

                        tempRectF.set(item.x - halfInner, item.y - halfInner, item.x + halfInner, item.y + halfInner)
                        shapeFillPaint.color = if (stale) bgArgb else bodyArgb
                        shapeFillPaint.alpha = alphaInt
                        nativeCanvas.drawRoundRect(tempRectF, cInner, cInner, shapeFillPaint)

                        if (stale) {
                            val halfMid = (pinPx - 1f * density) * scale
                            tempRectF.set(item.x - halfMid, item.y - halfMid, item.x + halfMid, item.y + halfMid)
                            shapeStrokePaint.color = bodyArgb
                            shapeStrokePaint.alpha = alphaInt
                            shapeStrokePaint.strokeWidth = 2f * density * scale
                            nativeCanvas.drawRoundRect(tempRectF, (5f * density * scale).coerceAtLeast(1f), (5f * density * scale).coerceAtLeast(1f), shapeStrokePaint)
                        }
                        if (scale >= 0.75f) {
                            glyphPaint.textSize = 10f * density * scale
                            glyphPaint.isFakeBoldText = true
                            glyphPaint.color = if (stale) swatchFill else swatchInk
                            glyphPaint.alpha = alphaInt
                            val fm = glyphPaint.fontMetrics
                            nativeCanvas.drawText("#", item.x, item.y - (fm.ascent + fm.descent) / 2f, glyphPaint)
                        }
                        shapeFillPaint.alpha = 255
                        shapeStrokePaint.alpha = 255
                    }
                    4 -> {
                        nativeCanvas.save()
                        nativeCanvas.translate(item.x, item.y)
                        nativeCanvas.scale(scale, scale)
                        buildPinPath(androidShapePath, 4, 0f, 1f * density, 0.5f * density)
                        shapeFillPaint.color = android.graphics.Color.argb((56f * alphaFactor).toInt(), 0, 0, 0)
                        nativeCanvas.drawPath(androidShapePath, shapeFillPaint)

                        buildPinPath(androidShapePath, 4, 0f, 0f, 0f)
                        shapeFillPaint.color = if (stale) bgArgb else bodyArgb
                        shapeFillPaint.alpha = alphaInt
                        nativeCanvas.drawPath(androidShapePath, shapeFillPaint)
                        if (stale) {
                            shapeStrokePaint.color = bodyArgb
                            shapeStrokePaint.alpha = alphaInt
                            shapeStrokePaint.strokeWidth = 2f * density
                            nativeCanvas.drawPath(androidShapePath, shapeStrokePaint)
                        }
                        shapeFillPaint.alpha = 255
                        shapeStrokePaint.alpha = 255
                        nativeCanvas.restore()
                    }
                    else -> {
                        val rOuter = pinPx * scale
                        val rInner = ((pinPx - 2f * density) * scale).coerceAtLeast(1f)
                        shapeFillPaint.color = android.graphics.Color.argb((56f * alphaFactor).toInt(), 0, 0, 0)
                        nativeCanvas.drawCircle(item.x, item.y + 1f * density * scale, rOuter + 0.5f * density * scale, shapeFillPaint)

                        shapeFillPaint.color = bgArgb
                        shapeFillPaint.alpha = alphaInt
                        nativeCanvas.drawCircle(item.x, item.y, rOuter, shapeFillPaint)

                        shapeFillPaint.color = if (stale) bgArgb else bodyArgb
                        shapeFillPaint.alpha = alphaInt
                        nativeCanvas.drawCircle(item.x, item.y, rInner, shapeFillPaint)

                        if (stale) {
                            shapeStrokePaint.color = bodyArgb
                            shapeStrokePaint.alpha = alphaInt
                            shapeStrokePaint.strokeWidth = 2f * density * scale
                            nativeCanvas.drawCircle(item.x, item.y, (pinPx - 1f * density) * scale, shapeStrokePaint)
                        }
                        val g = nodeGlyph(ct)
                        if (g.text.isNotEmpty() && scale >= 0.75f) {
                            glyphPaint.textSize = (if (g.isEmoji) 13f else 10f) * density * scale
                            glyphPaint.isFakeBoldText = !g.isEmoji
                            glyphPaint.color = if (stale) swatchFill else swatchInk
                            glyphPaint.alpha = alphaInt
                            val fm = glyphPaint.fontMetrics
                            val gy = item.y - (fm.ascent + fm.descent) / 2f + (if (g.isEmoji) 0.5f * scale else 0f) * density
                            nativeCanvas.drawText(g.text, item.x, gy, glyphPaint)
                        }
                        shapeFillPaint.alpha = 255
                        shapeStrokePaint.alpha = 255
                    }
                }

                // Route relay order pill (`nodeCanvas.ts:530-545`)
                val relayOrder = overlay.numbers[lk]
                if (relayOrder != null) {
                    val text = relayOrder.toString()
                    val pillW = max(16f * density, numberPaint.measureText(text) + 12f * density)
                    val pillH = 16f * density
                    val px0 = item.x + 2f * density
                    val py0 = item.y - 19f * density
                    shapeFillPaint.color = bgArgb
                    tempRectF.set(px0, py0, px0 + pillW, py0 + pillH)
                    nativeCanvas.drawRoundRect(tempRectF, 8f * density, 8f * density, shapeFillPaint)
                    shapeFillPaint.color = accentArgb
                    tempRectF.set(px0 + 2f * density, py0 + 2f * density, px0 + pillW - 2f * density, py0 + pillH - 2f * density)
                    nativeCanvas.drawRoundRect(tempRectF, 6f * density, 6f * density, shapeFillPaint)
                    val fm = numberPaint.fontMetrics
                    val ny = py0 + pillH / 2f - (fm.ascent + fm.descent) / 2f
                    nativeCanvas.drawText(text, px0 + pillW / 2f, ny, numberPaint)
                }
            }
        }

        // 2. Select non-overlapping labels by precomputed priority order (`labelOrder`)
        val singles = ArrayList<MapDrawnItem>(drawn.size)
        for (i in 0 until drawn.size) {
            val d = drawn[i]
            if (d.single != null) singles.add(d)
        }
        singles.sortWith(LABEL_ORDER_COMPARATOR)
        val nowBucket = nowMs / 30_000L
        val activeLang = OmmeshI18n.currentLang
        if (whenTextBucketRef[0] != nowBucket || whenTextLangRef[0] != activeLang) {
            whenTextCache.clear()
            whenTextBucketRef[0] = nowBucket
            whenTextLangRef[0] = activeLang
        }
        val justNowStr = OmmeshI18n.t("common.justNow")
        val mapNowStr = OmmeshI18n.t("mesh.map.now")
        val labels = ArrayList<MapPinLabel>(singles.size)
        for (i in 0 until singles.size) {
            val item = singles[i]
            if (item.y < minLabelY) continue
            val node = item.single ?: continue
            val ct = node.contact
            val lk = node.lowerKey
            val heardSec = ct.heardAtSecs
            val ageSec = if (heardSec > 0L) (nowSec - heardSec).coerceAtLeast(0L) else Long.MAX_VALUE
            val fresh = mapNodeFreshness(ct.type, ageSec)
            val name = node.name
            val whenText = if (heardSec > 0L) {
                whenTextCache.getOrPut(heardSec) {
                    val ago = formatAgo(heardSec, nowMs)
                    " · ${if (ago == justNowStr) mapNowStr else ago}"
                }
            } else ""
            val answered = lk in heardKeys
            val nameW = if (answered) {
                answeredNameWidthCache.getOrPut(name) {
                    labelFillPaint.textSize = 12f * density * mapLcdScale
                    labelFillPaint.typeface = mapUiBoldTypeface
                    labelFillPaint.isFakeBoldText = !isLcdLook
                    labelFillPaint.measureText(name)
                }
            } else {
                nameWidthCache.getOrPut(name) {
                    labelFillPaint.textSize = 11f * density * mapLcdScale
                    labelFillPaint.typeface = mapUiTypeface
                    labelFillPaint.isFakeBoldText = false
                    labelFillPaint.measureText(name)
                }
            }
            val whenW = if (whenText.isNotEmpty()) {
                whenWidthCache.getOrPut(whenText) {
                    labelFillPaint.textSize = 11f * density * mapLcdScale
                    labelFillPaint.typeface = mapUiTypeface
                    labelFillPaint.isFakeBoldText = false
                    labelFillPaint.measureText(whenText)
                }
            } else 0f
            val hasNum = overlay.numbers.containsKey(lk)
            val left = item.x + (if (hasNum) 19f * density else item.r + 4f * density)
            val bx0 = left
            val by0 = item.y - 8f * density
            val bx1 = left + nameW + whenW
            val by1 = item.y + 8f * density
            val isSel = item.isSelected
            if (!isSel && taken.hits(bx0, by0, bx1, by1)) continue
            taken.add(bx0, by0, bx1, by1)
            labels.add(MapPinLabel(item, ct, name, whenText, fresh, left, nameW))
        }

        // 3. Draw non-overlapping labels with crisp 3dp bg halo (`nodeCanvas.ts:437-459`)
        for (lbl in labels) {
            val lk = lbl.contact.lowerKey
            val answered = lk in heardKeys
            val aside = heardKeys.isNotEmpty() && !answered && (selLower == null || lk != selLower)
            val textSize = (if (answered) 12f else 11f) * density * mapLcdScale
            val labelTf = if (answered) mapUiBoldTypeface else mapUiTypeface
            labelStrokePaint.textSize = textSize
            labelStrokePaint.typeface = labelTf
            labelStrokePaint.isFakeBoldText = answered && !isLcdLook
            labelFillPaint.textSize = textSize
            labelFillPaint.typeface = labelTf
            labelFillPaint.isFakeBoldText = answered && !isLcdLook
            val fm = labelFillPaint.fontMetrics
            val baseline = lbl.item.y - (fm.ascent + fm.descent) / 2f
            nativeCanvas.drawText(lbl.name, lbl.left, baseline, labelStrokePaint)
            labelFillPaint.color = when {
                answered -> textArgb
                aside -> faintArgb
                lbl.freshness == MapNodeFreshness.STALE -> mutedArgb
                else -> textArgb
            }
            nativeCanvas.drawText(lbl.name, lbl.left, baseline, labelFillPaint)
            if (lbl.whenText.isNotEmpty()) {
                labelStrokePaint.textSize = 11f * density * mapLcdScale
                labelStrokePaint.typeface = mapUiTypeface
                labelStrokePaint.isFakeBoldText = false
                labelFillPaint.textSize = 11f * density * mapLcdScale
                labelFillPaint.typeface = mapUiTypeface
                labelFillPaint.isFakeBoldText = false
                labelFillPaint.color = faintArgb
                nativeCanvas.drawText(lbl.whenText, lbl.left + lbl.nameWidth, baseline, labelStrokePaint)
                nativeCanvas.drawText(lbl.whenText, lbl.left + lbl.nameWidth, baseline, labelFillPaint)
            }
        }

        // Overlay pins for historical repeaters no longer in contacts/map (`surveyOverlay`)
        for (pin in overlay.pins) {
            val pp = project(pin.lat, pin.lon)
            drawCircle(c.bg, radius = 6.5f * density, center = pp)
            drawCircle(c.text, radius = 4.5f * density, center = pp)
        }

        // Local survey point dots (ask=6dp, check=4dp, off=2.5dp, picked=8dp ringed)
        if (displayedSurvey != null && displayedSurvey.points.isNotEmpty()) {
            displayedSurvey.points.forEachIndexed { idx, pt ->
                val sp = project(pt.lat, pt.lon)
                if (sp.x < -20f * density || sp.x > w + 20f * density || sp.y < -20f * density || sp.y > h + 20f * density) {
                    return@forEachIndexed
                }
                val tone = toneFor(pt, surveyOnlyKey)
                val isPicked = idx == pickedSurveyPointIdx
                val dotColor = when (tone) {
                    CoverageTone.GOOD -> c.success
                    CoverageTone.FAIR -> c.warning
                    CoverageTone.WEAK -> c.danger
                    CoverageTone.NONE -> c.textMuted
                    null -> c.textFaint.copy(alpha = 0.45f)
                }
                if (isPicked) {
                    drawCircle(c.bg, radius = 10.5f * density, center = sp)
                    drawCircle(c.text, radius = 9f * density, center = sp)
                    drawCircle(dotColor, radius = 6.5f * density, center = sp)
                } else if (tone == null) {
                    drawCircle(dotColor, radius = 2.5f * density, center = sp)
                } else {
                    val r = if (pt.check) 4f * density else 6f * density
                    drawCircle(c.bg, radius = r + 1.5f * density, center = sp)
                    drawCircle(dotColor, radius = r, center = sp)
                }
            }
        }

        // Phone GPS accuracy halo (`c.text`, map.css:321-327) + hollow ring or directional course arrow + "Телефон" label
        if (phoneFix != null) {
            val mp = project(phoneFix.lat, phoneFix.lon)
            if (phoneAccuracyM != null && phoneAccuracyM > 0f) {
                val metresPerPx = (156_543.03392 * abs(cos(Math.toRadians(phoneFix.lat))).coerceAtLeast(0.05)) / (worldScale * density)
                val accPx = (phoneAccuracyM / metresPerPx).toFloat()
                if (accPx in (10f * density)..(max(w, h) * 0.8f)) {
                    drawCircle(c.text.copy(alpha = 0.10f), radius = accPx, center = mp)
                    drawCircle(c.text.copy(alpha = 0.30f), radius = accPx, center = mp, style = Stroke(width = 1.dp.toPx()))
                }
            }
            if (phoneMoving && phoneCourseDeg != null) {
                val relDeg = (phoneCourseDeg - camera.bearing).toFloat()
                nativeCanvas.save()
                nativeCanvas.translate(mp.x, mp.y)
                nativeCanvas.rotate(relDeg)
                val sz = 11f * density
                androidShapePath.reset()
                androidShapePath.moveTo(0f, -sz)
                androidShapePath.lineTo(sz * 0.72f, sz * 0.82f)
                androidShapePath.lineTo(0f, sz * 0.36f)
                androidShapePath.lineTo(-sz * 0.72f, sz * 0.82f)
                androidShapePath.close()
                shapeStrokePaint.color = bgArgb
                shapeStrokePaint.strokeWidth = 3.5f * density
                nativeCanvas.drawPath(androidShapePath, shapeStrokePaint)
                shapeFillPaint.color = accentArgb
                nativeCanvas.drawPath(androidShapePath, shapeFillPaint)
                nativeCanvas.restore()
            } else {
                drawCircle(c.bg, radius = 9.5f * density, center = mp)
                drawCircle(c.text, radius = 8f * density, center = mp)
                drawCircle(c.bg, radius = 4.5f * density, center = mp)
            }
            val showPhoneLabel = mp.y >= minLabelY && (selfPos == null || hypot(mp.x - selfPos.x, mp.y - selfPos.y) > 40f * density)
            if (showPhoneLabel) {
                val phoneName = OmmeshI18n.t("mesh.map.phone")
                labelStrokePaint.textSize = 11f * density * mapLcdScale
                labelStrokePaint.typeface = mapUiTypeface
                labelStrokePaint.isFakeBoldText = false
                labelFillPaint.textSize = 11f * density * mapLcdScale
                labelFillPaint.typeface = mapUiTypeface
                labelFillPaint.isFakeBoldText = false
                labelFillPaint.color = textArgb
                val fm = labelFillPaint.fontMetrics
                val baseline = mp.y - (fm.ascent + fm.descent) / 2f
                val nameLeft = mp.x + (if (phoneMoving) 18f else 13f) * density
                val pW = labelFillPaint.measureText(phoneName)
                if (!taken.hits(nameLeft, mp.y - 8f * density, nameLeft + pW, mp.y + 8f * density)) {
                    taken.add(nameLeft, mp.y - 8f * density, nameLeft + pW, mp.y + 8f * density)
                    nativeCanvas.drawText(phoneName, nameLeft, baseline, labelStrokePaint)
                    nativeCanvas.drawText(phoneName, nameLeft, baseline, labelFillPaint)
                }
            }
        }

        // Self radio beacon ("Моё радио" — dot & label here; expanding pulse draws clipped with crisp dot in sibling layer!)
        if (selfPos != null) {
            // `.map-self-dot`: 14dp total diameter (`inset: 4px` inside 22px) with 2.5dp `--bg` rim and `--accent` core
            drawCircle(c.bg, radius = 7f * density, center = selfPos)
            drawCircle(c.accent, radius = 4.5f * density, center = selfPos)

            if (selfPos.y >= minLabelY) {
                val thisRadioLabel = OmmeshI18n.t("mesh.map.thisRadio")
                val selfName = self?.name?.ifBlank { thisRadioLabel } ?: thisRadioLabel
                labelStrokePaint.textSize = 11f * density * mapLcdScale
                labelStrokePaint.typeface = mapUiTypeface
                labelStrokePaint.isFakeBoldText = false
                labelFillPaint.textSize = 11f * density * mapLcdScale
                labelFillPaint.typeface = mapUiTypeface
                labelFillPaint.isFakeBoldText = false
                labelFillPaint.color = textArgb
                val fm = labelFillPaint.fontMetrics
                val baseline = selfPos.y - (fm.ascent + fm.descent) / 2f
                val nameLeft = selfPos.x + 15f * density
                val sW = labelFillPaint.measureText(selfName)
                if (!taken.hits(nameLeft, selfPos.y - 8f * density, nameLeft + sW, selfPos.y + 8f * density)) {
                    nativeCanvas.drawText(selfName, nameLeft, baseline, labelStrokePaint)
                    nativeCanvas.drawText(selfName, nameLeft, baseline, labelFillPaint)
                }
            }
        }
        } finally {
            nativeCanvas.restore()
        }
    }
    if (selfHasPos) {
        val selfInfo = self!!
        SelfRadioPulseOverlay(
            lat = selfInfo.lat,
            lon = selfInfo.lon,
            camera = camera,
            accentColor = c.accent,
            bgColor = c.bg,
            visibleBottomPxProvider = visibleBottomPxProvider,
            pauseProvider = pauseSelfPulseProvider,
            modifier = Modifier.fillMaxSize()
        )
    }
    }
}

/**
 * Lightweight expanding pulse for "Моё радио" drawn directly onto a single `Canvas` with
 * `drawCircle(accentColor.copy(alpha = ...))` (zero `graphicsLayer { alpha }` `saveLayer` FBO
 * switches, zero `BoxWithConstraints`). Ticks at a gentle ~24 FPS with a calm rest between pulses
 * so idle power and Mali-G71 GPU load stay near zero instead of pinning RenderThread at 60 FPS.
 */
@Composable
private fun SelfRadioPulseOverlay(
    lat: Double,
    lon: Double,
    camera: MapCameraState,
    accentColor: Color,
    bgColor: Color,
    visibleBottomPxProvider: () -> Float,
    pauseProvider: () -> Boolean,
    modifier: Modifier = Modifier
) {
    val paused by remember(pauseProvider) {
        androidx.compose.runtime.derivedStateOf { pauseProvider() }
    }
    if (paused) return
    val density = LocalDensity.current.density
    val pulseProgress = remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(Unit) {
        val stepMs = 42L // ~24 fps during the expanding wave
        val pulseDurationMs = 1_800L
        val restDurationMs = 1_600L
        while (true) {
            var elapsed = 0L
            while (elapsed <= pulseDurationMs) {
                val linear = (elapsed.toFloat() / pulseDurationMs.toFloat()).coerceIn(0f, 1f)
                pulseProgress.floatValue = LinearOutSlowInEasing.transform(linear)
                delay(stepMs)
                elapsed += stepMs
            }
            pulseProgress.floatValue = -1f
            delay(restDurationMs)
        }
    }
    Canvas(modifier = modifier.graphicsLayer()) {
        val t = pulseProgress.floatValue
        if (t < 0f) return@Canvas
        val visBottom = visibleBottomPxProvider().coerceIn(0f, size.height)
        if (visBottom <= 1f) return@Canvas
        val pos = camera.project(lat, lon, size.width, size.height, density)
        val maxR = 25f * density
        if (pos.x < -maxR || pos.x > size.width + maxR || pos.y < -maxR || pos.y > visBottom + maxR) return@Canvas
        val radiusPx = (11f * (0.6f + 1.6f * t)) * density
        val alpha = (0.38f * (1f - t)).coerceIn(0f, 0.38f)
        if (alpha > 0.005f) {
            drawCircle(
                color = accentColor.copy(alpha = alpha),
                radius = radiusPx,
                center = pos
            )
            // Re-stamp crisp 14dp self dot on top so the expanding wave stays underneath it.
            drawCircle(color = bgColor, radius = 7f * density, center = pos)
            drawCircle(color = accentColor, radius = 4.5f * density, center = pos)
        }
    }
}

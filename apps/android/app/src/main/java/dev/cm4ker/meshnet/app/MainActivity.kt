package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.service.RadioChatRequest
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.content.res.Configuration
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.view.Display
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import android.widget.Toast
import kotlinx.coroutines.launch
import dev.cm4ker.meshnet.app.model.ConnectStage
import dev.cm4ker.meshnet.app.model.SessionStatus
import dev.cm4ker.meshnet.app.radio.BleDeviceInfo
import dev.cm4ker.meshnet.app.radio.BleDeviceRole
import dev.cm4ker.meshnet.app.radio.BleScanner
import dev.cm4ker.meshnet.app.radio.mayConnectBle
import dev.cm4ker.meshnet.app.service.DirectShareManager
import dev.cm4ker.meshnet.app.service.MeshRelayService
import dev.cm4ker.meshnet.app.service.MessageNotifier
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.CapacitorWebViewMigrator
import dev.cm4ker.meshnet.app.session.DraftsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.RadioSessionManager
import dev.cm4ker.meshnet.app.session.ReleaseInfo
import dev.cm4ker.meshnet.app.session.UpdateChecker
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.ui.components.HolidaySnowOverlay
import dev.cm4ker.meshnet.app.ui.components.NativeLaunchIntro
import dev.cm4ker.meshnet.app.ui.components.NewYearController
import dev.cm4ker.meshnet.app.ui.components.NewYearOverlay
import dev.cm4ker.meshnet.app.ui.components.NewYearSchedule
import dev.cm4ker.meshnet.app.ui.screens.AppSettings
import dev.cm4ker.meshnet.app.ui.screens.ConnectScreen
import dev.cm4ker.meshnet.app.ui.screens.ExportDocumentIoScope
import dev.cm4ker.meshnet.app.ui.screens.LastRadioInfo
import dev.cm4ker.meshnet.app.ui.screens.LocalSafDocumentExporter
import dev.cm4ker.meshnet.app.ui.screens.NodeSubPageKind
import dev.cm4ker.meshnet.app.ui.screens.ParityRoute
import dev.cm4ker.meshnet.app.ui.screens.PendingExportStore
import dev.cm4ker.meshnet.app.ui.screens.PendingSafExport
import dev.cm4ker.meshnet.app.ui.screens.SafDocumentExporter
import dev.cm4ker.meshnet.app.ui.screens.SafExportKind
import dev.cm4ker.meshnet.app.ui.screens.SafExportOutcome
import dev.cm4ker.meshnet.app.ui.screens.SettingsSubPage
import dev.cm4ker.meshnet.app.ui.screens.UpdateReleaseInfo
import dev.cm4ker.meshnet.app.ui.screens.VERIFIED_FULL_BACKUP_PREFIX
import dev.cm4ker.meshnet.app.ui.screens.WorkspaceScreen
import dev.cm4ker.meshnet.app.ui.screens.WorkspaceTab
import dev.cm4ker.meshnet.app.ui.screens.decodePendingSafExport
import dev.cm4ker.meshnet.app.ui.screens.deleteDocumentQuietly
import dev.cm4ker.meshnet.app.ui.screens.encodePendingSafExport
import dev.cm4ker.meshnet.app.ui.screens.openSafDocumentForWrite
import dev.cm4ker.meshnet.app.ui.screens.recordKeySavedAt
import dev.cm4ker.meshnet.app.ui.screens.writeBackupDocument
import dev.cm4ker.meshnet.app.ui.screens.writeStagedDocument
import dev.cm4ker.meshnet.app.ui.theme.OmmeshTheme
import dev.cm4ker.meshnet.app.ui.theme.findOmmeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

private const val PREF_NATIVE_INTRO_SEEN = "native_launch_intro_v1_seen"
private const val PREF_NEW_YEAR_CELEBRATED = "new_year_celebrated_year"

private data class ParityRequest(
    val seq: Int,
    val screen: String?,
    val theme: String?,
    val stressBurst: Int = 0,
    val consoleCmd: String? = null,
    val lang: String? = null
)

class MainActivity : ComponentActivity() {
    private lateinit var radioManager: RadioSessionManager
    private val controller: OmmeshController get() = radioManager.currentController
    private val parityRequests = MutableStateFlow<ParityRequest?>(null)
    private val deepLinkConversation = MutableStateFlow<RadioChatRequest?>(null)
    private var consumedLaunchChat = false
    private val deepLinkProfile = MutableStateFlow<Pair<Int, String>?>(null)
    private val deepLinkMiniApp = MutableStateFlow<Triple<Int, String, String?>?>(null)
    private val openRunningSurveyReq = MutableStateFlow(0)
    private val incomingShareText = MutableStateFlow<Pair<Int, String>?>(null)
    private val pendingDirectShare = MutableStateFlow<Triple<Int, String, String>?>(null)
    private val locationEnabledFlow = MutableStateFlow(true)
    private var paritySeq = 0

    private val blePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            radioManager.startBleScan()
        }
    }

    private var openBluetoothSettings by mutableStateOf(false)
    private val connectPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        openBluetoothSettings = !granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)
        if (granted) radioManager.resumeAfterBlePermission()
    }

    private fun allowSavedBleConnection() {
        // This is invoked only by a user action, never by startup or a background retry.
        if (mayConnectBle(this)) radioManager.resumeAfterBlePermission()
        else if (openBluetoothSettings) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            connectPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* MessageNotifier checks runtime permission before posting */ }

    private var pendingSafExport: PendingSafExport? = null
    private val safExportBusy = MutableStateFlow<SafExportKind?>(null)
    private val safExportOutcome = MutableStateFlow<SafExportOutcome?>(null)
    private var safExportSeq = 0

    private val createJsonDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        handleSafDocumentResult(uri)
    }

    private val safDocumentExporter = object : SafDocumentExporter {
        override val busyKind: StateFlow<SafExportKind?> = safExportBusy
        override val lastOutcome: StateFlow<SafExportOutcome?> = safExportOutcome

        override fun launch(fileName: String, request: PendingSafExport): Boolean {
            if (pendingSafExport != null || safExportBusy.value != null) return false
            pendingSafExport = request
            safExportBusy.value = request.kind
            return runCatching {
                createJsonDocumentLauncher.launch(fileName)
                true
            }.getOrElse {
                pendingSafExport = null
                safExportBusy.value = null
                false
            }
        }

        override fun consumeOutcome(seq: Int) {
            if (safExportOutcome.value?.seq == seq) {
                safExportOutcome.value = null
            }
        }
    }

    private fun handleSafDocumentResult(uri: Uri?) {
        val req = pendingSafExport
        pendingSafExport = null
        val appContext = applicationContext
        if (req == null) {
            if (uri != null) {
                ExportDocumentIoScope.launch {
                    deleteDocumentQuietly(appContext.contentResolver, uri)
                }
            }
            safExportBusy.value = null
            return
        }
        if (uri == null) {
            when (req.kind) {
                SafExportKind.HISTORY -> ExportDocumentIoScope.launch {
                    PendingExportStore.discardDisk(appContext.cacheDir, req.token)
                }
                SafExportKind.BACKUP, SafExportKind.KEY -> PendingExportStore.discardInMemory(req.token)
            }
            safExportBusy.value = null
            return
        }
        safExportBusy.value = req.kind
        ExportDocumentIoScope.launch {
            val written = when (req.kind) {
                SafExportKind.HISTORY -> try {
                    val staged = PendingExportStore.stagedFile(appContext.cacheDir, req.token)
                    staged != null && writeStagedDocument(staged) {
                        openSafDocumentForWrite(appContext.contentResolver, uri)
                    }
                } finally {
                    PendingExportStore.discardDisk(appContext.cacheDir, req.token)
                }
                SafExportKind.BACKUP, SafExportKind.KEY -> {
                    val payload = PendingExportStore.takeFromMemory(req.token)
                    payload != null && writeBackupDocument(payload) {
                        openSafDocumentForWrite(appContext.contentResolver, uri)
                    }
                }
            }
            if (!written) {
                deleteDocumentQuietly(appContext.contentResolver, uri)
            }
            withContext(Dispatchers.Main) {
                if (written) {
                    val now = System.currentTimeMillis()
                    when (req.kind) {
                        SafExportKind.HISTORY -> Unit
                        SafExportKind.BACKUP -> req.radioKey?.let { key ->
                            if (req.hasValidatedKey) {
                                appContext.getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
                                    .edit()
                                    .putLong(VERIFIED_FULL_BACKUP_PREFIX + key.lowercase(Locale.ROOT), now)
                                    .apply()
                            }
                            AppSettingsStore.setLastBackupAt(key, now)
                        }
                        SafExportKind.KEY -> req.radioKey?.let { key ->
                            recordKeySavedAt(appContext, key, now)
                        }
                    }
                }
                val toastKey = when (req.kind) {
                    SafExportKind.HISTORY -> if (written) "radio.history.downloaded" else "radio.history.androidSaveFailed"
                    SafExportKind.BACKUP -> when {
                        !written -> "radio.backup.androidSaveFailed"
                        req.hasValidatedKey -> "radio.backup.downloaded"
                        else -> "radio.backup.androidSavedWithoutKey"
                    }
                    SafExportKind.KEY -> if (written) "radio.key.downloaded" else "radio.backup.androidSaveFailed"
                }
                safExportBusy.value = null
                safExportSeq += 1
                val outcome = SafExportOutcome(safExportSeq, req.kind, written, toastKey)
                safExportOutcome.value = outcome
                // If the originating settings subpage unmounted while the file picker was open
                // (e.g. radio disconnect or process recreation), still inform the user via Toast.
                lifecycleScope.launch {
                    delay(250L)
                    if (safExportOutcome.value?.seq == outcome.seq) {
                        safExportOutcome.value = null
                        Toast.makeText(appContext, OmmeshI18n.t(outcome.toastKey), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0

        if (!fromHistory) {
            val intentRadio = DirectShareManager.extractTargetRadio(intent)
                ?: intent.getStringExtra(MessageNotifier.EXTRA_NOTIFICATION_RADIO)?.takeIf { it.isNotBlank() }
            if (!intentRadio.isNullOrBlank() && ::radioManager.isInitialized) {
                radioManager.selectRadioByKey(intentRadio)
            }
            if (intent.getBooleanExtra(MeshRelayService.EXTRA_OPEN_RUNNING_SURVEY, false)) {
                paritySeq += 1
                openRunningSurveyReq.value = paritySeq
            }

            if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
                val shared = DirectShareManager.composeSharedText(
                    title = intent.getStringExtra(Intent.EXTRA_SUBJECT),
                    text = intent.getStringExtra(Intent.EXTRA_TEXT)
                )
                val targetConv = DirectShareManager.extractTargetConversation(intent)
                if (shared.isNotEmpty()) {
                    paritySeq += 1
                    if (!targetConv.isNullOrBlank()) {
                        pendingDirectShare.value = Triple(paritySeq, targetConv, shared)
                    } else {
                        incomingShareText.value = paritySeq to shared
                    }
                }
            } else {
                val openConv = intent.getStringExtra(MessageNotifier.EXTRA_OPEN_CONVERSATION)
                    ?: DirectShareManager.extractTargetConversation(intent)
                if (!consumedLaunchChat && !openConv.isNullOrBlank()) {
                    paritySeq += 1
                    val radio = if (intent.hasExtra(MessageNotifier.EXTRA_OPEN_CONVERSATION))
                        intent.getStringExtra(MessageNotifier.EXTRA_NOTIFICATION_RADIO).orEmpty() else null
                    deepLinkConversation.value = RadioChatRequest(paritySeq, openConv, radio)
                }

                val openProfile = intent.getStringExtra(MessageNotifier.EXTRA_OPEN_PROFILE)
                if (!openProfile.isNullOrBlank()) {
                    paritySeq += 1
                    deepLinkProfile.value = paritySeq to openProfile
                }

                val openMiniApp = intent.getStringExtra(MessageNotifier.EXTRA_OPEN_MINIAPP)
                if (!openMiniApp.isNullOrBlank()) {
                    val activityId = intent.getStringExtra(MessageNotifier.EXTRA_OPEN_MINIAPP_ACTIVITY)
                        ?.takeIf { it.isNotBlank() }
                    paritySeq += 1
                    deepLinkMiniApp.value = Triple(paritySeq, openMiniApp, activityId)
                }
            }
        }

        if (fromHistory || !BuildConfig.DEBUG) return
        val screen = intent.getStringExtra("parity_screen")
        val theme = intent.getStringExtra("parity_theme")
        val stressBurst = intent.getIntExtra("stress_burst", 0)
        val consoleCmd = intent.getStringExtra("console_cmd")
        val lang = intent.getStringExtra("parity_lang")
        intent.removeExtra("parity_screen")
        intent.removeExtra("parity_theme")
        intent.removeExtra("stress_burst")
        intent.removeExtra("console_cmd")
        intent.removeExtra("parity_lang")
        if (!lang.isNullOrBlank()) {
            AppSettingsStore.setLanguage(lang)
        }
        if (screen != null || theme != null || stressBurst > 0 || consoleCmd != null || lang != null) {
            paritySeq += 1
            parityRequests.value = ParityRequest(paritySeq, screen, theme, stressBurst, consoleCmd, lang)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("consumed_launch_chat", consumedLaunchChat)
        pendingSafExport?.let { outState.putString("pending_saf_export", encodePendingSafExport(it)) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumedLaunchChat = false
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        if (::radioManager.isInitialized) {
            radioManager.onAppForeground()
        }
    }

    override fun onResume() {
        super.onResume()
        if (mayConnectBle(this)) openBluetoothSettings = false
        locationEnabledFlow.value = BleScanner.isLocationEnabled(this)
        if (::radioManager.isInitialized) {
            radioManager.onAppForeground()
        }
    }

    override fun onStop() {
        if (::radioManager.isInitialized) {
            radioManager.onAppBackground()
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        consumedLaunchChat = savedInstanceState?.getBoolean("consumed_launch_chat") == true
        pendingSafExport = decodePendingSafExport(savedInstanceState?.getString("pending_saf_export"))
        safExportBusy.value = pendingSafExport?.kind
        fitBarsToTurn()
        preferFastestRefresh()

        radioManager = (application as OmmeshApp).radioManager
        val prefs = getSharedPreferences(AppSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        AppSettingsStore.init(this)
        DraftsStore.init(this)
        OmmeshI18n.init(prefs)
        locationEnabledFlow.value = BleScanner.isLocationEnabled(this)

        handleIntent(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                MeshRelayService.foregroundWarning.collect { key ->
                    if (key != null) {
                        Toast.makeText(this@MainActivity, OmmeshI18n.t(key), Toast.LENGTH_LONG).show()
                        MeshRelayService.acknowledgeWarning(key)
                    }
                }
            }
        }

        setContent {
            val appPrefs by AppSettingsStore.prefs.collectAsState()
            val activeLang by OmmeshI18n.activeLangFlow.collectAsState()
            val activeCtrl by radioManager.activeController.collectAsState()
            val activeSlotId by radioManager.activeSlotId.collectAsState()
            val radioSlots by radioManager.slotSummaries.collectAsState()
            val addSlot by radioManager.addSlot.collectAsState()
            val multiToast by radioManager.toast.collectAsState()

            val snapshot by activeCtrl.snapshot.collectAsState()
            val transportLabel by activeCtrl.transportLabel.collectAsState()
            val activeTargetLabel by activeCtrl.activeTargetLabel.collectAsState()
            val connecting by activeCtrl.connecting.collectAsState()
            val connectStage by activeCtrl.connectStage.collectAsState()
            val linkState by activeCtrl.linkState.collectAsState()
            val bleDevices by radioManager.bleDevices.collectAsState()
            val scanning by radioManager.scanning.collectAsState()
            val bleError by radioManager.bleError.collectAsState()
            val parityReq by parityRequests.collectAsState()

            LaunchedEffect(multiToast?.seq) {
                val t = multiToast ?: return@LaunchedEffect
                Toast.makeText(this@MainActivity, t.text, Toast.LENGTH_SHORT).show()
                radioManager.consumeToast(t.seq)
            }
            val notifConv by deepLinkConversation.collectAsState()
            val notifProfile by deepLinkProfile.collectAsState()
            val notifMiniApp by deepLinkMiniApp.collectAsState()
            val openSurveySeq by openRunningSurveyReq.collectAsState()
            val pendingShare by pendingDirectShare.collectAsState()
            val locationEnabled by locationEnabledFlow.collectAsState()
            val newBuildState by UpdateChecker.state.collectAsState()
            val holidayState by NewYearController.state.collectAsState()
            var newYearClockTick by remember { mutableIntStateOf(0) }

            DisposableEffect(Unit) {
                val lifecycleObs = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        newYearClockTick += 1
                    }
                }
                lifecycle.addObserver(lifecycleObs)
                val timeReceiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        newYearClockTick += 1
                    }
                }
                val timeFilter = IntentFilter().apply {
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
                }
                ContextCompat.registerReceiver(
                    this@MainActivity,
                    timeReceiver,
                    timeFilter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                onDispose {
                    lifecycle.removeObserver(lifecycleObs)
                    runCatching { unregisterReceiver(timeReceiver) }
                }
            }

            LaunchedEffect(newYearClockTick) {
                while (true) {
                    val now = System.currentTimeMillis()
                    val celebrated = prefs.getInt(PREF_NEW_YEAR_CELEBRATED, 0)
                    val remaining = NewYearSchedule.msUntilNextCelebration(now, celebrated)
                    if (remaining == 0L) {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            val year = NewYearSchedule.yearAt(now)
                            prefs.edit().putInt(PREF_NEW_YEAR_CELEBRATED, year).apply()
                            NewYearController.triggerMidnight(year)
                        }
                        delay(65_000L)
                    } else {
                        delay(NewYearSchedule.nextTimerDelayMs(remaining).coerceAtLeast(50L))
                    }
                }
            }

            val permissionActionKey = if (openBluetoothSettings) "connect.permission.openSettings"
                else "connect.permission.allowBluetooth"
            var legacyTcpVersion by remember { mutableIntStateOf(0) }
            var migrationRevision by remember { mutableIntStateOf(0) }
            val migrationStart = remember { CapacitorWebViewMigrator.state(applicationContext) }
            var migratingFromCapacitor by remember { mutableStateOf(migrationStart == CapacitorWebViewMigrator.State.AUTOMATIC) }
            var migrationDecision by remember { mutableStateOf(migrationStart == CapacitorWebViewMigrator.State.PAUSED) }
            var migrationRequest by remember { mutableIntStateOf(0) }
            var introUpgradeMode by remember { mutableStateOf(migrationStart == CapacitorWebViewMigrator.State.AUTOMATIC) }
            var introSimulatedMigrating by remember { mutableStateOf(false) }
            var introPlayNonce by remember { mutableIntStateOf(0) }
            val hasDeepLinkOnLaunch = remember {
                deepLinkConversation.value != null ||
                    deepLinkProfile.value != null ||
                    deepLinkMiniApp.value != null ||
                    pendingDirectShare.value != null ||
                    incomingShareText.value != null ||
                    openRunningSurveyReq.value > 0
            }
            var showLaunchIntro by remember {
                val isParityLaunch = parityRequests.value != null
                val alreadySeen = prefs.getBoolean(PREF_NATIVE_INTRO_SEEN, false)
                val shouldShow = migrationStart == CapacitorWebViewMigrator.State.AUTOMATIC ||
                    (!alreadySeen && !isParityLaunch && !hasDeepLinkOnLaunch &&
                        migrationStart != CapacitorWebViewMigrator.State.PAUSED)
                mutableStateOf(shouldShow)
            }
            var parityRoute by remember { mutableStateOf<ParityRoute?>(null) }

            LaunchedEffect(introPlayNonce, introSimulatedMigrating) {
                if (introSimulatedMigrating) {
                    delay(2_200L)
                    introSimulatedMigrating = false
                }
            }

            val radioKey = snapshot.selfInfo?.publicKey.orEmpty()
            val lastRadio = remember(
                snapshot.status,
                snapshot.selfInfo?.name,
                snapshot.selfInfo?.publicKey,
                linkState.dropped,
                appPrefs,
                migrationRevision
            ) {
                loadLastRadio(prefs)
            }
            val legacyRememberedTcp = remember(appPrefs.rememberedTcp, legacyTcpVersion) {
                prefs.getStringSet("remembered_tcp", emptySet())?.toList()?.sorted().orEmpty()
            }
            val appSettings = remember(appPrefs) {
                AppSettings(
                    notificationsEnabled = appPrefs.notificationsEnabled,
                    notifySound = appPrefs.soundDirect != OmmeshAppPrefs.SIGNAL_NONE ||
                        appPrefs.soundChats != OmmeshAppPrefs.SIGNAL_NONE ||
                        appPrefs.soundNodes != OmmeshAppPrefs.SIGNAL_NONE ||
                        appPrefs.soundApps != OmmeshAppPrefs.SIGNAL_NONE,
                    notifyVibrate = appPrefs.notifyVibrate,
                    homoglyphsEnabled = appPrefs.lookalikesExact,
                    linkPreviewsEnabled = appPrefs.previewMode != OmmeshAppPrefs.PREVIEW_OFF,
                    followSystemTheme = appPrefs.followSystemTheme,
                    textScaleIdx = appPrefs.textScaleIdx,
                    largeEmoji = appPrefs.largeEmoji
                )
            }
            val themeId = appPrefs.themeId
            val chatBackdropEnabled = appPrefs.chatBackground != OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND
            val pinnedIds = remember(appPrefs.pinnedByRadio, radioKey) {
                if (radioKey.isNotEmpty()) appPrefs.pinnedChats(radioKey) else setOf("ch:0")
            }
            val mutedIds = appPrefs.mutedChats

            val looksForBuilds = remember(applicationContext) {
                UpdateChecker.looksForBuilds(applicationContext)
            }
            val availableUpdate = remember(newBuildState, looksForBuilds) {
                if (looksForBuilds) UpdateReleaseInfo.from(newBuildState) else null
            }
            val bundledNews by produceState<List<ReleaseInfo>>(initialValue = emptyList()) {
                value = loadBundledNewsReleases(applicationContext)
            }
            val newestNewsVersion = remember(bundledNews) { bundledNews.firstOrNull()?.version }
            val ranBeforeLaunch = remember {
                prefs.contains("last_kind") || prefs.contains("theme_id") || prefs.contains("notif_perm_asked")
            }
            val unseenNews = remember(bundledNews, appPrefs.seenNewsVersion, ranBeforeLaunch) {
                computeUnseenNewsVersion(
                    releases = bundledNews,
                    seenVersion = appPrefs.seenNewsVersion,
                    ranBefore = ranBeforeLaunch
                )
            }

            // Record seen version automatically on fresh first install or fixes-only release (news.ts#arrival)
            LaunchedEffect(bundledNews, appPrefs.seenNewsVersion, ranBeforeLaunch) {
                val newest = bundledNews.firstOrNull()?.version ?: return@LaunchedEffect
                val seen = appPrefs.seenNewsVersion
                if (seen == null && !ranBeforeLaunch) {
                    AppSettingsStore.setSeenNewsVersion(newest)
                } else {
                    val fresh = bundledNews.filter { r ->
                        if (seen == null) r.version == newest
                        else UpdateChecker.compareVersions(r.version, seen) > 0
                    }
                    if (fresh.isNotEmpty() && fresh.none { rel -> rel.items.any { it.kind == "new" } }) {
                        AppSettingsStore.setSeenNewsVersion(newest)
                    }
                }
            }

            // Non-blocking release APK update check on launch (6-hour cache window; skipped on Play builds)
            LaunchedEffect(looksForBuilds) {
                if (!looksForBuilds) return@LaunchedEffect
                UpdateChecker.restoreCached(prefs, BuildConfig.VERSION_NAME)
                UpdateChecker.checkForBuild(prefs, BuildConfig.VERSION_NAME, force = false, enabled = true)
            }

            // Keep active radio key synchronized with the draft editor
            LaunchedEffect(radioKey) {
                if (radioKey.isNotEmpty()) {
                    DraftsStore.setActiveRadio(radioKey)
                }
            }

            // Re-sync Android O+ notification channels whenever sound, vibrate, or language changes
            LaunchedEffect(
                activeLang,
                appPrefs.notifyVibrate,
                appPrefs.soundDirect,
                appPrefs.soundChats,
                appPrefs.soundNodes,
                appPrefs.soundApps,
                appPrefs.perChatSound,
                appPrefs.perAppSound
            ) {
                MessageNotifier.syncChannels(this@MainActivity, appPrefs)
            }

            // Direct Share target: insert shared text directly into DraftsStore and open that chat
            LaunchedEffect(pendingShare?.first, radioKey) {
                val req = pendingShare ?: return@LaunchedEffect
                if (radioKey.isBlank()) return@LaunchedEffect
                val (_, targetConv, sharedText) = req
                val cur = DraftsStore.get(radioKey, targetConv).trim()
                val next = if (cur.isEmpty()) sharedText else "$cur $sharedText"
                DraftsStore.set(radioKey, targetConv, next)
                paritySeq += 1
                deepLinkConversation.value = RadioChatRequest(paritySeq, targetConv, null)
                pendingDirectShare.value = null
            }

            fun connectToLast(last: LastRadioInfo?) {
                when (last?.kind) {
                    "ble" -> if (!last.address.isNullOrBlank()) {
                        controller.connectBle(
                            BleDeviceInfo(
                                address = last.address,
                                name = last.name,
                                rssi = null,
                                role = if (last.isRelay) BleDeviceRole.PHONE else BleDeviceRole.RADIO
                            )
                        )
                    }
                    "tcp" -> if (!last.tcpHost.isNullOrBlank()) {
                        controller.connectTcp(last.tcpHost, last.tcpPort)
                    }
                    "demo" -> controller.connectDemo(throughPhone = false)
                    "demo_phone" -> controller.connectDemo(throughPhone = true)
                }
            }

            val systemDark = isSystemInDarkTheme()
            val effectiveThemeId = if (appPrefs.followSystemTheme) {
                if (systemDark) "one-dark" else "one-light"
            } else {
                themeId
            }
            val palette = remember(effectiveThemeId) { findOmmeshTheme(effectiveThemeId) }

            CompositionLocalProvider(LocalSafDocumentExporter provides safDocumentExporter) {
            OmmeshTheme(
                palette = palette,
                textScale = appPrefs.textScale(),
                followSystemTextSize = appPrefs.followSystemTextSize
            ) {
                val connected = connectStage == ConnectStage.READY ||
                    (connectStage == ConnectStage.IDLE && (snapshot.status == SessionStatus.READY ||
                        (snapshot.status == SessionStatus.SYNCING && snapshot.selfInfo != null)))
                val showWorkspace = connected || (linkState.dropped && snapshot.selfInfo != null)

                // Request Android 13+ POST_NOTIFICATIONS once on first successful radio connection (App.tsx:215-218)
                LaunchedEffect(connected) {
                    if (connected) {
                        askNotificationPermissionOnce(prefs)
                    }
                }

                var handledBurstSeq by remember { mutableStateOf(0) }
                var handledConnectSeq by remember { mutableStateOf(0) }
                var handledDemoConnectSeq by remember { mutableStateOf(0) }
                LaunchedEffect(parityReq?.seq, connected, connectStage, snapshot.status, snapshot.contacts.size) {
                    val req = parityReq ?: return@LaunchedEffect
                    fun consumeParityReq() {
                        if (parityRequests.value?.seq == req.seq) {
                            parityRequests.value = null
                        }
                    }
                    if (req.theme != null && req.theme != appPrefs.themeId) {
                        AppSettingsStore.setTheme(req.theme, followSystem = false)
                    }
                    if (req.screen != null && appPrefs.chatBackground != OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND) {
                        AppSettingsStore.setChatBackground(OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND)
                    }
                    val screen = req.screen
                    if (screen == "launch_intro" || screen == "launch_intro_migrate") {
                        introUpgradeMode = screen == "launch_intro_migrate"
                        introSimulatedMigrating = screen == "launch_intro_migrate"
                        introPlayNonce += 1
                        showLaunchIntro = true
                        consumeParityReq()
                        return@LaunchedEffect
                    }
                    if (screen == "new_year") {
                        NewYearController.previewFireworks()
                        consumeParityReq()
                        return@LaunchedEffect
                    }
                    if (screen == "new_year_snow") {
                        NewYearController.setForceSnow(true)
                        consumeParityReq()
                        return@LaunchedEffect
                    }
                    if (screen == "connect") {
                        if (handledConnectSeq != req.seq) {
                            handledConnectSeq = req.seq
                            if (connected || connecting || connectStage.isInProgress || linkState.dropped) {
                                controller.disconnect(null)
                            }
                            parityRoute = null
                        }
                        consumeParityReq()
                        return@LaunchedEffect
                    }
                    if (!connected && !connecting && !connectStage.isInProgress &&
                        snapshot.status != SessionStatus.CONNECTING &&
                        snapshot.status != SessionStatus.SYNCING
                    ) {
                        if (handledDemoConnectSeq != req.seq) {
                            handledDemoConnectSeq = req.seq
                            controller.connectDemo()
                        }
                        return@LaunchedEffect
                    }
                    if (!connected) return@LaunchedEffect
                    val needsReady = req.stressBurst > 0 ||
                        !req.consoleCmd.isNullOrBlank() ||
                        screen in setOf(
                            "chat_alice",
                            "console_node",
                            "repeater_sheet",
                            "repeater_profile",
                            "repeater_signed_in",
                            "repeater_neighbours"
                        )
                    if (needsReady && snapshot.status != SessionStatus.READY) return@LaunchedEffect
                    if (req.stressBurst > 0 && handledBurstSeq != req.seq) {
                        if (appPrefs.previewMode != OmmeshAppPrefs.PREVIEW_AUTO) {
                            AppSettingsStore.setPreviewMode(OmmeshAppPrefs.PREVIEW_AUTO)
                        }
                        handledBurstSeq = req.seq
                        controller.injectStressBurst(req.stressBurst, channelIndex = 0)
                    }
                    if (!req.consoleCmd.isNullOrBlank() && handledBurstSeq != req.seq) {
                        handledBurstSeq = req.seq
                        if (screen == "console_node") {
                            val rep = snapshot.contacts.firstOrNull { it.type == 2 }
                            if (rep != null) controller.sendCli(rep.publicKey, req.consoleCmd)
                        } else {
                            controller.runOwnCli(req.consoleCmd)
                        }
                    }
                    if (screen == null) {
                        consumeParityReq()
                        return@LaunchedEffect
                    }
                    parityRoute = when (screen) {
                        "chats" -> ParityRoute(req.seq, WorkspaceTab.CHATS)
                        "chat_public" -> ParityRoute(req.seq, WorkspaceTab.CHATS, conversation = "ch:0")
                        "chat_alice" -> {
                            val alice = snapshot.contacts.firstOrNull { it.name == "Alice" }
                            ParityRoute(req.seq, WorkspaceTab.CHATS, conversation = alice?.let { "c:${it.publicKey}" } ?: "ch:0")
                        }
                        "mesh" -> ParityRoute(req.seq, WorkspaceTab.MESH)
                        "settings" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS)
                        "settings_appearance" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.APPEARANCE)
                        "settings_background" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.BACKGROUND)
                        "settings_name" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.NAME)
                        "settings_frequency" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.FREQUENCY)
                        "settings_readings" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.READINGS)
                        "settings_notifications" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.NOTIFICATIONS)
                        "settings_messages" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.MESSAGES)
                        "settings_log" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.LOG)
                        "settings_about" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.ABOUT)
                        "console_radio" -> ParityRoute(req.seq, WorkspaceTab.SETTINGS, settingsSubPage = SettingsSubPage.CONSOLE)
                        "console_node" -> {
                            val rep = snapshot.contacts.firstOrNull { it.type == 2 }
                            ParityRoute(req.seq, WorkspaceTab.MESH, consoleNodeKey = rep?.publicKey)
                        }
                        "repeater_sheet" -> {
                            val rep = snapshot.contacts.firstOrNull { it.type == 2 }
                            if (rep != null && handledBurstSeq != req.seq && snapshot.status == SessionStatus.READY) {
                                handledBurstSeq = req.seq
                                controller.logout(rep.publicKey)
                                controller.clearNodeReadings(rep.publicKey)
                            }
                            ParityRoute(req.seq, WorkspaceTab.MESH, profileNodeKey = rep?.publicKey)
                        }
                        "repeater_profile" -> {
                            val rep = snapshot.contacts.firstOrNull { it.type == 2 }
                            ParityRoute(req.seq, WorkspaceTab.CHATS, profileNodeKey = rep?.publicKey)
                        }
                        "repeater_signed_in" -> {
                            val rep = snapshot.contacts.firstOrNull { it.type == 2 }
                            if (rep != null && handledBurstSeq != req.seq && snapshot.status == SessionStatus.READY) {
                                handledBurstSeq = req.seq
                                controller.sendLogin(rep.publicKey, "")
                                controller.sendStatusReq(rep.publicKey)
                                controller.sendTelemetryReq(rep.publicKey)
                                controller.requestOwnerInfo(rep.publicKey)
                            }
                            ParityRoute(req.seq, WorkspaceTab.MESH, profileNodeKey = rep?.publicKey)
                        }
                        "repeater_neighbours" -> {
                            val rep = snapshot.contacts.firstOrNull { it.type == 2 }
                            if (rep != null && handledBurstSeq != req.seq && snapshot.status == SessionStatus.READY) {
                                handledBurstSeq = req.seq
                                controller.sendLogin(rep.publicKey, "")
                                controller.sendNeighboursReqOrdered(rep.publicKey, 10, 0, 0)
                            }
                            ParityRoute(
                                req.seq,
                                WorkspaceTab.MESH,
                                consoleNodeKey = rep?.publicKey,
                                profileNodeKey = rep?.publicKey,
                                nodeSubPage = NodeSubPageKind.NEIGHBOURS
                            )
                        }
                        else -> ParityRoute(req.seq, WorkspaceTab.CHATS)
                    }
                    consumeParityReq()
                }

                // One-shot Capacitor WebView migration (runs once when upgrading in place over Capacitor),
                // followed by cold-start auto-connect: open cached chats immediately via resumeCachedLastRadio(),
                // falling back to normal auto-connect if no cached snapshot exists yet.
                LaunchedEffect(migrationRequest) {
                    if (migrationDecision) return@LaunchedEffect
                    if (migratingFromCapacitor) {
                        val outcome = CapacitorWebViewMigrator.runMigration(this@MainActivity, controller, prefs,
                            manual = migrationRequest > 0)
                        migratingFromCapacitor = false
                        if (!outcome.succeeded) {
                            showLaunchIntro = false
                            migrationDecision = true
                            return@LaunchedEffect
                        }
                        migrationRevision += 1
                    }
                    if (parityReq != null) return@LaunchedEffect
                    val currentAutoConnect = AppSettingsStore.current.autoConnect
                    val currentLastRadio = loadLastRadio(prefs)
                    if (currentAutoConnect && !connected && !connecting && !connectStage.isInProgress &&
                        !linkState.dropped) {
                        val restored = radioManager.restoreSavedRadiosOnStartup()
                        if (!restored && currentLastRadio != null && activeCtrl.claimStartupAutoConnect()) {
                            connectToLast(currentLastRadio)
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    if (migrationDecision) {
                        fun decide(retry: Boolean) {
                            migrationDecision = false
                            migratingFromCapacitor = retry
                            if (retry) {
                                introUpgradeMode = true
                                introPlayNonce += 1
                                showLaunchIntro = true
                            }
                            migrationRequest++
                        }
                        AlertDialog(
                            onDismissRequest = { decide(false) },
                            title = { Text(OmmeshI18n.tr("Перенос истории не завершён", "History import is incomplete")) },
                            text = { Text(OmmeshI18n.tr(
                                "Старые данные не удалены. Повторить перенос сейчас или открыть приложение без переноса?",
                                "Your original data has not been removed. Retry the import now or continue without it?"
                            )) },
                            confirmButton = { TextButton(onClick = { decide(true) }) {
                                Text(OmmeshI18n.tr("Повторить", "Retry"))
                            } },
                            dismissButton = { TextButton(onClick = { decide(false) }) {
                                Text(OmmeshI18n.tr("Продолжить", "Continue"))
                            } }
                        )
                    } else if (migratingFromCapacitor) {
                        // Hold the workspace off-screen while migration writes SQLite/prefs; NativeLaunchIntro covers it.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(palette.bg)
                        )
                    } else if (addSlot != null) {
                    val addCtrl = addSlot!!
                    val addSnapshot by addCtrl.snapshot.collectAsState()
                    val addConnecting by addCtrl.connecting.collectAsState()
                    val addStage by addCtrl.connectStage.collectAsState()
                    val addLinkState by addCtrl.linkState.collectAsState()
                    val addTargetLabel by addCtrl.activeTargetLabel.collectAsState()
                    val addStatus = if ((addConnecting || addStage.isInProgress) && addSnapshot.status == SessionStatus.DISCONNECTED) {
                        SessionStatus.CONNECTING
                    } else {
                        addSnapshot.status
                    }
                    val addAnsweredName = if (addStage == ConnectStage.HISTORY || addStage == ConnectStage.DONE) {
                        addSnapshot.selfInfo?.name?.ifBlank { null }
                    } else null
                    val connectedNames = remember(radioSlots) {
                        radioSlots.joinToString(", ") { it.name }
                    }
                    ConnectScreen(
                        status = addStatus,
                        connectStage = addStage,
                        answeredName = addAnsweredName,
                        error = addSnapshot.error,
                        bleDevices = bleDevices,
                        scanning = scanning,
                        bleError = bleError,
                        lastRadio = null,
                        rememberedTcp = legacyRememberedTcp,
                        autoConnect = appPrefs.autoConnect,
                        onAutoConnectChange = { on ->
                            AppSettingsStore.update { it.copy(autoConnect = on) }
                        },
                        onStartBleScan = { requestBleAndScan() },
                        onStopBleScan = { radioManager.stopBleScan() },
                        onConnectBle = { dev -> radioManager.connectBleInAddMode(dev) },
                        onConnectTcp = { host, port -> radioManager.connectTcpInAddMode(host, port) },
                        onForgetTcp = { entry ->
                            AppSettingsStore.forgetTcp(entry)
                            val legacy = prefs.getStringSet("remembered_tcp", null)
                            if (legacy != null && entry in legacy) {
                                prefs.edit().putStringSet("remembered_tcp", legacy - entry).apply()
                                legacyTcpVersion += 1
                            }
                        },
                        onConnectDemo = { radioManager.connectDemoInAddMode() },
                        onConnectLast = {},
                        onCancelConnect = { addCtrl.disconnect(null) },
                        linkState = addLinkState,
                        onAllowBleConnection = ::allowSavedBleConnection,
                        permissionActionKey = permissionActionKey,
                        activeTargetLabel = addTargetLabel,
                        rememberedBle = appPrefs.rememberedBle,
                        rememberedTcpEntries = appPrefs.rememberedTcp,
                        onForgetBle = { addr -> AppSettingsStore.forgetBle(addr) },
                        onConnectDemoPhone = { radioManager.connectDemoInAddMode(throughPhone = true) },
                        onCloseTarget = { addCtrl.disconnect(null) },
                        locationDisabled = !locationEnabled,
                        addMode = true,
                        onCancelAdd = {
                            radioManager.stopBleScan()
                            radioManager.cancelAddRadio()
                        },
                        connectedBleAddresses = radioManager.connectedBleAddresses(),
                        connectedTcpIds = radioManager.connectedTcpIds(),
                        connectedDemo = radioSlots.any { it.isDemo },
                        connectedRadiosSummary = connectedNames
                    )
                } else if (!showWorkspace) {
                    val effectiveStatus = if ((connecting || connectStage.isInProgress) && snapshot.status == SessionStatus.DISCONNECTED) {
                        SessionStatus.CONNECTING
                    } else {
                        snapshot.status
                    }
                    val answeredName = if (connectStage == ConnectStage.HISTORY || connectStage == ConnectStage.DONE) {
                        snapshot.selfInfo?.name?.ifBlank { null }
                    } else {
                        null
                    }
                    ConnectScreen(
                        status = effectiveStatus,
                        connectStage = connectStage,
                        answeredName = answeredName,
                        error = snapshot.error,
                        bleDevices = bleDevices,
                        scanning = scanning,
                        bleError = bleError,
                        lastRadio = lastRadio,
                        rememberedTcp = legacyRememberedTcp,
                        autoConnect = appPrefs.autoConnect,
                        onAutoConnectChange = { on ->
                            AppSettingsStore.update { it.copy(autoConnect = on) }
                        },
                        onStartBleScan = { requestBleAndScan() },
                        onStopBleScan = { radioManager.stopBleScan() },
                        onConnectBle = { dev -> activeCtrl.connectBle(dev) },
                        onConnectTcp = { host, port -> activeCtrl.connectTcp(host, port) },
                        onForgetTcp = { entry ->
                            AppSettingsStore.forgetTcp(entry)
                            val legacy = prefs.getStringSet("remembered_tcp", null)
                            if (legacy != null && entry in legacy) {
                                prefs.edit().putStringSet("remembered_tcp", legacy - entry).apply()
                                legacyTcpVersion += 1
                            }
                        },
                        onConnectDemo = { activeCtrl.connectDemo() },
                        onConnectLast = { connectToLast(lastRadio) },
                        onCancelConnect = {
                            parityRequests.value = null
                            parityRoute = null
                            radioManager.disconnectActive(null)
                        },
                        linkState = linkState,
                        onAllowBleConnection = ::allowSavedBleConnection,
                        permissionActionKey = permissionActionKey,
                        activeTargetLabel = activeTargetLabel,
                        rememberedBle = appPrefs.rememberedBle,
                        rememberedTcpEntries = appPrefs.rememberedTcp,
                        onForgetBle = { addr -> AppSettingsStore.forgetBle(addr) },
                        onConnectDemoPhone = { activeCtrl.connectDemo(throughPhone = true) },
                        onCloseTarget = {
                            parityRequests.value = null
                            parityRoute = null
                            radioManager.disconnectActive(null)
                        },
                        locationDisabled = !locationEnabled
                    )
                } else {
                    LaunchedEffect(activeSlotId, snapshot.status) {
                        while (snapshot.status == SessionStatus.READY) {
                            delay(30_000L)
                            activeCtrl.sweepStaleRoutes()
                        }
                    }
                    WorkspaceScreen(
                        snapshot = snapshot,
                        controller = activeCtrl,
                        messagesFlowProvider = { convId -> activeCtrl.messagesFlow(convId) },
                        routingEngine = activeCtrl.routing,
                        openRunningSurveyRequest = openSurveySeq,
                        transportLabel = transportLabel,
                        themeId = themeId,
                        chatBackdropEnabled = chatBackdropEnabled,
                        appSettings = appSettings,
                        logsFlow = radioManager.logs,
                        pinnedIds = pinnedIds,
                        mutedIds = mutedIds,
                        onTogglePin = { id ->
                            if (radioKey.isNotEmpty()) {
                                val chName = if (id.startsWith("ch:")) {
                                    val idx = id.removePrefix("ch:").toIntOrNull()
                                    snapshot.channels.find { it.index == idx }?.name
                                } else null
                                AppSettingsStore.togglePinChat(radioKey, id, channelName = chName)
                            }
                        },
                        onToggleMute = { id ->
                            if (AppSettingsStore.current.isChatMutedAt(id, radioKey = radioKey)) {
                                AppSettingsStore.unmuteChat(id, radioKey = radioKey)
                            } else {
                                AppSettingsStore.muteChat(id, radioKey = radioKey)
                            }
                        },
                        onSelectTheme = { id ->
                            AppSettingsStore.setTheme(id, followSystem = false)
                        },
                        onToggleChatBackdrop = { enabled ->
                            val cur = AppSettingsStore.current.chatBackground
                            if (enabled && cur == OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND) {
                                AppSettingsStore.setChatBackground("doodles")
                            } else if (!enabled && cur != OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND) {
                                AppSettingsStore.setChatBackground(OmmeshAppPrefs.DEFAULT_CHAT_BACKGROUND)
                            }
                        },
                        onUpdateSettings = { next ->
                            AppSettingsStore.update { cur ->
                                cur.copy(
                                    notificationsEnabled = next.notificationsEnabled,
                                    notifyVibrate = next.notifyVibrate,
                                    lookalikesExact = next.homoglyphsEnabled,
                                    previewMode = if (next.linkPreviewsEnabled) {
                                        if (cur.previewMode == OmmeshAppPrefs.PREVIEW_OFF) {
                                            OmmeshAppPrefs.PREVIEW_AUTO
                                        } else {
                                            cur.previewMode
                                        }
                                    } else {
                                        OmmeshAppPrefs.PREVIEW_OFF
                                    },
                                    followSystemTheme = next.followSystemTheme,
                                    textScaleIdx = next.textScaleIdx.coerceIn(0, OmmeshAppPrefs.TEXT_SCALE_STEPS.lastIndex),
                                    largeEmoji = next.largeEmoji
                                )
                            }
                        },
                        onClearLogs = { radioManager.clearLogs() },
                        onResetAppSettings = { AppSettingsStore.resetAll(prefs) },
                        onFocusConversation = { controller.focus(it) },
                        onSendDirect = { key, text -> controller.sendDirect(key, text) },
                        onSendChannel = { idx, text -> controller.sendChannel(idx, text) },
                        onSendReaction = { convId, msgId, emoji -> controller.sendReaction(convId, msgId, emoji) },
                        onClearUnreadReactions = { convId -> controller.clearUnreadReactions(convId) },
                        onDeleteMessage = { convId, msgId -> controller.deleteMessage(convId, msgId) },
                        onRetryMessage = { convId, msgId, flood -> controller.retryMessage(convId, msgId, flood) },
                        onSendAdvert = { flood -> controller.sendAdvert(flood) },
                        onRefreshBattery = { controller.refreshBattery() },
                        onRefreshOwnReadings = { controller.refreshOwnReadings() },
                        onSetNodeName = { name -> controller.setAdvertName(name) },
                        onSetRadioParams = { freq, bw, sf, cr, repeat -> controller.setRadioParams(freq, bw, sf, cr, repeat) },
                        onSetTxPower = { dbm -> controller.setTxPower(dbm) },
                        onSetPathHashMode = { mode -> controller.setPathHashMode(mode) },
                        onSetDefaultFloodScope = { region -> controller.setDefaultFloodScope(region) },
                        onSetChannelRegion = { idx, region -> controller.setChannelRegion(idx, region) },
                        onStartRegionSurvey = { controller.startRegionSurvey() },
                        onClearRegionSurvey = { controller.clearRegionSurvey() },
                        onSetPosition = { lat, lon -> controller.setAdvertLatLon(lat, lon) },
                        onSetDevicePin = { pin -> controller.setDevicePin(pin) },
                        onResync = { controller.resync() },
                        onAddContactByKey = { key, name, kind -> controller.addContactByKey(key, name, kind) },
                        onAddHeardContact = { key, kind -> controller.addHeardContact(key, kind) },
                        onSetContactFavourite = { key, fav -> controller.setContactFavourite(key, fav) },
                        onRenameContact = { key, name -> controller.renameContact(key, name) },
                        onShareContactOverRadio = { key -> controller.shareContact(key) },
                        onResetContactPath = { key -> controller.resetContactPath(key) },
                        onRemoveContact = { key -> controller.removeContact(key) },
                        onSetChannel = { idx, name, secret -> controller.setChannel(idx, name, secret) },
                        onDeleteConversation = { convId -> controller.deleteConversation(convId) },
                        onSendLogin = { key, pwd -> controller.sendLogin(key, pwd) },
                        onRelearnReturnPath = { key, pwd -> controller.relearnReturnPath(key, pwd) },
                        onPlaceContact = { key, lat, lon -> controller.placeContact(key, lat, lon) },
                        onRequestNeighboursOrdered = { key, cnt, off, ord ->
                            controller.sendNeighboursReqOrdered(key, cnt, off, ord)
                        },
                        onRequestAccessList = { key -> controller.requestAccessList(key) },
                        onRequestOwnerInfo = { key -> controller.requestOwnerInfo(key) },
                        onRequestNodeMcrs = { key -> controller.requestNodeMcrs(key) },
                        onResetNodeClock = { key -> controller.resetNodeClock(key) },
                        onForgetNode = { key -> controller.forgetNode(key) },
                        onRestartReadingLine = { key, line, cb ->
                            controller.restartReadingLine(key, line, cb)
                        },
                        onClearNodeReadings = { key, cb -> controller.clearNodeReadings(key, cb) },
                        onRestoreNodeReadings = { json -> controller.restoreNodeReadings(json) },
                        onLogout = { key -> controller.logout(key) },
                        onSendTelemetryReq = { key -> controller.sendTelemetryReq(key) },
                        onSendStatusReq = { key -> controller.sendStatusReq(key) },
                        onSendNodeDiscover = { filter -> controller.sendNodeDiscover(filter) },
                        onStopNodeDiscover = { controller.stopNodeDiscover() },
                        onSendCli = { key, cmd -> controller.sendCli(key, cmd) },
                        onRunOwnCli = { cmd -> controller.runOwnCli(cmd) },
                        onClearConsole = { key -> controller.clearConsole(key) },
                        onRebootRadio = { controller.rebootRadio() },
                        onExportHistoryJson = { cb -> controller.exportHistoryJson(cb) },
                        onRestoreBackupJson = { json, cb -> controller.restoreBackupJson(json, cb) },
                        peerDataPackets = activeCtrl.peerDataPackets,
                        peerDataDeliveries = activeCtrl.peerDataDeliveries,
                        onSendPeerData = { peerPrefix, appId, payload, options, onResult ->
                            controller.sendPeerData(peerPrefix, appId, payload, options, onResult)
                        },
                        onCancelPeerData = { peerPrefix, appId, replaceKey ->
                            controller.cancelPeerData(peerPrefix, appId, replaceKey)
                        },
                        onPeerDataRouteStatus = { peerPrefix ->
                            controller.peerDataRouteStatus(peerPrefix)
                        },
                        onDisconnect = {
                            parityRequests.value = null
                            parityRoute = null
                            radioManager.disconnectActive(null)
                        },
                        parityRoute = parityRoute,
                        openConversationRequest = notifConv,
                        onChatRequestConsumed = { request ->
                            if (deepLinkConversation.compareAndSet(request, null)) consumedLaunchChat = true
                        },
                        incomingShare = incomingShareText.collectAsState().value,
                        onConsumeIncomingShare = { incomingShareText.value = null },
                        linkState = linkState,
                        onAllowBleConnection = ::allowSavedBleConnection,
                        permissionActionKey = permissionActionKey,
                        availableUpdate = availableUpdate,
                        unseenNews = unseenNews,
                        onDismissNews = {
                            newestNewsVersion?.let { AppSettingsStore.setSeenNewsVersion(it) }
                        },
                        onDismissUpdate = {
                            UpdateChecker.hideStrip(prefs)
                        },
                        deepLinkProfile = notifProfile,
                        deepLinkMiniApp = notifMiniApp,
                        radioSlots = radioSlots,
                        activeSlotId = activeSlotId,
                        onSelectRadioSlot = { radioManager.selectSlot(it) },
                        onQuickSwitchRadio = { radioManager.switchToNextSlot() },
                        onDisconnectRadioSlot = { radioManager.disconnectSlot(it) },
                        onStartAddRadio = { radioManager.startAddRadio() }
                    )
                }

                    if ((showLaunchIntro || migratingFromCapacitor) && !migrationDecision) {
                        key(introPlayNonce) {
                            NativeLaunchIntro(
                                migrating = migratingFromCapacitor || introSimulatedMigrating,
                                isUpgrade = introUpgradeMode || migratingFromCapacitor,
                                onFinished = {
                                    showLaunchIntro = false
                                    introSimulatedMigrating = false
                                    prefs.edit().putBoolean(PREF_NATIVE_INTRO_SEEN, true).apply()
                                }
                            )
                        }
                    }

                    val showHolidaySnow = ((NewYearSchedule.isHolidaySeason() && appPrefs.holidaySnow) || holidayState.forceSnow) &&
                        holidayState.active == null &&
                        !showLaunchIntro &&
                        !migratingFromCapacitor &&
                        !migrationDecision
                    HolidaySnowOverlay(enabled = showHolidaySnow)

                    holidayState.active?.let { celebration ->
                        key(celebration.id) {
                            NewYearOverlay(
                                year = celebration.year,
                                onDismiss = { NewYearController.dismiss() }
                            )
                        }
                    }
                }
            }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            radioManager.stopBleScan()
        }
        super.onDestroy()
    }

    private fun askNotificationPermissionOnce(prefs: SharedPreferences) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (prefs.getBoolean("notif_perm_asked", false)) return
        prefs.edit().putBoolean("notif_perm_asked", true).apply()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return
        }
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun loadLastRadio(prefs: SharedPreferences): LastRadioInfo? {
        val kind = prefs.getString("last_kind", null) ?: return null
        val name = prefs.getString("last_name", null) ?: return null
        val detail = prefs.getString("last_detail", "") ?: ""
        return LastRadioInfo(
            kind = kind,
            name = name,
            detail = detail,
            address = prefs.getString("last_addr", null),
            tcpHost = prefs.getString("last_host", null),
            tcpPort = prefs.getInt("last_port", AppSettingsStore.DEFAULT_TCP_PORT),
            isRelay = prefs.getBoolean("last_is_relay", false)
        )
    }

    private fun requestBleAndScan() {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            radioManager.startBleScan()
        } else {
            blePermissionLauncher.launch(missing.toTypedArray())
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!newConfig.locales.isEmpty) OmmeshI18n.onSystemLocaleChanged(newConfig.locales[0])
        fitBarsToTurn()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        fitBarsToTurn()
        preferFastestRefresh()
    }

    /**
     * Hides the status bar when a phone is held sideways so short landscape screens keep full
     * vertical height for the map and side panel (matching `apps/mobile/android/.../MainActivity.java`).
     * Tablets (`smallestSide >= 600dp`) always keep their status bar.
     */
    private fun fitBarsToTurn() {
        val sideways = !isLargeScreen() && resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (sideways) bars.hide(WindowInsetsCompat.Type.statusBars())
        else bars.show(WindowInsetsCompat.Type.statusBars())
    }

    @Suppress("DEPRECATION")
    private fun isLargeScreen(): Boolean {
        val width: Int
        val height: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            width = bounds.width()
            height = bounds.height()
        } else {
            val size = Point()
            windowManager.defaultDisplay.getRealSize(size)
            width = size.x
            height = size.y
        }
        return minOf(width, height) / resources.displayMetrics.density >= 600f
    }

    @Suppress("DEPRECATION")
    private fun preferFastestRefresh() {
        val display: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display ?: return
        } else {
            windowManager.defaultDisplay
        }
        val current = display.mode
        var best = current
        for (mode in display.supportedModes) {
            if (mode.physicalWidth == current.physicalWidth &&
                mode.physicalHeight == current.physicalHeight &&
                mode.refreshRate > best.refreshRate
            ) {
                best = mode
            }
        }
        val params = window.attributes
        params.preferredDisplayModeId = best.modeId
        params.preferredRefreshRate = best.refreshRate
        window.attributes = params
    }
}

private suspend fun loadBundledNewsReleases(context: Context): List<ReleaseInfo> = withContext(Dispatchers.IO) {
    runCatching {
        val own = UpdateChecker.baseVersion(BuildConfig.VERSION_NAME)
        val idxRaw = context.assets.open("info/news/index.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val files = JSONArray(idxRaw)
        buildList {
            for (i in 0 until files.length()) {
                val name = files.optString(i, "").trim()
                if (name.isEmpty()) continue
                val relRaw = runCatching {
                    context.assets.open("info/news/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
                }.getOrNull() ?: continue
                val rel = UpdateChecker.parseRelease(runCatching { JSONObject(relRaw) }.getOrNull()) ?: continue
                if (UpdateChecker.compareVersions(rel.version, own) <= 0) {
                    add(rel)
                }
            }
        }.sortedWith { a, b -> UpdateChecker.compareVersions(b.version, a.version) }
    }.getOrDefault(emptyList())
}

private fun computeUnseenNewsVersion(
    releases: List<ReleaseInfo>,
    seenVersion: String?,
    ranBefore: Boolean
): String? {
    val newest = releases.firstOrNull()?.version ?: return null
    if (seenVersion == null && !ranBefore) return null
    val fresh = releases.filter { r ->
        if (seenVersion == null) r.version == newest
        else UpdateChecker.compareVersions(r.version, seenVersion) > 0
    }
    return if (fresh.any { rel -> rel.items.any { it.kind == "new" } }) newest else null
}

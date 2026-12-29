package dev.cm4ker.meshnet.app

import android.app.Application
import dev.cm4ker.meshnet.app.miniapps.MiniAppBackgroundRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import dev.cm4ker.meshnet.app.location.SurveyStore
import dev.cm4ker.meshnet.app.service.MessageNotifier
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.DraftsStore
import dev.cm4ker.meshnet.app.session.OmmeshController
import dev.cm4ker.meshnet.app.session.RadioSessionManager
import dev.cm4ker.meshnet.app.text.LinkPreviewStore
import dev.cm4ker.meshnet.app.ui.screens.ExportDocumentIoScope
import dev.cm4ker.meshnet.app.ui.screens.PendingExportStore
import kotlinx.coroutines.launch

/**
 * Process-scoped holder for [RadioSessionManager] so active BLE/TCP/Demo radio links
 * and Rust [dev.cm4ker.meshnet.core.Session] instances survive Activity configuration
 * changes (screen rotation, dark mode toggle, multi-window resize).
 */
class OmmeshApp : Application() {
    private val miniAppScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val radioManager: RadioSessionManager by lazy {
        RadioSessionManager(applicationContext).also { mgr ->
            MiniAppBackgroundRuntime.start(applicationContext, miniAppScope, mgr)
            SurveyStore.attachManager(applicationContext, mgr)
        }
    }

    val controller: OmmeshController get() = radioManager.currentController

    override fun onCreate() {
        super.onCreate()
        AppSettingsStore.init(this)
        DraftsStore.init(this)
        LinkPreviewStore.init(this)
        MessageNotifier.syncChannels(this)
        ExportDocumentIoScope.launch { PendingExportStore.pruneStale(cacheDir) }
        // Touch radioManager to ensure background session worker, persistent logs,
        // FollowPhoneManager, TidyRuleManager, and settings observers are initialized.
        radioManager
    }
}

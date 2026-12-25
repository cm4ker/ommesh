package dev.cm4ker.meshnet.app.ui.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cm4ker.meshnet.app.model.ConsoleEntryRecord
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.LoginRecord
import dev.cm4ker.meshnet.app.model.McrsInfo
import dev.cm4ker.meshnet.app.model.RemoteJobRecord
import dev.cm4ker.meshnet.app.model.isMcepFirmwareVersion
import dev.cm4ker.meshnet.app.text.CliCatalog
import dev.cm4ker.meshnet.app.text.CliCommand
import dev.cm4ker.meshnet.app.text.CliGroup
import dev.cm4ker.meshnet.app.text.CliTarget
import dev.cm4ker.meshnet.app.text.LocalOmmeshLang
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.i18n
import dev.cm4ker.meshnet.app.ui.components.HoldRingButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshAvatar
import dev.cm4ker.meshnet.app.ui.components.OmmeshButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonSize
import dev.cm4ker.meshnet.app.ui.components.OmmeshButtonVariant
import dev.cm4ker.meshnet.app.ui.components.OmmeshConfirmDialog
import dev.cm4ker.meshnet.app.ui.components.OmmeshGroup
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcon
import dev.cm4ker.meshnet.app.ui.components.OmmeshIconButton
import dev.cm4ker.meshnet.app.ui.components.OmmeshIcons
import dev.cm4ker.meshnet.app.ui.components.OmmeshLinkRow
import dev.cm4ker.meshnet.app.ui.components.OmmeshQueuePill
import dev.cm4ker.meshnet.app.ui.components.OmmeshRowDivider
import dev.cm4ker.meshnet.app.ui.components.OmmeshScreenHead
import dev.cm4ker.meshnet.app.ui.components.OmmeshSearchField
import dev.cm4ker.meshnet.app.ui.components.OmmeshSheetGrab
import dev.cm4ker.meshnet.app.ui.components.OmmeshSwitch
import dev.cm4ker.meshnet.app.ui.components.OmmeshTextInput
import dev.cm4ker.meshnet.app.ui.components.copyToClipboard
import dev.cm4ker.meshnet.app.ui.components.formatDayLabel
import dev.cm4ker.meshnet.app.ui.components.readSavedNodePassword
import dev.cm4ker.meshnet.app.ui.components.sheetShape
import dev.cm4ker.meshnet.app.ui.theme.LocalOmmeshColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val MAX_PASSWORD_BYTES = 15

/**
 * Infers whether a remote repeater/room runs Ommesh FW / meshcore-rs even before `nodeMcrs`
 * metadata arrives (#195): from known `nodeMcrs`, `ownerInfo.firmware`, or successful console
 * replies (e.g. `ver` reporting `ommesh-fw`/`-rs`, or a `fw`/`get fw.*`/`mcrs` reply).
 */
internal fun inferRemoteIsRs(
    entries: List<ConsoleEntryRecord>,
    ownerFirmware: String?,
    hasNodeMcrs: Boolean
): Boolean {
    if (hasNodeMcrs || isMcepFirmwareVersion(ownerFirmware)) return true
    for (entry in entries) {
        val reply = entry.reply?.trim().orEmpty()
        if (reply.isEmpty()) continue
        val lowerReply = reply.lowercase(Locale.ROOT)
        val cmd = entry.command.trim().lowercase(Locale.ROOT)
        if (lowerReply.contains("ommesh-fw")) return true
        if ((cmd == "ver" || cmd == "fw" || cmd == "fw info" || cmd == "mcrs" || cmd == "mcep" || cmd == "mcep features") &&
            (lowerReply.contains("-rs") || lowerReply.contains("mcrs") || lowerReply.contains("mcep"))
        ) {
            return true
        }
        val isFwOrMcrsCmd = cmd == "fw" || cmd == "mcrs" || cmd == "mcep" ||
            cmd.startsWith("mcep ") || cmd.startsWith("fw ") || cmd.startsWith("get fw.") || cmd.startsWith("set fw.")
        if (isFwOrMcrsCmd && entry.status == "done" &&
            !lowerReply.startsWith("unknown") && !lowerReply.startsWith("error: unknown")
        ) {
            return true
        }
    }
    return false
}

fun aclRoleNameRu(role: Int?): String = when (role?.and(3)) {
    3 -> OmmeshI18n.t("node.role.admin").replaceFirstChar { it.uppercaseChar() }
    2 -> OmmeshI18n.t("node.role.readWrite").replaceFirstChar { it.uppercaseChar() }
    1 -> OmmeshI18n.t("node.role.readOnly").replaceFirstChar { it.uppercaseChar() }
    0 -> OmmeshI18n.t("node.role.guest").replaceFirstChar { it.uppercaseChar() }
    else -> OmmeshI18n.t("mesh.profile.signedIn")
}

/**
 * 1-to-1 port of `apps/web/src/components/node/SignIn.tsx`:
 * Password sign-in sheet for a remote repeater, room server, or sensor,
 * with local password remembering, 15-byte firmware limit check, live reply waiting,
 * refusal error display, and "Обновить путь назад" (`relearnReturnPath`) recovery.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeSignInSheet(
    contact: ContactRecord,
    login: LoginRecord?,
    online: Boolean,
    remoteActive: dev.cm4ker.meshnet.app.model.RemoteJobRecord? = null,
    relearn: Boolean = false,
    onSendLogin: (String) -> Unit,
    onRelearnReturnPath: ((String) -> Unit)? = null,
    onSignedIn: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }
    val key = contact.publicKey.lowercase()
    val displayName = contact.name.ifBlank { contact.publicKey.take(12) }

    var password by remember(contact.publicKey) {
        mutableStateOf(prefs.getString("node_pwd_$key", "") ?: "")
    }
    var rememberPwd by remember(contact.publicKey) { mutableStateOf(true) }
    var showPwd by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var silent by remember { mutableStateOf(false) }
    var attemptStartMs by remember { mutableStateOf(0L) }
    var attemptByFlood by remember { mutableStateOf(false) }
    var attemptPassword by remember { mutableStateOf("") }

    val pwdBytes = password.toByteArray(Charsets.UTF_8).size
    val tooLong = pwdBytes > MAX_PASSWORD_BYTES

    // Observe login reply arriving after attemptStartMs
    androidx.compose.runtime.LaunchedEffect(login?.atMs, login?.ok, busy, attemptStartMs) {
        if (!busy || attemptStartMs <= 0L) return@LaunchedEffect
        val rec = login ?: return@LaunchedEffect
        if (rec.atMs >= attemptStartMs) {
            busy = false
            if (rec.ok) {
                if (rememberPwd && attemptPassword.isNotEmpty()) {
                    prefs.edit().putString("node_pwd_$key", attemptPassword).apply()
                } else if (!rememberPwd) {
                    prefs.edit().remove("node_pwd_$key").apply()
                }
                if (onSignedIn != null) onSignedIn() else onDismiss()
            } else {
                error = if (attemptPassword.isNotEmpty()) {
                    OmmeshI18n.t("node.signIn.refused")
                } else {
                    OmmeshI18n.t("node.signIn.unknownRadio")
                }
                silent = false
            }
        }
    }

    // Timeout if no login response arrives
    androidx.compose.runtime.LaunchedEffect(busy, attemptStartMs) {
        if (!busy || attemptStartMs <= 0L) return@LaunchedEffect
        kotlinx.coroutines.delay(12_000L)
        if (busy) {
            busy = false
            error = OmmeshI18n.t("node.signIn.noReply", "name" to displayName)
            silent = !attemptByFlood
        }
    }

    fun startSignIn(byFlood: Boolean) {
        if (!online || tooLong || busy) return
        busy = true
        error = null
        silent = false
        attemptByFlood = byFlood
        attemptPassword = password
        attemptStartMs = System.currentTimeMillis()
        if (byFlood && onRelearnReturnPath != null) {
            onRelearnReturnPath(password)
        } else {
            onSendLogin(password)
        }
    }

    val title = if (relearn) {
        i18n("node.signIn.relearnTitle", "name" to displayName)
    } else {
        i18n("node.signIn.title", "name" to displayName)
    }

    val lastLoginNote = if (login != null && error == null) {
        when {
            login.ok && login.role != null ->
                i18n("node.signIn.lastRole", "role" to aclRoleNameRu(login.role).lowercase())
            !login.ok ->
                i18n("node.signIn.lastRefused")
            else -> null
        }
    } else null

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
                .imePadding()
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
                horizontalArrangement = Arrangement.spacedBy(8.dp)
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
            HorizontalDivider(color = c.border)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(i18n("node.signIn.password"), color = c.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                OmmeshTextInput(
                    value = password,
                    onValueChange = { password = it },
                    placeholder = if (contact.type == 4) i18n("node.signIn.adminPassword") else i18n("node.signIn.adminOrGuest"),
                    visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                    isError = tooLong,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { startSignIn(byFlood = relearn) }),
                    trailing = {
                        OmmeshIconButton(onClick = { showPwd = !showPwd }, size = 32.dp) {
                            OmmeshIcon(
                                if (showPwd) OmmeshIcons.EyeOff else OmmeshIcons.Eye,
                                tint = if (showPwd) c.accent else c.textFaint,
                                size = 18.dp
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = if (tooLong) {
                        i18n("node.signIn.tooLong", "max" to MAX_PASSWORD_BYTES)
                    } else {
                        i18n("node.signIn.blank")
                    },
                    color = if (tooLong) c.danger else c.textFaint,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(rememberPwd, role = Role.Switch) { rememberPwd = it }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(i18n("node.signIn.remember"), color = c.text, fontSize = 14.sp)
                        Text(i18n("connect.passwordKept.phone"), color = c.textFaint, fontSize = 12.sp)
                    }
                    OmmeshSwitch(checked = rememberPwd, onCheckedChange = null)
                }

                if (!lastLoginNote.isNullOrBlank()) {
                    Text(
                        text = lastLoginNote,
                        color = c.textMuted,
                        fontSize = 12.5.sp
                    )
                }

                if (relearn) {
                    Text(
                        text = i18n("node.signIn.relearnHint"),
                        color = c.textMuted,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp
                    )
                }

                if (!error.isNullOrBlank()) {
                    Text(
                        text = error!!,
                        color = c.danger,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }

                if (silent && onRelearnReturnPath != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = i18n("node.signIn.relearnHint"),
                            color = c.textMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp
                        )
                        OmmeshButton(
                            onClick = { startSignIn(byFlood = true) },
                            enabled = online && !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(i18n("node.signIn.relearn"), color = c.text, fontSize = 13.5.sp)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OmmeshButton(
                        onClick = onDismiss,
                        size = OmmeshButtonSize.DEFAULT
                    ) {
                        Text(i18n("common.cancel"), color = c.text, fontSize = 13.5.sp)
                    }
                    OmmeshButton(
                        onClick = { startSignIn(byFlood = relearn) },
                        variant = OmmeshButtonVariant.PRIMARY,
                        size = OmmeshButtonSize.DEFAULT,
                        busy = busy,
                        enabled = online && !tooLong && !busy
                    ) {
                        Text(i18n("node.signIn.signIn"), color = c.accentContrast, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

/**
 * 1-to-1 pixel-perfect port of `apps/web/src/components/node/Console.tsx` + `CommandHelp.tsx` +
 * `NodePage.tsx` / `RadioPages.tsx` (`OwnConsole`):
 * - Clean flat terminal log on `--bg` with centered day pills, `›` accent prompt, `XX|` tag,
 *   right-aligned `HH:mm` timestamp, indented `--text-muted` reply, and entry action sheet
 * - Bottom quick-command chips (outline pills above the composer box, tapping fills input)
 * - Floating autocomplete card (`.cli-pick`) and in-frame value hint bar (`.cli-hint-bar`)
 * - Rounded 16dp composer frame with Help button (tap: reference sheet, hold: menu) & Send circle inside
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NodeConsoleScreen(
    contact: ContactRecord? = null,
    selfName: String = "",
    entries: List<ConsoleEntryRecord>,
    online: Boolean,
    isRs: Boolean = false,
    mcrs: McrsInfo? = null,
    hasBottomBar: Boolean = true,
    onSendCommand: (String) -> Unit,
    onClearHistory: () -> Unit,
    onBack: () -> Unit,
    remoteActive: RemoteJobRecord? = null,
    contacts: List<ContactRecord> = emptyList(),
    login: LoginRecord? = null,
    onSendLogin: ((String) -> Unit)? = null,
    onRelearnReturnPath: ((String) -> Unit)? = null,
    onAutoProbeMcrs: (() -> Unit)? = null,
    onShowToast: ((String) -> Unit)? = null
) {
    val c = LocalOmmeshColors.current
    val lang = LocalOmmeshLang.current
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("ommesh_prefs", Context.MODE_PRIVATE) }
    val own = contact == null
    val person = contact?.type == 1
    val target = if (contact != null && !person) CliTarget.NODE else CliTarget.RADIO
    val displayName = contact?.name?.ifBlank { contact.publicKey.take(10) } ?: selfName.ifBlank { i18n("cli.group.radio") }
    val nodeKey = contact?.publicKey?.lowercase().orEmpty()

    var draft by remember { mutableStateOf(TextFieldValue("")) }
    var inputFocused by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }
    var dismissedHint by remember { mutableStateOf<String?>(null) }
    var helpOpen by remember { mutableStateOf(false) }
    var helpQuery by remember { mutableStateOf("") }
    var helpMenuOpen by remember { mutableStateOf(false) }
    var menuEntry by remember { mutableStateOf<ConsoleEntryRecord?>(null) }
    var confirmingCmd by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var relearnSheetOpen by remember(nodeKey) { mutableStateOf(false) }
    var relearning by remember(nodeKey) { mutableStateOf(false) }
    var relearnStartedAtMs by remember(nodeKey) { mutableLongStateOf(0L) }
    var relearnSuccessAtMs by remember(nodeKey) { mutableLongStateOf(0L) }
    var relearnBannerMsg by remember(nodeKey) { mutableStateOf<String?>(null) }
    val screenOpenedAtMs = remember(nodeKey) { System.currentTimeMillis() }

    LaunchedEffect(nodeKey, online, login?.ok, mcrs == null) {
        if (!own && !person && online && login?.ok == true && mcrs == null && onAutoProbeMcrs != null) {
            onAutoProbeMcrs()
        }
    }

    LaunchedEffect(login?.atMs, login?.ok, relearning, relearnStartedAtMs) {
        if (!relearning || relearnStartedAtMs <= 0L) return@LaunchedEffect
        val rec = login ?: return@LaunchedEffect
        if (rec.atMs >= relearnStartedAtMs) {
            relearning = false
            if (rec.ok) {
                relearnSuccessAtMs = System.currentTimeMillis()
                val msg = OmmeshI18n.t("node.console.relearned", "name" to displayName, lang = lang)
                if (onShowToast != null) onShowToast(msg) else relearnBannerMsg = msg
            } else {
                relearnSheetOpen = true
            }
        }
    }

    LaunchedEffect(relearning, relearnStartedAtMs) {
        if (!relearning || relearnStartedAtMs <= 0L) return@LaunchedEffect
        kotlinx.coroutines.delay(12_000L)
        if (relearning) {
            relearning = false
            relearnSheetOpen = true
        }
    }

    fun triggerRelearn() {
        if (!online || relearning || contact == null) return
        val saved = readSavedNodePassword(prefs, nodeKey)
        if (saved != null && onRelearnReturnPath != null) {
            relearning = true
            relearnBannerMsg = null
            relearnStartedAtMs = System.currentTimeMillis()
            onRelearnReturnPath(saved)
        } else {
            relearnSheetOpen = true
        }
    }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (entries.size - 1).coerceAtLeast(0)
    )
    val focusRequester = remember { FocusRequester() }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val tzOffsetSec = remember { TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L }

    fun applyDraft(text: String) {
        draft = TextFieldValue(text, selection = TextRange(text.length))
        dismissed = false
        if (text.trim().isEmpty()) dismissedHint = null
    }

    fun sendNow(prepared: String, clearField: Boolean) {
        if (clearField) applyDraft("")
        onSendCommand(prepared)
    }

    fun submitDraft() {
        val prepared = CliCatalog.prepareCommand(draft.text)
        if (prepared.isEmpty() || !online) return
        if (CliCatalog.isDangerous(prepared)) {
            confirmingCmd = prepared to true
        } else {
            sendNow(prepared, clearField = true)
        }
    }

    fun sendAgain(cmd: String) {
        if (cmd.isBlank() || !online) return
        if (CliCatalog.isDangerous(cmd)) {
            confirmingCmd = cmd to false
        } else {
            onSendCommand(cmd)
        }
    }

    val typed = draft.text.trim()
    val suggestions = remember(draft.text, target, isRs, mcrs) {
        CliCatalog.suggest(draft.text, target, limit = 12, isRs = isRs, mcrs = mcrs)
    }
    val assist = remember(draft.text, suggestions, inputFocused, dismissed, dismissedHint) {
        CliCatalog.consoleAssist(
            draft = draft.text,
            suggestions = suggestions,
            focused = inputFocused,
            dismissed = dismissed,
            dismissedHint = dismissedHint,
            limit = CliCatalog.PICK_ROWS
        )
    }

    LaunchedEffect(assist.activeHint, dismissedHint) {
        if (dismissedHint != null && assist.activeHint != dismissedHint) {
            dismissedHint = null
        }
    }

    // Exact `wayBack` / timeout recovery condition from `Console.tsx:70-96`
    val lastEntry = entries.lastOrNull()
    val lastStatus = lastEntry?.status
    val showWayBackBanner = !own &&
        lastEntry != null &&
        lastEntry.status == "timeout" &&
        lastEntry.atMs >= screenOpenedAtMs &&
        (relearnSuccessAtMs == 0L || lastEntry.atMs > relearnSuccessAtMs)

    LaunchedEffect(entries.size, lastStatus, showWayBackBanner, relearnBannerMsg) {
        val tailCount = if (showWayBackBanner || !relearnBannerMsg.isNullOrBlank()) 1 else 0
        val lastIdx = entries.size + tailCount - 1
        if (lastIdx >= 0) {
            listState.scrollToItem(lastIdx)
        }
    }

    val density = LocalDensity.current
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val keyboardLift = (imeBottomDp - 52.dp).coerceAtLeast(0.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .then(
                if (hasBottomBar) Modifier.padding(bottom = keyboardLift)
                else Modifier.imePadding()
            )
    ) {
        // Exact `.screen-head` from NodePage.tsx (avatar + stacked title/name + QueuePill) or RadioPageView (title only)
        if (contact != null) {
            OmmeshScreenHead(
                title = i18n("node.page.console"),
                subtitle = displayName,
                onBack = onBack,
                leading = {
                    OmmeshAvatar(
                        name = displayName,
                        size = 28.dp,
                        nodeType = contact.type
                    )
                },
                actions = {
                    OmmeshQueuePill(
                        remoteActive = remoteActive,
                        nodeKey = contact.publicKey,
                        contacts = contacts
                    )
                }
            )
        } else {
            OmmeshScreenHead(
                title = i18n("radio.titles.console"),
                onBack = onBack
            )
        }

        // Console log + floating `.cli-pick` card over bottom of log (so log never shifts)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(assist.showList) {
                        if (assist.showList) {
                            detectTapGestures(onPress = { dismissed = true })
                        }
                    },
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    count = entries.size,
                    key = { idx -> entries[idx].id }
                ) { idx ->
                    val entry = entries[idx]
                    val prev = if (idx > 0) entries[idx - 1] else null
                    val dayBucket = (entry.atMs / 1000L + tzOffsetSec) / 86_400L
                    val prevBucket = if (prev != null) (prev.atMs / 1000L + tzOffsetSec) / 86_400L else -1L
                    val showDay = idx == 0 || dayBucket != prevBucket

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (showDay) {
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(c.shape(10.dp))
                                        .background(c.panel)
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = formatDayLabel(entry.atMs / 1000L),
                                        color = c.textMuted,
                                        fontSize = 11.sp,
                                        lineHeight = 13.sp,
                                        style = TextStyle(
                                            platformStyle = PlatformTextStyle(includeFontPadding = false)
                                        )
                                    )
                                }
                            }
                        }

                        ConsoleEntryRow(
                            entry = entry,
                            timeStr = timeFmt.format(Date(entry.atMs)),
                            showTag = !own,
                            onOpenMenu = { menuEntry = entry },
                            onRetry = { sendAgain(entry.command) }
                        )
                    }
                }

                // Exact lean inline `.c-wayback` inside the scrolling log (`Console.tsx:298-309`, `node-pages.css:199-206`)
                if (showWayBackBanner) {
                    item(key = "wayback") {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
                        ) {
                            Text(
                                text = if (person) i18n("node.console.personNoReply") else i18n("node.console.wayBack"),
                                color = c.textMuted,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                            if (!person && (onRelearnReturnPath != null || onSendLogin != null)) {
                                OmmeshButton(
                                    onClick = { triggerRelearn() },
                                    size = OmmeshButtonSize.SM,
                                    busy = relearning,
                                    enabled = online && !relearning
                                ) {
                                    Text(i18n("node.console.relearn"), color = c.text, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                } else if (!relearnBannerMsg.isNullOrBlank()) {
                    item(key = "relearn_msg") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OmmeshIcon(OmmeshIcons.Check, tint = c.success, size = 14.dp)
                            Text(relearnBannerMsg!!, color = c.textMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            OmmeshIconButton(onClick = { relearnBannerMsg = null }, size = 24.dp) {
                                OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
                            }
                        }
                    }
                }
            }

            // Floating `.cli-pick` suggestion card anchored directly above `.compose` (`max-height: 340px`, scrollable)
            if (assist.showList) {
                Surface(
                    color = c.elevated,
                    shape = c.shape(8.dp),
                    border = BorderStroke(1.dp, c.borderStrong),
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        assist.shown.forEach { s ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(c.shape(4.dp))
                                    .clickable {
                                        applyDraft(s.fill)
                                        runCatching { focusRequester.requestFocus() }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = s.label,
                                    color = c.text,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                if (!s.about.isNullOrBlank()) {
                                    Text(
                                        text = s.about,
                                        color = c.textMuted,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp
                                    )
                                }
                            }
                        }
                        if (suggestions.total > CliCatalog.PICK_ROWS) {
                            HorizontalDivider(
                                color = c.border,
                                thickness = 1.dp,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                            Text(
                                text = i18n("cli.more", count = suggestions.total - CliCatalog.PICK_ROWS),
                                color = c.textFaint,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                        if (assist.activeHint != null) {
                            if (suggestions.total <= CliCatalog.PICK_ROWS) {
                                HorizontalDivider(
                                    color = c.border,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                            Text(
                                text = i18n("cli.whatToEnter", "hint" to assist.activeHint),
                                color = c.textMuted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        // Exact `.compose.console-compose` (chips above `.compose-box`, no top hairline!)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.bg)
                .then(if (hasBottomBar) Modifier else Modifier.navigationBarsPadding())
                .padding(8.dp)
        ) {
            // Exact `.chips.console-chips` when nothing is typed
            if (!assist.showList && typed.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    suggestions.chips.forEach { s ->
                        Box(
                            modifier = Modifier
                                .height(24.dp)
                                .clip(c.shape(12.dp))
                                .border(1.dp, c.borderStrong, c.shape(12.dp))
                                .clickable {
                                    applyDraft(s.fill)
                                    runCatching { focusRequester.requestFocus() }
                                }
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = s.label,
                                color = c.textMuted,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    if (entries.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .height(24.dp)
                                .clip(c.shape(12.dp))
                                .border(1.dp, c.borderStrong, c.shape(12.dp))
                                .clickable(onClick = onClearHistory)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = i18n("common.clear"),
                                color = c.textMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Exact `.compose-box` (16dp radius, transparent fill, border --border-strong / --text-faint on focus)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(c.shape(16.dp))
                    .border(
                        1.dp,
                        if (inputFocused) c.textFaint else c.borderStrong,
                        c.shape(16.dp)
                    )
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Exact `.compose-bar.cli-hint-bar` inside composer frame
                    if (assist.showHintBar && assist.activeHint != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = i18n("cli.whatToEnter", "hint" to assist.activeHint),
                                color = c.textMuted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 3.dp)
                            )
                            OmmeshIconButton(
                                onClick = { dismissedHint = assist.activeHint },
                                size = 24.dp
                            ) {
                                OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 14.dp)
                            }
                        }
                        HorizontalDivider(
                            color = c.text.copy(alpha = 0.12f),
                            thickness = 1.dp
                        )
                    }

                    // Exact `.compose-row` (padding 3dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(3.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 32.dp)
                                .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (draft.text.isEmpty()) {
                                Text(
                                    text = if (online) i18n("node.console.command") else i18n("node.console.disconnected"),
                                    color = c.textFaint,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = draft,
                                onValueChange = { nextVal ->
                                    draft = nextVal
                                    dismissed = false
                                    if (nextVal.text.trim().isEmpty()) dismissedHint = null
                                },
                                enabled = online,
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = c.text,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    fontFamily = FontFamily.Monospace
                                ),
                                cursorBrush = SolidColor(c.accent),
                                keyboardOptions = KeyboardOptions(
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Send
                                ),
                                keyboardActions = KeyboardActions(onSend = { submitDraft() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                                    .onFocusChanged { st -> inputFocused = st.isFocused }
                            )
                        }

                        // Exact `.compose-send.attach.cli-help-btn` (32dp, tap: reference, hold: menu)
                        HoldRingButton(
                            onTap = {
                                helpQuery = ""
                                helpOpen = true
                            },
                            onHold = { helpMenuOpen = true },
                            showHoldRing = true,
                            buttonSize = 32.dp
                        ) { holding ->
                            OmmeshIcon(
                                OmmeshIcons.Help,
                                tint = if (holding) c.accent else c.textMuted,
                                size = 18.dp
                            )
                        }

                        // Exact `.compose-send` (32dp circle, transparent when idle, accent when ready)
                        val canSend = online && typed.isNotEmpty()
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(if (canSend) c.accent else Color.Transparent)
                                .clickable(enabled = canSend) { submitDraft() },
                            contentAlignment = Alignment.Center
                        ) {
                            OmmeshIcon(
                                OmmeshIcons.Send,
                                tint = if (canSend) c.accentContrast else c.textFaint,
                                size = 18.dp
                            )
                        }
                    }
                }
            }
        }
    }

    // Hold-on-Help menu (Command reference + Clear history, exact Console.tsx:167-174)
    if (helpMenuOpen) {
        ModalBottomSheet(
            onDismissRequest = { helpMenuOpen = false },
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
                    .padding(bottom = 18.dp)
            ) {
                OmmeshSheetGrab()
                OmmeshGroup(onSheet = true) {
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Help,
                        label = i18n("cli.title"),
                        showChevron = false,
                        onClick = {
                            helpMenuOpen = false
                            helpQuery = ""
                            helpOpen = true
                        }
                    )
                    OmmeshRowDivider()
                    OmmeshLinkRow(
                        icon = OmmeshIcons.Trash,
                        label = i18n("cli.clearHistory"),
                        showChevron = false,
                        onClick = {
                            helpMenuOpen = false
                            onClearHistory()
                        }
                    )
                }
            }
        }
    }

    // Entry action menu (Copy command / Copy reply / Send again, exact Console.tsx:179-197)
    val selectedEntry = menuEntry
    if (selectedEntry != null) {
        val masked = selectedEntry.command.contains("••")
        val cmdText = if (selectedEntry.command.isNotBlank() && !masked) selectedEntry.command else null
        val replyText = if (selectedEntry.status == "done" && !selectedEntry.reply.isNullOrBlank()) selectedEntry.reply else null
        val settled = selectedEntry.status != "queued" && selectedEntry.status != "waiting" && selectedEntry.status != "sent"
        ModalBottomSheet(
            onDismissRequest = { menuEntry = null },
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
                    .padding(bottom = 18.dp)
            ) {
                OmmeshSheetGrab()
                if (cmdText != null) {
                    Text(
                        text = cmdText,
                        color = c.textMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
                    )
                }
                OmmeshGroup(onSheet = true) {
                    var hasPrev = false
                    if (cmdText != null) {
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Copy,
                            label = i18n("node.console.copyCommand"),
                            showChevron = false,
                            onClick = {
                                copyToClipboard(context, "cli_cmd", cmdText)
                                menuEntry = null
                            }
                        )
                        hasPrev = true
                    }
                    if (replyText != null) {
                        if (hasPrev) OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Copy,
                            label = i18n("node.console.copyReply"),
                            showChevron = false,
                            onClick = {
                                copyToClipboard(context, "cli_reply", replyText)
                                menuEntry = null
                            }
                        )
                        hasPrev = true
                    }
                    if (cmdText != null && settled && online) {
                        if (hasPrev) OmmeshRowDivider()
                        OmmeshLinkRow(
                            icon = OmmeshIcons.Refresh,
                            label = i18n("node.console.sendAgain"),
                            showChevron = false,
                            onClick = {
                                menuEntry = null
                                sendAgain(cmdText)
                            }
                        )
                    }
                }
            }
        }
    }

    // Full Command Reference Sheet (exact `CommandHelp.tsx` + `Sheet.tsx`)
    if (helpOpen) {
        val allCmds = remember(target, isRs, mcrs, lang) { CliCatalog.commandsFor(target, isRs = isRs, mcrs = mcrs) }
        val qLower = helpQuery.trim().lowercase()
        val grouped = remember(allCmds, qLower) {
            val filtered = if (qLower.isEmpty()) allCmds else {
                allCmds.filter {
                    it.text.lowercase().contains(qLower) || it.about.lowercase().contains(qLower)
                }
            }
            CliGroup.entries.mapNotNull { g ->
                val rows = filtered.filter { it.group == g }
                if (rows.isEmpty()) null else g to rows
            }
        }
        val maxSheetHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.85f).coerceAtLeast(320.dp)
        ModalBottomSheet(
            onDismissRequest = { helpOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.elevated,
            contentColor = c.text,
            shape = c.sheetShape(),
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                OmmeshSheetGrab()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = i18n("cli.title"),
                        color = c.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    OmmeshIconButton(onClick = { helpOpen = false }, size = 32.dp) {
                        OmmeshIcon(OmmeshIcons.Close, tint = c.textMuted, size = 18.dp)
                    }
                }
                OmmeshSearchField(
                    value = helpQuery,
                    onValueChange = { helpQuery = it },
                    placeholder = i18n("cli.search"),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
                )
                HorizontalDivider(color = c.border, thickness = 1.dp)

                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 20.dp)
                ) {
                    item(key = "cli_note") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .clip(c.shape(8.dp))
                                .background(c.accentSubtle)
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = i18n("cli.note"),
                                color = c.text,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }

                    if (grouped.isEmpty()) {
                        item(key = "cli_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(i18n("mesh.list.noMatch"), color = c.textMuted, fontSize = 13.sp)
                            }
                        }
                    } else {
                        grouped.forEach { (group, rows) ->
                            item(key = "grp_${group.name}") {
                                Text(
                                    text = group.title.uppercase(),
                                    color = c.textFaint,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.7.sp,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                                )
                            }
                            items(rows, key = { it.text }) { cmd: CliCommand ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            applyDraft(cmd.text)
                                            helpOpen = false
                                            runCatching { focusRequester.requestFocus() }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = cmd.text.trim(),
                                            color = c.text,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        Text(
                                            text = cmd.about,
                                            color = c.textMuted,
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp
                                        )
                                    }
                                    OmmeshIcon(OmmeshIcons.ChevronRight, tint = c.textFaint, size = 14.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Exact Dangerous command confirmation dialog (Console.tsx:483-504)
    val pendingDanger = confirmingCmd
    if (pendingDanger != null) {
        val (dangerCmd, fromField) = pendingDanger
        val warnBody = when {
            dangerCmd.startsWith("set radio", ignoreCase = true) ->
                if (!own) i18n("node.console.radioWarn")
                else i18n("radio.console.radioWarn")
            dangerCmd.startsWith("password", ignoreCase = true) ||
                dangerCmd.startsWith("set guest.password", ignoreCase = true) ->
                i18n("node.console.passwordWarn")
            else -> i18n("node.console.actsAtOnce", "name" to displayName)
        }
        val maskedDanger = CliCatalog.maskSensitive(dangerCmd.trim())
        OmmeshConfirmDialog(
            title = i18n("node.console.sendTitle", "command" to maskedDanger),
            body = warnBody,
            confirmLabel = i18n("common.send"),
            confirmVariant = OmmeshButtonVariant.DANGER,
            onConfirm = {
                confirmingCmd = null
                sendNow(dangerCmd, clearField = fromField)
            },
            onDismiss = { confirmingCmd = null }
        )
    }

    if (relearnSheetOpen && contact != null) {
        NodeSignInSheet(
            contact = contact,
            login = login,
            online = online,
            remoteActive = remoteActive,
            relearn = true,
            onSendLogin = { pwd -> onSendLogin?.invoke(pwd) },
            onRelearnReturnPath = onRelearnReturnPath,
            onSignedIn = {
                relearnSheetOpen = false
                relearnSuccessAtMs = System.currentTimeMillis()
                val msg = OmmeshI18n.t("node.console.relearned", "name" to displayName, lang = lang)
                if (onShowToast != null) onShowToast(msg) else relearnBannerMsg = msg
            },
            onDismiss = { relearnSheetOpen = false }
        )
    }
}

@Composable
private fun ConsoleEntryRow(
    entry: ConsoleEntryRecord,
    timeStr: String,
    showTag: Boolean = true,
    onOpenMenu: () -> Unit,
    onRetry: () -> Unit
) {
    val c = LocalOmmeshColors.current
    val hasCmd = entry.command.isNotBlank()
    val hasMenu = (hasCmd && !entry.command.contains("••")) ||
        (entry.status == "done" && !entry.reply.isNullOrBlank())

    val monoNoPad = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        // Exact `.c-cmd` (flush with 12dp console padding, 8dp gap):
        // Nested weight(1f) Row keeps command + optional reply tag together while preventing long
        // commands from pushing tag| or HH:mm off the right edge.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(c.shape(4.dp))
                .then(if (hasMenu) Modifier.clickable(onClick = onOpenMenu) else Modifier),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (hasCmd) "›" else "‹",
                color = c.accent,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                style = monoNoPad
            )
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (hasCmd) entry.command else i18n("node.console.unasked"),
                    color = if (hasCmd) c.text else c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    style = monoNoPad,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (showTag && hasCmd && entry.tag.isNotBlank()) {
                    Text(
                        text = "${entry.tag}|",
                        color = c.textFaint,
                        fontSize = 11.sp,
                        lineHeight = 18.sp,
                        style = monoNoPad
                    )
                }
            }
            Text(
                text = timeStr,
                color = c.textFaint,
                fontSize = 11.sp,
                lineHeight = 18.sp,
                style = monoNoPad
            )
        }

        // Exact `.c-out` (padding-left: 16dp)
        Box(modifier = Modifier.padding(start = 16.dp)) {
            when (entry.status) {
                "queued" -> Text(
                    text = i18n("node.console.queued"),
                    color = c.textFaint,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    style = monoNoPad
                )
                "waiting", "sent" -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 2.dp,
                        color = c.textMuted
                    )
                    Text(
                        text = i18n("node.console.waiting"),
                        color = c.textFaint,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        style = monoNoPad
                    )
                }
                "timeout" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = i18n("node.console.noReply"),
                        color = c.danger,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        style = monoNoPad
                    )
                    if (hasCmd && !entry.command.contains("••")) {
                        Text(
                            text = " · ",
                            color = c.danger,
                            fontSize = 12.sp,
                            style = monoNoPad
                        )
                        Text(
                            text = i18n("node.console.sendAgain"),
                            color = c.accent,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            style = monoNoPad,
                            modifier = Modifier.clickable(onClick = onRetry)
                        )
                    }
                }
                "failed" -> Text(
                    text = entry.error?.ifBlank { i18n("common.error.timedOut") } ?: i18n("common.error.timedOut"),
                    color = c.danger,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    style = monoNoPad
                )
                else -> Text(
                    text = entry.reply.orEmpty(),
                    color = c.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    style = monoNoPad
                )
            }
        }
    }
}

package dev.cm4ker.meshnet.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.cm4ker.meshnet.app.MainActivity
import dev.cm4ker.meshnet.app.R
import dev.cm4ker.meshnet.app.session.AppSettingsStore
import dev.cm4ker.meshnet.app.session.OmmeshAppPrefs
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.SharedDomainText
import java.util.Locale
import java.util.TimeZone

/** Delivery decision produced by pure notification policy evaluation. */
enum class NoticeDelivery {
    /** Do not post a notification at all. */
    SUPPRESS,
    /** Post silently on the low-importance Do Not Disturb channel (`ommesh_dnd`). */
    QUIET_DND,
    /** Post normally on the sound-specific high-importance channel. */
    LOUD
}

/**
 * 1-to-1 Android port of `NoticesPlugin.java`, `apps/web/src/lib/noticePrefs.ts`,
 * `apps/web/src/lib/quiet.ts`, `apps/web/src/lib/announce.ts`, and `apps/web/src/lib/chime.ts`.
 *
 * Manages 4 notification categories (`direct`, `chats`, `nodes`, `apps`) with dynamic per-sound
 * Android channels (`ommesh_<kind>_<sound>`) plus the silent `ommesh_dnd` channel, respects
 * global/per-category/per-chat/per-app levels, blocked senders, nightly & manual Quiet Hours
 * with favourites/mentions bypass, live signal preview, and deterministic withdrawal on read.
 */
object MessageNotifier {
    /** Legacy channel ID kept for backward compatibility and cleaned up during [syncChannels]. */
    const val CHANNEL_ID = "ommesh_messages"

    const val KIND_DIRECT = "direct"
    const val KIND_CHATS = "chats"
    const val KIND_NODES = "nodes"
    const val KIND_APPS = "apps"
    const val CHANNEL_DND = "ommesh_dnd"

    const val EXTRA_NOTIFICATION_RADIO = "notification_radio"
    const val EXTRA_OPEN_CONVERSATION = "open_conversation"
    const val EXTRA_OPEN_PROFILE = "open_profile"
    const val EXTRA_OPEN_MINIAPP = "open_miniapp"
    const val EXTRA_OPEN_MINIAPP_ACTIVITY = "open_miniapp_activity"

    private const val ACCENT_COLOR = 0xFF74ADE8.toInt()
    private val ALL_KINDS = listOf(KIND_DIRECT, KIND_CHATS, KIND_NODES, KIND_APPS)

    private val previewLock = Any()
    private var previewPlayer: MediaPlayer? = null
    private var previewRingtone: Ringtone? = null

    /** Normalizes a sound ID, mapping legacy `"ack"` -> `"roger"`. */
    fun normalizeSound(raw: String?): String = AppSettingsStore.normalizeSignal(raw)

    fun normalizeKind(raw: String?): String = when (raw?.trim()?.lowercase(Locale.US)) {
        KIND_DIRECT -> KIND_DIRECT
        KIND_NODES -> KIND_NODES
        KIND_APPS -> KIND_APPS
        else -> KIND_CHATS
    }

    /** Dynamic channel ID for a `(kind, sound)` pair (`ommesh_<kind>_<sound>`). */
    fun channelId(kind: String, sound: String): String =
        "ommesh_${normalizeKind(kind)}_${normalizeSound(sound)}"

    fun conversationTag(radioKey: String, conversationId: String): String = "c:${radioKey.lowercase(Locale.ROOT)}:$conversationId"

    fun nodeTag(publicKey: String, radioKey: String = ""): String {
        val pk = publicKey.trim().lowercase(Locale.ROOT)
        val rk = radioKey.trim().lowercase(Locale.ROOT)
        return if (rk.isEmpty()) "n:$pk" else "n:$rk:$pk"
    }

    fun appTag(appId: String, activityId: String? = null, radioKey: String = ""): String {
        val rk = radioKey.trim().lowercase(Locale.ROOT)
        val prefix = if (rk.isEmpty()) "app" else "app:$rk"
        return if (activityId.isNullOrBlank()) "$prefix:$appId" else "$prefix:$appId:$activityId"
    }

    /** Deterministic positive notification ID >= 1000 (avoids foreground service IDs 1..99). */
    fun notificationIdForTag(tag: String): Int =
        1000 + ((tag.hashCode() and 0x7FFF_FFFF) % 1_000_000)

    /** Resolves `res/raw/signal_<sound>` as a `Uri`, or `null` for `"none"` or missing resource. */
    fun soundUri(context: Context, sound: String): Uri? {
        val norm = normalizeSound(sound)
        if (norm == OmmeshAppPrefs.SIGNAL_NONE) return null
        val resName = "signal_$norm"
        val resId = context.resources.getIdentifier(resName, "raw", context.packageName)
        if (resId == 0) return null
        return Uri.parse("android.resource://${context.packageName}/raw/$resName")
    }

    /**
     * Exact `@[name]` mention check matching `apps/web/src/lib/noticePrefs.ts#mentionsMe`,
     * additionally matching lookalike-decoded text so Cyrillic names packed as Latin still ring.
     */
    fun mentionsMe(
        body: String,
        selfName: String?,
        decodeLookalikes: (String) -> String = ::safeDecodeLookalikes
    ): Boolean {
        val me = selfName?.trim().orEmpty()
        if (me.isEmpty()) return false
        val exactNeedle = "@[$me]"
        if (body.contains(exactNeedle)) return true
        val decodedBody = decodeLookalikes(body)
        if (decodedBody.contains(exactNeedle)) return true
        val decodedMe = decodeLookalikes(me)
        if (decodedMe != me && decodedBody.contains("@[$decodedMe]")) return true
        return false
    }

    /** Pure policy evaluation for incoming messages (`noticePrefs.ts` + `quiet.ts` + `blocked.ts`). */
    fun evaluateMessageNotice(
        prefs: OmmeshAppPrefs,
        conversationId: String,
        body: String,
        selfName: String? = null,
        senderName: String? = null,
        senderPrefix: String? = null,
        isSignedRoomPost: Boolean = false,
        isDirect: Boolean = !conversationId.startsWith("ch:"),
        isFavouriteContact: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        decodeLookalikes: (String) -> String = ::safeDecodeLookalikes,
        radioKey: String? = null
    ): NoticeDelivery {
        if (!prefs.notificationsEnabled) return NoticeDelivery.SUPPRESS
        if (AppSettingsStore.isSenderBlocked(prefs, conversationId, senderName, senderPrefix, isSignedRoomPost)) {
            return NoticeDelivery.SUPPRESS
        }
        val level = prefs.effectiveChatNoticeLevel(conversationId, isDirect, nowMs, radioKey = radioKey)
        if (level == OmmeshAppPrefs.LEVEL_OFF) return NoticeDelivery.SUPPRESS
        val mentioned = mentionsMe(body, selfName, decodeLookalikes)
        if (level == OmmeshAppPrefs.LEVEL_MENTIONS && !mentioned) return NoticeDelivery.SUPPRESS

        val quiet = prefs.isQuietAt(nowMs, timeZone)
        if (quiet) {
            return if (prefs.ringsThrough(isDirect = isDirect, isFavouriteContact = isFavouriteContact, isMention = mentioned)) {
                NoticeDelivery.LOUD
            } else {
                NoticeDelivery.QUIET_DND
            }
        }
        return NoticeDelivery.LOUD
    }

    data class BatchNoticeCandidate(
        val body: String,
        val senderName: String? = null,
        val senderPrefix: String? = null,
        val isSignedRoomPost: Boolean = false,
        val isDirect: Boolean = false,
        val isFavouriteContact: Boolean = false
    )

    data class SelectedNotice<T>(
        val item: T,
        val delivery: NoticeDelivery
    )

    /**
     * Selects the single notification-worthy message from a coalesced burst for one conversation (#159).
     * Evaluates every message against [evaluateMessageNotice], discards suppressed ones, and picks
     * the latest message in the highest delivery tier (`LOUD` > `QUIET_DND`) so a trailing ordinary
     * or blocked message never hides an earlier mention or loud message in the same batch.
     */
    fun <T> selectBatchCandidate(
        items: List<T>,
        prefs: OmmeshAppPrefs,
        conversationId: String,
        selfName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        decodeLookalikes: (String) -> String = ::safeDecodeLookalikes,
        radioKey: String? = null,
        describe: (T) -> BatchNoticeCandidate
    ): SelectedNotice<T>? {
        var best: SelectedNotice<T>? = null
        for (item in items) {
            val d = describe(item)
            val delivery = evaluateMessageNotice(
                prefs = prefs,
                conversationId = conversationId,
                body = d.body,
                selfName = selfName,
                senderName = d.senderName,
                senderPrefix = d.senderPrefix,
                isSignedRoomPost = d.isSignedRoomPost,
                isDirect = d.isDirect,
                isFavouriteContact = d.isFavouriteContact,
                nowMs = nowMs,
                timeZone = timeZone,
                decodeLookalikes = decodeLookalikes,
                radioKey = radioKey
            )
            if (delivery == NoticeDelivery.SUPPRESS) continue
            val currentBest = best
            if (currentBest == null ||
                (delivery == NoticeDelivery.LOUD && currentBest.delivery != NoticeDelivery.LOUD) ||
                delivery == currentBest.delivery
            ) {
                best = SelectedNotice(item, delivery)
            }
        }
        return best
    }

    /** Pure policy evaluation for first-time heard nodes (`noticePrefs.ts#nodeWanted` + `quiet.ts`). */
    fun evaluateNodeNotice(
        prefs: OmmeshAppPrefs,
        nodeType: Int,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): NoticeDelivery {
        if (!prefs.notificationsEnabled) return NoticeDelivery.SUPPRESS
        val wanted = when (prefs.nodesLevel) {
            OmmeshAppPrefs.NODE_LEVEL_ALL -> true
            OmmeshAppPrefs.NODE_LEVEL_PEOPLE -> nodeType == 1 // AdvType.Chat
            else -> false
        }
        if (!wanted) return NoticeDelivery.SUPPRESS
        // Per quiet.ts: "New nodes are not told of at all" while Do Not Disturb is active.
        if (prefs.isQuietAt(nowMs, timeZone)) return NoticeDelivery.SUPPRESS
        return NoticeDelivery.LOUD
    }

    /** Pure policy evaluation for mini-app notifications (`noticePrefs.ts#appNoticeAllowed` + `quiet.ts`). */
    fun evaluateAppNotice(
        prefs: OmmeshAppPrefs,
        appId: String,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): NoticeDelivery {
        if (!prefs.notificationsEnabled) return NoticeDelivery.SUPPRESS
        return when (prefs.effectiveAppNoticeLevel(appId)) {
            OmmeshAppPrefs.APP_LEVEL_OFF -> NoticeDelivery.SUPPRESS
            OmmeshAppPrefs.APP_LEVEL_SILENT -> NoticeDelivery.QUIET_DND
            else -> if (prefs.isQuietAt(nowMs, timeZone)) NoticeDelivery.QUIET_DND else NoticeDelivery.LOUD
        }
    }

    /**
     * Synchronizes Android O+ notification channels with [prefs]:
     * creates/updates channels for all 4 kinds, any per-chat/per-app sound overrides, and `ommesh_dnd`,
     * and deletes obsolete unused sound channels (as well as legacy `ommesh_messages`).
     */
    fun syncChannels(
        context: Context,
        prefs: OmmeshAppPrefs = AppSettingsStore.currentOrLoad(context)
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val wantedIds = HashSet<String>()
        // 1. Base channel for each kind
        val baseSounds = mapOf(
            KIND_DIRECT to normalizeSound(prefs.soundDirect),
            KIND_CHATS to normalizeSound(prefs.soundChats),
            KIND_NODES to normalizeSound(prefs.soundNodes),
            KIND_APPS to normalizeSound(prefs.soundApps)
        )
        for ((kind, sound) in baseSounds) {
            wantedIds.add(ensureKindChannel(context, nm, kind, sound, extraSoundLabel = null, vibrate = prefs.notifyVibrate, rename = true))
        }

        // 2. Additional per-chat sound channels
        for ((slotKey, rawSound) in prefs.perChatSound) {
            val convId = AppSettingsStore.stripChatSlot(slotKey).second
            val kind = if (convId.startsWith("ch:")) KIND_CHATS else KIND_DIRECT
            val sound = normalizeSound(rawSound)
            val id = channelId(kind, sound)
            if (id !in wantedIds) {
                val label = signalLabel(sound)
                wantedIds.add(ensureKindChannel(context, nm, kind, sound, extraSoundLabel = label, vibrate = prefs.notifyVibrate, rename = true))
            }
        }

        // 3. Additional per-app sound channels
        for ((_, rawSound) in prefs.perAppSound) {
            val sound = normalizeSound(rawSound)
            val id = channelId(KIND_APPS, sound)
            if (id !in wantedIds) {
                val label = signalLabel(sound)
                wantedIds.add(ensureKindChannel(context, nm, KIND_APPS, sound, extraSoundLabel = label, vibrate = prefs.notifyVibrate, rename = true))
            }
        }

        // 4. Silent DND channel
        ensureDndChannel(nm, rename = true)
        wantedIds.add(CHANNEL_DND)

        // 5. Remove obsolete unused sound channels and legacy `ommesh_messages`
        for (existing in nm.notificationChannels) {
            val id = existing.id
            if (id in wantedIds) continue
            val isManaged = id == CHANNEL_ID || ALL_KINDS.any { k -> id.startsWith("ommesh_${k}_") }
            if (isManaged) {
                runCatching { nm.deleteNotificationChannel(id) }
            }
        }
    }

    /**
     * Posts an incoming mesh message notification respecting global, per-category, per-chat,
     * blocked sender, and Quiet Hours rules.
     */
    fun notifyMessage(
        context: Context,
        radioKey: String,
        conversationId: String,
        title: String,
        body: String,
        selfName: String? = null,
        senderName: String? = null,
        senderPrefix: String? = null,
        isSignedRoomPost: Boolean = false,
        isDirect: Boolean = !conversationId.startsWith("ch:"),
        isFavouriteContact: Boolean = false,
        silent: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        radioSubText: String? = null
    ) {
        AppSettingsStore.currentOrLoad(context)
        AppSettingsStore.expireMutes(nowMs)
        val prefs = AppSettingsStore.current

        val delivery = evaluateMessageNotice(
            prefs = prefs,
            conversationId = conversationId,
            body = body,
            selfName = selfName,
            senderName = senderName,
            senderPrefix = senderPrefix,
            isSignedRoomPost = isSignedRoomPost,
            isDirect = isDirect,
            isFavouriteContact = isFavouriteContact,
            nowMs = nowMs,
            radioKey = radioKey
        )
        if (delivery == NoticeDelivery.SUPPRESS) return
        if (!canPostNotifications(context)) return

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val kind = if (isDirect) KIND_DIRECT else KIND_CHATS
        val sound = normalizeSound(prefs.effectiveSound(kind, convId = conversationId, radioKey = radioKey))
        val quiet = delivery == NoticeDelivery.QUIET_DND
        val chId = if (quiet) {
            ensureDndChannel(nm, rename = false)
            CHANNEL_DND
        } else {
            ensureKindChannel(context, nm, kind, sound, extraSoundLabel = null, vibrate = prefs.notifyVibrate, rename = false)
        }

        val tag = conversationTag(radioKey, conversationId)
        val id = notificationIdForTag(tag)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.fromParts("ommesh-chat", tag, null) // extras do not distinguish PendingIntents
            putExtra(EXTRA_NOTIFICATION_RADIO, radioKey)
            putExtra(EXTRA_OPEN_CONVERSATION, conversationId)
        }
        val pi = PendingIntent.getActivity(
            context,
            id,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, chId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(ACCENT_COLOR)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(if (quiet) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
        if (!radioSubText.isNullOrBlank()) {
            builder.setSubText(radioSubText)
        }

        applyLegacySoundAndSilence(context, builder, sound, prefs.notifyVibrate, quiet || silent)
        runCatching { nm.notify(tag, id, builder.build()) }
    }

    /**
     * Posts a notification for a node heard for the first time, respecting `nodesLevel` and Quiet Hours.
     * Tapping opens the node profile (`open_profile` extra).
     */
    fun notifyNodeDiscovered(
        context: Context,
        publicKey: String,
        name: String,
        nodeType: Int,
        distanceText: String? = null,
        directionText: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        radioKey: String = "",
        radioSubText: String? = null
    ) {
        val prefs = AppSettingsStore.currentOrLoad(context)
        val delivery = evaluateNodeNotice(prefs, nodeType, nowMs)
        if (delivery == NoticeDelivery.SUPPRESS) return
        if (!canPostNotifications(context)) return

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val sound = normalizeSound(prefs.effectiveSound(KIND_NODES))
        val chId = ensureKindChannel(context, nm, KIND_NODES, sound, extraSoundLabel = null, vibrate = prefs.notifyVibrate, rename = false)

        val displayName = name.trim().ifBlank { publicKey.take(8) }
        val titleKey = when (nodeType) {
            1 -> "notices.newContact"
            2 -> "notices.newRepeater"
            3 -> "notices.newRoom"
            4 -> "notices.newSensor"
            else -> "notices.newNode"
        }
        val title = OmmeshI18n.t(titleKey, "name" to displayName)
        val body = if (!distanceText.isNullOrBlank() && !directionText.isNullOrBlank()) {
            OmmeshI18n.t("notices.heardFirstAt", "distance" to distanceText, "direction" to directionText)
        } else {
            OmmeshI18n.t("notices.heardFirst")
        }

        val tag = nodeTag(publicKey, radioKey)
        val id = notificationIdForTag(tag)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.fromParts("ommesh-node", tag, null)
            if (radioKey.isNotBlank()) putExtra(EXTRA_NOTIFICATION_RADIO, radioKey)
            putExtra(EXTRA_OPEN_PROFILE, publicKey)
        }
        val pi = PendingIntent.getActivity(
            context,
            id,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, chId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(ACCENT_COLOR)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (!radioSubText.isNullOrBlank()) {
            builder.setSubText(radioSubText)
        }

        applyLegacySoundAndSilence(context, builder, sound, prefs.notifyVibrate, silent = false)
        runCatching { nm.notify(tag, id, builder.build()) }
    }

    /**
     * Posts a mini-app notification respecting `appsEnabled`, `perAppNoticeLevel`, and Quiet Hours.
     * Tapping opens the mini-app (`open_miniapp` / `open_miniapp_activity` extras).
     */
    fun notifyMiniApp(
        context: Context,
        appId: String,
        activityId: String? = null,
        title: String,
        body: String,
        nowMs: Long = System.currentTimeMillis(),
        radioKey: String = "",
        radioSubText: String? = null
    ) {
        val prefs = AppSettingsStore.currentOrLoad(context)
        val delivery = evaluateAppNotice(prefs, appId, nowMs)
        if (delivery == NoticeDelivery.SUPPRESS) return
        if (!canPostNotifications(context)) return

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val sound = normalizeSound(prefs.effectiveSound(KIND_APPS, appId = appId))
        val quiet = delivery == NoticeDelivery.QUIET_DND
        val chId = if (quiet) {
            ensureDndChannel(nm, rename = false)
            CHANNEL_DND
        } else {
            ensureKindChannel(context, nm, KIND_APPS, sound, extraSoundLabel = null, vibrate = prefs.notifyVibrate, rename = false)
        }

        val tag = appTag(appId, activityId, radioKey)
        val id = notificationIdForTag(tag)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.fromParts("ommesh-app", tag, null)
            if (radioKey.isNotBlank()) putExtra(EXTRA_NOTIFICATION_RADIO, radioKey)
            putExtra(EXTRA_OPEN_MINIAPP, appId)
            if (!activityId.isNullOrBlank()) {
                putExtra(EXTRA_OPEN_MINIAPP_ACTIVITY, activityId)
            }
        }
        val pi = PendingIntent.getActivity(
            context,
            id,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, chId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(ACCENT_COLOR)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(if (quiet) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
        if (!radioSubText.isNullOrBlank()) {
            builder.setSubText(radioSubText)
        }

        applyLegacySoundAndSilence(context, builder, sound, prefs.notifyVibrate, silent = quiet)
        runCatching { nm.notify(tag, id, builder.build()) }
    }

    /** Withdraws an active notification for [conversationId] when the chat is opened or read. */
    fun withdraw(context: Context, radioKey: String, conversationId: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val tag = conversationTag(radioKey, conversationId)
        runCatching {
            nm.cancel(tag, notificationIdForTag(tag))
            // Also clear any notification posted by older builds without a tag.
            nm.cancel(conversationId.hashCode() and 0x7FFF_FFFF)
        }
    }

    /** Withdraws an active notification by its deterministic [tag]. */
    fun withdrawTag(context: Context, tag: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(tag, notificationIdForTag(tag)) }
    }

    /**
     * Immediately plays a preview of [sound] on `USAGE_NOTIFICATION` (via [MediaPlayer],
     * falling back to [RingtoneManager]) so sound pickers give instant audible feedback.
     */
    fun previewSignal(context: Context, sound: String) {
        stopPreview()
        val uri = soundUri(context, sound) ?: return
        val attrs = notificationAudioAttributes()
        synchronized(previewLock) {
            val playedByMediaPlayer = runCatching {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(attrs)
                    setDataSource(context.applicationContext, uri)
                    setOnCompletionListener { player ->
                        synchronized(previewLock) {
                            if (previewPlayer === player) previewPlayer = null
                        }
                        runCatching { player.release() }
                    }
                    setOnErrorListener { player, _, _ ->
                        synchronized(previewLock) {
                            if (previewPlayer === player) previewPlayer = null
                        }
                        runCatching { player.release() }
                        true
                    }
                    prepare()
                    start()
                }
                previewPlayer = mp
                true
            }.getOrDefault(false)

            if (!playedByMediaPlayer) {
                runCatching {
                    val tone = RingtoneManager.getRingtone(context.applicationContext, uri)
                    if (tone != null) {
                        tone.audioAttributes = attrs
                        tone.play()
                        previewRingtone = tone
                    }
                }
            }
        }
    }

    fun stopPreview() {
        synchronized(previewLock) {
            previewPlayer?.let { mp ->
                runCatching {
                    if (mp.isPlaying) mp.stop()
                    mp.release()
                }
            }
            previewPlayer = null
            previewRingtone?.let { r -> runCatching { r.stop() } }
            previewRingtone = null
        }
    }

    /**
     * Plays a notification chime respecting system Do Not Disturb and ringer mode
     * (`NoticesPlugin.java#chime`), buzzing briefly on vibrate mode.
     */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun chime(context: Context, sound: String) {
        val norm = normalizeSound(sound)
        if (norm == OmmeshAppPrefs.SIGNAL_NONE) return
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val systemDnd = nm != null && nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        if (systemDnd) return

        when (audio.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> previewSignal(context, norm)
            AudioManager.RINGER_MODE_VIBRATE -> {
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createOneShot(60L, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        vibrator.vibrate(60L)
                    }
                }
            }
        }
    }

    data class ChannelVibration(val id: String, val name: String, val vibration: Boolean, val blocked: Boolean)
    internal fun isMessageChannel(id: String): Boolean = ALL_KINDS.any { kind -> id.startsWith("ommesh_${kind}_") }

    /** Android owns behaviour after creation. Read it; never replace a channel to change vibration. */
    fun channelVibrations(context: Context): List<ChannelVibration> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptyList()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return emptyList()
        return manager.notificationChannels.filter { isMessageChannel(it.id) }.map {
            ChannelVibration(it.id, it.name.toString(), it.shouldVibrate(), it.importance == NotificationManager.IMPORTANCE_NONE)
        }.sortedWith(compareBy({ it.name }, { it.id }))
    }

    fun openChannelSettings(context: Context, id: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isMessageChannel(id)) return false
        context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    /** Android 7 only offers app details. Some newer phones also hide the notification page. */
    fun openSystemNotificationSettings(context: Context): Boolean {
        val pkg = context.packageName
        val notifications: (() -> Unit)? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } else null
        return openAppSettings(notifications) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    internal fun openAppSettings(notifications: (() -> Unit)?, details: () -> Unit): Boolean {
        fun tryOpen(launch: () -> Unit): Boolean = try {
            launch()
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        return (notifications != null && tryOpen(notifications)) || tryOpen(details)
    }

    // ---- Internal channel & builder helpers ----

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun notificationAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    private fun signalLabel(sound: String): String =
        OmmeshI18n.t("radio.signals.${normalizeSound(sound)}")

    private fun kindNameAndDescription(kind: String): Pair<String, String> = when (normalizeKind(kind)) {
        KIND_DIRECT -> OmmeshI18n.t("notices.android.channelDirect") to OmmeshI18n.t("notices.android.channelDirectHint")
        KIND_NODES -> OmmeshI18n.t("notices.android.channelNodes") to OmmeshI18n.t("notices.android.channelNodesHint")
        KIND_APPS -> OmmeshI18n.t("notices.android.channelApps") to OmmeshI18n.t("notices.android.channelAppsHint")
        else -> OmmeshI18n.t("notices.android.channelChats") to OmmeshI18n.t("notices.android.channelChatsHint")
    }

    private fun ensureKindChannel(
        context: Context,
        nm: NotificationManager,
        kind: String,
        sound: String,
        extraSoundLabel: String?,
        vibrate: Boolean,
        rename: Boolean
    ): String {
        val normKind = normalizeKind(kind)
        val normSound = normalizeSound(sound)
        val id = channelId(normKind, normSound)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return id

        val (baseName, desc) = kindNameAndDescription(normKind)
        val name = if (extraSoundLabel.isNullOrBlank()) baseName else "$baseName · $extraSoundLabel"
        val existing = nm.getNotificationChannel(id)
        if (existing != null) {
            if (rename && (!name.contentEquals(existing.name) || desc != existing.description)) {
                val updated = NotificationChannel(id, name, existing.importance).apply {
                    description = desc
                }
                nm.createNotificationChannel(updated)
            }
            return id
        }

        val uri = soundUri(context, normSound)
        val channel = NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
            description = desc
            lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            enableVibration(vibrate)
            if (uri != null) {
                setSound(uri, notificationAudioAttributes())
            } else {
                setSound(null, null)
            }
        }
        nm.createNotificationChannel(channel)
        return id
    }

    private fun ensureDndChannel(nm: NotificationManager, rename: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val name = OmmeshI18n.t("notices.android.channelQuiet")
        val desc = OmmeshI18n.t("notices.android.channelQuietHint")
        val existing = nm.getNotificationChannel(CHANNEL_DND)
        if (existing != null && (!rename || (name.contentEquals(existing.name) && desc == existing.description))) {
            return
        }
        val channel = NotificationChannel(
            CHANNEL_DND,
            name,
            existing?.importance ?: NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = desc
            if (existing == null) {
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
                setSound(null, null)
                enableVibration(false)
            }
        }
        nm.createNotificationChannel(channel)
    }

    private fun applyLegacySoundAndSilence(
        context: Context,
        builder: NotificationCompat.Builder,
        sound: String,
        vibrate: Boolean,
        silent: Boolean
    ) {
        if (silent) {
            builder.setSilent(true)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            val uri = soundUri(context, sound)
            if (uri != null) {
                builder.setSound(uri)
            } else if (!vibrate) {
                builder.setSilent(true)
            }
        } else if (sound == OmmeshAppPrefs.SIGNAL_NONE && !vibrate) {
            builder.setSilent(true)
        }
    }

    private fun safeDecodeLookalikes(text: String): String =
        runCatching { SharedDomainText.decodeLookalikes(text) }.getOrDefault(text)
}

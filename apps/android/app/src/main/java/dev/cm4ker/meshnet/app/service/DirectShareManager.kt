package dev.cm4ker.meshnet.app.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.cm4ker.meshnet.app.MainActivity
import dev.cm4ker.meshnet.app.model.ChannelRecord
import dev.cm4ker.meshnet.app.model.ContactRecord
import dev.cm4ker.meshnet.app.model.MessageDirection
import dev.cm4ker.meshnet.app.model.MessageRecord
import dev.cm4ker.meshnet.app.model.SessionSnapshot
import dev.cm4ker.meshnet.app.session.PinEntry
import dev.cm4ker.meshnet.app.text.OmmeshI18n
import dev.cm4ker.meshnet.app.text.SharedDomainText
import dev.cm4ker.meshnet.app.ui.theme.avatarBgColor
import dev.cm4ker.meshnet.app.ui.theme.avatarFgColor
import java.util.Locale

data class DirectShareTarget(
    val id: String,
    val title: String,
    val isChannel: Boolean = false,
    val isPrivateChannel: Boolean = false,
    val nodeType: Int = 1
)

/**
 * 1-to-1 port of `ShareInPlugin.java`, `apps/web/src/lib/shareTargets.ts`,
 * `apps/web/src/lib/shareIn.ts`, and `apps/web/src/lib/avatarImage.ts`.
 *
 * Publishes up to 4 pinned / most-recently-written writable conversations as Android Direct Share
 * dynamic shortcuts with rendered adaptive circular avatar Bitmaps (`CATEGORY_TEXT_SHARE_TARGET`).
 */
object DirectShareManager {
    /** Matches `<category android:name="..." />` in `res/xml/shortcuts.xml`. */
    const val CATEGORY_TEXT_SHARE_TARGET = "dev.cm4ker.meshnet.app.SHARE_TARGET"

    /** Matches `MainActivity` deep-link extra so launcher shortcut taps open the conversation directly. */
    const val EXTRA_CHAT = "open_conversation"

    /** As many as Android's system share sheet shows in its Direct Share row. */
    const val MAX_TARGETS = 4

    private const val AVATAR_SIZE_PX = 192

    @Volatile
    private var lastSignature: String = ""

    /**
     * Port of `sharedText` in `apps/web/src/lib/shareIn.ts`:
     * combines text + URL (when URL is not already contained in text), falling back to title only
     * when both text and URL are absent.
     */
    fun composeSharedText(title: String? = null, text: String? = null, url: String? = null): String {
        val cleanText = text?.trim().orEmpty()
        val cleanUrl = url?.trim().orEmpty()
        val both = if (cleanUrl.isNotEmpty() && !cleanText.contains(cleanUrl)) {
            listOf(cleanText, cleanUrl).filter { it.isNotEmpty() }.joinToString(" ")
        } else {
            cleanText
        }
        return both.ifEmpty { title?.trim().orEmpty() }
    }

    /**
     * Extracts the target conversation ID from an incoming `ACTION_SEND` (Direct Share) or
     * `ACTION_VIEW` (launcher shortcut) intent, if present. Supports both plain `convId` and
     * multi-radio `"<radioKey>|<convId>"` shortcut IDs.
     */
    fun extractTargetConversation(intent: Intent?): String? {
        if (intent == null) return null
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.takeIf { it.isNotBlank() }
            Intent.ACTION_VIEW -> intent.getStringExtra(EXTRA_CHAT)?.takeIf { it.isNotBlank() }
            else -> null
        } ?: return null
        val sep = raw.indexOf('|')
        return if (sep > 0) raw.substring(sep + 1).takeIf { it.isNotBlank() } else raw
    }

    /** Extracts the originating radio key encoded in a Direct Share / shortcut intent, if present. */
    fun extractTargetRadio(intent: Intent?): String? {
        if (intent == null) return null
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
        val explicit = intent.getStringExtra(MessageNotifier.EXTRA_NOTIFICATION_RADIO)?.takeIf { it.isNotBlank() }
        if (explicit != null) return explicit
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.takeIf { it.isNotBlank() }
            Intent.ACTION_VIEW -> intent.getStringExtra(EXTRA_CHAT)?.takeIf { it.isNotBlank() }
            else -> null
        } ?: return null
        val sep = raw.indexOf('|')
        return if (sep > 0) raw.substring(0, sep).takeIf { it.isNotBlank() } else null
    }

    /**
     * Pure target selection matching `apps/web/src/lib/shareTargets.ts`:
     * 1. Writable conversations only (existing channels on the radio, or known Chat/Room contacts).
     * 2. Pinned chats first, newest-pinned first (honoring channel-name pin validity).
     * 3. Then unpinned writable chats with outgoing messages, most recently written first.
     * 4. Capped at [max] (default 4).
     */
    fun selectTargets(
        channels: List<ChannelRecord>,
        contacts: List<ContactRecord>,
        messagesByConv: Map<String, List<MessageRecord>>,
        pins: Map<String, PinEntry>,
        max: Int = MAX_TARGETS
    ): List<DirectShareTarget> {
        if (max <= 0) return emptyList()

        // Writable targets indexed by conversation ID
        val writable = LinkedHashMap<String, DirectShareTarget>()
        val channelById = HashMap<String, ChannelRecord>(channels.size)
        for (ch in channels) {
            val id = ch.conversationId
            channelById[id] = ch
            val isPublic = ch.index == 0 || ch.name.equals("Public", ignoreCase = true) || ch.name.startsWith("#")
            val title = ch.name.trim().ifBlank { OmmeshI18n.t("chats.conversation.channel", "index" to ch.index) }
            writable[id] = DirectShareTarget(
                id = id,
                title = title,
                isChannel = true,
                isPrivateChannel = !isPublic,
                nodeType = 0
            )
        }
        for (c in contacts) {
            if (c.type != 1 && c.type != 3) continue // Only Chat (1) and Room (3) accept messages
            val id = c.conversationId
            val title = c.name.trim().ifBlank { c.publicKey.take(8) }
            writable[id] = DirectShareTarget(
                id = id,
                title = title,
                isChannel = false,
                isPrivateChannel = false,
                nodeType = c.type
            )
        }
        if (writable.isEmpty()) return emptyList()

        // Pinned writable targets, newest pin first
        val pinnedPairs = ArrayList<Pair<DirectShareTarget, Long>>()
        for ((id, target) in writable) {
            val pin = pins[id] ?: continue
            val ch = channelById[id]
            if (ch != null && pin.name != null && pin.name != ch.name) continue
            pinnedPairs.add(target to pin.at)
        }
        pinnedPairs.sortByDescending { it.second }
        val pinnedTargets = pinnedPairs.map { it.first }
        if (pinnedTargets.size >= max) {
            return pinnedTargets.take(max)
        }
        val pinnedIds = pinnedTargets.map { it.id }.toHashSet()

        // Latest outgoing message timestamp per unpinned writable conversation
        val lastSentAt = HashMap<String, Long>()
        for ((convId, list) in messagesByConv) {
            if (convId !in writable || convId in pinnedIds) continue
            var best = 0L
            for (m in list) {
                if (m.direction != MessageDirection.OUT) continue
                val at = maxOf(m.receivedAt, m.timestamp * 1000L)
                if (at > best) best = at
            }
            if (best > 0L) lastSentAt[convId] = best
        }

        // Recently written unpinned targets
        val writtenTargets = writable.values
            .filter { it.id !in pinnedIds && it.id in lastSentAt }
            .sortedByDescending { lastSentAt[it.id] ?: 0L }

        return (pinnedTargets + writtenTargets).take(max)
    }

    /**
     * Publishes dynamic Direct Share shortcuts derived from the active [SessionSnapshot] and [pins].
     * Deduplicates consecutive identical lists so rapid message bursts do not churn the launcher.
     */
    fun publishFromSnapshot(
        context: Context,
        snapshot: SessionSnapshot,
        pins: Map<String, PinEntry>,
        max: Int = MAX_TARGETS
    ): List<DirectShareTarget> {
        val radioKey = snapshot.selfInfo?.publicKey.orEmpty()
        if (radioKey.isEmpty()) return emptyList()
        val targets = selectTargets(
            channels = snapshot.channels,
            contacts = snapshot.contacts,
            messagesByConv = snapshot.messages,
            pins = pins,
            max = max
        )
        val sig = "$radioKey|${targets.joinToString("|") { "${it.id}=${it.title}" }}"
        if (sig == lastSignature) return targets
        if (publishTargets(context, targets, radioKey = radioKey)) {
            lastSignature = sig
        }
        return targets
    }

    /** Publishes [targets] directly via [ShortcutManagerCompat.setDynamicShortcuts]. */
    fun publishTargets(
        context: Context,
        targets: List<DirectShareTarget>,
        radioKey: String? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val normRadio = radioKey?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return runCatching {
            val shortcuts = targets.take(MAX_TARGETS).mapIndexed { rank, target ->
                val title = target.title.trim().ifBlank { target.id }
                val shortcutId = if (normRadio.isNotEmpty()) "$normRadio|${target.id}" else target.id
                val openIntent = Intent(Intent.ACTION_VIEW, null, appCtx, MainActivity::class.java)
                    .putExtra(EXTRA_CHAT, target.id)
                    .apply {
                        if (normRadio.isNotEmpty()) {
                            putExtra(MessageNotifier.EXTRA_NOTIFICATION_RADIO, normRadio)
                        }
                    }
                val avatarBmp = renderAvatarBitmap(target, AVATAR_SIZE_PX)
                ShortcutInfoCompat.Builder(appCtx, shortcutId)
                    .setShortLabel(title)
                    .setLongLived(true)
                    .setRank(rank)
                    .setIntent(openIntent)
                    .setCategories(setOf(CATEGORY_TEXT_SHARE_TARGET))
                    .setPerson(Person.Builder().setName(title).setKey(shortcutId).build())
                    .setIcon(IconCompat.createWithAdaptiveBitmap(avatarBmp))
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(appCtx, shortcuts)
            true
        }.getOrDefault(false)
    }

    fun clearTargets(context: Context) {
        lastSignature = ""
        runCatching {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context.applicationContext)
        }
    }

    /**
     * Renders an adaptive-icon-safe circular avatar [Bitmap] using the exact OKLCH hash colors
     * (`avatarBgColor` / `avatarFgColor`) and centered glyph/initials within the middle safe zone.
     */
    fun renderAvatarBitmap(target: DirectShareTarget, sizePx: Int = AVATAR_SIZE_PX): Bitmap {
        val size = sizePx.coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgArgb = avatarBgColor(target.title).toArgb()
        val fgArgb = avatarFgColor(target.title).toArgb()

        // Fill full adaptive canvas (Android applies circular/squircle mask over the inner 66%).
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgArgb
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        // Subtle inner ring for crisp separation on circular masks.
        val glyph = avatarGlyph(target)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fgArgb
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = size * if (glyph.length >= 2) 0.30f else 0.36f
        }
        val bounds = Rect()
        textPaint.getTextBounds(glyph, 0, glyph.length, bounds)
        val cx = size / 2f
        val cy = size / 2f - bounds.exactCenterY()
        canvas.drawText(glyph, cx, cy, textPaint)
        return bmp
    }

    internal fun avatarGlyph(target: DirectShareTarget): String {
        if (target.isChannel) {
            return if (target.isPrivateChannel) "\uD83D\uDD12" else "#"
        }
        val name = target.title.trim()
        if (name.isEmpty()) return "?"
        val emoji = runCatching { SharedDomainText.firstEmojiGrapheme(name) }.getOrNull()
        if (!emoji.isNullOrBlank()) return emoji
        val parts = name.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            val a = parts[0].firstOrNull { it.isLetterOrDigit() }
            val b = parts[1].firstOrNull { it.isLetterOrDigit() }
            if (a != null && b != null) {
                return "${a.uppercaseChar()}${b.uppercaseChar()}"
            }
        }
        val first = name.firstOrNull { it.isLetterOrDigit() } ?: name.first()
        return first.toString().uppercase(Locale.getDefault())
    }
}

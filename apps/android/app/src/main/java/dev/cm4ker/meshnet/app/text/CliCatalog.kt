package dev.cm4ker.meshnet.app.text

import androidx.compose.runtime.Immutable
import dev.cm4ker.meshnet.app.model.McrsInfo
import dev.cm4ker.meshnet.core.domainCliCommandsForJson
import dev.cm4ker.meshnet.core.domainCliIsDangerous
import dev.cm4ker.meshnet.core.domainCliMaskSensitive
import dev.cm4ker.meshnet.core.domainCliPrepareCommand
import dev.cm4ker.meshnet.core.domainCliSuggestJson
import org.json.JSONArray
import org.json.JSONObject

/**
 * Thin Kotlin wrapper over canonical Rust CLI catalog (`crates/meshcore-domain/src/cli.rs`)
 * using Russian strings synced from `apps/web/src/i18n/ru/{cli,node}.json`.
 */

enum class CliGroup(val titleRu: String, val titleEn: String) {
    NODE("Узел", "Node"),
    UPDATES("Обновления", "Updates"),
    ADVERT("Реклама и соседи", "Adverts & neighbours"),
    WHERE("Имя, время и место", "Name, time & place"),
    RADIO("Радио", "Radio"),
    REPEAT("Повтор и эфир", "Repeating & airtime"),
    ACCESS("Доступ", "Access"),
    POWER("Питание и плата", "Power & board"),
    NET("Мост, Wi-Fi и MQTT", "Bridge, Wi-Fi & MQTT"),
    SENSORS("Датчики", "Sensors");

    val title: String get() = if (OmmeshI18n.isRu) titleRu else titleEn

    companion object {
        fun fromRust(raw: String): CliGroup = when (raw.lowercase()) {
            "updates" -> UPDATES
            "advert" -> ADVERT
            "where" -> WHERE
            "radio" -> RADIO
            "repeat" -> REPEAT
            "access" -> ACCESS
            "power" -> POWER
            "net" -> NET
            "sensors" -> SENSORS
            else -> NODE
        }
    }
}

enum class CliTarget {
    NODE,
    RADIO;

    internal fun toRust(): String = if (this == RADIO) "radio" else "node"
}

@Immutable
data class CliCommand(
    val text: String,
    val about: String,
    val group: CliGroup,
    val arg: String? = null,
    val values: List<String>? = null
)

@Immutable
data class CliSuggestion(
    val label: String,
    val fill: String,
    val about: String? = null,
    val hint: String? = null
)

@Immutable
data class CliSuggestions(
    val chips: List<CliSuggestion>,
    val hint: String?,
    val total: Int
)

@Immutable
data class ConsoleAssistState(
    val shown: List<CliSuggestion>,
    val activeHint: String?,
    val showList: Boolean,
    val showHintBar: Boolean
)

object CliCatalog {
    const val PICK_ROWS = 4

    private fun loadCliMap(path: String): Map<String, String> {
        val out = HashMap<String, String>(384)
        val stream = CliCatalog::class.java.getResourceAsStream(path)
        if (stream != null) {
            runCatching {
                val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val obj = JSONObject(text)
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    out[k] = obj.optString(k, "")
                }
            }
        }
        return out
    }

    private val i18nRu: Map<String, String> by lazy { loadCliMap("/i18n/cli_ru.json") }
    private val i18nEn: Map<String, String> by lazy { loadCliMap("/i18n/cli_en.json") }

    private fun tr(key: String?): String? {
        if (key.isNullOrEmpty()) return null
        val primary = if (OmmeshI18n.isRu) i18nRu else i18nEn
        return primary[key] ?: i18nEn[key] ?: i18nRu[key] ?: key
    }

    private fun McrsInfo.toRustJson(): String {
        val featArr = JSONArray()
        for (f in features) {
            featArr.put(JSONObject().put("id", f.id).put("version", f.version))
        }
        return JSONObject()
            .put("version", version)
            .put("board", board)
            .put("role", role)
            .put("counter", counter)
            .put("caps", caps)
            .put("productVersion", productVersion)
            .put("features", featArr)
            .toString()
    }

    fun isDangerous(command: String): Boolean = domainCliIsDangerous(command)

    fun prepareCommand(draft: String): String = domainCliPrepareCommand(draft)

    fun maskSensitive(command: String): String = domainCliMaskSensitive(command)

    fun commandsFor(
        target: CliTarget,
        isRs: Boolean = false,
        mcrs: McrsInfo? = null
    ): List<CliCommand> {
        val raw = domainCliCommandsForJson(target.toRust(), mcrs?.toRustJson(), isRs)
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<CliCommand>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val valuesArr = o.optJSONArray("values")
            val values = if (valuesArr != null && valuesArr.length() > 0) {
                List(valuesArr.length()) { j -> valuesArr.optString(j) }
            } else null
            val argKey = o.optString("arg").takeIf { it.isNotEmpty() && !o.isNull("arg") }
            val aboutKey = o.optString("about")
            out.add(
                CliCommand(
                    text = o.optString("text"),
                    about = tr(aboutKey) ?: aboutKey,
                    group = CliGroup.fromRust(o.optString("group")),
                    arg = tr(argKey),
                    values = values
                )
            )
        }
        return out
    }

    fun suggest(
        draft: String,
        target: CliTarget = CliTarget.NODE,
        limit: Int = 12,
        isRs: Boolean = false,
        mcrs: McrsInfo? = null
    ): CliSuggestions {
        val raw = domainCliSuggestJson(
            draft = draft,
            target = target.toRust(),
            limit = limit.coerceAtLeast(1).toUInt(),
            mcrsJson = mcrs?.toRustJson(),
            isRs = isRs
        )
        val root = runCatching { JSONObject(raw) }.getOrNull()
            ?: return CliSuggestions(emptyList(), null, 0)
        val chipsArr = root.optJSONArray("chips")
        val chips = ArrayList<CliSuggestion>(chipsArr?.length() ?: 0)
        if (chipsArr != null) {
            for (i in 0 until chipsArr.length()) {
                val o = chipsArr.optJSONObject(i) ?: continue
                val aboutKey = o.optString("about").takeIf { it.isNotEmpty() && !o.isNull("about") }
                val hintKey = o.optString("hint").takeIf { it.isNotEmpty() && !o.isNull("hint") }
                chips.add(
                    CliSuggestion(
                        label = o.optString("label"),
                        fill = o.optString("fill"),
                        about = tr(aboutKey),
                        hint = tr(hintKey)
                    )
                )
            }
        }
        val hintKey = root.optString("hint").takeIf { it.isNotEmpty() && !root.isNull("hint") }
        return CliSuggestions(
            chips = chips,
            hint = tr(hintKey),
            total = root.optInt("total", chips.size)
        )
    }

    fun consoleAssist(
        draft: String,
        suggestions: CliSuggestions,
        focused: Boolean,
        dismissed: Boolean,
        dismissedHint: String?,
        limit: Int = PICK_ROWS
    ): ConsoleAssistState {
        val typed = draft.trim().isNotEmpty()
        val matched = if (typed) suggestions.chips.take(limit) else emptyList()
        val shown = if (focused && !dismissed) matched else emptyList()
        val activeHint = suggestions.hint
        val showList = shown.isNotEmpty()
        val showHintBar = typed && matched.isEmpty() && activeHint != null && activeHint != dismissedHint
        return ConsoleAssistState(
            shown = shown,
            activeHint = activeHint,
            showList = showList,
            showHintBar = showHintBar
        )
    }
}

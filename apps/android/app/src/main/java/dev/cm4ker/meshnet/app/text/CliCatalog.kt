package dev.cm4ker.meshnet.app.text

import androidx.compose.runtime.Immutable
import dev.cm4ker.meshnet.core.domainCliPrepareCommand

/**
 * 1-to-1 Kotlin port of `apps/web/src/lib/cli.ts` with Russian strings from
 * `apps/web/src/i18n/ru/cli.json` and `apps/web/src/i18n/ru/node.json`.
 */

enum class CliGroup(val titleRu: String) {
    NODE("Узел"),
    UPDATES("Обновления"),
    ADVERT("Реклама и соседи"),
    WHERE("Имя, время и место"),
    RADIO("Радио"),
    REPEAT("Повтор и эфир"),
    ACCESS("Доступ"),
    POWER("Питание и плата"),
    NET("Мост, Wi-Fi и MQTT"),
    SENSORS("Датчики")
}

enum class CliTarget { NODE, RADIO }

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

    private val ONOFF = listOf("on", "off")

    private val DANGEROUS_RE = Regex(
        """^(reboot|clkreboot|erase|start ota|fw (update|install|rollback|wifi|ble)\b|poweroff|shutdown|set radio |set pin |password |set prv\.key|set guest\.password|setperm |set wifi\.(ssid|pwd) |set fw\.(root|owner) |set room )""",
        RegexOption.IGNORE_CASE
    )

    private val CLEARABLE_SET = Regex(
        """^(?:room\s+)?set\s+(?:guest\.password|owner\.info)$""",
        RegexOption.IGNORE_CASE
    )

    fun isDangerous(command: String): Boolean = DANGEROUS_RE.containsMatchIn(command)

    fun prepareCommand(draft: String): String = try {
        domainCliPrepareCommand(draft)
    } catch (_: UnsatisfiedLinkError) {
        val trimmed = draft.trim()
        if (trimmed.isEmpty()) "" else if (CLEARABLE_SET.matches(trimmed)) "$trimmed " else trimmed
    } catch (_: NoClassDefFoundError) {
        val trimmed = draft.trim()
        if (trimmed.isEmpty()) "" else if (CLEARABLE_SET.matches(trimmed)) "$trimmed " else trimmed
    }

    private data class Setting(
        val key: String,
        val group: CliGroup,
        val read: String? = null,
        val write: String? = null,
        val arg: String? = null,
        val values: List<String>? = null
    )

    private fun commandsOf(plain: List<CliCommand>, settings: List<Setting>): List<CliCommand> {
        val out = ArrayList<CliCommand>(plain.size + settings.size * 2)
        out.addAll(plain)
        for (s in settings) {
            if (s.read != null) {
                out.add(CliCommand("get ${s.key}", s.read, s.group))
            }
        }
        for (s in settings) {
            if (s.write != null) {
                out.add(CliCommand("set ${s.key} ", s.write, s.group, arg = s.arg, values = s.values))
            }
        }
        return out
    }

    private val NODE_SETTINGS = listOf(
        // Radio
        Setting("radio", CliGroup.RADIO, "Частота, полоса, SF и CR.", "Новые настройки радио; применятся после перезагрузки.", "freq,bw,sf,cr — например 869.525,250,11,5; применится после перезагрузки"),
        Setting("freq", CliGroup.RADIO, "Частота приёма-передачи."),
        Setting("tx", CliGroup.RADIO, "Мощность передатчика.", "Новая мощность, дБм.", "дБм"),
        Setting("dutycycle", CliGroup.RADIO, "Сколько эфирного времени узлу можно занимать.", "Новый предел занятости эфира, %.", "1–100, % эфирного времени, которое можно занять"),
        Setting("af", CliGroup.RADIO, "Коэффициент эфирного времени.", "Новый коэффициент эфирного времени.", "коэффициент эфирного времени, например 1.0"),
        Setting("radio.rxgain", CliGroup.RADIO, "Усилитель приёмника: включён или нет.", "Включает или выключает усилитель приёмника.", values = ONOFF),
        Setting("int.thresh", CliGroup.RADIO, "Порог помех на приёме.", "Новый порог помех; 0 — выключено.", "порог помех; 0 — выключено"),
        Setting("agc.reset.interval", CliGroup.RADIO, "Как часто сбрасывается АРУ.", "Секунды между сбросами АРУ; 0 — выключено.", "секунды, кратно 4; 0 — выключено"),
        Setting("cad", CliGroup.RADIO, "Проверка эфира перед передачей.", "Включает проверку эфира перед передачей.", values = ONOFF),
        Setting("extra.sf", CliGroup.RADIO, "Дополнительные SF, которые узел слушает.", "До трёх дополнительных SF для приёма.", "до 3 дополнительных SF для приёма, например 9 10"),
        Setting("radio.fem.rxgain", CliGroup.RADIO, "Внешний усилитель приёма на плате с ним.", "Включает внешний усилитель приёма.", values = ONOFF),
        Setting("radio.fem.txgain", CliGroup.RADIO, "Внешний усилитель передачи.", "Включает внешний усилитель передачи.", values = ONOFF),
        Setting("path.hash.mode", CliGroup.RADIO, "Сколько байт в хопе пути.", "Размер хеша пути: 0 — 1 байт, 1 — 2, 2 — 3.", "размер хеша минус один: 0 — это 1 байт", listOf("0", "1", "2")),
        // Repeat
        Setting("repeat", CliGroup.REPEAT, "Повторяет ли узел чужие пакеты.", "Включает или выключает повтор.", values = ONOFF),
        Setting("flood.max", CliGroup.REPEAT, "Предел хопов для флуда.", "Хопы, 0–64.", "хопы, 0–64"),
        Setting("flood.max.advert", CliGroup.REPEAT, "Предел хопов для объявлений.", "Хопы для объявлений.", "хопы, 0–64"),
        Setting("flood.max.unscoped", CliGroup.REPEAT, "Предел хопов для пакетов без региона.", "Хопы для пакетов без региона.", "хопы, 0–64"),
        Setting("loop.detect", CliGroup.REPEAT, "Как узел ищет петли.", "Насколько строго узел ищет петли.", values = listOf("off", "minimal", "moderate", "strict")),
        Setting("txdelay", CliGroup.REPEAT, "Пауза перед повтором.", "Пауза 0–2.", "0–2"),
        Setting("direct.txdelay", CliGroup.REPEAT, "Пауза перед прямой передачей.", "Пауза 0–2.", "0–2"),
        Setting("rxdelay", CliGroup.REPEAT, "Пауза между приёмом и ответом.", "Пауза 0–20.", "0–20"),
        Setting("multi.acks", CliGroup.REPEAT, "Шлёт ли узел подтверждения пачкой.", "0 или 1.", values = listOf("0", "1")),
        // Where
        Setting("advert.interval", CliGroup.WHERE, "Как часто узел объявляет о себе.", "Минуты между объявлениями; 0 — не объявлять.", "минуты, до 240; 0 — выключено"),
        Setting("flood.advert.interval", CliGroup.WHERE, "Как часто объявление идёт по всей сети.", "Часы между объявлениями по сети; 0 — выключено.", "часы, 3–168; 0 — выключено"),
        Setting("name", CliGroup.WHERE, "Имя, которое узел объявляет в сети.", "Новое имя узла.", "имя"),
        Setting("lat", CliGroup.WHERE, "Широта, которую объявляет узел.", "Новая широта узла.", "градусы"),
        Setting("lon", CliGroup.WHERE, "Долгота, которую объявляет узел.", "Новая долгота узла.", "градусы"),
        Setting("owner.info", CliGroup.WHERE, "Строка о владельце в профиле узла.", "Новый текст о владельце: | начинает строку.", "текст; | начинает новую строку"),
        Setting("public.key", CliGroup.WHERE, "Открытый ключ узла."),
        Setting("role", CliGroup.WHERE, "Роль узла: ретранслятор, комната или датчик."),
        // Access
        Setting("prv.key", CliGroup.ACCESS, write = "Личный ключ узла; применятся после перезагрузки.", arg = "закрытый ключ, hex; применится после перезагрузки"),
        Setting("guest.password", CliGroup.ACCESS, "Пароль гостя.", "Новый пароль гостя; без значения — убрать пароль.", "до 15 байт; пусто — убрать пароль"),
        Setting("allow.read.only", CliGroup.ACCESS, "Может ли гость только читать.", "Гость только читает или может менять.", values = ONOFF),
        // Power
        Setting("adc.multiplier", CliGroup.POWER, "Множитель АЦП: по нему узел считает напряжение батареи.", "Новый множитель АЦП; 0 — собственный множитель платы.", "например 1.0; 0 — собственный множитель платы"),
        Setting("bootloader.ver", CliGroup.POWER, "Версия загрузчика платы."),
        Setting("pwrmgt.support", CliGroup.POWER, "Что плата умеет по питанию."),
        Setting("pwrmgt.source", CliGroup.POWER, "От чего плата питается."),
        Setting("pwrmgt.bootreason", CliGroup.POWER, "Почему плата включалась."),
        Setting("pwrmgt.bootmv", CliGroup.POWER, "Напряжение питания при включении."),
        Setting("fan", CliGroup.POWER, "Что делает вентилятор платы.", "Вентилятор: auto, on, off или timeout.", values = listOf("auto", "on", "off", "timeout ")),
        // Net
        Setting("bridge.type", CliGroup.NET, "Что узел мостит."),
        Setting("bridge.enabled", CliGroup.NET, "Включён ли мост.", "Включает или выключает мост.", values = ONOFF),
        Setting("bridge.delay", CliGroup.NET, "Задержка моста, мс.", "Задержка 0–10000 мс.", "0–10000 мс"),
        Setting("bridge.source", CliGroup.NET, "Откуда мост берёт пакеты.", "rx или tx.", values = listOf("rx", "tx")),
        Setting("bridge.baud", CliGroup.NET, "Скорость моста.", "Скорость от 9600.", "от 9600"),
        Setting("bridge.channel", CliGroup.NET, "Канал моста.", "Канал 1–14.", "1–14"),
        Setting("bridge.secret", CliGroup.NET, "Секрет моста.", "Новый секрет моста.", "секрет"),
        Setting("web", CliGroup.NET, "Включён ли веб-пульт.", "Включает или выключает веб-пульт.", values = ONOFF),
        Setting("web.stats", CliGroup.NET, write = "Показывать ли статистику на веб-пульте.", values = ONOFF),
        Setting("web.status", CliGroup.NET, "Состояние веб-пульта."),
        Setting("web.stats.status", CliGroup.NET, "Состояние статистики."),
        Setting("wifi.ssid", CliGroup.NET, "Имя Wi-Fi сети узла.", "Новое имя сети.", "имя сети"),
        Setting("wifi.pwd", CliGroup.NET, write = "Новый пароль сети.", arg = "пароль"),
        Setting("wifi.powersaving", CliGroup.NET, "Экономия Wi-Fi.", "none, min или max.", values = listOf("none", "min", "max")),
        Setting("wifi.status", CliGroup.NET, "Состояние Wi-Fi."),
        Setting("mqtt.status", CliGroup.NET, "Состояние Wi-Fi, NTP и брокеров MQTT.", "Включает или выключает периодическую отправку статуса в MQTT (не выключает брокеры).", values = ONOFF),
        Setting("mqtt.statuscfg", CliGroup.NET, "Шлёт ли узел периодический статус в MQTT."),
        Setting("mqtt.client_version", CliGroup.NET, "Версия клиента MQTT."),
        Setting("mqtt.iata", CliGroup.NET, "Код аэропорта для MQTT.", "Код региона в топиках; UNSET — отключить публикацию.", "код аэропорта, например OMS"),
        Setting("mqtt.owner", CliGroup.NET, "Ключ владельца в MQTT.", "Новый ключ владельца.", "открытый ключ владельца, 64 hex"),
        Setting("mqtt.email", CliGroup.NET, "Адрес для MQTT.", "Новый адрес.", "e-mail"),
        Setting("mqtt.packets", CliGroup.NET, "Шлёт ли узел пакеты в MQTT.", "Включает или выключает пакеты.", values = ONOFF),
        Setting("mqtt.raw", CliGroup.NET, "Шлёт ли узел сырые пакеты в MQTT.", "Включает или выключает сырые пакеты.", values = ONOFF),
        Setting("mqtt.tx", CliGroup.NET, "Шлёт ли узел свои передачи в MQTT.", "Включает или выключает публикацию своих передач в MQTT.", values = ONOFF),
        Setting("mqtt.meshcoretel", CliGroup.NET, "MQTT MeshCoreTel.", "Включает или выключает MQTT MeshCoreTel.", values = ONOFF)
    )

    private val NODE_PLAIN = listOf(
        CliCommand("ver", "Версия прошивки и протокола узла.", CliGroup.NODE),
        CliCommand("board", "Плата, на которой собран узел.", CliGroup.NODE),
        CliCommand("memory", "Свободная память узла.", CliGroup.NODE),
        CliCommand("clock", "Время и дата на узле.", CliGroup.NODE),
        CliCommand("clock sync", "Ставит время узла по часам телефона.", CliGroup.NODE),
        CliCommand("time ", "Время и дата по секундам Unix; часы идут только вперёд.", CliGroup.NODE, arg = "секунды Unix; часы идут только вперёд"),
        CliCommand("power", "Батарея, USB и зарядка, как их видит плата.", CliGroup.NODE),
        CliCommand("powersaving", "Режим экономии: включён или нет.", CliGroup.NODE),
        CliCommand("powersaving ", "Включает или выключает экономию.", CliGroup.NODE, values = ONOFF),
        CliCommand("reboot", "Перезагрузка узла.", CliGroup.NODE),
        CliCommand("clkreboot", "Перезагрузка и сброс часов на 15 мая 2024.", CliGroup.NODE),
        CliCommand("poweroff", "Выключение узла.", CliGroup.NODE),
        CliCommand("shutdown", "Выключение узла.", CliGroup.NODE),
        CliCommand("start ota", "Узел уходит в режим обновления по воздуху.", CliGroup.NODE),
        CliCommand("log start", "Начинает писать лог на узле.", CliGroup.NODE),
        CliCommand("log stop", "Останавливает запись лога.", CliGroup.NODE),
        CliCommand("log erase", "Стирает лог узла.", CliGroup.NODE),
        CliCommand("clear stats", "Обнуляет счётчики пакетов узла.", CliGroup.NODE),
        CliCommand("advert", "Объявление о себе по всей сети.", CliGroup.ADVERT),
        CliCommand("advert.zerohop", "Объявление о себе без ретрансляции, только рядом.", CliGroup.ADVERT),
        CliCommand("discover.neighbors", "Просит соседей отозваться.", CliGroup.ADVERT),
        CliCommand("neighbors", "Кого узел слышал за час: префикс, секунды назад, SNR.", CliGroup.ADVERT),
        CliCommand("neighbor.remove ", "Забывает соседа по префиксу его ключа.", CliGroup.ADVERT, arg = "открытый ключ, hex"),
        CliCommand("gps", "Состояние GPS-приёмника.", CliGroup.WHERE),
        CliCommand("gps ", "Включает приёмник, берёт время, ставит координаты из него.", CliGroup.WHERE, values = listOf("on", "off", "sync", "setloc", "advert", "diag")),
        CliCommand("gps advert ", "Что узел объявляет о своём положении.", CliGroup.WHERE, values = listOf("none", "share", "prefs")),
        CliCommand("region", "Дерево регионов, как его знает узел.", CliGroup.WHERE),
        CliCommand("region ", "Регионы: загрузка, сохранение, домашний, списки.", CliGroup.WHERE, values = listOf("load", "save", "home", "default", "get ", "put ", "remove ", "allowf ", "denyf ", "list ", "def ")),
        CliCommand("region home ", "Домашний регион узла.", CliGroup.WHERE, arg = "регион"),
        CliCommand("region default ", "Регион по умолчанию.", CliGroup.WHERE, arg = "регион или <null>"),
        CliCommand("region get ", "Правила региона.", CliGroup.WHERE, arg = "регион"),
        CliCommand("region put ", "Заводит регион с родительским.", CliGroup.WHERE, arg = "регион, затем родительский"),
        CliCommand("region remove ", "Убирает регион.", CliGroup.WHERE, arg = "регион"),
        CliCommand("region allowf ", "Регион, который узел пускает.", CliGroup.WHERE, arg = "регион"),
        CliCommand("region denyf ", "Регион, который узел не пускает.", CliGroup.WHERE, arg = "регион"),
        CliCommand("region list ", "Список разрешённых или запрещённых регионов.", CliGroup.WHERE, values = listOf("allowed", "denied")),
        CliCommand("region def ", "Дерево регионов целиком.", CliGroup.WHERE, arg = "дерево регионов"),
        CliCommand("time.force ", "Время по секундам Unix, даже назад.", CliGroup.WHERE, arg = "секунды Unix"),
        CliCommand("tempradio ", "Временные настройки радио на N минут, потом прежние.", CliGroup.POWER, arg = "freq,bw,sf,cr,минуты — например 869.525,250,11,5,10"),
        CliCommand("password ", "Новый пароль администратора.", CliGroup.ACCESS, arg = "новый пароль администратора"),
        CliCommand("setperm ", "Права для ключа: ключ и права 0–3.", CliGroup.ACCESS, arg = "открытый ключ hex, затем права 0–3"),
        CliCommand("eth.status", "Состояние Ethernet, если он есть у платы.", CliGroup.NET),
        CliCommand("send mqtt.status", "Отправляет состояние MQTT.", CliGroup.NET),
        CliCommand("sensor list", "Датчики, которые знает узел.", CliGroup.SENSORS),
        CliCommand("sensor get ", "Показание датчика по ключу.", CliGroup.SENSORS, arg = "ключ"),
        CliCommand("sensor set ", "Записывает значение в датчик.", CliGroup.SENSORS, arg = "ключ значение")
    )

    private val RADIO_SETTINGS = listOf(
        Setting("radio", CliGroup.RADIO, "Частота, полоса, SF и CR.", "Новые настройки радио; применятся после перезагрузки.", "freq,bw,sf,cr — например 869.525,250,11,5; применится после перезагрузки"),
        Setting("freq", CliGroup.RADIO, "Частота приёма-передачи."),
        Setting("tx", CliGroup.RADIO, "Мощность передатчика.", "Новая мощность, дБм.", "дБм"),
        Setting("dutycycle", CliGroup.RADIO, "Сколько эфирного времени узлу можно занимать.", "Новый предел занятости эфира, %.", "1–100, % эфирного времени, которое можно занять"),
        Setting("af", CliGroup.RADIO, "Коэффициент эфирного времени.", "Новый коэффициент эфирного времени.", "коэффициент эфирного времени, например 1.0"),
        Setting("radio.rxgain", CliGroup.RADIO, "Усилитель приёмника: включён или нет.", "Включает или выключает усилитель приёмника.", values = ONOFF),
        Setting("int.thresh", CliGroup.RADIO, "Порог помех на приёме.", "Новый порог помех; 0 — выключено.", "порог помех; 0 — выключено"),
        Setting("cad", CliGroup.RADIO, "Проверка эфира перед передачей.", "Включает проверку эфира перед передачей.", values = ONOFF),
        Setting("radio.fem.rxgain", CliGroup.RADIO, "Внешний усилитель приёма на плате с ним.", "Включает внешний усилитель приёма.", values = ONOFF),
        Setting("agc.reset.interval", CliGroup.RADIO, "Как часто сбрасывается АРУ.", "Секунды между сбросами АРУ; 0 — выключено.", "секунды, кратно 4; 0 — выключено"),
        Setting("path.hash.mode", CliGroup.RADIO, "Сколько байт в хопе пути.", "Размер хеша пути: 0 — 1 байт, 1 — 2, 2 — 3.", "размер хеша минус один: 0 — это 1 байт", listOf("0", "1", "2")),
        Setting("txdelay", CliGroup.REPEAT, "Пауза перед повтором.", "Пауза 0–2.", "0–2"),
        Setting("direct.txdelay", CliGroup.REPEAT, "Пауза перед прямой передачей.", "Пауза 0–2.", "0–2"),
        Setting("rxdelay", CliGroup.REPEAT, "Пауза между приёмом и ответом.", "Пауза 0–20.", "0–20"),
        Setting("multi.acks", CliGroup.REPEAT, "Шлёт ли узел подтверждения пачкой.", "0 или 1.", values = listOf("0", "1")),
        Setting("name", CliGroup.WHERE, "Имя, которое узел объявляет в сети.", "Новое имя узла.", "имя"),
        Setting("pin", CliGroup.ACCESS, write = "PIN для Bluetooth; 6 цифр или 0 — по умолчанию.", arg = "6 цифр или 0 — по умолчанию"),
        Setting("tz.offset", CliGroup.WHERE, "Смещение часового пояса от UTC.", "Новое смещение, часы от −12 до 14.", "часы от UTC, от −12 до 14"),
        Setting("wifi.ssid", CliGroup.NET, "Имя Wi-Fi сети узла.", "Новое имя сети.", "имя сети"),
        Setting("wifi.pwd", CliGroup.NET, write = "Новый пароль сети.", arg = "пароль"),
        Setting("wifi.enabled", CliGroup.NET, write = "Включает Wi-Fi на радио или выключает.", values = listOf("0", "1")),
        Setting("wifi.status", CliGroup.NET, "Состояние Wi-Fi."),
        Setting("wifi.ip", CliGroup.NET, "Адрес радио в Wi-Fi сети.")
    )

    private val RADIO_PLAIN = listOf(
        CliCommand("ver", "Версия прошивки и протокола узла.", CliGroup.NODE),
        CliCommand("board", "Плата, на которой собран узел.", CliGroup.NODE),
        CliCommand("fw", "Текущая прошивка, сборка и доступные обновления.", CliGroup.UPDATES),
        CliCommand("set wifi.clear", "Забывает Wi-Fi сеть, сохранённую на радио.", CliGroup.NET),
        CliCommand("reboot", "Перезагрузка узла.", CliGroup.NODE),
        CliCommand("poweroff", "Выключение узла.", CliGroup.NODE),
        CliCommand("shutdown", "Выключение узла.", CliGroup.NODE)
    )

    private val MCRS_SHARED_SETTINGS = listOf(
        Setting("fw.auto", CliGroup.UPDATES, "Обновляется ли узел сам.", "Автообновление: off, download или install.", values = listOf("off", "download", "install")),
        Setting("fw.channel", CliGroup.UPDATES, "Канал выпусков, за которым следит узел.", "Канал выпусков: stable или dev.", values = listOf("stable", "dev")),
        Setting("fw.source", CliGroup.UPDATES, "Репитер, с которого брать обновления по LoRa.", "Имя репитера, начало ключа или auto.", "auto, имя репитера или начало ключа (8+ hex)", listOf("auto")),
        Setting("fw.server", CliGroup.UPDATES, "Сервер выпусков для обновлений по Wi-Fi.", "Новый адрес сервера выпусков (хост или хост:порт).", "хост или хост:порт"),
        Setting("fw.root", CliGroup.UPDATES, "Закреплённые корневые ключи подписи прошивки.", "Отпечатки корневых ключей (64 hex) или off.", "отпечаток(и) 64 hex или off"),
        Setting("fw.owner", CliGroup.UPDATES, "Закреплённые ключи владельца в дополнение к корневому.", "Отпечатки ключей владельца (64 hex) или off.", "отпечаток(и) 64 hex или off"),
        Setting("time.status", CliGroup.NODE, "Состояние часов и последний источник сетевого времени."),
        Setting("time.sync", CliGroup.NODE, "Режим синхронизации времени по сети.", "Синхронизация времени: off, listen или auto.", values = listOf("off", "listen", "auto")),
        Setting("screen", CliGroup.POWER, "Режим работы экрана.", "Режим экрана: auto, manual или off.", values = listOf("auto", "manual", "off")),
        Setting("led", CliGroup.POWER, "Включён ли светодиод.", "Включает или выключает светодиод.", values = ONOFF)
    )

    private val MCRS_SHARED_PLAIN = listOf(
        CliCommand("mcrs", "Версия протокола MCRS и возможности платы.", CliGroup.NODE),
        CliCommand("fw", "Состояние обновлений прошивки, канал и доступный выпуск.", CliGroup.UPDATES),
        CliCommand("fw check", "Проверяет новый выпуск без установки.", CliGroup.UPDATES),
        CliCommand("fw update", "Скачивает и устанавливает последний выпуск.", CliGroup.UPDATES),
        CliCommand("fw install", "Устанавливает скачанный выпуск и перезагружает.", CliGroup.UPDATES),
        CliCommand("fw rollback", "Возвращает прошлую прошивку из соседнего слота и перезагружает.", CliGroup.UPDATES),
        CliCommand("time sync", "Запрашивает подписанное время у шлюза.", CliGroup.NODE),
        CliCommand("sensor scan", "Адреса на шине I2C, найденные при запуске.", CliGroup.SENSORS)
    )

    private val MCRS_NODE_SETTINGS = MCRS_SHARED_SETTINGS + listOf(
        Setting("fw.serve", CliGroup.UPDATES, "Кеширует ли репитер обновления и раздаёт ли соседям.", "Включает или выключает раздачу обновлений соседям.", values = ONOFF),
        Setting("time.serve", CliGroup.NODE, "Раздаёт ли этот репитер подписанное время в сеть.", "Включает или выключает шлюз сетевого времени.", values = ONOFF),
        Setting("time.server", CliGroup.NODE, "Адрес сервера времени для шлюза.", "Новый адрес сервера времени.", "хост или URL"),
        Setting("time.beacon", CliGroup.NODE, "Сколько раз в сутки слать маяк времени.", "Маяков в сутки; 0 — выключено.", "маяков в сутки; 0 — выключено"),
        Setting("time.key", CliGroup.NODE, "Открытый ключ, которым подписывается сетевое время.", "Открытый ключ сервера времени (64 hex).", "открытый ключ, 64 hex"),
        Setting("dyncr", CliGroup.RADIO, "Адаптивный coding rate по числу хопов.", "Включает или выключает динамический coding rate.", values = ONOFF),
        Setting("seen.size", CliGroup.REPEAT, "Размер таблицы дедупликации пакетов.", "Размер таблицы дедупликации (160–512 или default).", "160–512 или default (160)", listOf("default")),
        Setting("flood.ttl", CliGroup.REPEAT, "Срок жизни транзитных flood-пакетов в очереди передачи.", "Секунды до сброса устаревшего flood-пакета (5–60); 0 или off — выключено.", "0 (off) или 5–60 секунд", listOf("off")),
        Setting("room", CliGroup.NODE, "Включён ли встроенный Room Server.", "Включает или выключает режим комнаты.", values = ONOFF),
        Setting("buzzer", CliGroup.POWER, "Включён ли зуммер.", "Включает или выключает зуммер.", values = ONOFF),
        Setting("wifi.enabled", CliGroup.NET, "Включён ли Wi-Fi на узле.", "Включает или выключает Wi-Fi на узле.", values = ONOFF),
        Setting("mqtt.ommesh", CliGroup.NET, "Шлёт ли узел статистику в MQTT nw.ommesh.ru.", "Включает или выключает MQTT nw.ommesh.ru.", values = ONOFF)
    )

    private val MCRS_NODE_PLAIN = MCRS_SHARED_PLAIN + listOf(
        CliCommand("fw ble", "Открывает окно Bluetooth на 15 минут для обновления прошивки.", CliGroup.UPDATES),
        CliCommand("fw wifi", "Поднимает страницу по Wi-Fi для обновления прошивки.", CliGroup.UPDATES),
        CliCommand("powersaving stats", "Статистика режимов сна и энергосбережения.", CliGroup.POWER),
        CliCommand("sensor add ", "Добавляет I2C-датчик по текстовому описанию.", CliGroup.SENSORS, arg = "строка описания датчика"),
        CliCommand("sensor del ", "Удаляет I2C-датчик по имени.", CliGroup.SENSORS, arg = "имя датчика"),
        CliCommand("gps interval", "Пауза в часах между сеансами периодического GPS.", CliGroup.WHERE),
        CliCommand("gps interval ", "Задаёт паузу между сеансами периодического GPS (1–48 ч).", CliGroup.WHERE, arg = "1–48 целых часов (по умолчанию 1)")
    )

    private val MCRS_RADIO_SETTINGS = MCRS_SHARED_SETTINGS + listOf(
        Setting("rtpath", CliGroup.REPEAT, "Передавать ли обратный маршрут вместе с ручным путём.", "Включает или выключает отправку обратного маршрута.", values = ONOFF),
        Setting("flood.guard", CliGroup.REPEAT, "Защита компаньона от флуд-штормов и перезаписи короткого пути.", "Включает или выключает защиту от флуд-штормов (flood.guard).", values = ONOFF),
        Setting("ui.show_clock", CliGroup.POWER, "Показывать ли часы на экране.", "0 или 1.", values = listOf("0", "1")),
        Setting("advert.interval", CliGroup.WHERE, "Как часто объявление идёт соседям.", "Минуты между объявлениями; 0 — выключено.", "минуты, 0 или 60–240"),
        Setting("flood.advert.interval", CliGroup.WHERE, "Как часто объявление идёт по всей сети.", "Часы между объявлениями по сети; 0 — выключено.", "часы, 0 или 3–168"),
        Setting("adc.multiplier", CliGroup.POWER, "Множитель АЦП для напряжения батареи.", "Новый множитель; 0 — собственный платы.", "например 1.0; 0 — собственный множитель платы")
    )

    private val MCRS_RADIO_PLAIN = MCRS_SHARED_PLAIN + listOf(
        CliCommand("log", "Последние строки журнала запуска радио.", CliGroup.NODE),
        CliCommand("gps", "Состояние GPS-приёмника.", CliGroup.WHERE),
        CliCommand("gps ", "Включает приёмник, берёт время, ставит координаты из него.", CliGroup.WHERE, values = listOf("on", "off", "sync", "setloc", "advert", "diag")),
        CliCommand("gps advert ", "Что узел объявляет о своём положении.", CliGroup.WHERE, values = listOf("none", "share", "prefs"))
    )

    val NODE_COMMANDS: List<CliCommand> = commandsOf(NODE_PLAIN, NODE_SETTINGS)
    val RADIO_COMMANDS: List<CliCommand> = commandsOf(RADIO_PLAIN, RADIO_SETTINGS)
    val MCRS_NODE_COMMANDS: List<CliCommand> = commandsOf(MCRS_NODE_PLAIN, MCRS_NODE_SETTINGS)
    val MCRS_RADIO_COMMANDS: List<CliCommand> = commandsOf(MCRS_RADIO_PLAIN, MCRS_RADIO_SETTINGS)

    private val FIRST_NODE = listOf("ver", "clock", "neighbors", "get radio", "get dutycycle", "advert")
    private val FIRST_RADIO = listOf("ver", "get radio", "get tx", "get name", "board")

    fun commandsFor(target: CliTarget, isRs: Boolean = false): List<CliCommand> {
        val base = if (target == CliTarget.RADIO) RADIO_COMMANDS else NODE_COMMANDS
        if (!isRs) return base
        val extra = if (target == CliTarget.RADIO) MCRS_RADIO_COMMANDS else MCRS_NODE_COMMANDS
        val existing = base.mapTo(HashSet()) { it.text }
        return base + extra.filter { it.text !in existing }
    }

    fun suggest(
        draft: String,
        target: CliTarget = CliTarget.NODE,
        limit: Int = 12,
        isRs: Boolean = false
    ): CliSuggestions {
        val list = commandsFor(target, isRs)
        val typed = draft.trimStart().replace(Regex("\\s+"), " ").lowercase()
        if (typed.trim().isEmpty()) {
            val baseStarters = if (target == CliTarget.RADIO) FIRST_RADIO else FIRST_NODE
            val starters = if (isRs) baseStarters + "fw" else baseStarters
            val chips = starters.map { text ->
                val found = list.find { it.text.trim() == text }
                CliSuggestion(label = text, fill = text, about = found?.about)
            }
            return CliSuggestions(chips = chips, hint = null, total = chips.size)
        }

        val full = if (list.any { it.values != null && it.text == "$typed " }) "$typed " else typed
        val at = list
            .filter { it.text.endsWith(" ") && full.startsWith(it.text) && (it.arg != null || it.values != null) }
            .maxByOrNull { it.text.length }
        if (at != null) {
            val rest = full.substring(at.text.length)
            val deeper = list.filter { it !== at && it.text.startsWith(full) && it.text.length > full.length }
            if (deeper.isEmpty() || rest.isNotEmpty() || at.values != null) {
                val chips = ArrayList<CliSuggestion>()
                val seen = HashSet<String>()
                for (v in at.values.orEmpty()) {
                    if (v.startsWith(rest) && v != rest) {
                        val fill = at.text + v
                        chips.add(CliSuggestion(label = v.trim(), fill = fill))
                        seen.add(fill.trim())
                    }
                }
                for (d in deeper) {
                    val sub = d.text.substring(at.text.length)
                    if (seen.add(d.text.trim()) && sub.trim() != rest.trim()) {
                        chips.add(CliSuggestion(label = sub.trim(), fill = d.text, about = d.about, hint = d.arg))
                    }
                }
                return CliSuggestions(chips = chips, hint = at.arg, total = chips.size)
            }
        }

        val word = typed.trim()
        val starts = list.filter { it.text.startsWith(typed) && it.text.trim() != word }
        val inside = if (word.length >= 2) {
            list.filter { !it.text.startsWith(typed) && it.text.contains(word) }
        } else emptyList()

        val seen = HashSet<String>()
        val chips = ArrayList<CliSuggestion>(limit)
        var total = 0
        for (c in starts + inside) {
            val label = c.text.trim()
            if (!seen.add(label)) continue
            total += 1
            if (chips.size < limit) {
                chips.add(CliSuggestion(label = label, fill = c.text, about = c.about, hint = c.arg))
            }
        }
        return CliSuggestions(chips = chips, hint = chips.firstOrNull()?.hint, total = total)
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

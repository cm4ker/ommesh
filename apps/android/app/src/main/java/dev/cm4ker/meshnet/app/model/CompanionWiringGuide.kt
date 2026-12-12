package dev.cm4ker.meshnet.app.model

/**
 * Physical pad map from ommesh-fw D320 docs/alerts/README.md. IDs are the wire
 * MCRS IDs, not the firmware's internal BOARD_* enum. No pin guessing.
 */
internal enum class CompanionWiringGuide(
    val mcrsBoardId: Int,
    val boardName: String,
    val revision: String?,
    val ground: String?,
    val piezoA: String?,
    val piezoB: String?,
    val externalLed: String?,
    val onboardLed: String,
    val guideAnchor: String
) {
    HELTEC_V4(1, "Heltec WiFi LoRa 32 V4", "V4.2 / V4.3", "J3-1", "J3-15 · GPIO4", "J3-17 · GPIO6", "J2-13 · GPIO47", "GPIO35", "7-heltec-wifi-lora-32-v4"),
    HELTEC_V3(2, "Heltec WiFi LoRa 32 V3", "V3.1 / V3.2", "J3-1", "J3-15 · GPIO4", "J3-17 · GPIO6", "J3-18 · GPIO7", "GPIO35", "6-heltec-wifi-lora-32-v3"),
    XIAO_C6(3, "Seeed XIAO ESP32-C6 + Core2021-HF", null, "GND", "D6 · GPIO16", "D7 · GPIO17", "D4 · GPIO22", "GPIO15", "9-seeed-xiao-esp32-c6--core2021-hf"),
    T_ECHO(4, "LilyGO T-Echo", null, "CN1-10", "CN1-9 · P0.06", "CN1-7 · P1.07", "CN1-6 · P1.06", "P0.15", "4-lilygo-t-echo"),
    PROMICRO(5, "ProMicro / FakeTec", "nice!nano V2 / SuperMini nRF52840", "GND · Pin 3/4", "Pin 12 · P1.06 (106)", "Pin 8 · P0.24 (024)", "Pad 107 · P1.07", "P0.15", "3-promicro--faketec-nrf52840"),
    HELTEC_PAPER(6, "Heltec Wireless Paper", "V1.0–V1.2", null, null, null, null, "GPIO18", "10-heltec-wireless-paper"),
    HELTEC_T114(7, "Heltec T114", "V2.0 / V2.1", "P2-2", "P2-10 · D31", "P2-11 · D29", "P2-12 · D30", "P1.03", "2-heltec-mesh-node-t114"),
    T3S3(8, "LilyGO LoRa32 T3-S3", "V1.0–V1.3", "JP1-4", "JP2-12 · IO15", "JP2-13 · IO16", "JP2-7 · IO47", "GPIO37", "8-lilygo-lora32-t3-s3"),
    HELTEC_T096(9, "Heltec T096", "V0.2", "P3-1", "P3-3 · D31", "P3-4 · D29", "P3-7 · D45", "P0.28", "1-heltec-mesh-node-t096"),
    MESH_POCKET(10, "Heltec MeshPocket", null, "P1-7", "P1-5 · P0.07", "P1-6 · P0.06", null, "P0.13", "5-heltec-meshpocket");

    val guideUrl: String get() = "$ALL_BOARDS_GUIDE_URL#$guideAnchor"

    fun availableModes(alerts: CompanionAlerts): List<Int> = buildList {
        if (ground != null && piezoA != null && alerts.outputs and 2 != 0) add(1)
        if (piezoA != null && piezoB != null && alerts.outputs and 4 != 0) add(2)
    }

    fun hasOnboardLed(alerts: CompanionAlerts): Boolean = 1 in alerts.ledOptions
    fun hasExternalLed(alerts: CompanionAlerts): Boolean =
        ground != null && externalLed != null && 2 in alerts.ledOptions

    fun usesApprovedArtwork(alerts: CompanionAlerts): Boolean =
        this == HELTEC_T096 && hasExternalLed(alerts) && availableModes(alerts) == listOf(1, 2)

    companion object {
        const val ALL_BOARDS_GUIDE_URL = "https://github.com/cm4ker/ommesh-fw/blob/main/docs/alerts/README.md"

        fun forLiveRadio(alerts: CompanionAlerts, info: McrsInfo?): CompanionWiringGuide? {
            if (info == null || info.role != 2 || info.version < 1 ||
                !info.hasFeature(McepFeatures.ALERTS, 1) || alerts.link == 0L ||
                alerts.discovery != "supported" || alerts.phase == "unverified" || alerts.profile == null
            ) return null
            val guide = entries.firstOrNull { it.mcrsBoardId == info.board } ?: return null
            return guide.takeIf {
                it.availableModes(alerts).isNotEmpty() ||
                    it.hasOnboardLed(alerts) || it.hasExternalLed(alerts)
            }
        }
    }
}

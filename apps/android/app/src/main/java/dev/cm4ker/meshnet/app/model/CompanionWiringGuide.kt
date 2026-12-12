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
    val onboardLed: String
) {
    HELTEC_V4(1, "Heltec WiFi LoRa 32 V4", "V4.2 / V4.3", "J3-1", "J3-15 · GPIO4", "J3-17 · GPIO6", "J2-13 · GPIO47", "GPIO35"),
    HELTEC_V3(2, "Heltec WiFi LoRa 32 V3", "V3.1 / V3.2", "J3-1", "J3-15 · GPIO4", "J3-17 · GPIO6", "J3-18 · GPIO7", "GPIO35"),
    XIAO_C6(3, "Seeed XIAO ESP32-C6 + Core2021-HF", null, "GND", "D6 · GPIO16", "D7 · GPIO17", "D4 · GPIO22", "GPIO15"),
    T_ECHO(4, "LilyGO T-Echo", null, "CN1-10", "CN1-9 · P0.06", "CN1-7 · P1.07", "CN1-6 · P1.06", "P0.15"),
    PROMICRO(5, "ProMicro / FakeTec", "nice!nano V2 / SuperMini nRF52840", "GND · Pin 3/4", "Pin 12 · P1.06 (106)", "Pin 8 · P0.24 (024)", "Pad 107 · P1.07", "P0.15"),
    HELTEC_PAPER(6, "Heltec Wireless Paper", "V1.0–V1.2", null, null, null, null, "GPIO18"),
    HELTEC_T114(7, "Heltec T114", "V2.0 / V2.1", "P2-2", "P2-10 · D31", "P2-11 · D29", "P2-12 · D30", "P1.03"),
    T3S3(8, "LilyGO LoRa32 T3-S3", "V1.0–V1.3", "JP1-4", "JP2-12 · IO15", "JP2-13 · IO16", "JP2-7 · IO47", "GPIO37"),
    HELTEC_T096(9, "Heltec T096", "V0.2", "P3-1", "P3-3 · D31", "P3-4 · D29", "P3-7 · D45", "P0.28"),
    MESH_POCKET(10, "Heltec MeshPocket", null, "P1-7", "P1-5 · P0.07", "P1-6 · P0.06", null, "P0.13");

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
        private const val PROFILE = 1L shl 18
        private const val EXTERNAL_LED = 1L shl 19
        private const val PUBLIC_REPEAT = 1L shl 24

        fun forLiveRadio(alerts: CompanionAlerts, info: McrsInfo?): CompanionWiringGuide? {
            if (info == null || info.role != 2 || info.version < 1 ||
                info.caps and PROFILE == 0L || alerts.link == 0L ||
                alerts.discovery != "supported" || alerts.phase == "unverified" || alerts.profile == null ||
                alerts.schema !in 1..2
            ) return null
            val guide = entries.firstOrNull { it.mcrsBoardId == info.board } ?: return null
            // Only T096 had a previously approved mapping. Older private builds of
            // other boards may use different GPIOs (notably T114); require the
            // public companion generation before showing their accessory pads.
            val verified = when (guide) {
                HELTEC_T096 -> alerts.supportsTiny(info) && 2 in alerts.ledOptions
                HELTEC_PAPER -> alerts.outputs == 1
                else -> info.caps and PUBLIC_REPEAT != 0L &&
                    (alerts.schema == 1 || info.caps and EXTERNAL_LED != 0L)
            }
            return guide.takeIf {
                verified && (it.availableModes(alerts).isNotEmpty() ||
                    it.hasOnboardLed(alerts) || it.hasExternalLed(alerts))
            }
        }
    }
}

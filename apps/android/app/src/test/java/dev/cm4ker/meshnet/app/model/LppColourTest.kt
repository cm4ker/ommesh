package dev.cm4ker.meshnet.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LppColourTest {
    private fun reading(fields: String): LppReadingRecord {
        val json = """{"telemetry":{"PEER":{"readings":[{"channel":3,$fields}]}}}"""
        return SessionSnapshot.fromMetaJson(json).telemetry.getValue("peer").readings.single()
    }

    @Test fun rgbFromTheCompanionProtocolIsNotAnAxisTriple() {
        val colour = reading(""""type":"colour","r":255,"g":128,"b":0""")
        assertEquals(3, colour.channel)
        assertEquals("#FF8000", colour.colourHex)
        assertEquals("#000000", reading(""""type":"colour","r":0,"g":0,"b":0""").colourHex)
        assertNull(colour.x)
    }

    @Test fun missingOrInvalidComponentsAreNotBlack() {
        assertNull(reading(""""type":"colour","r":0,"g":0""").colourHex)
        assertNull(reading(""""type":"colour","r":256,"g":0,"b":0""").colourHex)
        assertNull(reading(""""type":"colour","r":null,"g":0,"b":0""").colourHex)
        assertNull(reading(""""type":"colour","r":1.5,"g":0,"b":0""").colourHex)
    }

    @Test fun vectorReadingsStillUseTheirOwnAxes() {
        val vector = reading(""""type":"gyrometer","x":1.5,"y":-2.0,"z":0.0""")
        assertEquals(1.5, vector.x!!, 0.0)
        assertEquals(-2.0, vector.y!!, 0.0)
        assertEquals(0.0, vector.z!!, 0.0)
        assertNull(vector.colourHex)
    }
}

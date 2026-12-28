package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.attachments.AttachErrorCode
import dev.cm4ker.meshnet.app.attachments.AttachException
import dev.cm4ker.meshnet.app.attachments.AttachKind
import dev.cm4ker.meshnet.app.attachments.AttachmentsEngine
import dev.cm4ker.meshnet.app.attachments.AttachmentsSettings
import java.io.ByteArrayInputStream
import dev.cm4ker.meshnet.app.location.LatLon
import dev.cm4ker.meshnet.app.location.PhoneFix
import dev.cm4ker.meshnet.app.location.PlaceFormat
import dev.cm4ker.meshnet.app.location.PlaceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class PlaceAndAttachmentsTest {
    @Test
    fun placeTextMatchesWebFormat() {
        assertEquals("geo:55.75580,37.61730", PlaceFormat.placeText(55.7558, 37.6173, rough = false, accuracy = null))
        assertEquals("geo:55.75580,37.61730;u=12", PlaceFormat.placeText(55.7558, 37.6173, rough = false, accuracy = 11.6f))
        assertEquals("geo:55.76,37.62;u=1000", PlaceFormat.placeText(55.7558, 37.6173, rough = true, accuracy = 5f))
    }

    @Test
    fun placeMessageParsesGeoAndCaption() {
        val exact = PlaceFormat.placeMessage("geo:55.75580,37.61730;u=12 Встречаемся тут")
        assertNotNull(exact)
        assertFalse(exact!!.place.rough)
        assertEquals(55.7558, exact.place.lat, 1e-5)
        assertEquals(37.6173, exact.place.lon, 1e-5)
        assertEquals("Встречаемся тут", exact.caption)

        val rough = PlaceFormat.placeMessage("geo:55.76,37.62;u=1000")
        assertNotNull(rough)
        assertTrue(rough!!.place.rough)
        assertEquals("", rough.caption)
    }

    @Test
    fun pointFromTextParsesCoordsAndMapLinks() {
        val plain = PlaceFormat.pointFromText("55.7558, 37.6173")
        assertNotNull(plain)
        assertEquals(55.7558, plain!!.lat, 1e-4)
        assertEquals(37.6173, plain.lon, 1e-4)

        val comma = PlaceFormat.pointFromText("55,7558 37,6173")
        assertNotNull(comma)
        assertEquals(55.7558, comma!!.lat, 1e-4)
        assertEquals(37.6173, comma.lon, 1e-4)

        val yandex = PlaceFormat.pointFromText("https://yandex.ru/maps/?ll=37.6173,55.7558&z=15")
        assertNotNull(yandex)
        assertEquals(55.7558, yandex!!.lat, 1e-4)
        assertEquals(37.6173, yandex.lon, 1e-4)

        val osm = PlaceFormat.pointFromText("https://www.openstreetmap.org/#map=16/55.7558/37.6173")
        assertNotNull(osm)
        assertEquals(55.7558, osm!!.lat, 1e-4)
        assertEquals(37.6173, osm.lon, 1e-4)

        assertNull(PlaceFormat.pointFromText("not a coordinate"))
    }

    @Test
    fun firstSourcePrioritizesFreshPhoneThenRadioGps() {
        val now = 1_000_000L
        val freshFix = PhoneFix(55.0, 73.0, 15f, now - 10_000L)
        assertEquals(
            PlaceSource.PHONE,
            PlaceFormat.firstSource(freshFix, canLocate = true, radio = LatLon(55.0, 73.0), radioGps = true, nowMs = now)
        )
        assertEquals(
            PlaceSource.RADIO,
            PlaceFormat.firstSource(null, canLocate = true, radio = LatLon(55.0, 73.0), radioGps = true, nowMs = now)
        )
        assertEquals(
            PlaceSource.PHONE,
            PlaceFormat.firstSource(null, canLocate = true, radio = LatLon(55.0, 73.0), radioGps = false, nowMs = now)
        )
        assertNull(
            PlaceFormat.firstSource(null, canLocate = false, radio = null, radioGps = false, nowMs = now)
        )
    }

    @Test
    fun s3PresignPutAndPathStyle() {
        val s = AttachmentsSettings(
            enabled = true,
            endpoint = "https://s3.example.ru",
            bucket = "mesh",
            region = "ru-1",
            accessKey = "AKIA123",
            secretKey = "SECRET456",
            publicBase = "https://i.example.ru"
        )
        assertTrue(AttachmentsEngine.attachmentsReady(s))
        assertFalse(AttachmentsEngine.autoPathStyle(s))
        assertTrue(AttachmentsEngine.autoPathStyle(s.copy(endpoint = "http://192.168.1.10:9000")))

        val key = AttachmentsEngine.keyFor(AttachKind.PHOTO, "IMG_001.HEIC", "image/jpeg")
        assertTrue(key.startsWith("p/") && key.endsWith(".jpg"))
        assertEquals("https://i.example.ru/$key", AttachmentsEngine.linkFor(key, s))

        val url = AttachmentsEngine.presignPut(s, "p/abcdef01.jpg", Date(1_700_000_000_000L))
        assertTrue(url.startsWith("https://mesh.s3.example.ru/p/abcdef01.jpg?"))
        assertTrue(url.contains("X-Amz-Algorithm=AWS4-HMAC-SHA256"))
        assertTrue(url.contains("X-Amz-SignedHeaders=host"))
        assertTrue(url.contains("X-Amz-Signature="))

        // Uppercase host and explicit default HTTPS port match JS URL normalization and SigV4 host header.
        val upperAndDefaultPort = s.copy(endpoint = "https://S3.Example.RU:443")
        assertFalse(AttachmentsEngine.autoPathStyle(upperAndDefaultPort))
        assertEquals(url, AttachmentsEngine.presignPut(upperAndDefaultPort, "p/abcdef01.jpg", Date(1_700_000_000_000L)))
    }

    @Test
    fun decodePhotoBoundsSucceedsWhenInJustDecodeBoundsReturnsNullBitmap() {
        var closed = false
        val stream = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
            override fun close() {
                closed = true
                super.close()
            }
        }
        val (w, h) = AttachmentsEngine.decodePhotoBounds(
            openStream = { stream },
            decode = { _, opts ->
                assertTrue(opts.inJustDecodeBounds)
                opts.outWidth = 4032
                opts.outHeight = 3024
            }
        )
        assertEquals(4032, w)
        assertEquals(3024, h)
        assertTrue("stream must be closed after bounds decode", closed)

        val missingErr = runCatching {
            AttachmentsEngine.decodePhotoBounds(openStream = { null })
        }.exceptionOrNull() as? AttachException
        assertEquals(AttachErrorCode.PHOTO, missingErr?.code)

        val invalidErr = runCatching {
            AttachmentsEngine.decodePhotoBounds(
                openStream = { ByteArrayInputStream(ByteArray(0)) },
                decode = { _, opts ->
                    opts.outWidth = 0
                    opts.outHeight = 0
                }
            )
        }.exceptionOrNull() as? AttachException
        assertEquals(AttachErrorCode.PHOTO, invalidErr?.code)
    }

    @Test
    fun clipboardKindNameAndSchemeClassification() {
        assertEquals(AttachKind.PHOTO, AttachmentsEngine.kindOf("image/png"))
        assertEquals(AttachKind.PHOTO, AttachmentsEngine.kindOf("IMAGE/WEBP"))
        assertEquals(AttachKind.PHOTO, AttachmentsEngine.kindOf("", "Screenshot_2026.png"))
        assertEquals(AttachKind.PHOTO, AttachmentsEngine.kindOf("application/octet-stream", "photo.JPG"))
        assertEquals(AttachKind.FILE, AttachmentsEngine.kindOf("application/pdf", "doc.pdf"))
        assertEquals(AttachKind.FILE, AttachmentsEngine.kindOf("", "archive.zip"))

        assertEquals("shot.png", AttachmentsEngine.nameOfPaste("shot.png", "image/png"))
        assertEquals("clipboard.png", AttachmentsEngine.nameOfPaste("", "image/png"))
        assertEquals("clipboard.jpg", AttachmentsEngine.nameOfPaste("  ", "image/jpeg"))
        assertEquals("clipboard.bin", AttachmentsEngine.nameOfPaste("", ""))

        assertTrue(AttachmentsEngine.isAttachableUriScheme("content"))
        assertTrue(AttachmentsEngine.isAttachableUriScheme("file"))
        assertFalse(AttachmentsEngine.isAttachableUriScheme("https"))
        assertFalse(AttachmentsEngine.isAttachableUriScheme("http"))
        assertFalse(AttachmentsEngine.isAttachableUriScheme(null))

        assertTrue(AttachmentsEngine.isAttachableClipMime("image/png"))
        assertTrue(AttachmentsEngine.isAttachableClipMime("application/pdf"))
        assertTrue(AttachmentsEngine.isAttachableClipMime("text/plain", "photo.jpg"))
        assertFalse(AttachmentsEngine.isAttachableClipMime("text/plain", "note.txt"))
        assertFalse(AttachmentsEngine.isAttachableClipMime("text/html"))
        assertFalse(AttachmentsEngine.isAttachableClipMime("vnd.android.cursor.item/contact"))
    }

    @Test
    fun parseDataImageDecodesRawAndHtmlBase64Images() {
        val raw = AttachmentsEngine.parseDataImage("data:image/png;base64,iVBORw0K")
        assertNotNull(raw)
        assertEquals("image/png", raw!!.first)
        assertEquals("clipboard.png", raw.second)
        assertEquals(
            listOf(0x89.toByte(), 0x50.toByte(), 0x4E.toByte(), 0x47.toByte(), 0x0D.toByte(), 0x0A.toByte()),
            raw.third.toList()
        )

        val html = AttachmentsEngine.parseDataImage("""<img alt="pic" src="data:image/jpeg;base64,/9j/4A=="/>""")
        assertNotNull(html)
        assertEquals("image/jpeg", html!!.first)
        assertEquals("clipboard.jpg", html.second)
        assertEquals(listOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()), html.third.toList())

        assertNull(AttachmentsEngine.parseDataImage("hello world"))
        assertNull(AttachmentsEngine.parseDataImage("data:image/png;base64,%%%invalid%%%"))
    }
}

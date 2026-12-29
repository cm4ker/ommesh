package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.ui.screens.PendingExportStore
import dev.cm4ker.meshnet.app.ui.screens.PendingSafExport
import dev.cm4ker.meshnet.app.ui.screens.SafExportKind
import dev.cm4ker.meshnet.app.ui.screens.decodePendingSafExport
import dev.cm4ker.meshnet.app.ui.screens.encodePendingSafExport
import dev.cm4ker.meshnet.app.ui.screens.writeBackupDocument
import dev.cm4ker.meshnet.app.ui.screens.writeStagedDocument
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupDocumentWriterTest {
    @Test fun writesUtf8FlushesAndClosesBeforeReportingSuccess() {
        var flushed = false
        var closed = false
        val stream = object : ByteArrayOutputStream() {
            override fun flush() { flushed = true }
            override fun close() { closed = true }
        }
        val payload = """{"name":"Копия"}"""
        assertTrue(writeBackupDocument(payload) { stream })
        assertTrue(flushed)
        assertTrue(closed)
        assertEquals(payload, stream.toString("UTF-8"))
    }

    @Test fun blankPayloadDoesNotOpenOrCountAsWritten() {
        var opened = false
        assertFalse(writeBackupDocument("   ") { opened = true; ByteArrayOutputStream() })
        assertFalse(opened)
    }

    @Test fun noStreamDoesNotCountAsWritten() {
        assertFalse(writeBackupDocument("{}") { null })
    }

    @Test fun errorWhileFinalizingDocumentDoesNotCountAsWritten() {
        val stream = object : ByteArrayOutputStream() {
            override fun close() { throw IOException("document could not be finalized") }
        }
        assertFalse(writeBackupDocument("{}") { stream })
    }

    @Test fun providerWriteFailureDoesNotCountAsWritten() {
        val stream = object : OutputStream() {
            override fun write(b: Int) { throw IOException("local disk full") }
        }
        assertFalse(writeBackupDocument("{}") { stream })
    }

    @Test fun diskStagingStreamsLargeUtf8PayloadAcrossRecreationAndCleansUp() {
        val cacheDir = Files.createTempDirectory("ommesh-export-test").toFile()
        try {
            val payload = buildString {
                append("""{"format":"ommesh-history","messages":[""")
                repeat(1_200) { idx ->
                    if (idx > 0) append(',')
                    append("""{"id":"m$idx","text":"Привет из эфира #$idx"}""")
                }
                append("]}\n")
            }
            val token = PendingExportStore.stageToDisk(cacheDir, payload)
            assertNotNull(token)

            val staged = PendingExportStore.stagedFile(cacheDir, token)
            assertNotNull(staged)
            assertTrue(staged!!.length() > 32 * 1024)

            val out = ByteArrayOutputStream()
            assertTrue(writeStagedDocument(staged) { out })
            assertEquals(payload, out.toString("UTF-8"))

            PendingExportStore.discardDisk(cacheDir, token)
            assertNull(PendingExportStore.stagedFile(cacheDir, token))
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test fun diskStagingRejectsBlankEmptyAndTraversalTokens() {
        val cacheDir = Files.createTempDirectory("ommesh-export-guard").toFile()
        try {
            assertNull(PendingExportStore.stageToDisk(cacheDir, ""))
            assertNull(PendingExportStore.stageToDisk(cacheDir, "   "))
            assertNull(PendingExportStore.stagedFile(cacheDir, "../escape"))
            assertNull(PendingExportStore.stagedFile(cacheDir, "not-a-uuid"))

            val emptyFile = File(cacheDir, "empty.json").apply { writeBytes(ByteArray(0)) }
            assertFalse(writeStagedDocument(emptyFile) { ByteArrayOutputStream() })
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test fun diskStagingPrunesStaleFilesAndKeepsFreshOnes() {
        val cacheDir = Files.createTempDirectory("ommesh-export-prune").toFile()
        try {
            val now = 2_000_000_000_000L
            val oldToken = PendingExportStore.stageToDisk(cacheDir, """{"old":true}""", now - 7_200_000L)!!
            val oldFile = PendingExportStore.stagedFile(cacheDir, oldToken)!!
            oldFile.setLastModified(now - 7_200_000L)

            val freshToken = PendingExportStore.stageToDisk(cacheDir, """{"fresh":true}""", now)!!
            assertNull(PendingExportStore.stagedFile(cacheDir, oldToken))
            assertNotNull(PendingExportStore.stagedFile(cacheDir, freshToken))
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test fun memoryStagingTakesOnceAndRejectsBlank() {
        assertNull(PendingExportStore.stageInMemory(""))
        val token = PendingExportStore.stageInMemory("""{"format":"ommesh-key"}""")
        assertNotNull(token)
        assertEquals("""{"format":"ommesh-key"}""", PendingExportStore.takeFromMemory(token))
        assertNull(PendingExportStore.takeFromMemory(token))

        val toDiscard = PendingExportStore.stageInMemory("""{"format":"ommesh-backup"}""")
        PendingExportStore.discardInMemory(toDiscard)
        assertNull(PendingExportStore.takeFromMemory(toDiscard))
    }

    @Test fun pendingSafExportRoundTripsThroughSavedInstanceString() {
        val history = PendingSafExport(SafExportKind.HISTORY, "00112233-4455-6677-8899-aabbccddeeff")
        assertEquals(history, decodePendingSafExport(encodePendingSafExport(history)))

        val backup = PendingSafExport(
            kind = SafExportKind.BACKUP,
            token = "fedcba98-7654-3210-0123-456789abcdef",
            radioKey = "aabbccddeeff0011",
            hasValidatedKey = true
        )
        assertEquals(backup, decodePendingSafExport(encodePendingSafExport(backup)))

        assertNull(decodePendingSafExport(null))
        assertNull(decodePendingSafExport(""))
        assertNull(decodePendingSafExport("UNKNOWN\ntoken\n0\n"))
        assertNull(decodePendingSafExport("HISTORY\n\n0\n"))
    }
}

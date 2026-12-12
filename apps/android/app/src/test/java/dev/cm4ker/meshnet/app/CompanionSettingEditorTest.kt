package dev.cm4ker.meshnet.app

import dev.cm4ker.meshnet.app.model.AlertFormDraft
import dev.cm4ker.meshnet.app.model.AlertProfile
import dev.cm4ker.meshnet.app.model.CompanionSettingsAction
import dev.cm4ker.meshnet.app.model.CompanionSettingEditor
import dev.cm4ker.meshnet.app.model.ReminderFormDraft
import org.junit.Assert.*
import org.junit.Test

class CompanionSettingEditorTest {
    @Test fun combinedApplyOnlyIncludesSelectedSettingsAndRejectsBadMinutes() {
        val profile = AlertProfile(2, 2, 0, 65535, 65535)
        assertNull(CompanionSettingsAction.encode(null, null))
        assertNull(CompanionSettingsAction.encode(profile, 1441))
        assertArrayEquals(byteArrayOf(1) + profile.bytes(), CompanionSettingsAction.encode(profile, null))
        assertArrayEquals(byteArrayOf(2, 0, 0), CompanionSettingsAction.encode(null, 0))
        assertArrayEquals(byteArrayOf(3) + profile.bytes() + byteArrayOf(29, 0),
            CompanionSettingsAction.encode(profile, 29))
    }

    @Test fun writeReadbackUpdatesBaselineWithoutDiscardingMoreRecentEdits() {
        val known = AlertFormDraft.from(AlertProfile(2, 2, 1, 65535, 65535))
        val requested = known.copy(pattern = 0)
        val editedAgain = requested.copy(quiet = true, start = "22:3")
        val state = CompanionSettingEditor(link = 13, baseline = known, draft = editedAgain)
            .withReport(13, requested)
        assertEquals(requested, state.baseline)
        assertEquals(editedAgain, state.draft)
        assertNull(state.draft.asProfile())
        assertArrayEquals(byteArrayOf(2, 2, 0, -1, -1, -1, -1), requested.asProfile()!!.bytes())
    }

    @Test fun cleanDraftFollowsReadbackButFailedOrRepeatedReadKeepsAnEdit() {
        val initial = ReminderFormDraft.from(15)
        val readback = ReminderFormDraft.from(45)
        val original = CompanionSettingEditor(91, initial)
        assertEquals(readback, original.withReport(91, readback).draft)
        val edit = original.copy(draft = ReminderFormDraft.from(30))
        assertSame(edit, edit.withReport(91, initial))
        val actual = edit.withReport(91, readback)
        assertEquals(readback, actual.baseline)
        assertEquals(30, actual.draft.asMinutes())
    }

    @Test fun changingLinksDoesNotKeepTheOldRadioDraft() {
        val old = CompanionSettingEditor(6L, ReminderFormDraft.from(15), ReminderFormDraft.from(33))
        val reported = ReminderFormDraft.from(0)
        assertEquals(CompanionSettingEditor(7L, reported), old.withReport(7L, reported))
    }
}

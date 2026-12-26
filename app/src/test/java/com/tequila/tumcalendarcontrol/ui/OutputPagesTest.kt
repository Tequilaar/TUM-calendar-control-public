/*
 * Aufgabe: Bedienung und Bildbasis der Ausgabeseiten (Schreibbestätigung, Bereinigung mit Glasdialog, Offline-Beispiel)
 *   sowie des Neulese-Dialogs festhalten.
 * Ein-/Ausgabe: Synthetischer Datenstand und Regeln -> Compose-Interaktionen, Zustandsprüfungen und PNG-Dateien.
 * Nebenwirkungen: Nur lokale Testbilder; keine Kalender, Konten oder Netzwerke.
 * Nicht zuständig: echte Ausgabe, Zielabgleich oder Calendar Provider.
 */
package com.tequila.tumcalendarcontrol.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.github.takahirom.roborazzi.captureRoboImage
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.i18n.AppLanguage
import com.tequila.tumcalendarcontrol.sync.RESTORE_DEFAULT
import com.tequila.tumcalendarcontrol.sync.ReminderInventory
import com.tequila.tumcalendarcontrol.sync.SyncChangeType
import com.tequila.tumcalendarcontrol.sync.planReminders
import com.tequila.tumcalendarcontrol.sync.DesiredCalendarEvent
import com.tequila.tumcalendarcontrol.sync.GroupAttendanceRule
import com.tequila.tumcalendarcontrol.sync.ManagedEventIdentity
import com.tequila.tumcalendarcontrol.sync.SourceCourseGroupKey
import com.tequila.tumcalendarcontrol.sync.StoredEventMapping
import com.tequila.tumcalendarcontrol.sync.AppOwnedCalendarContract
import com.tequila.tumcalendarcontrol.sync.CleanupInventory
import com.tequila.tumcalendarcontrol.sync.OutputTarget
import com.tequila.tumcalendarcontrol.sync.OwnedCalendarRef
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfiguration
import com.tequila.tumcalendarcontrol.sync.RuleLedger
import com.tequila.tumcalendarcontrol.sync.SourceCalendarOccurrence
import com.tequila.tumcalendarcontrol.sync.SyncRunSummary
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h892dp-420dpi")
class OutputPagesTest {
    @get:Rule val composeRule = createComposeRule()

    private val start = Instant.parse("2026-10-05T08:00:00Z")
    private val items = (0L until 4L).map { day ->
        SourceCalendarOccurrence("uid-${day % 2}", "inst-$day", if (day % 2 == 0L) "Synthetik Messtechnik" else "Synthetik Regelung",
            start.plusSeconds(day * 86_400), start.plusSeconds(day * 86_400 + 5_400), false, "Raum")
    }

    /** Fester Zeitpunkt des Ergebnisses, damit Bilder nicht vom Tag abhängen. */
    private val lastSummary = SyncRunSummary(Instant.parse("2026-10-20T10:00:00Z"), 3, 1, 0, 2, failureSummary = "Synthetik: Google-Kalender nicht erreichbar")

    private fun state(dark: Boolean = false) = CalendarControlState(
        initialSourceSnapshots = SavedSourceSnapshots(latest = SavedSourceSnapshot(start, items.size, emptyMap(), items)),
        initialRuleLedger = RuleLedger(lastSummary = lastSummary),
        initialSyncDestinations = SyncDestinations(localCalendarEnabled = true),
    ).also {
        it.themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        it.lightPaletteStyle = LightPaletteStyle.WARM_WHITE
    }

    /** Beide Ziele, nichts autorisiert: Verbindungsschaltflächen sichtbar, Hauptaktion meldet fehlende Rechte. */
    private fun writeState(dark: Boolean = false) = state(dark).also {
        it.openSourceCourseSelector()
        it.selectAllSourceOccurrences()
        it.setSyncDestinationEnabled(SyncDestination.GOOGLE_CALENDAR, true)
        it.prepareCalendarWrite()
    }

    private fun render(state: CalendarControlState, language: AppLanguage = AppLanguage.CHINESE) {
        val selected = mutableStateOf(language)
        composeRule.setContent {
            CompositionLocalProvider(LocalAppLanguage provides LanguageSelection(selected.value) { selected.value = it }) { CalendarControlSurface(state) }
        }
        composeRule.waitForIdle()
    }

    private fun capture(name: String) = composeRule.onRoot().captureRoboImage("src/test/screenshots/$name.png")

    private fun scrollToEnd(tag: String) {
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        composeRule.waitForIdle()
    }

    @Test fun `写入确认 两本日历分别显示并保留上次结果`() {
        val state = writeState()
        render(state)
        assertEquals(AppScreen.MANAGED_SYNC_PREVIEW, state.screen)
        composeRule.onNodeWithTag("write-count").assertIsDisplayed()
        composeRule.onNodeWithTag("write-breakdown").assertTextContains("2 门来源课程 · 4 个课次 · 0 个手动事项", substring = true)
        composeRule.onNodeWithTag("write-target-records").assertTextContains("8 条记录", substring = true)
        composeRule.onNodeWithTag("write-confirm").assertTextContains("确认建历并写入", substring = true)
        capture("write_redesign_412x892")
        scrollToEnd("write-content")
        composeRule.onNodeWithTag("write-connect-google").assertIsDisplayed()
        composeRule.onNodeWithTag("write-last-result").assertIsDisplayed()
        capture("write_redesign_end_412x892")
        // Ohne Rechte schreibt die Hauptaktion nichts, sondern meldet den fehlenden Schritt.
        composeRule.onNodeWithTag("write-confirm").performClick()
        assertFalse(state.managedSyncInProgress)
    }

    @Test fun previewRequiresAnInventoryAndShowsReminderRiskPerTarget() {
        val state = state().also {
            it.updatePrivateSyncConfiguration(PrivateSyncConfiguration(googleCalendarId = "g", localCalendarId = "l"))
            it.openSourceCourseSelector()
            it.selectAllSourceOccurrences()
            it.setSyncDestinationEnabled(SyncDestination.GOOGLE_CALENDAR, true)
            it.chooseCalendarReminder(RESTORE_DEFAULT)
            it.prepareCalendarWrite()
        }
        render(state)
        composeRule.onNodeWithTag("write-confirm").assertTextContains("只核对日程和提醒", substring = true)
        val google = OutputTarget.GOOGLE_CALENDAR
        composeRule.runOnIdle {
            val estimate = checkNotNull(state.managedSyncPreview)
            val rows = estimate.targetChanges.mapValues { (target, entries) ->
                entries.mapIndexed { index, change ->
                    val before = if (index == 0) ReminderInventory.single(10) else ReminderInventory(useDefault = true)
                    change.copy(type = if (index == 0) SyncChangeType.UPDATE else SyncChangeType.KEEP,
                        reminders = if (target == google) planReminders(google, RESTORE_DEFAULT, before) else null)
                }
            }
            state.managedSyncPreview = estimate.copy(targetChanges = rows, observedTargets = rows.keys)
        }
        composeRule.onNodeWithTag("write-reminders-GOOGLE_CALENDAR").assertTextContains("提醒变化 1", substring = true)
        composeRule.onNodeWithTag("write-reminder-risk-GOOGLE_CALENDAR").assertTextContains("替换 1 条", substring = true)
        composeRule.onNodeWithTag("write-reminders-LOCAL_CALENDAR").assertTextContains("提醒变化 0", substring = true)
        composeRule.onNodeWithTag("write-confirm").assertTextContains("确认提醒变化并写入", substring = true)
    }

    @Test fun `写入确认 德语与深色`() {
        render(writeState(dark = true), AppLanguage.GERMAN)
        capture("write_de_dark_412x892")
    }

    @Test fun `没有待写内容时只显示说明`() {
        val state = state()
        state.open(AppScreen.MANAGED_SYNC_PREVIEW)
        render(state)
        composeRule.onNodeWithTag("write-last-result").assertIsDisplayed()
        capture("write_empty_412x892")
    }

    @Test fun conflictingGroupHistoryShowsAffectedTimeWithoutWriteButton() {
        val item = items.first()
        val key = ManagedEventIdentity(item.sourceUid, item.instanceKey)
        val event = DesiredCalendarEvent(key, item.title, item.startsAt, item.endsAt, AttendanceState.STOP_ATTENDING)
        val records = listOf(
            StoredEventMapping(OutputTarget.LOCAL_CALENDAR, key, "local", "l", "owned-a", event),
            StoredEventMapping(OutputTarget.GOOGLE_CALENDAR, key, "google", "g", "owned-b",
                event.copy(attendanceState = AttendanceState.MUST_ATTEND)),
        )
        val state = CalendarControlState(
            initialSourceSnapshots = SavedSourceSnapshots(SavedSourceSnapshot(start, 1, emptyMap(), listOf(item))),
            initialRuleLedger = RuleLedger(mappings = records,
                groupRules = listOf(GroupAttendanceRule(SourceCourseGroupKey.fromTitle(item.title)))),
        )
        state.selectAllSourceOccurrences()
        state.prepareCalendarWrite()
        render(state)
        composeRule.onNodeWithTag("write-history-conflict").assertIsDisplayed()
            .assertTextContains("2026-10-05 10:00 +02:00", substring = true)
        composeRule.onNodeWithTag("write-confirm").assertDoesNotExist()
        assertFalse(state.managedSyncRequested)
    }

    @Test fun noSelectionDisablesNormalAndReadyOnlyActions() {
        val state = writeState()
        state.clearSourceCourseSelection()
        state.refreshLocalCalendarPermission(true)
        state.prepareCalendarWrite()
        render(state)
        composeRule.onNodeWithTag("write-confirm").assertIsNotEnabled()
        composeRule.onNodeWithTag("write-ready-only").assertIsNotEnabled()
        composeRule.onNodeWithTag("write-scope-note").assertTextContains("没有可写入", substring = true)
        assertFalse(state.managedSyncRequested)
    }

    private fun finishInventory(state: CalendarControlState) {
        val target = OutputTarget.LOCAL_CALENDAR
        val ref = OwnedCalendarRef(target, "synthetic-local", AppOwnedCalendarContract.OWNERSHIP_MARKER)
        composeRule.runOnIdle {
            assertFalse(state.managedRollbackRequested)
            val proof = CleanupInventory(ref, mapOf("a".repeat(64) to "one", "b".repeat(64) to "two"), emptyMap())
            state.finishCleanupInspection(state.outputWorkflow.cleanupToken, mapOf(target to proof))
        }
        composeRule.waitForIdle()
    }

    /** Zweite Bestätigung als Glasdialog; Abbrechen löscht nichts und schließt den Dialog. */
    @Test fun `清理 需二次确认且取消不执行`() {
        val state = state()
        state.updatePrivateSyncConfiguration(PrivateSyncConfiguration(localCalendarId = "synthetic-local"))
        state.refreshLocalCalendarPermission(true)
        state.openOutputCleanup()
        render(state)
        composeRule.onNodeWithTag("cleanup-target-LOCAL_CALENDAR").performClick()
        composeRule.onNodeWithTag("cleanup-mode-ALL").performClick()
        capture("cleanup_redesign_412x892")
        composeRule.onNodeWithTag("cleanup-continue").assertIsEnabled().performClick()
        finishInventory(state)
        composeRule.onNodeWithTag("confirm-title").assertIsDisplayed()
        capture("cleanup_confirm_412x892")
        composeRule.onNodeWithTag("confirm-cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTagCount("confirm-dialog"))
        assertFalse(state.managedSyncInProgress)
    }

    @Test fun `清理确认框 深色`() {
        val state = state(dark = true)
        state.updatePrivateSyncConfiguration(PrivateSyncConfiguration(localCalendarId = "synthetic-local"))
        state.refreshLocalCalendarPermission(true)
        state.openOutputCleanup()
        render(state)
        composeRule.onNodeWithTag("cleanup-target-LOCAL_CALENDAR").performClick()
        composeRule.onNodeWithTag("cleanup-mode-ALL").performClick()
        composeRule.onNodeWithTag("cleanup-continue").performClick()
        finishInventory(state)
        composeRule.onNodeWithTag("confirm-title").assertIsDisplayed()
        capture("cleanup_confirm_dark_412x892")
    }

    @Test fun `离线示例只显示合成数据`() {
        val state = state()
        state.open(AppScreen.SYNC_PREVIEW)
        render(state)
        composeRule.onNodeWithTag("offline-summary").assertIsDisplayed()
        capture("offline_preview_redesign_412x892")
    }

    @Test fun `重新读取使用玻璃确认框 取消后不读取`() {
        val state = state()
        state.updatePrivateSyncConfiguration(PrivateSyncConfiguration(tumSubscriptionUrl = "https://synthetic.example.test/calendar"))
        state.openSourceRange()
        render(state)
        scrollToEnd("source-range-content")
        composeRule.onNodeWithTag("source-reload").performClick()
        composeRule.onNodeWithTag("confirm-title").assertIsDisplayed()
        capture("source_reload_confirm_412x892")
        composeRule.onNodeWithTag("confirm-cancel").performClick()
        assertFalse(state.sourceReloadConfirmationPending)
        assertFalse(state.sourceReadRequested)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size
}

/*
 * Aufgabe: Vorschau und bestätigte Ausgabe bis zur Rücklesung pro Ziel und zur präzisen Bereinigung prüfen.
 * Ein-/Ausgabe: Synthetisches iCalendar, Regeln und eine Frist -> sichtbare Mengen, Operationen und gelesene Ereignisse.
 * Nebenwirkungen: Lokale Compose-Tests mit zwei isolierten Speichern und simulierten Freigaben.
 * Nicht zuständig: Testen von Geräten, Android-Providern, Netzwerken oder OAuth.
 */
package com.tequila.tumcalendarcontrol.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tequila.tumcalendarcontrol.domain.AttendanceState.*
import com.tequila.tumcalendarcontrol.i18n.AppLanguage
import com.tequila.tumcalendarcontrol.sync.*
import com.tequila.tumcalendarcontrol.sync.SyncChangeType.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h892dp-420dpi")
class CandidateOutputTest {
    @get:Rule val ui = createComposeRule()

    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private val local = OutputTarget.LOCAL_CALENDAR
    private val google = OutputTarget.GOOGLE_CALENDAR
    private val both = setOf(local, google)
    private val initial = RuleLedger(rules = listOf(
        SyncRule("A", defaultState = MUST_ATTEND),
        SyncRule("C", instanceOverrides = mapOf(SINGLE_KEY to STOP_ATTENDING)),
    ))

    /** Bei der zweiten Lesung ändert sich nur das Datum von A, nicht die UID. */
    private fun courses(moved: Boolean): List<SourceCalendarOccurrence> {
        val text = buildString {
            appendLine("BEGIN:VCALENDAR")
            appendLine("VERSION:2.0")
            appendLine("PRODID:-//Synthetic//Candidate//EN")
            for ((uid, start) in listOf("A" to "08", "B" to "10", "C" to "12")) {
                val date = if (moved && uid == "A") "20270112" else "20270111"
                appendLine("BEGIN:VEVENT")
                appendLine("UID:$uid")
                appendLine("SUMMARY:Fixture $uid")
                appendLine("DTSTART:${date}T${start}0000Z")
                appendLine("DURATION:PT1H")
                appendLine("END:VEVENT")
            }
            appendLine("END:VCALENDAR")
        }.replace("\n", "\r\n")
        val read = IcalSourceParser().parse(text, now, Instant.parse("2027-02-01T00:00:00Z"))
        assertTrue(read.skipped.isEmpty())
        assertEquals(3, read.occurrences.size)
        return read.occurrences
    }

    private fun state(
        platform: CandidatePlatform, targets: Set<OutputTarget>, ledger: RuleLedger = initial,
        source: List<SourceCalendarOccurrence> = courses(false),
    ) = CalendarControlState(
        initialRuleLedger = ledger,
        initialPrivateSyncConfiguration = platform.config,
        initialSyncDestinations = SyncDestinations(local in targets, google in targets),
        initialSourceSnapshots = SavedSourceSnapshots(SavedSourceSnapshot(now, source.size, emptyMap(), source)),
        attendanceClock = Clock.fixed(now, ZoneId.of("Europe/Berlin")),
    ).also { state ->
        state.refreshLocalCalendarPermission(local in targets)
        if (google in targets) state.resolveGoogleAuthorization(GoogleAuthorizationOutcome.AccessToken("fixture"))
        assertTrue(state.selectedSourceOccurrences.isEmpty())
        state.selectAllSourceOccurrences()
        if (ledger.manualEvents.isEmpty()) {
            assertTrue(state.addManualEvent("Fixture D", "2027-01-14", "", "", "00", "10",
                CHOOSE_TO_ATTEND, ManualEventKind.DEADLINE))
        }
        state.prepareCalendarWrite()
        assertFalse(state.managedSyncRequested)
    }

    private fun render(state: CalendarControlState) {
        ui.setContent {
            CompositionLocalProvider(LocalAppLanguage provides LanguageSelection(AppLanguage.CHINESE) {}) {
                CalendarControlSurface(state)
            }
        }
        ui.waitForIdle()
    }

    /** Nur den vom UI bestätigten Auftrag ausführen. Jede Mutation unabhängig mit dem Gateway abgleichen. */
    private fun dispatch(
        platform: CandidatePlatform, state: CalendarControlState, control: WriteControl = WriteControl(),
        viaButton: Boolean = false,
    ): ManagedSyncResult {
        val previous = platform.targets.mapValues { it.value.mutations.size }
        val preview = checkNotNull(state.managedSyncPreview)
        if (viaButton) ui.onNodeWithTag("write-confirm").performClick() else state.requestManagedSyncExecution()
        val plan = checkNotNull(state.outputWorkflow.confirmed)
        assertTrue(plan.matches(state))
        assertEquals(preview, plan.preview)
        val outcome = PlatformManagedSyncRunner(platform).execute(plan.preview.candidates, plan.inputs.ledger.mappings,
            plan.targets, plan.inputs.configuration, null, control, plan.preview)
        val result = outcome.result
        assertEquals(plan.targets, result.targetResults.map { it.target }.toSet())
        for ((target, calendar) in platform.targets) {
            val completed = result.targetResults.singleOrNull { it.target == target }?.changes.orEmpty()
            val expected = preview.targetChanges[target].orEmpty().associateBy { it.identity }
            for (change in completed) {
                val approved = expected.getValue(change.identity)
                assertEquals(approved, if (change.type == CREATE) change.copy(targetEventId = null) else change)
            }
            assertEquals(completed.filter { it.type != KEEP }.map { it.type to it.identity },
                calendar.mutations.drop(previous.getValue(target)))
        }
        state.resolveManagedOperation(state.currentManagedOperationToken(), result, outcome.configuration)
        assertFalse(state.managedSyncInProgress)
        assertNull(platform.read())
        assertEquals(platform.mappings.toSet(), state.ruleLedger.mappings.toSet())
        return result
    }

    private fun ManagedSyncResult.expect(target: OutputTarget, added: Int, updated: Int, kept: Int) {
        val result = targetResults.single { it.target == target }
        assertNull(result.failureSummary)
        assertEquals(0, result.failedCount + result.skippedCount + result.unverifiedCount)
        assertEquals(listOf(added, updated, kept, 0), listOf(CREATE, UPDATE, KEEP, REMOVE).map { type ->
            result.changes.count { it.type == type }
        })
    }

    private fun readBack(platform: CandidatePlatform, target: OutputTarget, size: Int) {
        val calendar = platform.targets.getValue(target)
        val mappings = platform.mappings.filter { it.target == target }
        assertEquals(size, mappings.size)
        assertEquals(size, calendar.rows.size)
        assertEquals(size, calendar.rows.distinctBy { it.event.identity }.size)
        assertTrue(calendar.snapshots > 0)
        for (row in calendar.rows) {
            val mapping = mappings.single { it.identity == row.event.identity }
            assertEquals(calendar.ref.calendarId, mapping.calendarId)
            assertEquals(row.id, mapping.targetEventId)
            assertEquals(mapping.writtenEvent!!.copy(reminderMinutes = null), row.event)
            mapping.confirmation?.receipt?.let { assertEquals(it.digest, row.reminders.digest()) }
        }
    }

    @Test fun singleTargetReadCreateRepeatMoveDeselectAndChangeOneInstance() {
        for (target in both) {
            val platform = CandidatePlatform()
            val calendar = platform.targets.getValue(target)
            val chosen = setOf(target)
            val first = state(platform, chosen)
            val inventory = PlatformManagedSyncRunner(platform).inspectCleanup(emptyList(), chosen, platform.config,
                null, ManagedEventCleanupScope.AllManagedEvents)
            assertEquals(0, inventory.getValue(target).count)
            assertTrue(calendar.mutations.isEmpty())
            dispatch(platform, first).expect(target, 4, 0, 0)
            val original = calendar.rows
            assertEquals(MUST_ATTEND, calendar.row("A").event.attendanceState)
            assertEquals(CHOOSE_TO_ATTEND, calendar.row("B").event.attendanceState)
            assertEquals(STOP_ATTENDING, calendar.row("C").event.attendanceState)
            val deadline = original.single { it.event.identity.sourceUid.startsWith("manual:") }.event
            assertEquals(Instant.parse("2027-01-13T22:40:00Z"), deadline.startsAt)
            assertEquals(Instant.parse("2027-01-13T23:10:00Z"), deadline.endsAt)
            dispatch(platform, first).expect(target, 0, 0, 4)
            assertEquals(original, calendar.rows)

            val moved = state(platform, chosen, first.ruleLedger, courses(true))
            dispatch(platform, moved).expect(target, 0, 1, 3)
            assertEquals(original.single { it.event.identity.sourceUid == "A" }.id, calendar.row("A").id)
            assertEquals(Instant.parse("2027-01-12T08:00:00Z"), calendar.row("A").event.startsAt)
            val c = SourceOccurrenceIdentity("C", SINGLE_KEY)
            moved.toggleSourceOccurrenceSelection(c)
            moved.prepareCalendarWrite()
            dispatch(platform, moved).expect(target, 0, 0, 3)
            assertEquals(STOP_ATTENDING, calendar.row("C").event.attendanceState)
            moved.toggleSourceOccurrenceSelection(c)
            val edit = RuleEditCommand.Instances(setOf("C"), setOf(SINGLE_KEY), CHOOSE_TO_ATTEND)
            val rules = RuleLedgerEditor.apply(moved.ruleLedger.rules, edit, AttendanceHistory(now, moved.currentSourceOccurrences))
            assertTrue(moved.commitUserData(moved.ruleLedger.copy(rules = rules)))
            moved.prepareCalendarWrite()
            dispatch(platform, moved).expect(target, 0, 1, 3)
            assertEquals(CHOOSE_TO_ATTEND, calendar.row("C").event.attendanceState)
            assertEquals(listOf("A", "C"), calendar.mutations.filter { it.first == UPDATE }.map { it.second.sourceUid })
            assertEquals(chosen, platform.prepared.toSet())
            readBack(platform, target, 4)
        }
    }

    @Test fun reviewedReminderCountsMatchBothCalendarsAndPreservePersonalRows() {
        val platform = CandidatePlatform()
        val state = state(platform, both)
        render(state)
        ui.onNodeWithTag("write-count").assertTextEquals("4")
        ui.onNodeWithTag("write-breakdown").assertTextContains("3 门来源课程 · 3 个课次 · 1 个手动事项", substring = true)
        ui.onNodeWithTag("write-target-records").assertTextContains("8 条记录，预计新增或更新 8 条", substring = true)
        val first = dispatch(platform, state, viaButton = true)
        val personal = platform.targets.mapValues { (target, calendar) ->
            first.expect(target, 4, 0, 0)
            calendar.setPersonalReminder("B", 7)
            calendar.row("B").reminders
        }
        for (minutes in listOf(15, NO_REMINDER)) {
            state.chooseCalendarReminder(minutes)
            state.prepareCalendarWrite()
            ui.onNodeWithTag("write-confirm").assertTextContains("只核对日程和提醒", substring = true)
            val before = platform.targets.mapValues { it.value.rows }
            assertTrue(dispatch(platform, state, viaButton = true).reviewOnly)
            assertEquals(before, platform.targets.mapValues { it.value.rows })
            for (target in both) {
                ui.onNodeWithTag("write-reminders-${target.name}").assertTextEquals("其中提醒变化 1 条")
            }
            ui.onNodeWithTag("write-target-records").assertTextContains("8 条记录，预计新增或更新 2 条", substring = true)
            val written = dispatch(platform, state, viaButton = true)
            for ((target, calendar) in platform.targets) {
                written.expect(target, 0, 1, 3)
                val alarms = if (minutes == 15) listOf(15) else emptyList()
                assertEquals(alarms, calendar.row("A").reminders.rows.map { it.minutes })
                assertEquals(personal[target], calendar.row("B").reminders)
                readBack(platform, target, 4)
            }
        }
    }

    @Test fun changedInventoryInvalidatesApprovalEvenWhenTheReminderTimeMatches() {
        val platform = CandidatePlatform()
        val state = state(platform, both)
        dispatch(platform, state)
        state.chooseCalendarReminder(15)
        state.prepareCalendarWrite()
        assertTrue(dispatch(platform, state).reviewOnly)
        assertEquals(1, state.managedSyncPreview!!.impact(local).reminders)
        // Ein persönlicher Alarm kommt nach der Inventur, aber vor Ausführung hinzu.
        val calendar = platform.targets.getValue(local)
        calendar.setPersonalReminder("A", 15)
        val before = platform.targets.mapValues { it.value.rows }
        val blocked = dispatch(platform, state)
        assertNotNull(blocked.failureSummary)
        assertEquals(before, platform.targets.mapValues { it.value.rows })
        assertEquals(setOf(local), state.managedSyncPreview!!.observedTargets)
        assertEquals(0, state.managedSyncPreview!!.impact(local).reminders)
        assertTrue(dispatch(platform, state).reviewOnly)
        val written = dispatch(platform, state)
        written.expect(local, 0, 0, 4)
        written.expect(google, 0, 1, 3)
        val receipt = platform.mappings.single { it.target == local && it.identity.sourceUid == "A" }.confirmation!!.receipt
        assertNull(checkNotNull(receipt).owned)
        assertEquals(before.getValue(local), calendar.rows)
        both.forEach { readBack(platform, it, 4) }
    }

    @Test fun stoppedBatchResumesFromDecodedCheckpointsWithoutPreparingSecondTarget() {
        val platform = CandidatePlatform()
        val source = List(31) { index ->
            val start = now.plusSeconds(3600L * (index + 1))
            SourceCalendarOccurrence("batch-$index", SINGLE_KEY, "Fixture $index", start,
                start.plusSeconds(900), false, kind = SourceInstanceKind.SINGLE)
        }
        val state = state(platform, both, RuleLedger(), source)
        lateinit var control: WriteControl
        control = WriteControl { if (it.done == 7) control.requestStop() }
        val stopped = dispatch(platform, state, control)
        assertTrue(stopped.stoppedEarly)
        assertEquals(listOf(25, 32), stopped.targetResults.map { it.skippedCount })
        assertEquals(listOf(local), platform.prepared)
        assertEquals(7, platform.mappings.size)
        assertEquals(7, platform.targets.getValue(local).mutations.size)
        val restarted = state(platform, both, state.ruleLedger.copy(mappings = platform.mappings), source)
        assertEquals(7, platform.targets.getValue(local).mutations.size)
        val resumed = dispatch(platform, restarted)
        resumed.expect(local, 25, 0, 7)
        resumed.expect(google, 32, 0, 0)
        both.forEach { readBack(platform, it, 32) }
    }

    @Test fun dateFilterUsesEachWrittenVersionAndDialogMatchesOnlyConfirmedRemoval() {
        val platform = CandidatePlatform()
        val first = state(platform, both)
        dispatch(platform, first)
        val moved = state(platform, setOf(local), first.ruleLedger, courses(true))
        dispatch(platform, moved).expect(local, 0, 1, 3)
        val localCalendar = platform.targets.getValue(local)
        val googleCalendar = platform.targets.getValue(google)
        assertEquals(localCalendar.row("A").id, googleCalendar.row("A").id)
        both.forEach { readBack(platform, it, 4) }
        val untouched = googleCalendar.rows
        val before = localCalendar.rows
        val state = state(platform, both, moved.ruleLedger, courses(true))
        state.pageMemory = state.pageMemory.copy(cleanupMode = "DATES", cleanupStart = "2027-01-12",
            cleanupEnd = "2027-01-12", cleanupTargets = both.map { it.name }.toSet())
        state.openOutputCleanup()
        render(state)
        ui.onNodeWithTag("cleanup-continue").performClick()
        val request = checkNotNull(state.outputWorkflow.cleanupRequest)
        val runner = PlatformManagedSyncRunner(platform)
        val proof = runner.inspectCleanup(platform.mappings, request.targets, platform.config, null, request.scope)
        assertEquals(1, proof.getValue(local).count)
        assertEquals(0, proof.getValue(google).count)
        state.finishCleanupInspection(request.token, proof)
        ui.onNodeWithText("本机日历 · 删除 1 条", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Google 日历 · 删除 0 条", substring = true).assertIsDisplayed()
        assertFalse(state.managedRollbackRequested)
        assertEquals(before, localCalendar.rows)
        ui.onNodeWithTag("confirm-accept").performClick()
        val confirmed = checkNotNull(state.confirmedCleanup)
        assertTrue(confirmed.matches(state))
        val outcome = runner.rollback(platform.mappings, confirmed.targets, platform.config, null,
            confirmed.scope, checkNotNull(confirmed.inventory))
        state.resolveManagedOperation(state.currentManagedOperationToken(), outcome.result, outcome.configuration)
        assertNull(outcome.result.failureSummary)
        assertEquals(1, state.ruleLedger.lastSummary!!.removedCount)
        assertEquals(before.filterNot { it.event.identity.sourceUid == "A" }, localCalendar.rows)
        assertEquals(untouched, googleCalendar.rows)
        readBack(platform, local, 3)
        readBack(platform, google, 4)
    }
}

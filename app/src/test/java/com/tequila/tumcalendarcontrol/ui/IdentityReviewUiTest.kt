/*
 * Aufgabe: Lokale Zuordnungsentscheidung und getrennte, lesende Kalenderprüfung bedienen.
 * Ein-/Ausgabe: Synthetische Altversion und Prüfergebnis -> sichtbare Schaltflächen und Zustand.
 * Nebenwirkungen: Nur lokaler Robolectric-Testprozess.
 * Nicht zuständig: Echte Konten, Provider, Installationen und Bildschirmaufnahmen.
 */
package com.tequila.tumcalendarcontrol.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.sync.*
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
class IdentityReviewUiTest {
    @get:Rule val compose = createComposeRule()
    private val f = IdentityFixture

    @Test fun cancelKeepsTheOriginalAndNeverStartsAnOutput() {
        val state = f.state()
        f.read(state)
        compose.setContent { CalendarControlSurface(state) }
        compose.onNodeWithTag("identity-review").assertIsDisplayed()
        compose.onNodeWithTag("identity-cancel").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertNull(state.sourceWorkflow.identityReview)
        assertEquals(f.original, state.savedSourceSnapshots)
        assertEquals(f.ledger, state.ruleLedger)
        assertFalse(state.managedSyncRequested)
    }

    @Test fun localApprovalThenReadOnlyTargetReviewThenWriteConfirmation() {
        val state = f.state()
        f.read(state)
        compose.setContent { CalendarControlSurface(state) }
        compose.onNodeWithTag("identity-accept").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertFalse(state.managedSyncRequested)
            state.resolveLocalCalendarPermission(true)
            state.prepareCalendarWrite()
        }
        compose.onNodeWithTag("legacy-review-required").performScrollTo().assertTextContains("沿用旧键", substring = true)
        compose.onNodeWithTag("write-confirm").assertTextContains("只核对旧日程", substring = true).performClick()
        compose.runOnIdle {
            assertTrue(state.managedSyncRequested)
            assertTrue(state.outputWorkflow.confirmed!!.preview.needsIdentityReview(setOf(f.local)))
            val evidence = ManagedEventContent(f.old.title, f.old.startsAt, f.old.endsAt, AttendanceState.MUST_ATTEND, "")
            val change = SyncChange(SyncChangeType.UPDATE, f.mapping.identity, f.mapping.targetEventId,
                LegacyTargetEvidence(evidence, false))
            val reviewed = TargetSyncResult(f.local, f.ledger.mappings, emptyList(), revisedChanges = listOf(change))
            state.resolveManagedOperation(state.currentManagedOperationToken(),
                ManagedSyncResult(f.ledger.mappings, listOf(reviewed), reviewOnly = true), f.config)
            assertEquals(f.ledger, state.ruleLedger)
            assertFalse(state.managedSyncRequested)
            assertEquals(setOf(f.local), state.managedSyncPreview!!.observedTargets)
        }
        compose.onNodeWithTag("legacy-review-confirmed").performScrollTo().assertTextContains("已核实 1", substring = true)
        compose.onNodeWithTag("legacy-review-times").performScrollTo()
            .assertTextContains("2026-01-28 09:00", substring = true)
            .assertTextContains("2026-02-04 11:00", substring = true)
        compose.onNodeWithTag("write-confirm").assertTextContains("确认", substring = true).performClick()
        compose.runOnIdle {
            assertTrue(state.managedSyncRequested)
            val confirmed = state.outputWorkflow.confirmed!!
            assertFalse(confirmed.preview.needsIdentityReview(confirmed.targets))
            assertEquals(f.mapping.identity, confirmed.preview.candidates.single().identity)
        }
    }

    @Test fun contradictoryLegacyRecordsOfferNoWriteButton() {
        val state = f.state(rules = f.ledger.copy(mappings = listOf(f.mapping.copy(calendarId = null))))
        f.read(state)
        state.prepareCalendarWrite()
        compose.setContent { CalendarControlSurface(state) }
        compose.onNodeWithTag("write-confirm").assertDoesNotExist()
        assertTrue(state.sourceWorkflow.identityBlocked)
        assertFalse(state.managedSyncRequested)
    }
}

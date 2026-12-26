/*
 * Aufgabe: Kalenderauswirkungen vor Ausgabe anzeigen, Bestätigung einholen und letztes Ergebnis zeigen.
 * Ein-/Ausgabe: Schätzung oder geprüfte Alteinträge -> getrennte Prüfung und Ausgabebestätigung.
 * Nebenwirkungen: Keine externen Aktionen; Ausgabe, Autorisierung und Berechtigung nur über bestehende Zustandsaufrufe.
 * Nicht zuständig: iCal-Lesen, OAuth-Details, Calendar-Provider-Aufrufe oder Speicherung von Termininhalten.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.i18n.restoreOwnedMessage

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tequila.tumcalendarcontrol.sync.OutputTarget
import com.tequila.tumcalendarcontrol.sync.impact
import com.tequila.tumcalendarcontrol.sync.needsIdentityReview
import com.tequila.tumcalendarcontrol.sync.DesiredCalendarEvent
import com.tequila.tumcalendarcontrol.sync.ManagedEventIdentity
import com.tequila.tumcalendarcontrol.sync.SyncChange
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory
import java.time.format.DateTimeFormatter
import com.tequila.tumcalendarcontrol.sync.StorageStatus
import com.tequila.tumcalendarcontrol.sync.SyncChangeType
import com.tequila.tumcalendarcontrol.ui.design.DesignActionPage
import com.tequila.tumcalendarcontrol.ui.design.DesignFrostCard
import com.tequila.tumcalendarcontrol.ui.design.DesignLine
import com.tequila.tumcalendarcontrol.ui.design.DesignMetrics
import com.tequila.tumcalendarcontrol.ui.design.DesignNote
import com.tequila.tumcalendarcontrol.ui.design.DesignPage
import com.tequila.tumcalendarcontrol.ui.design.DesignPillButton
import com.tequila.tumcalendarcontrol.ui.design.DesignSection
import com.tequila.tumcalendarcontrol.ui.design.DesignText
import com.tequila.tumcalendarcontrol.ui.design.LocalDesignColors

/** Freier Text auf der Titellinie (4 dp innerhalb der Blockkanten). */
private val TextInset = Modifier.padding(horizontal = 4.dp)

/**
 * Ohne Vorschau: Hinweis ohne Hauptaktion. Mit Vorschau: Umfang, Ziele, Datenstand, je Kalender erwartete Änderungen,
 * nötige Verbindungen und letztes Ergebnis; schwebende Hauptaktion „Bestätigen und schreiben“.
 */
@Composable
fun ManagedSyncPreviewScreen(state: CalendarControlState) {
    val preview = state.managedSyncPreview
    if (preview == null) {
        DesignPage(contentTag = "write-content") {
            val conflicts = state.sourceWorkflow.selectedConflicts(state.ruleLedger)
            if (state.sourceWorkflow.identityBlocked) {
                DesignNote(tr(message(1010)), tr(message(1018)), error = true)
            } else if (conflicts.isEmpty()) {
                DesignNote(tr(message(411)), tr(message(412)))
            } else {
                DesignNote(tr(message(1007)), tr(message(1008)), error = true)
                val format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm XXX")
                    .withZone(com.tequila.tumcalendarcontrol.sync.AttendanceHistory.zone)
                conflicts.forEach { item ->
                    DesignText(tr(message(1009, item.title, format.format(item.startsAt))), 14,
                        TextInset.testTag("write-history-conflict"))
                }
            }
            LastResultCard(state)
            state.feedback?.let { DesignText(tr(it), 12, TextInset, muted = true) }
        }
        return
    }
    val writing = state.writeProgress
    val running = state.managedSyncInProgress && writing.active
    val reported = writing.progress
    val label = when {
        !state.managedSyncInProgress && preview.needsIdentityReview(state.currentWriteTargets) ->
            if (state.calendarReminderMinutes == null) message(1012) else message(1032)
        !state.managedSyncInProgress && preview.targetChanges.values.flatten().any { it.reminders?.risk == true } -> message(1039)
        !state.managedSyncInProgress -> if (preview.createTargets.isEmpty() || !state.canResume(state.currentWriteTargets)) message(426) else message(976)
        writing.stopping -> message(783)
        preview.needsIdentityReview(state.currentManagedTargets()) -> if (state.calendarReminderMinutes == null) message(1017) else message(1034)
        reported != null -> message(781, reported.done, reported.total, reported.target.outputLabel())
        else -> message(304)
    }
    // Während des Schreibens: Pille füllt sich je Ziel, links „Anhalten“ (wirkt zwischen zwei Terminen).
    DesignActionPage(
        tr(label), onAction = state::requestManagedSyncExecution,
        actionEnabled = state.actionablePreview && state.canResume(state.currentWriteTargets) && preview.recoveryTargets.isEmpty() && state.currentWriteTargets.isNotEmpty(),
        actionTag = "write-confirm", contentTag = "write-content",
        actionProgress = if (running) writing.fraction ?: 0f else null,
        secondaryLabel = if (running) tr(message(782)) else null, onSecondary = writing::requestStop, secondaryTag = "write-stop",
    ) {
        if (running && !preview.needsIdentityReview(state.currentManagedTargets())) DesignText(tr(message(784)), 12, TextInset.testTag("write-progress-note"), color = LocalDesignColors.current.accent)
        if (running && reported != null) {
            DesignText(tr(message(987, reported.done, reported.total - reported.done)), 12, TextInset)
        }
        // Umfang: große Zahl, darunter Aufteilung nach Kursen und Campus-Terminen.
        DesignSection(tr(message(413)), TextInset)
        DesignText(preview.desiredEventCount.toString(), 56, TextInset.testTag("write-count"), weight = FontWeight.Light)
        val counts = state.outputCounts()
        DesignText(tr(message(414, counts.courses, counts.occurrences, counts.manual)), 14, TextInset.testTag("write-breakdown"))
        val totals = if (counts.targetRecords == null || counts.expectedChanges == null) message(1005)
            else message(1004, counts.targetRecords, counts.expectedChanges)
        DesignText(tr(totals), 12, TextInset.testTag("write-target-records"), muted = true)
        state.sourceWorkflow.selectionNotice?.let { DesignText(tr(it), 12, TextInset, muted = true) }
        val hint = when {
            state.outputWorkflow.journalError == StorageStatus.DAMAGED -> message(955)
            state.outputWorkflow.journalError == StorageStatus.UNSUPPORTED -> message(956)
            state.outputWorkflow.journalError != null -> message(957)
            state.outputWorkflow.pending != null -> message(991)
            !state.freshPreview -> message(978)
            preview.desiredEventCount == 0 -> message(969)
            state.currentWriteTargets.isEmpty() -> message(301)
            else -> message(979)
        }
        if (!running) {
            DesignText(tr(hint), 12, TextInset.testTag("write-scope-note"), muted = true)
            if (state.outputWorkflow.journalError != null) {
                DesignPillButton(tr(message(958)), Modifier.testTag("retry-write-journal"), primary = false) {
                    state.outputWorkflow.journalRetry++
                }
            }
            if (state.canResume(state.currentWriteTargets)) {
                preview.createTargets.forEach { target ->
                    DesignText(tr(message(975, target.outputLabel())), 13, TextInset, color = LocalDesignColors.current.accent)
                }
            }
        }
        DesignLine()
        WriteTargetSelector(state)
        if (state.sourceCatalogLoaded) {
            DesignSection(tr(message(418)), TextInset)
            DesignText(tr(message(419, state.sourceSnapshotLabel, state.sourceSnapshotSavedAt)), 13, TextInset, muted = true)
        }
        // Je Zielkalender getrennt: neu, prüfen/aktualisieren, Bereitschaft.
        DesignSection(tr(message(720)), TextInset)
        val desired = androidx.compose.runtime.remember(preview.candidates) { preview.candidates.associateBy { it.identity } }
        preview.targetChanges.toSortedMap(compareBy(OutputTarget::name)).forEach { (target, changes) ->
            DesignFrostCard(Modifier.testTag("write-target-card-${target.name}")) {
                DesignText(tr(target.outputLabel()), 17, serif = true)
                val review = preview.impact(target)
                if (!running) DesignText(tr(message(1035, review.calendars, review.conflicts, review.unchecked)), 12,
                    Modifier.testTag("write-impact-${target.name}"), muted = true)
                if (target in preview.recoveryTargets) {
                    DesignText(tr(message(974)), 13, color = LocalDesignColors.current.danger)
                } else {
                    if (!running && target !in preview.createTargets) DesignText(tr(if (target in preview.observedTargets) message(973) else message(972)), 12, muted = true)
                    if (!running && preview.needsIdentityReview(setOf(target)) && preview.candidates.any { it.legacySingle }) {
                        DesignText(tr(message(1014, preview.candidates.count { it.legacySingle })), 13,
                            Modifier.testTag("legacy-review-required"))
                    }
                    val verified = changes.mapNotNull { it.legacyReview }
                    if (!running && verified.isNotEmpty()) {
                        DesignText(tr(message(1015, verified.size, verified.count { it.restoreMapping })), 13,
                            Modifier.testTag("legacy-review-confirmed"))
                        LegacyChanges(changes, desired)
                    }
                    DesignMetrics(
                        tr(message(721)) to changes.count { it.type == SyncChangeType.CREATE }.toString(),
                        tr(message(970)) to changes.count { it.type == SyncChangeType.UPDATE }.toString(),
                        tr(message(971)) to changes.count { it.type == SyncChangeType.KEEP }.toString(),
                    )
                    if (!running && state.calendarReminderMinutes == null) DesignText(tr(message(1044)), 12, muted = true)
                    if (!running && state.calendarReminderMinutes != null) {
                        val label = when (val minutes = state.calendarReminderMinutes) {
                            com.tequila.tumcalendarcontrol.sync.NO_REMINDER -> message(1030)
                            com.tequila.tumcalendarcontrol.sync.RESTORE_DEFAULT -> message(1031)
                            else -> message(1045, checkNotNull(minutes))
                        }
                        DesignText(tr(label), 13)
                        DesignText(tr(review.reminders?.let { message(1036, it) } ?: message(1037)), 12,
                            Modifier.testTag("write-reminders-${target.name}"), muted = true)
                        if (review.risk > 0) DesignText(tr(message(1038, review.risk)), 13,
                            Modifier.testTag("write-reminder-risk-${target.name}"), color = LocalDesignColors.current.danger)
                        if (review.conflicts > 0) DesignText(tr(message(1042)), 13, color = LocalDesignColors.current.danger)
                    }
                    DesignText(tr(message(988, counts.occurrences, counts.manual)), 12, muted = true)
                }
            }
        }
        // Verbindungen nachholen; „nur bereite Kalender“ schreibt die übrigen später.
        if (OutputTarget.GOOGLE_CALENDAR in state.currentWriteTargets && !state.hasGoogleAuthorization) {
            DesignPillButton(tr(message(423)), Modifier.testTag("write-connect-google"), primary = false, onClick = state::requestGoogleAuthorization)
        }
        if (OutputTarget.LOCAL_CALENDAR in state.currentWriteTargets && !state.localCalendarPermissionGranted) {
            DesignPillButton(tr(message(424)), Modifier.testTag("write-allow-local"), primary = false, onClick = state::requestCurrentWriteLocalPermission)
        }
        if (state.readyWriteTargets.isNotEmpty() && state.readyWriteTargets != preview.targetChanges.keys) {
            val targets = com.tequila.tumcalendarcontrol.i18n.joinMessages(state.readyWriteTargets.map { it.outputLabel() }, "、")
            DesignPillButton(
                tr(when {
                    preview.needsIdentityReview(state.readyWriteTargets) -> if (state.calendarReminderMinutes == null) message(1013, targets) else message(1033, targets)
                    state.readyWriteTargets.any { it in preview.createTargets } -> message(977, targets)
                    else -> message(425, targets)
                }),
                Modifier.testTag("write-ready-only"), primary = false, enabled = state.actionablePreview && state.canResume(state.readyWriteTargets), onClick = state::requestReadyManagedSyncExecution,
            )
        }
        // Vom Schreiben unabhängig: abgesagte Quelltermine werden nie automatisch gelöscht.
        if (state.managedCancelledMappedCount > 0) {
            DesignNote(tr(message(415)), tr(message(416, state.managedCancelledMappedCount)), error = true)
            DesignPillButton(tr(message(417)), Modifier.testTag("write-open-cleanup"), primary = false, onClick = state::openOutputCleanup)
        }
        LastResultCard(state)
        state.feedback?.let { DesignText(tr(it), 12, TextInset.testTag("write-feedback"), muted = true) }
    }
}

/** Letztes Schreib-/Bereinigungsergebnis je Ziel; Fehlerteil in gedämpftem Rot. */
@Composable
private fun LastResultCard(state: CalendarControlState) {
    val summary = state.ruleLedger.lastSummary ?: return
    DesignFrostCard(Modifier.testTag("write-last-result")) {
        DesignSection(tr(message(427)))
        DesignText(tr(summary.detailSummary?.let(::restoreOwnedMessage) ?: message(428, summary.createdCount, summary.updatedCount, summary.removedCount)), 13)
        summary.failureSummary?.let { DesignText(tr(restoreOwnedMessage(it)), 12, color = LocalDesignColors.current.danger) }
    }
}

/** Nur geprüfte Einträge anzeigen, ohne technische Schlüssel, Marker oder Kalender-IDs. */
@Composable
private fun LegacyChanges(changes: List<SyncChange>, desired: Map<ManagedEventIdentity, DesiredCalendarEvent>) {
    val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm XXX").withZone(AttendanceHistory.zone)
    changes.forEach { change ->
        val proof = change.legacyReview ?: return@forEach
        val before = proof.content
        val after = desired.getValue(change.identity)
        DesignLine()
        DesignText(tr(message(147, change.type.label, after.title)), 14)
        if (before.title != after.title) DesignText(before.title, 13, muted = true)
        val oldTime = clock.format(before.startsAt) + " – " + clock.format(before.endsAt)
        val newTime = clock.format(after.startsAt) + " – " + clock.format(after.endsAt)
        DesignText(tr(message(1021, oldTime, newTime)), 12, Modifier.testTag("legacy-review-times"), muted = true)
        if (proof.restoreMapping) DesignText(tr(message(1029)), 12)
    }
}

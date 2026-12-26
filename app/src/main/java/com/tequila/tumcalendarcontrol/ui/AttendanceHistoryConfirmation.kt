/*
 * Aufgabe: Historische Einzelkorrektur an den unveränderten Editor und die gelesene Instanz binden.
 * Ein-/Ausgabe: Vollständiger Entwurf und Einzeltermin -> einmalig bestätigbare Anfrage.
 * Nebenwirkungen: Nur flüchtiger Dialogzustand. Speichern übernimmt die normale Regelaktion.
 * Nicht zuständig: Wiederherstellung von Dialogen, Datenablage oder Kalenderzugriff.
 */
package com.tequila.tumcalendarcontrol.ui

import androidx.compose.runtime.Composable
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory
import com.tequila.tumcalendarcontrol.sync.RuleLedger
import com.tequila.tumcalendarcontrol.sync.SourceCalendarOccurrence
import com.tequila.tumcalendarcontrol.sync.SourceOccurrenceIdentity
import com.tequila.tumcalendarcontrol.ui.design.DesignConfirmDialog
import com.tequila.tumcalendarcontrol.ui.design.DesignConfirmRequest
import java.time.format.DateTimeFormatter

internal data class HistoryConfirmation(
    val item: SourceCalendarOccurrence,
    val screen: AppScreen,
    val ledger: RuleLedger,
    val snapshot: SavedSourceSnapshot?,
    val selection: Set<SourceOccurrenceIdentity>,
    val outputSelection: Set<SourceOccurrenceIdentity>,
    val attendance: AttendanceState,
    val scope: AttendanceEditScope,
    val date: String,
    val individual: Boolean,
    val drafts: Map<String, IndividualAttendanceDraft>,
    val favorite: SourceFavoriteAction,
)

/** Quelle und Detail besitzen eigene Entwürfe. Der Benutzer bestätigt nur den gerade sichtbaren. */
internal fun CalendarControlState.historyDraft(item: SourceCalendarOccurrence): HistoryConfirmation? {
    val detail = screen == AppScreen.ATTENDANCE
    if (!detail && screen != AppScreen.SOURCE_ATTENDANCE) return null
    val selection = if (detail) setOf(SourceOccurrenceIdentity(selectedCourseId, selectedCourse.instanceKey.orEmpty()))
        else sourceWorkflow.editorSelection
    if (selection.singleOrNull() != item.identity || currentSourceOccurrences.singleOrNull { it.identity == item.identity } != item) return null
    return HistoryConfirmation(
        item, screen, ruleLedger, savedSourceSnapshots.active, selection, selectedSourceOccurrences,
        if (detail) pendingAttendance else pendingSourceAttendance,
        if (detail) pendingAttendanceScope else pendingSourceAttendanceScope,
        if (detail) pendingEffectiveDate else pendingSourceEffectiveDate,
        individualAttendanceMode, individualAttendanceDrafts.toMap(), pendingSourceFavoriteAction,
    )
}

internal fun CalendarControlState.checkedEdit(result: SourceAttendanceRuleResult): SourceAttendanceRuleResult.Applied? {
    when (result) {
        is SourceAttendanceRuleResult.Applied -> return result
        is SourceAttendanceRuleResult.Invalid -> feedback = result.message
        is SourceAttendanceRuleResult.History -> {
            historyConfirmation = historyDraft(result.item)
            feedback = if (historyConfirmation == null) message(999) else null
        }
    }
    return null
}

@Composable
internal fun HistoryDialog(state: CalendarControlState) {
    val request = state.historyConfirmation
    DesignConfirmDialog(request?.let {
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm XXX").withZone(AttendanceHistory.zone).format(it.item.startsAt)
        DesignConfirmRequest(
            kicker = tr(message(195)), title = tr(message(995)),
            body = tr(message(996, it.item.title, time)), note = tr(message(997)),
            cancelLabel = tr(message(197)), confirmLabel = tr(message(998)), danger = true,
            onCancel = { if (state.historyConfirmation === it) state.historyConfirmation = null },
            onConfirm = { state.confirmHistory(it) },
        )
    })
}

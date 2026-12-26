/*
 * Aufgabe: Aktionen des CalendarControlState zur Teilnahme: Editor für gelesene Termine, Bestätigung für Kurse und
 *   Einzeltermine, lokale Anzeigeänderungen und Favoriten ohne Änderung der Kalenderauswahl.
 * Ein-/Ausgabe: Auswahl, Bereich und Datum aus dem Zustand -> Regelbefehle, Regelbestand, Kursprojektion, Rückmeldungen.
 * Nebenwirkungen: Nur über commitUserData (private Präferenzen); keine Kalenderausgabe.
 * Nicht zuständig: Regelauflösung (GroupAttendanceRuleResolver, RuleLedgerEditor) oder Darstellung.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.domain.CourseLocalOverride
import com.tequila.tumcalendarcontrol.domain.displayTitle
import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory
import com.tequila.tumcalendarcontrol.sync.RuleEditCommand
import com.tequila.tumcalendarcontrol.sync.RuleLedgerEditor
import com.tequila.tumcalendarcontrol.sync.SourceOccurrenceIdentity
import com.tequila.tumcalendarcontrol.sync.SyncRule

fun CalendarControlState.openAttendance() {
    pendingAttendance = selectedCourse.attendance
    pendingAttendanceScope = pageMemory.scope
    pendingEffectiveDate = pageMemory.date
    detailAttendanceBaseline = Triple(pendingAttendance, pendingAttendanceScope, pendingEffectiveDate)
    feedback = null
    open(AppScreen.ATTENDANCE)
}

/** Nur private App-Änderung; Quell-title/schedule/location unverändert. */
fun CalendarControlState.updateSelectedCourseOverride(override: CourseLocalOverride) {
    val nextCourses = courses.map { if (it.id == selectedCourseId) it.copy(localOverride = override) else it }
    if (!commitUserData(nextCourses = nextCourses)) return
    invalidateWritePreview()
    feedback = message(255)
}

/** Neue Termine ohne Regel standardmäßig blau; gleicher Dreizustandseditor für Einzel-/Mehrfachwahl. */
fun CalendarControlState.sourceAttendanceFor(sourceUid: String): AttendanceState =
    courses.firstOrNull { it.id == sourceUid }?.attendance ?: AttendanceState.CHOOSE_TO_ATTEND

fun CalendarControlState.openSourceAttendanceEditor(selection: Set<SourceOccurrenceIdentity> = selectedSourceOccurrences) {
    historyConfirmation = null
    if (selection.isEmpty()) {
        feedback = message(283)
        return
    }
    val firstState = courses.firstOrNull { it.id == selection.first().sourceUid && it.instanceKey == selection.first().instanceKey }?.attendance
        ?: sourceAttendanceFor(selection.first().sourceUid)
    if (!sourceWorkflow.prepareAttendanceEditor(selection, firstState)) {
        feedback = message(999)
        return
    }
    individualAttendanceMode = pageMemory.individual
    sourceWorkflow.pendingAttendanceScope = pageMemory.scope
    sourceWorkflow.pendingEffectiveDate = pageMemory.date
    val selectedCourses = courses.filter { SourceOccurrenceIdentity(it.id, it.instanceKey.orEmpty()) in selection }
    sourceWorkflow.pendingFavoriteAction = selectedCourses.map { it.isFavorite }.distinct().singleOrNull()
        ?.let { if (it) SourceFavoriteAction.ADD else SourceFavoriteAction.REMOVE } ?: SourceFavoriteAction.KEEP
    individualAttendanceDrafts = individualAttendanceGroups.associate { group ->
        val members = courses.filter { SourceOccurrenceIdentity(it.id, it.instanceKey.orEmpty()) in group.selection }
        group.key to IndividualAttendanceDraft(members.map { it.attendance }.distinct().singleOrNull(),
            members.map { it.isFavorite }.distinct().singleOrNull()?.let { if (it) SourceFavoriteAction.ADD else SourceFavoriteAction.REMOVE } ?: SourceFavoriteAction.KEEP)
    }
    openedIndividualDrafts = individualAttendanceDrafts
    sourceEditorOpened = true
    sourceEditorChanged = false
    sourceAttendanceChanged = false
    sourceStateChosen = false
    navigation.openSourceAttendance()
}

/** Eine alte Rückmeldung darf weder einen neuen Entwurf noch ein zweites Speichern freigeben. */
internal fun CalendarControlState.confirmHistory(request: HistoryConfirmation) {
    if (request !== historyConfirmation) return
    historyConfirmation = null
    if (request != historyDraft(request.item) || request.scope != AttendanceEditScope.ONLY_THIS_OCCURRENCE) {
        feedback = message(999)
        return
    }
    if (request.screen == AppScreen.ATTENDANCE) saveAttendance(request.item.identity)
    else saveSourceAttendance(request.item.identity)
}

/** Vor einer historischen Korrektur immer über diesen Einstieg eine neue Anfrage anlegen. */
fun CalendarControlState.confirmSourceAttendance() = saveSourceAttendance(null)

private fun CalendarControlState.saveSourceAttendance(confirmed: SourceOccurrenceIdentity?) {
    historyConfirmation = null
    val unchanged = if (individualAttendanceMode) individualAttendanceDrafts == openedIndividualDrafts else !sourceEditorChanged
    if (sourceEditorOpened && unchanged) {
        rememberAttendanceOptions()
        feedback = message(284)
        navigation.handleBack()
        return
    }
    if (individualAttendanceMode) { confirmIndividualSourceAttendance(confirmed); return }
    if (sourceAttendanceChanged && !sourceStateChosen && openedIndividualDrafts.values.map { it.attendance }.let { it.contains(null) || it.distinct().size > 1 }) {
        feedback = message(285)
        return
    }
    val result = checkedEdit(sourceWorkflow.applyAttendanceRules(
        ruleLedger, attendance = if (!sourceEditorOpened || sourceAttendanceChanged) pendingSourceAttendance else null,
        confirmed = confirmed,
    )) ?: return
    var nextCourses = projectedCourses(result.rules)
    if (result.favoriteAction != SourceFavoriteAction.KEEP) {
        nextCourses = nextCourses.map { course ->
            if (course.id in result.sourceUids) course.copy(isFavorite = result.favoriteAction == SourceFavoriteAction.ADD) else course
        }
    }
    if (!commitUserData(result.rules, nextCourses)) return
    invalidateWritePreview()
    rememberAttendanceOptions()
    feedback = message(287, (result.affectedOccurrences.size), (if (result.favoriteAction == SourceFavoriteAction.KEEP) "" else message(288)))
    navigation.handleBack()
}

/** Vorschau und Speichern durchlaufen dieselben Entwürfe. Der andere Modus bleibt unberührt. */
internal fun CalendarControlState.individualEdits(
    confirmed: SourceOccurrenceIdentity? = null,
): Sequence<SourceAttendanceRuleResult> = sequence {
    var ledger = ruleLedger
    for (group in individualAttendanceGroups) {
        val draft = individualAttendanceDrafts[group.key] ?: continue
        val before = openedIndividualDrafts[group.key]
        if (draft == before) continue
        val result = sourceWorkflow.applyAttendanceRules(
            ledger, group.selection,
            draft.attendance.takeIf { it != before?.attendance },
            draft.favorite.takeIf { it != before?.favorite } ?: SourceFavoriteAction.KEEP,
            confirmed = confirmed, fullSelection = sourceWorkflow.editorSelection,
        )
        yield(result)
        if (result !is SourceAttendanceRuleResult.Applied) break
        ledger = result.rules
    }
}

/** Erst nach vollständiger Prüfung atomar speichern; kein Teilzustand bei späterem Datumsfehler. */
private fun CalendarControlState.confirmIndividualSourceAttendance(confirmed: SourceOccurrenceIdentity?) {
    val results = mutableListOf<SourceAttendanceRuleResult.Applied>()
    for (edit in individualEdits(confirmed)) {
        results += checkedEdit(edit) ?: return
    }
    val nextLedger = results.lastOrNull()?.rules ?: run { feedback = message(289); return }
    var nextCourses = projectedCourses(nextLedger)
    results.filter { it.favoriteAction != SourceFavoriteAction.KEEP }.forEach { result ->
        nextCourses = nextCourses.map { course -> if (course.id in result.sourceUids) course.copy(isFavorite = result.favoriteAction == SourceFavoriteAction.ADD) else course }
    }
    if (!commitUserData(nextLedger, nextCourses)) return
    invalidateWritePreview()
    rememberAttendanceOptions()
    feedback = message(290, (results.size))
    navigation.handleBack()
}

fun CalendarControlState.confirmAttendance() = saveAttendance(null)

private fun CalendarControlState.saveAttendance(confirmed: SourceOccurrenceIdentity?) {
    historyConfirmation = null
    if (detailAttendanceBaseline == Triple(pendingAttendance, pendingAttendanceScope, pendingEffectiveDate)) {
        feedback = message(291)
        open(AppScreen.DETAIL)
        return
    }
    if (sourceCatalogLoaded && selectedCourse.instanceKey != null) {
        val result = checkedEdit(sourceWorkflow.applyAttendanceRules(
            ruleLedger, setOf(SourceOccurrenceIdentity(selectedCourseId, selectedCourse.instanceKey!!)),
            pendingAttendance, SourceFavoriteAction.KEEP, pendingAttendanceScope, pendingEffectiveDate, confirmed,
        )) ?: return
        val nextCourses = projectedCourses(result.rules)
        if (!commitUserData(result.rules, nextCourses)) return
        pageMemory = pageMemory.copy(scope = pendingAttendanceScope, date = pendingEffectiveDate)
        invalidateWritePreview()
        feedback = message(292, (result.affectedOccurrences.size))
        open(AppScreen.DETAIL)
        return
    }
    val command = attendanceCommand() ?: return
    // Offline-Beispiele ohne verlässliche Instanzzeit dürfen keine graue Historie anlegen.
    val history = AttendanceHistory(attendanceClock.instant())
    if (!history.allows(command)) {
        feedback = message(992)
        return
    }
    val selectedRule = ruleLedger.rules.firstOrNull { it.sourceUid == selectedCourseId }
        ?: SyncRule(selectedCourseId, defaultState = selectedCourse.attendance)
    val nextLedger = ruleLedger.copy(rules = RuleLedgerEditor.apply(
        ruleLedger.rules.filterNot { it.sourceUid == selectedCourseId } + selectedRule,
        command, history,
    ))
    val nextCourses = if (sourceCatalogLoaded) projectedCourses(nextLedger) else courses.map { if (it.id == selectedCourseId) it.copy(attendance = pendingAttendance) else it }
    if (!commitUserData(nextLedger, nextCourses)) return
    invalidateWritePreview()
    feedback = message(293, (selectedCourse.displayTitle), (pendingAttendanceScope.label))
    open(AppScreen.DETAIL)
}

internal fun CalendarControlState.attendanceCommand(): RuleEditCommand? = when (pendingAttendanceScope) {
    AttendanceEditScope.ALL_OCCURRENCES -> RuleEditCommand.WholeCourse(setOf(selectedCourseId), pendingAttendance)
    AttendanceEditScope.ONLY_THIS_OCCURRENCE -> selectedCourse.instanceKey?.let {
        RuleEditCommand.Instances(setOf(selectedCourseId), setOf(it), pendingAttendance)
    } ?: run { feedback = message(294); null }
    AttendanceEditScope.CURRENT_AND_FUTURE -> selectedCourse.startsAt?.let {
        RuleEditCommand.FromOccurrence(mapOf(selectedCourseId to it), pendingAttendance)
    } ?: run { feedback = message(294); null }
    AttendanceEditScope.SPECIFIED_AND_FUTURE -> AttendanceEffectiveDateParser.parseOrNull(pendingEffectiveDate)
        ?.let { RuleEditCommand.FromDate(setOf(selectedCourseId), it, pendingAttendance) }
        ?: run { feedback = message(295); null }
}

fun CalendarControlState.toggleFavorite(courseId: String) {
    val nextCourses = courses.map { course ->
        if (course.id == courseId) course.copy(isFavorite = !course.isFavorite) else course
    }
    commitUserData(nextCourses = nextCourses)
}

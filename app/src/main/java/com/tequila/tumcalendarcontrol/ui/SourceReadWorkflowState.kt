/*
 * Aufgabe: Lesende Quellenanfrage, Laufzeitkatalog und Terminauswahl halten.
 * Ein-/Ausgabe: Leseergebnis und Terminwahl -> beobachtbarer Katalogzustand und Anfragetoken.
 * Nebenwirkungen: Keine externen Aktionen; reine Berechnung/Darstellung oder bestehende Aufrufrückmeldung.
 * Nicht zuständig: Preference-Kodierung, Kursprojektion, Teilnahmeregelspeicherung, Ausgabekandidaten, Kontoverbindungen oder Kalenderausgabe.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.i18n.message

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory
import com.tequila.tumcalendarcontrol.sync.SourceCourseGroupKey
import java.time.Clock
import com.tequila.tumcalendarcontrol.sync.RuleEditCommand
import com.tequila.tumcalendarcontrol.sync.RuleLedger
import com.tequila.tumcalendarcontrol.sync.IdentityReviewRequired
import com.tequila.tumcalendarcontrol.sync.IdentityTransition
import com.tequila.tumcalendarcontrol.sync.LegacyIdentityMigration
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfiguration
import com.tequila.tumcalendarcontrol.sync.SourceCourseCatalog
import com.tequila.tumcalendarcontrol.sync.RuleLedgerEditor
import com.tequila.tumcalendarcontrol.sync.SyncRule
import com.tequila.tumcalendarcontrol.sync.SourceChangeSummary
import com.tequila.tumcalendarcontrol.sync.IcalReadOnlyImportResult
import com.tequila.tumcalendarcontrol.sync.IcalReadOnlyPreview
import com.tequila.tumcalendarcontrol.sync.SourceCalendarOccurrence
import com.tequila.tumcalendarcontrol.sync.SourceCourse
import com.tequila.tumcalendarcontrol.sync.SourceOccurrenceIdentity
import com.tequila.tumcalendarcontrol.sync.GroupAttendanceRuleEditor
import com.tequila.tumcalendarcontrol.sync.GroupAttendanceRuleResolver

/** Reines Lesezustandsergebnis; Aufrufer entscheidet Rückmeldung oder Hintergrundauftrag. */
internal sealed interface SourceReadRequest {
    data object Ignored : SourceReadRequest
    data object NeedsReloadConfirmation : SourceReadRequest
    data class Rejected(val message: String) : SourceReadRequest
    data class Requested(val token: Long) : SourceReadRequest
}

/** Nach Lesung nur Laufzeitdaten zurückgeben; Aufrufer projiziert sie in die Kursanzeige. */
internal sealed interface SourceReadResolution {
    data object Ignored : SourceReadResolution
    data object Review : SourceReadResolution
    data class Success(val preview: IcalReadOnlyPreview) : SourceReadResolution
    data class Failure(val message: String) : SourceReadResolution
}

/** Regelberechnung ohne Quellinhalt; Aufrufer verbindet Regeln und Kursprojektion mit Oberfläche. */
internal sealed interface SourceAttendanceRuleResult {
    data class Invalid(val message: String) : SourceAttendanceRuleResult
    data class History(val item: SourceCalendarOccurrence) : SourceAttendanceRuleResult
    data class Applied(
        val rules: RuleLedger,
        val sourceUids: Set<String>,
        val favoriteAction: SourceFavoriteAction,
        val affectedOccurrences: Set<SourceOccurrenceIdentity> = emptySet(),
    ) : SourceAttendanceRuleResult
}

/** Flüchtiger Plan. Kein neuer Slot, bis der unveränderte Vorschlag ausdrücklich bestätigt ist. */
internal class IdentityReadReview(
    val transition: IdentityTransition, val preview: IcalReadOnlyPreview, val original: SavedSourceSnapshots,
    val selection: Set<SourceOccurrenceIdentity>, val ledger: RuleLedger, val config: PrivateSyncConfiguration,
)

internal class SourceReadWorkflowState(
    initialSnapshots: SavedSourceSnapshots = SavedSourceSnapshots(),
    private val clock: Clock = Clock.system(AttendanceHistory.zone),
) {
    /** Private Präferenzen stellen Daten wieder her; Zustandsmaschine wählt und rotiert erfolgreiche Lesungen. */
    private var snapshots by mutableStateOf(
        initialSnapshots.let { snapshots ->
            if (snapshots.active == null && snapshots.previous != null) snapshots.select(SourceSnapshotSlot.PREVIOUS) else snapshots
        },
    )
    var identityReview by mutableStateOf<IdentityReadReview?>(null)
        private set
    var identityBlocked by mutableStateOf(false)
        private set
    var readRequested by mutableStateOf(false)
        private set
    var readInProgress by mutableStateOf(false)
        private set
    /** Markiert nur gerade abgeschlossene Lesung; nach Neustart bleibt „neueste“ die letzte gespeicherte erfolgreiche Version. */
    private var freshReadCompletedInThisRun by mutableStateOf(false)
    var preview by mutableStateOf(snapshots.active?.toPreview())
        private set
    var previewError by mutableStateOf<String?>(null)
        private set
    var courses by mutableStateOf(preview?.courses.orEmpty())
        private set
    var catalogLoaded by mutableStateOf(preview != null)
        private set
    var occurrences by mutableStateOf(preview?.occurrences.orEmpty())
        private set
    /** Private Seitenpräferenzen dürfen Auswahl herstellen; jedes Element bezeichnet UID plus Originalinstanz. */
    var selectedOccurrences by mutableStateOf<Set<SourceOccurrenceIdentity>>(emptySet())
        private set
    /** Regelanker sind eine Kopie für den Editor. Sie ändern niemals die Ausgabeauswahl. */
    var editorSelection by mutableStateOf<Set<SourceOccurrenceIdentity>>(emptySet())
        private set
    var browserQuery by mutableStateOf("")
    var browserFilter by mutableStateOf(SourceCourseFilter.ALL)
    var reloadConfirmationPending by mutableStateOf(false)
        private set
    var pendingAttendance by mutableStateOf(AttendanceState.CHOOSE_TO_ATTEND)
    var pendingAttendanceScope by mutableStateOf(AttendanceEditScope.ALL_OCCURRENCES)
    var pendingEffectiveDate by mutableStateOf("")
    var pendingFavoriteAction by mutableStateOf(SourceFavoriteAction.KEEP)
    var readToken by mutableStateOf(0L)
        private set
    var selectionNotice by mutableStateOf<String?>(null)
        private set
    var lastSelectionRemovedCount by mutableStateOf(0)
        private set

    /** Nur App-Einstieg schreibt private Präferenzen; keine Abonnementadresse oder Kalenderdaten offenlegen. */
    val savedSnapshots: SavedSourceSnapshots get() = snapshots
    val activeSnapshotSlot: SourceSnapshotSlot get() = snapshots.activeSlot
    val hasPreviousSnapshot: Boolean get() = snapshots.previous != null
    val activeSnapshotWasReadInThisRun: Boolean get() =
        freshReadCompletedInThisRun && snapshots.activeSlot == SourceSnapshotSlot.LATEST
    val activeSnapshotDifference: SourceSnapshotDifference? get() = snapshots.latest
        ?.let { latest -> snapshots.previous?.let { previous -> SourceSnapshotDifferenceModel.compare(previous, latest) } }

    /** Zwischenspeicher je Momentaufnahmepaar: Zeilen fragen Änderungsarten einzeln ab, Vergleich nur einmal. */
    private var changeCache: Pair<SavedSourceSnapshots, SourceChangeSummary>? = null

    /** Ausführliche Änderungen der neuesten gegenüber der vorherigen Lesung; leer ohne Vorgänger. */
    val latestChanges: SourceChangeSummary get() {
        val current = snapshots
        changeCache?.takeIf { it.first === current }?.let { return it.second }
        val latest = current.latest
        val previous = current.previous
        val summary = if (latest == null || previous == null) SourceChangeSummary.EMPTY else SourceChangeSummary.between(previous.occurrences, latest.occurrences, previous.scope, latest.scope)
        changeCache = current to summary
        return summary
    }

    /** Mit altem Katalog Bestätigung verlangen; ohne alten Katalog direkt lesende Anfrage vorbereiten. */
    fun requestRead(hasSubscription: Boolean): SourceReadRequest = when {
        !hasSubscription -> SourceReadRequest.Rejected(message(649))
        readInProgress -> SourceReadRequest.Ignored
        courses.isNotEmpty() -> {
            reloadConfirmationPending = true
            SourceReadRequest.NeedsReloadConfirmation
        }
        else -> requestDirectRead(hasSubscription)
    }

    fun resolveReloadConfirmation(accepted: Boolean, hasSubscription: Boolean): SourceReadRequest {
        reloadConfirmationPending = false
        return if (accepted) requestDirectRead(hasSubscription) else SourceReadRequest.Ignored
    }

    /** Monotoner Token; resolveRead ignoriert veraltete Hintergrundresultate. */
    fun requestDirectRead(hasSubscription: Boolean): SourceReadRequest = when {
        !hasSubscription -> SourceReadRequest.Rejected(message(649))
        readInProgress -> SourceReadRequest.Ignored
        else -> beginRead()
    }

    /** Nach Konfigurationsprüfung neue Anfrage ohne zusätzliche Katalogbestätigung erzeugen. */
    fun beginRead(): SourceReadRequest.Requested {
        identityReview = null
        previewError = null
        readToken += 1
        readInProgress = true
        readRequested = true
        return SourceReadRequest.Requested(readToken)
    }

    fun resolveRead(
        token: Long, result: IcalReadOnlyImportResult, ledger: RuleLedger = RuleLedger(),
        config: PrivateSyncConfiguration = PrivateSyncConfiguration(),
    ): SourceReadResolution {
        if (token != readToken || !readInProgress) return SourceReadResolution.Ignored
        readRequested = false
        readInProgress = false
        if (result is IcalReadOnlyImportResult.Failure) {
            if (result.conflictingIdentities) identityBlocked = true
            return reject(result.message)
        }
        val fresh = (result as IcalReadOnlyImportResult.Success).preview
        val before = listOfNotNull(snapshots.latest, snapshots.previous).flatMap { it.occurrences }
        val transition = try {
            LegacyIdentityMigration.plan(fresh.occurrences, before, snapshots.singleAliases, ledger, selectedOccurrences)
        } catch (_: IdentityReviewRequired) {
            identityBlocked = true
            return reject(message(1018))
        }
        val plan = IdentityReadReview(transition, fresh, snapshots, selectedOccurrences, ledger, config)
        if (transition.proposals.isNotEmpty()) {
            identityReview = plan
            return SourceReadResolution.Review
        }
        return accept(plan)
    }

    /** Abbruch, Doppelklick oder eine geänderte Auswahl dürfen keinen anderen Stand übernehmen. */
    fun resolveIdentity(
        plan: IdentityReadReview, approved: Boolean, ledger: RuleLedger, config: PrivateSyncConfiguration,
    ): SourceReadResolution {
        if (identityReview !== plan) return SourceReadResolution.Ignored
        identityReview = null
        if (!approved) return reject(message(1023))
        if (plan.original != snapshots || plan.selection != selectedOccurrences || plan.ledger != ledger || plan.config != config) {
            return reject(message(1028))
        }
        return accept(plan)
    }

    private fun reject(note: String): SourceReadResolution.Failure {
        previewError = note
        return SourceReadResolution.Failure(note)
    }

    private fun accept(plan: IdentityReadReview): SourceReadResolution {
        val transition = plan.transition
        val rows = transition.occurrences
        val fresh = if (rows == plan.preview.occurrences) plan.preview else plan.preview.copy(
            occurrences = rows, courses = SourceCourseCatalog.from(rows),
        )
        val next = snapshots.storeFresh(SavedSourceSnapshot.from(fresh, clock.instant()))
        val previous = next.previous?.let {
            it.copy(occurrences = LegacyIdentityMigration.applyConfirmed(it.occurrences, transition.aliases))
        }
        snapshots = next.copy(previous = previous, singleAliases = transition.aliases)
        identityBlocked = false
        freshReadCompletedInThisRun = true
        bindActiveSnapshot()
        browserQuery = ""
        browserFilter = SourceCourseFilter.ALL
        previewError = null
        return SourceReadResolution.Success(fresh)
    }

    /** Nur zwischen zwei gespeicherten erfolgreichen Versionen wechseln; weder Quelle lesen noch schreiben. */
    fun selectSnapshot(slot: SourceSnapshotSlot): Boolean {
        if (slot == SourceSnapshotSlot.PREVIOUS && snapshots.previous == null) return false
        snapshots = snapshots.select(slot)
        bindActiveSnapshot()
        previewError = null
        return true
    }

    /** Nur die tatsächlich aktive Version entscheidet. Eine neue Zeitspanne ist noch keine Lesung. */
    private fun bindActiveSnapshot() {
        editorSelection = emptySet()
        preview = snapshots.active?.toPreview()
        courses = preview?.courses.orEmpty()
        occurrences = preview?.occurrences.orEmpty()
        catalogLoaded = preview != null
        reconcileSelection(selectedOccurrences, restoring = false)
    }

    private val eligible: Set<SourceOccurrenceIdentity> get() = SourceBulkSelection.allSelectable(occurrences)

    fun restoreSelection(selection: Set<SourceOccurrenceIdentity>) {
        reconcileSelection(selection, restoring = true)
    }

    private fun reconcileSelection(requested: Set<SourceOccurrenceIdentity>, restoring: Boolean) {
        selectedOccurrences = requested.intersect(eligible)
        lastSelectionRemovedCount = requested.size - selectedOccurrences.size
        selectionNotice = when {
            requested.isEmpty() && (restoring || snapshots.previous == null) -> null
            restoring -> message(1001, selectedOccurrences.size, lastSelectionRemovedCount)
            else -> message(1002, selectedOccurrences.size, lastSelectionRemovedCount)
        }
    }

    private fun choose(next: Set<SourceOccurrenceIdentity>) {
        selectedOccurrences = next
        selectionNotice = null
    }

    fun toggleSelection(identity: SourceOccurrenceIdentity) {
        if (identity !in eligible) return
        choose(if (identity in selectedOccurrences) selectedOccurrences - identity else selectedOccurrences + identity)
    }

    fun selectAllOccurrences() = choose(eligible)
    fun clearSelection() = choose(emptySet())

    fun includeInSelection(identities: Set<SourceOccurrenceIdentity>) = choose(selectedOccurrences + identities.intersect(eligible))
    fun excludeFromSelection(identities: Set<SourceOccurrenceIdentity>) = choose(selectedOccurrences - identities)

    /** Gleiche zeitliche Grundlage für Anzeige, Bearbeitung und spätere Vorschau. */
    fun ruleProjection(ledger: RuleLedger) =
        GroupAttendanceRuleResolver.project(ledger, occurrences, snapshots.active?.capturedAt ?: clock.instant())

    fun materializedRules(ledger: RuleLedger): List<SyncRule> = ruleProjection(ledger).rules

    /** Nur ausgewählte, ungeklärte historische Instanzen sperren die neue Vorschau. */
    fun selectedConflicts(ledger: RuleLedger): List<SourceCalendarOccurrence> {
        val conflicts = ruleProjection(ledger).conflicts.intersect(selectedOccurrences)
        return occurrences.filter { it.identity in conflicts }
    }

    /** Sammelformular vor Öffnen zurücksetzen; vorheriger Bereich/Favoritenaktion nicht auf neue Auswahl übertragen. */
    fun prepareAttendanceEditor(selection: Set<SourceOccurrenceIdentity>, firstState: AttendanceState): Boolean {
        if (selection.isEmpty() || !eligible.containsAll(selection)) return false
        pendingAttendance = firstState
        pendingAttendanceScope = AttendanceEditScope.ALL_OCCURRENCES
        pendingEffectiveDate = ""
        pendingFavoriteAction = SourceFavoriteAction.KEEP
        editorSelection = selection.toSet()
        return true
    }

    /** Auswahl zu stabilen UID-Regeln; Einzelterminregel bewahrt Originalinstanz jeder Auswahl. */
    fun applyAttendanceRules(
        currentLedger: RuleLedger,
        selection: Set<SourceOccurrenceIdentity> = editorSelection,
        attendance: AttendanceState? = pendingAttendance,
        favoriteAction: SourceFavoriteAction = pendingFavoriteAction,
        scope: AttendanceEditScope = pendingAttendanceScope,
        effectiveDate: String = pendingEffectiveDate,
        confirmed: SourceOccurrenceIdentity? = null,
        fullSelection: Set<SourceOccurrenceIdentity> = selection,
    ): SourceAttendanceRuleResult {
        val history = AttendanceHistory(clock.instant(), occurrences, confirmed)
        val gray = attendance == AttendanceState.STOP_ATTENDING
        val single = scope == AttendanceEditScope.ONLY_THIS_OCCURRENCE
        if (gray && scope == AttendanceEditScope.ALL_OCCURRENCES) return SourceAttendanceRuleResult.Invalid(message(992))
        val anchors = occurrences.filter { it.identity in selection && it.isEligible }
        val range = SourceAttendanceScope.resolve(occurrences, selection, scope, effectiveDate)
            ?: return SourceAttendanceRuleResult.Invalid(message(295))
        if (range.isEmpty()) return SourceAttendanceRuleResult.Invalid(message(650))
        if (gray && single && range.any { it.startsAt <= history.now }) {
            if (range.size != 1 || fullSelection != selection) return SourceAttendanceRuleResult.Invalid(message(993))
            if (confirmed != range.single().identity) return SourceAttendanceRuleResult.History(range.single())
        }

        // Gruppen dürfen eigene UID-Regeln nicht übernehmen. Ein explizit gewählter Anker darf sie bearbeiten.
        val anchored = anchors.map { it.sourceUid }.toSet()
        val explicit = currentLedger.rules.map { it.sourceUid }.toSet()
        val selected = range.filter {
            (!gray || single || it.startsAt > history.now) &&
                (attendance == null || it.sourceUid in anchored || it.sourceUid !in explicit)
        }
        if (selected.isEmpty()) return SourceAttendanceRuleResult.Invalid(message(994))
        val sourceUids = selected.map(SourceCalendarOccurrence::sourceUid).toSet()
        if (attendance == null) return SourceAttendanceRuleResult.Applied(
            currentLedger, sourceUids, favoriteAction, selected.map(SourceCalendarOccurrence::identity).toSet(),
        )

        val grouped = selected.groupBy { it.sourceUid }
        val date = AttendanceEffectiveDateParser.parseOrNull(effectiveDate)
        val command = when (scope) {
            AttendanceEditScope.ALL_OCCURRENCES -> RuleEditCommand.WholeCourse(sourceUids, attendance)
            AttendanceEditScope.CURRENT_AND_FUTURE -> RuleEditCommand.FromOccurrence(
                grouped.mapValues { (_, items) -> items.minOf { it.startsAt } }, attendance,
            )
            AttendanceEditScope.SPECIFIED_AND_FUTURE -> {
                val midnight = requireNotNull(date).atStartOfDay(AttendanceHistory.zone).toInstant()
                if (gray && midnight <= history.now) {
                    RuleEditCommand.FromOccurrence(sourceUids.associateWith { history.earliest(midnight) }, attendance)
                } else RuleEditCommand.FromDate(sourceUids, date, attendance)
            }
            AttendanceEditScope.ONLY_THIS_OCCURRENCE -> RuleEditCommand.InstancesBySource(
                sourceUids, grouped.mapValues { (_, items) -> items.map { it.instanceKey }.toSet() }, attendance,
            )
        }
        if (!history.allows(command)) return SourceAttendanceRuleResult.Invalid(message(993))
        val existing = materializedRules(currentLedger).associateBy { it.sourceUid }
        val ensuredRules = sourceUids.map { existing[it] ?: SyncRule(it) }
        val nextRules = RuleLedgerEditor.apply(
            currentLedger.rules.filterNot { it.sourceUid in sourceUids } + ensuredRules, command, history,
        )

        // Gruppenzeitlinie nur für eindeutige Originaltitel der Anker. Keine künstlichen Einzelregeln.
        val uniqueTitles = occurrences.filter { it.isEligible }.groupBy { it.sourceUid }.mapValues { (_, items) ->
            items.map { it.title }.distinctBy(SourceCourseGroupKey::fromTitle).singleOrNull()?.takeIf(String::isNotBlank)
        }
        val starts = anchors.filter { uniqueTitles[it.sourceUid] != null }
            .groupBy { SourceCourseGroupKey.fromTitle(it.title) }.values.associate { items ->
                val start = if (scope == AttendanceEditScope.SPECIFIED_AND_FUTURE && date != null) {
                    date.atStartOfDay(AttendanceHistory.zone).toInstant()
                } else items.minOf { it.startsAt }
                items.first().title to if (gray) history.earliest(start) else start
            }
        val nextLedger = currentLedger.copy(
            rules = nextRules,
            groupRules = GroupAttendanceRuleEditor.apply(currentLedger.groupRules, starts.keys, command, starts, history),
        )
        return SourceAttendanceRuleResult.Applied(
            rules = nextLedger,
            sourceUids = sourceUids,
            favoriteAction = favoriteAction,
            affectedOccurrences = selected.filter { item ->
                single || item.instanceKey !in existing[item.sourceUid]?.instanceOverrides.orEmpty()
            }.map { it.identity }.toSet(),
        )
    }
}

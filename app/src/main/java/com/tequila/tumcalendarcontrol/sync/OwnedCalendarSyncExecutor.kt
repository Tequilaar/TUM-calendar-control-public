/*
 * Aufgabe: Bestätigte Differenz ausschließlich in eigenen Kalendern ausführen und stabile Zuordnungen pflegen.
 * Ein-/Ausgabe: Bestätigte Differenz, eigenes Ziel und Zuordnungen -> aktualisierte Zuordnungen/Ergebnisse.
 * Nebenwirkungen: Prüft Ziel und Termine, führt freigegebene Änderungen aus und meldet sie an Journal und Prüfpunkt-Rückrufe.
 * Nicht zuständig: Private iCal-Beschaffung, OAuth, Zielkalendererstellung, Bestätigungsoberfläche oder Titelerkennung.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState

import com.tequila.tumcalendarcontrol.i18n.message

data class OwnedCalendarRef(val target: OutputTarget, val calendarId: String, val ownershipMarker: String)

/** Termin extern gelöscht; Ausführung darf sicher zur Wiederherstellung wechseln. */
class ManagedEventMissingException : IllegalStateException()

interface OwnedCalendarGateway {
    fun verifyOwnership(calendar: OwnedCalendarRef): Boolean
    /** Jede Bereinigungsinventur benötigt einen neuen Eigentumsnachweis, auch bei leerem Ergebnis. */
    fun verifyInventoryOwnership(calendar: OwnedCalendarRef): Boolean = verifyOwnership(calendar)
    fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity): List<String>
    /** Nur ausdrücklich vollständige Bereinigung; liefert App-markierte Termin-IDs, niemals Inhalte. */
    fun findAllManagedEventIds(calendar: OwnedCalendarRef): List<String>
    /** Nur identitätsgeprüfte App-Felder lesen; unbekanntes Format ergibt null, niemals lokalen Fingerabdruck als Istwert ausgeben. */
    fun readEvent(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): DesiredCalendarEvent? = null
    /** Rücklesung mit vollständigen Zeilen in Plattformadaptern. */
    fun reminderInventory(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): ReminderInventory =
        ReminderInventory.single(checkNotNull(readEvent(calendar, eventId, identity)).reminderMinutes)

    /** Fingerabdruck der Ereignisfelder unabhängig von der Erinnerungsverwaltung. */
    fun readFingerprint(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): String? =
        readEvent(calendar, eventId, identity)?.let { SyncDiffPlanner().run { it.copy(reminderMinutes = null).fingerprint() } }
    fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String
    fun update(calendar: OwnedCalendarRef, eventId: String, event: DesiredCalendarEvent)
    /** Löschergebnis beschreibt nur diese Anfrage; keine Inhalte/IDs an Oberfläche oder Datenbank. */
    fun remove(calendar: OwnedCalendarRef, eventId: String): ManagedEventRemovalOutcome
    /** Präzise Löschung mit dem unmittelbar vor dem Aufruf bestätigten privaten Marker. */
    fun removeChecked(calendar: OwnedCalendarRef, eventId: String, expectedKey: String?): ManagedEventRemovalOutcome =
        remove(calendar, eventId)
    /**
     * Ein Lesedurchlauf über alle App-markierten Termine des eigenen Ziels (Identitätsschlüssel -> Einträge), damit die
     * Ausgabe nicht je Termin suchen und lesen muss. null = nicht unterstützt; dann gelten die Einzelabfragen.
     */
    fun snapshotManagedEvents(calendar: OwnedCalendarRef): Map<String, List<ManagedEventSnapshot>>? = null
}

/** Gelesener Zustand eines App-markierten Termins; content=null bei unbekanntem Format (gilt dann als geändert). */
data class ManagedEventSnapshot(
    val eventId: String, val content: ManagedEventContent?,
    val reminders: ReminderInventory = ReminderInventory.single(content?.reminderMinutes),
)

/** Vergleichbare Inhalte ohne Identität; Identität kommt aus dem Schlüssel des Durchlaufs. */
data class ManagedEventContent(
    val title: String, val startsAt: java.time.Instant, val endsAt: java.time.Instant, val state: AttendanceState, val location: String,
    /** Gelesene Erinnerung in Minuten (null = keine); nur bei verwalteten Erinnerungen verglichen. */
    val reminderMinutes: Int? = null,
) {
    fun toEvent(identity: ManagedEventIdentity) = DesiredCalendarEvent(identity, title, startsAt, endsAt, state, location, reminderMinutes)
}

/** 404/410 bedeutet vorherige Abwesenheit, nicht eine erfolgreiche Löschung dieses Aufrufs. */
enum class ManagedEventRemovalOutcome { REMOVED_NOW, ALREADY_ABSENT }

/** Bereinigungsnachweis je Ziel ohne private Daten; remaining=null bedeutet gescheiterte Nachprüfung. */
data class ManagedCleanupSummary(
    val mappedCandidateCount: Int,
    val recoveredCandidateCount: Int,
    val requestedCount: Int,
    val removedNowCount: Int,
    val alreadyAbsentCount: Int,
    val failedCount: Int,
    val remainingManagedCount: Int?,
    val unverifiedCount: Int = 0,
)

/** Bereinigte Fehlerklassen ermöglichen sichere Wiederaufnahme; keine HTTP-Antworten, Token oder Konten speichern. */
enum class TargetFailureCode {
    GOOGLE_AUTHORIZATION_EXPIRED,
}

data class TargetSyncResult(
    val target: OutputTarget,
    val mappings: List<StoredEventMapping>,
    val changes: List<SyncChange>,
    val failureSummary: String? = null,
    val failureCode: TargetFailureCode? = null,
    /** Alter App-markierter Termin ohne Zuordnung ausdrücklich gelöscht; Inhalt und Identität nicht speichern. */
    val recoveredRemovalCount: Int = 0,
    /** Nur separater Bereinigungspfad; Zielzählwerte ohne Termin-IDs oder Inhalte. */
    val cleanupSummary: ManagedCleanupSummary? = null,
    val restoredMissingCount: Int = 0,
    val failedCount: Int = 0,
    /** Wegen Anhaltens nicht bearbeitete Termine; eine erneute Ausgabe setzt dort fort. */
    val skippedCount: Int = 0,
    val unverifiedCount: Int = 0,
    val revisedChanges: List<SyncChange>? = null,
)

/** Bereinigungsbereich separat wählen; normale Ausgabe erzeugt ihn niemals. */
sealed interface ManagedEventCleanupScope {
    data object AllManagedEvents : ManagedEventCleanupScope
    data class SelectedIdentities(
        val identities: Set<ManagedEventIdentity>,
        val byTarget: Map<OutputTarget, Set<ManagedEventIdentity>> = emptyMap(),
        val startsOn: java.time.LocalDate? = null,
        val endsOn: java.time.LocalDate? = null,
    ) : ManagedEventCleanupScope {
        fun forTarget(target: OutputTarget): Set<ManagedEventIdentity> = if (byTarget.isEmpty()) identities else byTarget[target].orEmpty()
    }
}

/** Bei Eigentumsfehler null Schreibaktionen; Zuordnung ausschließlich nach Ziel, UID und Originalinstanz. */
class OwnedCalendarSyncExecutor(private val planner: SyncDiffPlanner = SyncDiffPlanner()) {
    fun execute(
        calendar: OwnedCalendarRef,
        desired: List<DesiredCalendarEvent>,
        storedMappings: List<StoredEventMapping>,
        gateway: OwnedCalendarGateway,
        control: WriteControl = WriteControl(),
        onCheckpoint: (List<StoredEventMapping>) -> Unit = {},
    ): TargetSyncResult {
        val target = calendar.target
        fun rejected(note: String?, failed: Int = 0, code: TargetFailureCode? = null) =
            TargetSyncResult(target, storedMappings, emptyList(), note, code, failedCount = failed, skippedCount = desired.size - failed)
        if (desired.isEmpty() || control.halted) return rejected(null)
        if (desired.distinctBy { it.identity }.size != desired.size || desired.distinctBy { it.identity.opaqueKey() }.size != desired.size) {
            return rejected(message(99), desired.size)
        }
        if (desired.any { it.legacySingle } && control.approved == null) return rejected(message(1011), desired.size)
        val actual = try {
            if (storedMappings.ambiguousFor(calendar) || !gateway.verifyOwnership(calendar)) return rejected(message(98), desired.size)
            WriteInspection.inspect(calendar, desired, gateway, control, planner, storedMappings)
        } catch (_: IdentityReviewRequired) {
            return rejected(message(1011)).copy(unverifiedCount = desired.size)
        } catch (_: WritePaused) {
            return rejected(null)
        } catch (error: Exception) {
            return rejected(error.googleSafeSummary(message(989)), desired.size, error.targetFailureCode())
        }
        if (actual.any { it.reminders?.conflict == true }) {
            control.block()
            return rejected(message(1042)).copy(revisedChanges = actual)
        }
        if (!WriteInspection.agrees(target, actual, control)) {
            control.block()
            return rejected(message(965)).copy(revisedChanges = actual)
        }

        val next = storedMappings.filter { it.belongsTo(calendar) }.associateBy { it.identity }.toMutableMap()
        val others = storedMappings.filterNot { it.belongsTo(calendar) }
        val completed = mutableListOf<SyncChange>()
        val sequence = (storedMappings.maxOfOrNull { it.confirmation?.sequence ?: 0L } ?: 0L) + 1
        if (sequence == Long.MAX_VALUE) return rejected(message(967))
        var restored = 0
        var failed = 0
        var pending = 0
        var processed = 0
        var note: String? = null
        var code: TargetFailureCode? = null
        for ((index, event) in desired.withIndex()) {
            if (control.halted) break
            val change = actual[index]
            val request = if (change.reminders == null) event else event.copy(reminderDelta = change.reminders)
            var affected: String? = null
            val id: String
            val receipt: ReminderReceipt?
            // Vorbereitung und externer Aufruf sind getrennt. Bei unklarem Ausgang nie blind erneut erstellen.
            if (change.type != SyncChangeType.KEEP) {
                try {
                    control.beforeMutation(calendar, change)
                } catch (_: Exception) {
                    note = message(967)
                    control.block()
                    break
                }
            }
            try {
                control.guard()
                id = when (change.type) {
                    SyncChangeType.CREATE -> gateway.create(calendar, request).also { check(it.isNotBlank()) }
                    SyncChangeType.UPDATE -> checkNotNull(change.targetEventId).also { gateway.update(calendar, it, request) }
                    SyncChangeType.KEEP -> checkNotNull(change.targetEventId)
                    SyncChangeType.REMOVE -> error(message(99))
                }
                affected = id
                receipt = change.reminders?.let { delta ->
                    val inventory = if (!delta.changed) delta.before else {
                        control.guard()
                        gateway.reminderInventory(calendar, id, event.identity)
                    }
                    delta.confirm(inventory)
                }
            } catch (error: Exception) {
                val partialId = (error as? ReminderIncomplete)?.eventId ?: affected
                if (partialId != null) {
                    // Ereignis bereits geschrieben. Journal offen lassen, keine unbestätigte Erinnerung übernehmen.
                    val partial = OutputConfirmation(sequence, event.reminderMinutes, pending = true)
                    next[event.identity] = StoredEventMapping(target, event.identity, partialId, "", calendar.calendarId,
                        event.copy(legacySingle = false), partial)
                    completed += change.copy(targetEventId = partialId, legacyReview = null, reminders = null)
                    note = if (runCatching { onCheckpoint(others + next.values) }.isSuccess) message(1040) else message(1043)
                    pending++
                    processed++
                    control.block()
                    break
                }
                code = error.targetFailureCode()
                val definite = error is ManagedEventMissingException || error is SecurityException ||
                    (error is GoogleCalendarRequestException && error.statusCode in setOf(400, 401, 403, 404, 410, 412))
                if (definite) {
                    failed++
                    if (runCatching { control.settled(calendar, event.identity) }.isFailure) control.block()
                    note = error.googleSafeSummary(message(96, target.safeLabel()))
                } else {
                    pending++
                    control.block()
                    note = message(967)
                }
                processed++
                break
            }
            if (change.type == SyncChangeType.CREATE && event.identity in next) restored++
            val previous = next[event.identity]
            val evidence = receipt ?: previous?.takeIf { it.targetEventId == id }?.confirmation?.receipt
            val confirmation = OutputConfirmation(sequence, event.reminderMinutes, evidence)
            next[event.identity] = StoredEventMapping(target, event.identity, id, planner.run { event.fingerprint() },
                calendar.calendarId, event.copy(legacySingle = false), confirmation)
            completed += change.copy(targetEventId = id, legacyReview = null)
            processed++
            // Der externe Erfolg bleibt genau einmal gezählt, auch wenn der lokale Prüfpunkt scheitert.
            try {
                if (event.legacySingle) StandaloneIdentity.verify(calendar, gateway, control, event, id, planner)
                onCheckpoint(others + next.values)
                control.settled(calendar, event.identity)
            } catch (_: Exception) {
                if (event.legacySingle) {
                    if (previous == null) next.remove(event.identity) else next[event.identity] = previous
                }
                pending++
                note = message(967)
                control.block()
            }
            control.report(target, processed, desired.size)
        }
        return TargetSyncResult(target, if (completed.isEmpty()) storedMappings else others + next.values, completed, note, code,
            restoredMissingCount = restored, failedCount = failed, skippedCount = desired.size - processed, unverifiedCount = pending)
    }

    /** Die normale Ausgabe kennt diesen gesondert bestätigten Löschpfad nicht. */
    fun rollback(
        calendar: OwnedCalendarRef,
        storedMappings: List<StoredEventMapping>,
        gateway: OwnedCalendarGateway,
        scope: ManagedEventCleanupScope = ManagedEventCleanupScope.AllManagedEvents,
        expected: CleanupInventory? = null,
    ): TargetSyncResult = VerifiedCleanup.run(calendar, storedMappings, gateway, scope, expected)
}

internal fun OutputTarget.safeLabel(): String = when (this) {
    OutputTarget.LOCAL_CALENDAR -> message(89)
    OutputTarget.GOOGLE_CALENDAR -> message(90)
}

/** Speicher-Gateway nur für Unit-Tests; simuliert Schreiben, keinen echten Calendar Provider. */
class FakeOwnedCalendarGateway(
    private val ownedCalendarIds: Set<String>,
    private val recoveredIds: Map<ManagedEventIdentity, List<String>> = emptyMap(),
    private val allManagedIds: List<String> = emptyList(),
    private val removalOutcomes: Map<String, ManagedEventRemovalOutcome> = emptyMap(),
    private val failedRemovalIds: Set<String> = emptySet(),
    private val retainedAfterRemovalIds: Set<String> = emptySet(),
) : OwnedCalendarGateway {
    val operations = mutableListOf<String>()
    private var nextId = 1
    private val currentManagedIds = allManagedIds.toMutableSet()
    private val currentRecoveredIds = recoveredIds.mapValues { (_, ids) -> ids.toMutableSet() }.toMutableMap()
    private val generated = mutableMapOf<Pair<String, ManagedEventIdentity>, String>()
    private val eventValues = mutableMapOf<Pair<String, String>, DesiredCalendarEvent>()
    private val inventories = mutableMapOf<Pair<String, String>, ReminderInventory>()
    override fun reminderInventory(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity) =
        inventories[calendar.calendarId to eventId] ?: super.reminderInventory(calendar, eventId, identity)

    private fun store(calendar: OwnedCalendarRef, id: String, event: DesiredCalendarEvent) {
        val key = calendar.calendarId to id
        val delta = event.reminderDelta
        val after = delta?.after ?: inventories[key] ?: ReminderInventory.single(event.reminderMinutes)
        inventories[key] = if (calendar.target == OutputTarget.LOCAL_CALENDAR && delta?.inserted != null) {
            after.copy(rows = after.rows.map { if (it == delta.inserted) it.copy(id = nextId++.toLong()) else it })
        } else after
        eventValues[key] = event.copy(reminderDelta = null)
    }

    override fun verifyOwnership(calendar: OwnedCalendarRef): Boolean = calendar.calendarId in ownedCalendarIds && calendar.ownershipMarker == "tum-calendar-control"
    override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity): List<String> = (currentRecoveredIds[identity].orEmpty() + listOfNotNull(generated[calendar.calendarId to identity])).distinct()
    override fun findAllManagedEventIds(calendar: OwnedCalendarRef): List<String> = (currentManagedIds + generated.filterKeys { it.first == calendar.calendarId }.values).distinct()
    override fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String = "${calendar.target.name.lowercase()}-${nextId++}".also { operations += "create:$it"; generated[calendar.calendarId to event.identity] = it; store(calendar, it, event) }
    override fun update(calendar: OwnedCalendarRef, eventId: String, event: DesiredCalendarEvent) { operations += "update:$eventId"; store(calendar, eventId, event) }
    override fun readEvent(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): DesiredCalendarEvent? = eventValues[calendar.calendarId to eventId]
    override fun readFingerprint(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): String? = eventValues[calendar.calendarId to eventId]?.let { SyncDiffPlanner().run { it.copy(reminderMinutes = null).fingerprint() } }
    override fun remove(calendar: OwnedCalendarRef, eventId: String): ManagedEventRemovalOutcome {
        operations += "remove:$eventId"
        check(eventId !in failedRemovalIds) { message(105) }
        val outcome = removalOutcomes[eventId] ?: ManagedEventRemovalOutcome.REMOVED_NOW
        if (outcome == ManagedEventRemovalOutcome.REMOVED_NOW && eventId !in retainedAfterRemovalIds) {
            currentManagedIds.remove(eventId)
            currentRecoveredIds.values.forEach { ids -> ids.remove(eventId) }
            generated.entries.removeAll { it.key.first == calendar.calendarId && it.value == eventId }
        }
        return outcome
    }
}

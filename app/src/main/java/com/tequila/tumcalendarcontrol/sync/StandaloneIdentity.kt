/*
 * Aufgabe: Unveränderliche Quellschlüssel und Marker von Einzelterminen unterscheiden.
 * Ein-/Ausgabe: Gewählte Termine und markiertes Zielinventar -> eindeutige Identität oder Sperre.
 * Nebenwirkungen: Die Nachprüfung liest den bestätigten Zieltermin und dessen Marker über das Gateway.
 * Nicht zuständig: Quellabgleich, Ausgabe, Bereinigung oder Speicherung.
 */
package com.tequila.tumcalendarcontrol.sync

/** Neue Einzeltermine behalten diesen Schlüssel auch nach einer Verlegung. */
internal const val SINGLE_KEY = "single:v1"

internal class IdentityReviewRequired : IllegalStateException()

/** Flüchtiger Beleg für genau die bestätigte Vorschau. Wird nicht in Regelbestand oder Protokoll übernommen. */
data class LegacyTargetEvidence(val content: ManagedEventContent, val restoreMapping: Boolean)

internal object StandaloneIdentity {
    /**
     * Alte Hashes sind nicht umkehrbar. Kein Anlegen, wenn unbekannte Marker eine frühere Ausgabe
     * enthalten könnten. Eine abweichende Kalender- oder Termin-ID wird nie bloß anhand der UID ersetzt.
     */
    fun checkInventory(
        calendar: OwnedCalendarRef, desired: List<DesiredCalendarEvent>,
        mappings: List<StoredEventMapping>, snapshot: Map<String, List<ManagedEventSnapshot>>?,
    ) {
        val singles = desired.filter { it.legacySingle || it.identity.instanceKey == SINGLE_KEY }
        if (singles.isEmpty()) return
        if (snapshot == null) throw IdentityReviewRequired()
        val singleUids = singles.mapTo(mutableSetOf()) { it.identity.sourceUid }
        if (singleUids.size != singles.size || mappings.any {
                it.target == calendar.target && it.identity.sourceUid in singleUids && !it.belongsTo(calendar)
            }) throw IdentityReviewRequired()
        val known = mappings.filter { it.belongsTo(calendar) }
        val byUid = known.groupBy { it.identity.sourceUid }
        val byKey = known.associateBy { it.identity.opaqueKey() }
        val requested = desired.mapTo(mutableSetOf()) { it.identity.opaqueKey() }
        val orphan = snapshot.keys.any { it !in byKey && it !in requested }
        val ids = mutableSetOf<String>()
        for ((key, entries) in snapshot) {
            val row = entries.singleOrNull() ?: throw IdentityReviewRequired()
            if (row.eventId.isBlank() || !ids.add(row.eventId)) throw IdentityReviewRequired()
            val mapped = byKey[key]
            if (mapped != null && mapped.targetEventId != row.eventId) throw IdentityReviewRequired()
        }
        for (event in singles) {
            val identity = event.identity
            val previous = byUid[identity.sourceUid].orEmpty()
            val row = snapshot[identity.opaqueKey()]?.singleOrNull()
            if (previous.any { it.identity != identity } ||
                orphan || (row == null && previous.isNotEmpty()) ||
                (event.legacySingle && identity.copy(instanceKey = SINGLE_KEY).opaqueKey() in snapshot) ||
                (row != null && row.content == null)
            ) throw IdentityReviewRequired()
        }
    }

    /** Nach der Ausgabe erneut den aktuellen Besitzer, den Marker, die genaue ID und die Sollfelder prüfen. */
    fun verify(
        calendar: OwnedCalendarRef, gateway: OwnedCalendarGateway, control: WriteControl,
        event: DesiredCalendarEvent, id: String, planner: SyncDiffPlanner,
    ) {
        control.guard()
        check(gateway.verifyInventoryOwnership(calendar))
        control.guard()
        check(gateway.findEventIdsByIdentity(calendar, event.identity) == listOf(id))
        control.guard()
        val actual = checkNotNull(gateway.readEvent(calendar, id, event.identity))
        check(actual.identity == event.identity && planner.run { actual.copy(reminderMinutes = null).fingerprint() == event.copy(reminderMinutes = null).fingerprint() })
        control.guard()
        check(gateway.findEventIdsByIdentity(calendar, event.identity.copy(instanceKey = SINGLE_KEY)).isEmpty())
    }
}

/*
 * Aufgabe: Tatsächliche Änderungen vor der ersten Mutation für ein konkretes Ziel bestimmen.
 * Ein-/Ausgabe: Solltermine und verifiziertes Gateway -> eindeutige Änderungen mit aktuellen Ziel-IDs.
 * Nebenwirkungen: Nur Leseabfragen über das Gateway, abbrechbar zwischen Aufrufen.
 * Nicht zuständig: Zielanlage, Schreiben, Bestätigungsdialog oder Speichern.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

internal object WriteInspection {
    fun inspect(
        calendar: OwnedCalendarRef,
        desired: List<DesiredCalendarEvent>,
        gateway: OwnedCalendarGateway,
        control: WriteControl,
        planner: SyncDiffPlanner,
        mappings: List<StoredEventMapping>,
    ): List<SyncChange> {
        control.guard()
        // Nur ein explizites null erlaubt den Einzelweg. Ein abgebrochener Seitenabruf ist kein leerer Kalender.
        val snapshot = gateway.snapshotManagedEvents(calendar)
        StandaloneIdentity.checkInventory(calendar, desired, mappings, snapshot)
        // Eine wiederverwendete Ereignis-ID darf nicht unbemerkt zu einer anderen Identität wechseln.
        val bound = mappings.filter { it.belongsTo(calendar) }.associateBy { it.targetEventId }
        val known = bound.mapValues { it.value.identity }
        snapshot?.forEach { (key, rows) ->
            rows.forEach { row -> known[row.eventId]?.let { check(it.opaqueKey() == key) } }
        }
        val seen = mutableSetOf<String>()
        return desired.map { event ->
            control.guard()
            val found = snapshot?.get(event.identity.opaqueKey()).orEmpty()
            val ids = if (snapshot != null) found.map { it.eventId } else gateway.findEventIdsByIdentity(calendar, event.identity)
            check(ids.size <= 1) { message(99) }
            val id = ids.singleOrNull() ?: return@map SyncChange(SyncChangeType.CREATE, event.identity, reminders = event.newReminders(calendar.target))
            check(id.isNotBlank() && seen.add(id) && (known[id] == null || known[id] == event.identity))
            control.guard()
            val actual = when {
                snapshot != null -> found.single().content?.let {
                    planner.run { it.toEvent(event.identity).copy(reminderMinutes = null).fingerprint() }
                }
                else -> gateway.readFingerprint(calendar, id, event.identity)
            }
            val reminders = event.reminderMinutes?.let {
                control.guard()
                val inventory = if (snapshot != null) found.single().reminders
                    else gateway.reminderInventory(calendar, id, event.identity)
                planReminders(calendar.target, it, inventory, bound[id]?.confirmation?.receipt)
            }
            val unchanged = actual == planner.run { event.copy(reminderMinutes = null).fingerprint() }
            val type = if (unchanged && reminders?.changed != true) SyncChangeType.KEEP else SyncChangeType.UPDATE
            val proof = if (event.legacySingle) LegacyTargetEvidence(checkNotNull(found.single().content), id !in known) else null
            SyncChange(type, event.identity, id, proof, reminders)
        }.also { control.guard() }
    }

    /** Auch ein gleich großer, aber anderer Eingriff erfordert eine neue Vorschau. */
    fun agrees(target: OutputTarget, actual: List<SyncChange>, control: WriteControl): Boolean {
        val approved = control.approved ?: return actual.none { it.legacyReview != null || it.reminders?.risk == true }
        val expected = approved[target] ?: return false
        return expected.size == actual.size && expected.associateBy { it.identity } == actual.associateBy { it.identity }
    }
}

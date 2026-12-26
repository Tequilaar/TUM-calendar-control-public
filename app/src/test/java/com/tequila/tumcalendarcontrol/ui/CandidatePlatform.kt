/*
 * Aufgabe: Vollständige Zielbestände für den Abgleich von Vorschau und Ausführung simulieren.
 * Ein-/Ausgabe: Zwei getrennte Testkalender und bestätigte Aufträge -> Inventar, Aufrufspur und Zuordnungen.
 * Nebenwirkungen: Ausschließlich Arbeitsspeicher der Tests, einschließlich serialisierter Prüfpunkte.
 * Nicht zuständig: Echte Konten, Provider, Kalenderanlage oder Entscheidung über Schreibumfang und Freigabe.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.sync.*

/** Gleiche Ereignis-IDs an verschiedenen Zielen sind absichtlich möglich. */
internal class CandidatePlatform : SyncPlatform, WriteJournal {
    val config = PrivateSyncConfiguration(localCalendarId = "fixture-local", googleCalendarId = "fixture-secondary")
    val targets = OutputTarget.entries.associateWith { target ->
        Calendar(OwnedCalendarRef(target, config.calendarIdFor(target), AppOwnedCalendarContract.OWNERSHIP_MARKER))
    }
    val prepared = mutableListOf<OutputTarget>()
    private var encoded: String? = null
    val mappings get() = RuleLedgerCodec.decode(encoded).mappings
    override val journal: WriteJournal get() = this
    private var pending: PendingWrite? = null

    override fun read() = pending

    override fun replace(expected: PendingWrite?, value: PendingWrite?) {
        check(expected == pending)
        pending = value
    }

    override fun checkStorage(configuration: PrivateSyncConfiguration, mappings: List<StoredEventMapping>) {
        check(configuration == config && mappings.size == this.mappings.size && mappings.toSet() == this.mappings.toSet())
    }

    override fun checkpoint(expected: List<StoredEventMapping>, next: List<StoredEventMapping>) {
        checkStorage(config, expected)
        encoded = RuleLedgerCodec.encode(RuleLedger(mappings = next))
        checkStorage(config, next)
    }

    override fun save(expected: PrivateSyncConfiguration, next: PrivateSyncConfiguration) =
        error("Keine Änderung der Zielbindung erlaubt")

    override fun prepare(
        target: OutputTarget, configuration: PrivateSyncConfiguration, token: String?,
        control: WriteControl, beforeCreate: (() -> Unit)?,
    ): PreparedTarget {
        check(configuration == config && beforeCreate == null && !control.halted)
        prepared += target
        val calendar = targets.getValue(target)
        return PreparedTarget(CalendarTargetResolution.Success(calendar.ref), calendar)
    }

    data class Row(val id: String, val event: DesiredCalendarEvent, val reminders: ReminderInventory)

    /** Das Inventar entsteht ausschließlich aus den empfangenen Mutationen, nie aus der Vorschau. */
    class Calendar(val ref: OwnedCalendarRef) : OwnedCalendarGateway {
        private var next = 0
        private var reminderId = 100L
        private val records = mutableMapOf<String, Row>()
        val rows: List<Row> get() = records.values.toList()
        val mutations = mutableListOf<Pair<SyncChangeType, ManagedEventIdentity>>()
        var snapshots = 0
            private set

        fun row(uid: String) = rows.single { it.event.identity.sourceUid == uid }

        fun setPersonalReminder(uid: String, minutes: Int) {
            val row = row(uid)
            val personal = ReminderRow(minutes, id = if (ref.target == OutputTarget.LOCAL_CALENDAR) ++reminderId else null)
            records[row.id] = row.copy(reminders = ReminderInventory(listOf(personal)))
        }

        override fun verifyOwnership(calendar: OwnedCalendarRef) = calendar == ref

        override fun snapshotManagedEvents(calendar: OwnedCalendarRef): Map<String, List<ManagedEventSnapshot>> {
            check(calendar == ref)
            snapshots++
            return rows.groupBy({ it.event.identity.opaqueKey() }, { row ->
                val item = row.event
                val fields = ManagedEventContent(item.title, item.startsAt, item.endsAt, item.attendanceState, item.location)
                ManagedEventSnapshot(row.id, fields, row.reminders)
            })
        }

        override fun findAllManagedEventIds(calendar: OwnedCalendarRef) = records.keys.toList().also { check(calendar == ref) }

        override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity) =
            rows.filter { it.event.identity == identity }.map { it.id }.also { check(calendar == ref) }

        private fun checked(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity) =
            records.getValue(eventId).also { check(calendar == ref && it.event.identity == identity) }

        override fun readEvent(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity) =
            checked(calendar, eventId, identity).event

        override fun reminderInventory(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity) =
            checked(calendar, eventId, identity).reminders

        /** Nur die angeforderte Differenz anwenden. Unverwaltete Erinnerungen bleiben am Ereignis. */
        private fun store(id: String, item: DesiredCalendarEvent, previous: ReminderInventory) {
            val delta = item.reminderDelta
            val inventory = if (delta == null) previous else {
                check(previous.canonical() == delta.before)
                delta.after.copy(rows = delta.after.rows.map { row ->
                    if (ref.target == OutputTarget.LOCAL_CALENDAR && row == delta.inserted) row.copy(id = ++reminderId) else row
                })
            }
            records[id] = Row(id, item.copy(reminderDelta = null, reminderMinutes = null), inventory)
        }

        override fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String {
            check(calendar == ref)
            val id = "row-${++next}"
            mutations += SyncChangeType.CREATE to event.identity
            store(id, event, ReminderInventory(useDefault = ref.target == OutputTarget.GOOGLE_CALENDAR))
            return id
        }

        override fun update(calendar: OwnedCalendarRef, eventId: String, event: DesiredCalendarEvent) {
            val before = checked(calendar, eventId, event.identity)
            mutations += SyncChangeType.UPDATE to event.identity
            store(eventId, event, before.reminders)
        }

        override fun remove(calendar: OwnedCalendarRef, eventId: String): ManagedEventRemovalOutcome =
            error("Löschen ohne bestätigte Identität")

        override fun removeChecked(calendar: OwnedCalendarRef, eventId: String, expectedKey: String?): ManagedEventRemovalOutcome {
            val identity = records.getValue(eventId).event.identity
            check(calendar == ref && identity.opaqueKey() == expectedKey)
            mutations += SyncChangeType.REMOVE to identity
            records.remove(eventId)
            return ManagedEventRemovalOutcome.REMOVED_NOW
        }
    }
}

/*
 * Aufgabe: Bestätigte Ausgabestände für Widgets, Kurznamen und Live-Hinweise auswählen.
 * Ein-/Ausgabe: Aktuelle Zielbindungen, Ledger und offener Prüfschritt -> eindeutige Termine und Prüfhinweis.
 * Nebenwirkungen: Liest app-private Daten, keine Kalenderabfrage.
 * Nicht zuständig: Ausgabe, Reparatur und plattformspezifische Darstellung.
 */
package com.tequila.tumcalendarcontrol.widget

import android.content.Context
import com.tequila.tumcalendarcontrol.sync.ManagedEventIdentity
import com.tequila.tumcalendarcontrol.sync.OutputTarget
import com.tequila.tumcalendarcontrol.sync.PendingWrite
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfiguration
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfigurationStore
import com.tequila.tumcalendarcontrol.sync.RuleLedgerPreferences
import com.tequila.tumcalendarcontrol.sync.StoredEventMapping
import com.tequila.tumcalendarcontrol.sync.WriteRecoveryJournal
import com.tequila.tumcalendarcontrol.sync.boundTo
import com.tequila.tumcalendarcontrol.sync.calendarIdFor
import com.tequila.tumcalendarcontrol.sync.hasConflict
import com.tequila.tumcalendarcontrol.sync.opaqueKey

internal data class ConfirmedSchedule(val events: List<WidgetEvent>, val needsReview: Boolean) {
    companion object {
        val unavailable = ConfirmedSchedule(emptyList(), true)

        /** Nicht mit einer zweiten, älteren Liste aus dem UI oder einer anderen Bindung mischen. */
        fun read(
            app: Context,
            configuration: () -> PrivateSyncConfiguration = { PrivateSyncConfigurationStore(app).load() },
        ): ConfirmedSchedule = runCatching {
            val journal = WriteRecoveryJournal(app)
            val before = journal.read()
            val config = configuration()
            val mappings = RuleLedgerPreferences(app).load().mappings
            check(before == journal.read())
            select(mappings, config, before)
        }.getOrDefault(unavailable)

        fun select(
            mappings: List<StoredEventMapping>, config: PrivateSyncConfiguration, pending: PendingWrite?,
        ): ConfirmedSchedule {
            val invalid = OutputTarget.entries.filter { mappings.hasConflict(it, config) }.toSet()
            val bound = mappings.boundTo(config).filterNot { it.target in invalid }
            val open = pending?.takeIf {
                it.calendar == null || ManagedEventIdentity(config.calendarIdFor(it.target), it.target.name).opaqueKey() == it.calendar
            }
            return resolve(bound, open, invalid.isNotEmpty())
        }

        /** Die Reihenfolge stammt aus serialisierten Prüfpunkten, weder aus der Gerätezeit noch aus der Liste. */
        fun resolve(rows: List<StoredEventMapping>, open: PendingWrite? = null, blocked: Boolean = false): ConfirmedSchedule {
            var review = blocked || open != null
            val events = rows.groupBy { it.identity }.mapNotNull { (identity, versions) ->
                val uncertain = open?.event == identity.opaqueKey() || versions.any {
                    it.confirmation?.pending == true || it.writtenEvent?.identity != identity ||
                        open != null && open.event == null && open.target == it.target
                }
                val sequence = versions.maxOf { it.confirmation?.sequence ?: 0L }
                val choices = versions.filter { (it.confirmation?.sequence ?: 0L) == sequence }
                    .mapNotNull { it.writtenEvent }
                    .map { event ->
                        WidgetEvent("${identity.sourceUid}|${identity.instanceKey}", identity.sourceUid,
                            event.title, event.startsAt, event.endsAt, event.attendanceState, event.location)
                    }.distinct()
                if (uncertain || choices.size != 1) {
                    review = true
                    null
                } else choices.single()
            }
            return ConfirmedSchedule(events.sortedWith(compareBy(WidgetEvent::startsAt, WidgetEvent::key)), review)
        }
    }
}

/*
 * Aufgabe: Eigene protokollierte Termine lesend um Titel/Zeiten für Kurs-/Datumsbereinigung ergänzen.
 * Ein-/Ausgabe: Eigene Zielreferenzen und Zuordnungen -> verfügbare Titel-/Zeitangaben zur Bereinigung.
 * Nebenwirkungen: Nur lesender Zugriff auf verifizierte eigene Zieltermine.
 * Nicht zuständig: Fremde Kalender, Übernahme anhand von Titeln, Bereinigungsausführung oder automatischer Start.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

data class CleanupCatalogReadResult(val mappings: List<StoredEventMapping>, val checkedCount: Int, val failedCount: Int)

object ManagedCleanupCatalog {
    fun read(mappings: List<StoredEventMapping>, bindings: List<TargetBinding>): CleanupCatalogReadResult {
        var checked = 0
        var failed = 0
        val next = mappings.map { mapping ->
            if (bindings.none { it.calendar.target == mapping.target }) return@map mapping
            val binding = bindings.singleOrNull { mapping.belongsTo(it.calendar) }
            if (binding == null) {
                if (mapping.calendarId.isNullOrBlank() || bindings.count { mapping.belongsTo(it.calendar) } > 1) failed++
                return@map mapping
            }
            runCatching {
                check(binding.gateway.verifyOwnership(binding.calendar))
                val ids = binding.gateway.findEventIdsByIdentity(binding.calendar, mapping.identity)
                if (ids.isEmpty()) { checked += 1; return@runCatching mapping }
                check(ids.size == 1)
                val actual = binding.gateway.readEvent(binding.calendar, ids.single(), mapping.identity)
                    ?: error(message(88))
                checked += 1
                check(actual.identity == mapping.identity)
                check(mappings.none { it !== mapping && it.belongsTo(binding.calendar) && it.targetEventId == ids.single() })
                val sameEvent = mapping.targetEventId == ids.single() &&
                    mapping.writtenEvent?.copy(reminderMinutes = null) == actual.copy(reminderMinutes = null)
                if (sameEvent) mapping else mapping.copy(targetEventId = ids.single(), writtenEvent = actual, confirmation = null)
            }.getOrElse { failed += 1; mapping }
        }
        return CleanupCatalogReadResult(next, checked, failed)
    }
}

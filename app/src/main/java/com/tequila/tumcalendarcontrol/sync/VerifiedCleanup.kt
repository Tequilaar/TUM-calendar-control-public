/*
 * Aufgabe: Bereinigung auf eine geprüfte Menge von Ereignissen pro Ziel begrenzen.
 * Ein-/Ausgabe: Kalender, Zuordnungen und Auswahl -> Inventar oder einzeln geprüfte Ergebnisse.
 * Nebenwirkungen: Nur nach Bestätigung über das gegebene Gateway löschen, danach lesend prüfen.
 * Nicht zuständig: Zielanlage, normale Ausgabe oder Wiederherstellung fremder Einträge.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message
import java.time.ZoneId

/** Nur im Speicher bis zur Bestätigung. Auch ein ID-Wechsel macht ein altes Inventar ungültig. */
data class CleanupInventory(
    val calendar: OwnedCalendarRef,
    val byKey: Map<String, String>,
    val tracked: Map<String, StoredEventMapping>,
) {
    val count: Int get() = (byKey.keys + tracked.keys).size
}

internal object VerifiedCleanup {
    /** Vor und nach der Löschung dieselben Identitäten abfragen. Keine Auswahl nach einer alten Ereignis-ID. */
    fun inspect(
        calendar: OwnedCalendarRef,
        stored: List<StoredEventMapping>,
        gateway: OwnedCalendarGateway,
        scope: ManagedEventCleanupScope,
    ): CleanupInventory {
        check(!stored.ambiguousFor(calendar) && gateway.verifyInventoryOwnership(calendar))
        val filter = scope as? ManagedEventCleanupScope.SelectedIdentities
        val selected = filter?.forTarget(calendar.target)
        val rows = stored.filter { it.belongsTo(calendar) && (selected == null || it.identity in selected) }
        val mapped = rows.associateBy { it.identity.opaqueKey() }
        check(mapped.size == rows.size)
        val knownKeys = stored.filter { it.belongsTo(calendar) }.associate { it.targetEventId to it.identity.opaqueKey() }
        val found = linkedMapOf<String, String>()
        fun match(key: String, id: String) {
            check(id.isNotBlank() && (knownKeys[id] == null || knownKeys[id] == key) && found.put(key, id) == null)
        }
        if (selected == null) {
            val snapshot = gateway.snapshotManagedEvents(calendar)
            if (snapshot != null) {
                for ((key, entries) in snapshot) {
                    check(key.isManagedKey() && entries.size == 1)
                    match(key, entries.single().eventId)
                }
            } else {
                // Ältere Gateways ohne Sammelabfrage: je Identität abgleichen, einschließlich geänderter IDs.
                val ids = gateway.findAllManagedEventIds(calendar)
                check(ids.toSet().size == ids.size)
                for ((key, row) in mapped) {
                    val actual = gateway.findEventIdsByIdentity(calendar, row.identity)
                    check(actual.size <= 1)
                    val id = actual.singleOrNull() ?: row.targetEventId.takeIf { it in ids }
                    if (id != null) {
                        check(id in ids)
                        match(key, id)
                    }
                }
                val attached = found.values.toSet()
                for (id in ids) if (id !in attached) match("unmapped:$id", id)
            }
        } else {
            for (identity in selected) {
                val ids = gateway.findEventIdsByIdentity(calendar, identity)
                check(ids.size <= 1)
                val id = ids.singleOrNull() ?: continue
                if (filter.startsOn != null || filter.endsOn != null) {
                    val current = checkNotNull(gateway.readEvent(calendar, id, identity))
                    val date = current.startsAt.atZone(ZoneId.of("Europe/Berlin")).toLocalDate()
                    check(current.identity == identity && (filter.startsOn == null || date >= filter.startsOn) &&
                        (filter.endsOn == null || date <= filter.endsOn))
                }
                match(identity.opaqueKey(), id)
            }
        }
        check(found.values.toSet().size == found.size)
        return CleanupInventory(calendar, found, mapped)
    }

    /** Nur vollständig verifizierte Abwesenheit erlaubt das Entfernen der Zuordnung. */
    fun run(
        calendar: OwnedCalendarRef,
        stored: List<StoredEventMapping>,
        gateway: OwnedCalendarGateway,
        scope: ManagedEventCleanupScope,
        expected: CleanupInventory?,
    ): TargetSyncResult {
        val target = calendar.target
        val before = runCatching { inspect(calendar, stored, gateway, scope) }.getOrElse {
            return TargetSyncResult(target, stored, emptyList(), it.googleSafeSummary(message(101)), it.targetFailureCode())
        }
        if (expected != null && expected != before) return TargetSyncResult(target, stored, emptyList(), message(965))
        val failed = mutableSetOf<String>()
        val removed = mutableSetOf<String>()
        val absent = (before.tracked.keys - before.byKey.keys).toMutableSet()
        var auth: TargetFailureCode? = null
        for ((key, id) in before.byKey) {
            try {
                check(gateway.verifyOwnership(calendar))
                when (gateway.removeChecked(calendar, id, key.takeIf { it.isManagedKey() })) {
                    ManagedEventRemovalOutcome.REMOVED_NOW -> removed += key
                    ManagedEventRemovalOutcome.ALREADY_ABSENT -> absent += key
                }
            } catch (error: Exception) {
                auth = error.targetFailureCode()
                failed += key
                if (auth != null || error is java.io.IOException || error is SecurityException) break
            }
        }
        val after = runCatching { inspect(calendar, stored, gateway, scope) }.getOrElse {
            auth = it.targetFailureCode() ?: auth
            null
        }
        val confirmed = (removed + absent).filterTo(mutableSetOf()) { key ->
            after != null && key !in after.byKey && before.byKey[key] !in after.byKey.values
        }
        val released = before.tracked.filterKeys { it in confirmed }.values.toSet()
        val pending = before.count - confirmed.size - failed.size
        val summary = ManagedCleanupSummary(
            mappedCandidateCount = before.tracked.size,
            recoveredCandidateCount = (before.byKey.keys - before.tracked.keys).size,
            requestedCount = before.count,
            removedNowCount = removed.count { it in confirmed },
            alreadyAbsentCount = absent.count { it in confirmed },
            failedCount = failed.size,
            remainingManagedCount = after?.byKey?.size,
            unverifiedCount = pending,
        )
        val failure = when {
            after == null -> message(103, target.safeLabel())
            failed.isNotEmpty() -> message(102, target.safeLabel(), failed.size)
            after.byKey.isNotEmpty() -> message(104, target.safeLabel(), after.byKey.size)
            pending > 0 -> message(965)
            else -> null
        }
        return TargetSyncResult(
            target, stored.filterNot { it in released },
            released.map { SyncChange(SyncChangeType.REMOVE, it.identity, before.byKey[it.identity.opaqueKey()] ?: it.targetEventId) },
            failure, auth, recoveredRemovalCount = removed.count { it !in before.tracked && it in confirmed },
            cleanupSummary = summary, failedCount = failed.size, unverifiedCount = pending,
        )
    }
}

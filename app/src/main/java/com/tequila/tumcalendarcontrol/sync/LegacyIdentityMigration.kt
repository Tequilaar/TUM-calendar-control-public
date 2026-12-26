/*
 * Aufgabe: Bestätigungsbedürftige alte Instanzanker auf exakte Widersprüche prüfen.
 * Ein-/Ausgabe: Neue Lesung, bekannte Identitäten und Ausnahmen -> unveränderte oder eindeutig gebundene Einzeltermine.
 * Nebenwirkungen: Keine, insbesondere kein Schreiben von Regeln, Markern oder Kalendern.
 * Nicht zuständig: Bestätigung, Netzwerk, Persistenz und heuristische Ähnlichkeitssuche.
 */
package com.tequila.tumcalendarcontrol.sync

import java.time.Instant

internal data class AliasProposal(
    val old: SourceCalendarOccurrence, val replacement: SourceCalendarOccurrence,
    val selected: Boolean, val exception: Boolean, val targets: Set<OutputTarget>,
)

internal data class IdentityTransition(
    val occurrences: List<SourceCalendarOccurrence>,
    val aliases: Map<String, String>,
    val proposals: List<AliasProposal>,
)

internal object LegacyIdentityMigration {
    /** Ein einzelner sichtbarer Serientermin ist kein Beweis für einen Einzeltermin. */
    fun plan(
        fresh: List<SourceCalendarOccurrence>, history: List<SourceCalendarOccurrence>,
        aliases: Map<String, String>, ledger: RuleLedger, selected: Set<SourceOccurrenceIdentity>,
    ): IdentityTransition {
        val prior = history.groupBy { it.sourceUid }
        val rules = ledger.rules.associateBy { it.sourceUid }
        val mappings = ledger.mappings.groupBy { it.identity.sourceUid }
        val selection = selected.groupBy { it.sourceUid }
        val proposals = mutableListOf<AliasProposal>()
        val resolved = aliases.toMutableMap()
        val freshByUid = fresh.groupBy { it.sourceUid }
        for ((uid, items) in freshByUid) {
            if (items.all { it.kind == SourceInstanceKind.LEGACY }) continue
            val old = prior[uid].orEmpty()
            val exceptions = rules[uid]?.instanceOverrides.orEmpty()
            val records = mappings[uid].orEmpty()
            val keys = buildSet {
                old.forEach { add(it.instanceKey) }
                addAll(exceptions.keys)
                records.forEach { add(it.identity.instanceKey) }
                selection[uid].orEmpty().forEach { add(it.instanceKey) }
                aliases[uid]?.let { add(it) }
            }
            if (items.all { it.kind == SourceInstanceKind.SERIES }) {
                if (SINGLE_KEY in keys || uid in aliases || old.any { it.kind == SourceInstanceKind.SINGLE }) {
                    throw IdentityReviewRequired()
                }
                continue
            }
            val item = items.singleOrNull() ?: throw IdentityReviewRequired()
            if (item.kind != SourceInstanceKind.SINGLE || item.instanceKey != SINGLE_KEY ||
                old.any { it.kind == SourceInstanceKind.SERIES } || keys.size > 1
            ) throw IdentityReviewRequired()
            val key = keys.singleOrNull() ?: continue
            if (key == SINGLE_KEY || aliases[uid] == key) continue
            // Zeitstempel nur als gespeicherte Schlüssel prüfen. Keine Zuordnung nach Uhrzeit oder Inhalt.
            if (runCatching { Instant.parse(key).toString() }.getOrNull() != key ||
                old.isEmpty() || old.any { it.kind != SourceInstanceKind.LEGACY || it.instanceKey != it.startsAt.toString() } ||
                records.any { it.calendarId.isNullOrBlank() } ||
                records.distinctBy { it.target }.size != records.size
            ) throw IdentityReviewRequired()
            val original = old.first()
            resolved[uid] = key
            proposals += AliasProposal(original, item.copy(instanceKey = key), original.identity in selected,
                key in exceptions, records.mapTo(mutableSetOf()) { it.target })
        }
        return IdentityTransition(applyConfirmed(fresh, resolved), resolved, proposals)
    }

    /** Sicherungen können alte Anker enthalten, aber keine Aliase neu festlegen. */
    fun rulesCompatible(
        rules: List<SyncRule>, known: List<SourceCalendarOccurrence>, aliases: Map<String, String>,
    ): Boolean {
        val identities = known.groupBy { it.sourceUid }
        return rules.all { rule ->
            val rows = identities[rule.sourceUid].orEmpty()
            val anchor = aliases[rule.sourceUid] ?: rows.firstOrNull { it.kind == SourceInstanceKind.SINGLE }?.instanceKey
            when {
                anchor != null -> rule.instanceOverrides.keys.all { it == anchor }
                rows.isNotEmpty() -> SINGLE_KEY !in rule.instanceOverrides
                else -> true
            }
        }
    }

    /** Die bisherige Kennung ist ein unveränderlicher Alias und wird nie aus der neuen Uhrzeit gebildet. */
    fun applyConfirmed(items: List<SourceCalendarOccurrence>, aliases: Map<String, String>) = items.map { item ->
        val key = aliases[item.sourceUid]
        when {
            key == null -> item
            item.kind == SourceInstanceKind.SINGLE && item.instanceKey == SINGLE_KEY -> item.copy(instanceKey = key)
            item.kind != SourceInstanceKind.SERIES && item.instanceKey == key -> item.copy(kind = SourceInstanceKind.SINGLE)
            else -> throw IdentityReviewRequired()
        }
    }
}

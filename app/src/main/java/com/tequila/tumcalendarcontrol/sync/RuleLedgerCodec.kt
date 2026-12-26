/*
 * Aufgabe: Regelbestand in versioniertem deterministischem Textformat für private Speicherung kodieren.
 * Ein-/Ausgabe: Regelbestand/versionierter Text -> deterministische Kodierung bzw. sicherer Wiederherstellungswert.
 * Nebenwirkungen: Keine externen Aktionen; reine Berechnung/Darstellung oder bestehende Aufrufrückmeldung.
 * Nicht zuständig: Verschlüsselung von Zugangsdaten, echte Kalender, OAuth-Tokenmigration oder externe Dienste.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.util.Base64

object RuleLedgerCodec {
    private const val VERSION = "v2"
    private const val SINGLE_VERSION = "v3"
    private const val CONFIRMED = "v4"
    private val SUPPORTED_VERSIONS = setOf("v1", VERSION, SINGLE_VERSION, CONFIRMED)

    /** Alte Leser dürfen neue Einzelanker nicht mit zeitbasierten Schlüsseln fortschreiben. */
    private fun RuleLedger.hasSingleKeys(): Boolean =
        rules.any { SINGLE_KEY in it.instanceOverrides } || mappings.any { it.identity.instanceKey == SINGLE_KEY }

    fun encode(ledger: RuleLedger): String = buildList {
        val confirmed = ledger.mappings.any { it.confirmation != null }
        add(if (confirmed) CONFIRMED else if (ledger.hasSingleKeys()) SINGLE_VERSION else VERSION)
        ledger.rules.sortedBy(SyncRule::sourceUid).forEach { rule ->
            add(listOf("r", pack(rule.sourceUid), rule.legacyFixplatzFlag, rule.defaultState.name, rule.stopAttendingFrom ?: "").joinToString("|"))
            rule.futureStateOverrides.toSortedMap().forEach { (date, state) -> add(listOf("f", pack(rule.sourceUid), date, state.name).joinToString("|")) }
            rule.instanceOverrides.toSortedMap().forEach { (key, state) -> add(listOf("i", pack(rule.sourceUid), pack(key), state.name).joinToString("|")) }
            rule.futureInstantOverrides.toSortedMap().forEach { (time, state) -> add(listOf("t", pack(rule.sourceUid), time, state.name).joinToString("|")) }
        }
        ledger.groupRules.sortedBy(GroupAttendanceRule::groupKey).forEach { rule ->
            add(listOf("g", rule.groupKey, rule.defaultState?.name.orEmpty()).joinToString("|"))
            rule.futureStateOverrides.toSortedMap().forEach { (date, state) -> add(listOf("gf", rule.groupKey, date, state.name).joinToString("|")) }
            rule.futureInstantOverrides.toSortedMap().forEach { (time, state) -> add(listOf("gt", rule.groupKey, time, state.name).joinToString("|")) }
        }
        ledger.manualEvents.sortedBy(ManualScheduleItem::id).forEach { event ->
            // Art nur anhängen, wenn nicht normal: normale Termine bleiben Zeichen für Zeichen wie bisher (alte Versionen lesen weiter).
            val fields = listOf("m", pack(event.id), pack(event.title), event.startsAt, event.endsAt, event.attendanceState.name)
            add((if (event.kind == ManualEventKind.NORMAL) fields else fields + event.kind.name).joinToString("|"))
        }
        ledger.mappings.sortedWith(compareBy(StoredEventMapping::target, { it.identity.sourceUid }, { it.identity.instanceKey })).forEach { mapping ->
            val event = mapping.writtenEvent
            val row = listOf("p", mapping.target.name, pack(mapping.identity.sourceUid), pack(mapping.identity.instanceKey), pack(mapping.targetEventId), pack(mapping.fingerprint), pack(mapping.calendarId.orEmpty()), pack(event?.title.orEmpty()), event?.startsAt ?: "", event?.endsAt ?: "", event?.attendanceState?.name ?: "", pack(event?.location.orEmpty()))
            add((if (confirmed) row + mapping.confirmation?.encode().orEmpty() else row).joinToString("|"))
        }
        ledger.lastSummary?.let { summary -> add(listOf("s", summary.completedAt, summary.createdCount, summary.updatedCount, summary.removedCount, summary.skippedCount, pack(summary.failureSummary.orEmpty()), pack(summary.detailSummary.orEmpty())).joinToString("|")) }
    }.joinToString("\n")

    /** Nur ein fehlender Schlüssel bedeutet Erststart. Leerer Text ist kein gültiger Datenbestand. */
    fun decode(text: String?): RuleLedger = read(text).required()

    fun decodeOrNull(text: String?): RuleLedger? = text?.let { read(it).value }

    internal fun read(text: String?): StorageRead<RuleLedger> {
        if (text == null) return StorageRead.initial(RuleLedger())
        val lines = text.lineSequence().filter(String::isNotBlank).toList()
        val version = lines.firstOrNull()
        if (version !in SUPPORTED_VERSIONS) {
            return StorageRead.failed(if (version?.matches(Regex("v[0-9]+")) == true) StorageStatus.UNSUPPORTED else StorageStatus.DAMAGED)
        }
        return try {
            val ledger = parse(lines)
            if ((version == CONFIRMED) != ledger.mappings.any { it.confirmation != null }) return StorageRead.failed(StorageStatus.UNSUPPORTED)
            if (version != CONFIRMED && (version == SINGLE_VERSION) != ledger.hasSingleKeys()) return StorageRead.failed(StorageStatus.UNSUPPORTED)
            StorageRead.valid(ledger, ledger == RuleLedger())
        } catch (_: StorageBlocked) {
            StorageRead.failed(StorageStatus.UNSUPPORTED)
        } catch (_: Exception) {
            StorageRead.failed(StorageStatus.DAMAGED)
        }
    }

    private fun attendance(name: String): AttendanceState =
        AttendanceState.entries.firstOrNull { it.name == name } ?: throw StorageBlocked(StorageStatus.UNSUPPORTED)

    /** Widersprüchliche Unterzeilen dürfen einander nicht überschreiben. Pro Schlüssel nur einmal einfügen. */
    private class Overrides {
        val dates = mutableMapOf<LocalDate, AttendanceState>()
        val times = mutableMapOf<Instant, AttendanceState>()
        val instances = mutableMapOf<String, AttendanceState>()

        fun add(row: List<String>) {
            val state = attendance(row[3])
            val old = when (row[0]) {
                "f", "gf" -> dates.put(LocalDate.parse(row[2]), state)
                "t", "gt" -> times.put(Instant.parse(row[2]), state)
                "i" -> instances.put(unpack(row[2]).also { require(it.isNotBlank()) }, state)
                else -> throw StorageBlocked(StorageStatus.UNSUPPORTED)
            }
            require(old == null)
        }
    }

    private fun parse(lines: List<String>): RuleLedger {
        val bySource = mutableMapOf<String, Overrides>()
        val byGroup = mutableMapOf<String, Overrides>()
        val rules = linkedMapOf<String, SyncRule>()
        val groupRules = linkedMapOf<String, GroupAttendanceRule>()
        val manualEvents = mutableListOf<ManualScheduleItem>()
        val mappings = mutableListOf<StoredEventMapping>()
        var summary: SyncRunSummary? = null
        lines.drop(1).forEach { line ->
            val fields = line.split('|')
            val sizes = when (fields.first()) {
                "r" -> setOf(5)
                "f", "i", "t", "gf", "gt" -> setOf(4)
                "g" -> setOf(2, 3)
                "m" -> setOf(6, 7)
                "p" -> if (lines.first() == CONFIRMED) setOf(13) else setOf(6, 7, 12)
                "s" -> setOf(7, 8)
                else -> throw StorageBlocked(StorageStatus.UNSUPPORTED)
            }
            if (fields.size > sizes.max()) throw StorageBlocked(StorageStatus.UNSUPPORTED)
            require(fields.size in sizes && fields[1].isNotBlank())
            when (fields.first()) {
                "r" -> {
                    val uid = unpack(fields[1])
                    require(uid.isNotBlank() && uid !in rules)
                    rules[uid] = SyncRule(uid, fields[2].toBooleanStrict(), attendance(fields[3]), fields[4].ifBlank { null }?.let(LocalDate::parse))
                }
                "f", "i", "t" -> {
                    val uid = unpack(fields[1])
                    require(uid in rules)
                    bySource.getOrPut(uid) { Overrides() }.add(fields)
                }
                "g" -> {
                    require(fields[1] !in groupRules)
                    groupRules[fields[1]] = GroupAttendanceRule(fields[1], fields.getOrNull(2)?.ifBlank { null }?.let(::attendance))
                }
                "gf", "gt" -> {
                    val key = fields[1]
                    require(key in groupRules)
                    byGroup.getOrPut(key) { Overrides() }.add(fields)
                }
                "m" -> manualEvents += ManualScheduleItem(
                    unpack(fields[1]), unpack(fields[2]), Instant.parse(fields[3]), Instant.parse(fields[4]), attendance(fields[5]),
                    // Sechs Felder sind das alte Format. Ein unbekannter siebter Wert darf nie verloren gehen.
                    if (fields.size == 6) ManualEventKind.NORMAL else ManualEventKind.entries.firstOrNull { it.name == fields[6] }
                        ?: throw StorageBlocked(StorageStatus.UNSUPPORTED),
                )
                "p" -> {
                    val identity = ManagedEventIdentity(unpack(fields[2]), unpack(fields[3]))
                    require(identity.sourceUid.isNotBlank() && identity.instanceKey.isNotBlank() && unpack(fields[4]).isNotBlank())
                    if (fields.size >= 12 && fields[8].isBlank()) require(fields.take(12).drop(7).all(String::isEmpty))
                    val event = if (!fields.getOrNull(8).isNullOrBlank()) DesiredCalendarEvent(identity, unpack(fields[7]), Instant.parse(fields[8]), Instant.parse(fields[9]), attendance(fields[10]), unpack(fields[11])) else null
                    val target = OutputTarget.entries.find { it.name == fields[1] }
                        ?: throw StorageBlocked(StorageStatus.UNSUPPORTED)
                    val confirmation = fields.getOrNull(12)?.takeIf(String::isNotEmpty)?.let { OutputConfirmation.decode(it, target) }
                    val calendarId = fields.getOrNull(6)?.let(::unpack)?.ifBlank { null }
                    if (confirmation != null) require(calendarId != null && event != null)
                    mappings += StoredEventMapping(target, identity, unpack(fields[4]), unpack(fields[5]), calendarId,
                        event?.copy(reminderMinutes = confirmation?.policy), confirmation)
                }
                "s" -> {
                    require(summary == null)
                    summary = SyncRunSummary(
                        Instant.parse(fields[1]),
                        fields[2].toInt(),
                        fields[3].toInt(),
                        fields[4].toInt(),
                        fields[5].toInt(),
                        unpack(fields[6]).ifBlank { null },
                        fields.getOrNull(7)?.let(::unpack)?.ifBlank { null },
                    )
                }
                else -> error(message(120))
            }
        }
        require(manualEvents.all { it.id.isNotBlank() && it.endsAt > it.startsAt })
        require(manualEvents.distinctBy { it.id }.size == manualEvents.size)
        require(mappings.distinctBy { Triple(it.target, it.calendarId, it.identity) }.size == mappings.size)
        // Erst nach vollständiger Prüfung materialisieren, auch bei vielen Ausnahmen pro Regel.
        bySource.forEach { (key, values) ->
            rules[key] = rules.getValue(key).copy(
                futureStateOverrides = values.dates, futureInstantOverrides = values.times, instanceOverrides = values.instances,
            )
        }
        byGroup.forEach { (key, values) ->
            groupRules[key] = groupRules.getValue(key).copy(
                futureStateOverrides = values.dates, futureInstantOverrides = values.times,
            )
        }
        return RuleLedger(rules.values.toList(), manualEvents, mappings, summary, groupRules.values.toList())
    }

    private fun pack(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))
    private fun unpack(value: String): String = Base64.getUrlDecoder().decode(value).decodeToString(throwOnInvalidSequence = true)
}

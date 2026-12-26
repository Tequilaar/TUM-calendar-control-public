/*
 * Aufgabe: Ausdrücklich behaltene Kursmomentaufnahmen in privaten Präferenzen speichern.
 * Ein-/Ausgabe: Erfolgreiche iCal-Vorschau -> wiederherstellbare Kurse, Instanzen und aktive Datenversion.
 * Nebenwirkungen: Nur app-private SharedPreferences, keine Quellenadressen oder Original-ICS.
 * Nicht zuständig: Abonnementadressen, Original-ICS, OAuth, Zielkalenderdaten, automatische Ausgabe oder Titelerkennung.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.i18n.message

import android.content.Context
import com.tequila.tumcalendarcontrol.sync.StorageRead
import com.tequila.tumcalendarcontrol.sync.StorageStatus
import com.tequila.tumcalendarcontrol.sync.storageRead
import com.tequila.tumcalendarcontrol.sync.IcalReadOnlyPreview
import com.tequila.tumcalendarcontrol.sync.IcalSkipReason
import com.tequila.tumcalendarcontrol.sync.SourceCalendarOccurrence
import com.tequila.tumcalendarcontrol.sync.SourceInstanceKind
import com.tequila.tumcalendarcontrol.sync.SINGLE_KEY
import com.tequila.tumcalendarcontrol.sync.SourceReadScope
import com.tequila.tumcalendarcontrol.sync.SourceChangeSummary
import com.tequila.tumcalendarcontrol.sync.SourceChangeKind
import com.tequila.tumcalendarcontrol.sync.SourceCourseCatalog
import java.time.Instant
import java.util.Base64

/** Beide Slots sind erfolgreich gelesene Quellen; nur aktiver Slot in Vorschau. */
enum class SourceSnapshotSlot { LATEST, PREVIOUS }

/** Nur Katalog und Instanzidentität speichern, keine Originaldatei oder Abonnementadresse. */
data class SavedSourceSnapshot(
    val capturedAt: Instant,
    val sourceEventCount: Int,
    val skippedByReason: Map<IcalSkipReason, Int>,
    val occurrences: List<SourceCalendarOccurrence>,
    val scope: SourceReadScope? = null,
) {
    fun toPreview(): IcalReadOnlyPreview {
        val eligible = occurrences.filter(SourceCalendarOccurrence::isEligible)
        return IcalReadOnlyPreview(
            sourceEventCount = sourceEventCount,
            manageableOccurrenceCount = eligible.size,
            skippedByReason = skippedByReason,
            firstManageableStart = eligible.minOfOrNull(SourceCalendarOccurrence::startsAt),
            lastManageableEnd = eligible.maxOfOrNull(SourceCalendarOccurrence::endsAt),
            courses = SourceCourseCatalog.from(occurrences),
            occurrences = occurrences,
            scope = scope,
        )
    }

    companion object {
        fun from(preview: IcalReadOnlyPreview, capturedAt: Instant = Instant.now()): SavedSourceSnapshot = SavedSourceSnapshot(
            capturedAt = capturedAt,
            sourceEventCount = preview.sourceEventCount,
            skippedByReason = preview.skippedByReason,
            occurrences = preview.occurrences,
            scope = preview.scope,
        )
    }
}

/** Neue Lesung behält eine Vorgängerversion; Wechsel nur aktive Referenz, kein implizites Lesen/Schreiben. */
data class SavedSourceSnapshots(
    val latest: SavedSourceSnapshot? = null,
    val previous: SavedSourceSnapshot? = null,
    val activeSlot: SourceSnapshotSlot = SourceSnapshotSlot.LATEST,
    /** Bestätigte alte Anker auch nach dem Herausfallen aus beiden Zeitfenstern beibehalten. */
    val singleAliases: Map<String, String> = emptyMap(),
) {
    val active: SavedSourceSnapshot? get() = when (activeSlot) {
        SourceSnapshotSlot.LATEST -> latest ?: previous
        SourceSnapshotSlot.PREVIOUS -> previous ?: latest
    }

    fun storeFresh(snapshot: SavedSourceSnapshot): SavedSourceSnapshots = copy(
        latest = snapshot,
        previous = latest,
        activeSlot = SourceSnapshotSlot.LATEST,
    )

    fun select(slot: SourceSnapshotSlot): SavedSourceSnapshots = when {
        slot == SourceSnapshotSlot.PREVIOUS && previous == null -> this
        else -> copy(activeSlot = slot)
    }
}

/** Ursprungsdaten beim Lesen nie ändern. Speichern nur über die zuletzt gelesene Revision. */
internal class SourceSnapshotPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    private var loaded: SavedSourceSnapshots? = null
    private var revision: String? = null
    val hasStoredData: Boolean get() = preferences.contains(KEY)

    /** Eine neuere Speicherform oder eine verwaiste Sicherung ist kein leerer Erststart. */
    private fun currentText(): String? {
        val keys = preferences.all.keys
        if (keys.any { it != KEY && it != "recovery_original" && !it.startsWith("recovery_v1_") }) {
            throw com.tequila.tumcalendarcontrol.sync.StorageBlocked(StorageStatus.UNSUPPORTED)
        }
        if (KEY !in keys && keys.isNotEmpty()) throw com.tequila.tumcalendarcontrol.sync.StorageBlocked(StorageStatus.DAMAGED)
        return preferences.getString(KEY, null)
    }

    fun read(): StorageRead<SavedSourceSnapshots> = synchronized(LOCK) {
        storageRead {
            loaded = null
            revision = null
            val raw = currentText()
            SourceSnapshotCodec.read(raw).also {
                loaded = it.value
                revision = raw
            }
        }
    }

    /** Nur intakte Slots mit sämtlichen Aliaszeilen desselben Formats zur Wiederherstellung anbieten. */
    fun recoverable(): SavedSourceSnapshots? = synchronized(LOCK) {
        val raw = revision ?: return null
        if (SourceSnapshotCodec.read(raw).status != StorageStatus.DAMAGED) return null
        val rows = raw.lineSequence().toList()
        val version = raw.substringBefore('|')
        if (version !in setOf("v1", "v2", "v3") || rows.any { !it.startsWith("$version|") }) return null
        val aliases = rows.filter { it.startsWith("$version|alias|") }
        fun intact(slot: String): SavedSourceSnapshots? {
            val part = rows.filter { it.startsWith("$version|$slot|") }
            if (part.isEmpty()) return null
            val text = (listOf("$version|active|LATEST") + aliases +
                part.map { it.replaceFirst("$version|$slot|", "$version|latest|") }).joinToString("\n")
            return SourceSnapshotCodec.read(text).value
        }
        val latest = intact("latest")
        val previous = intact("previous")
        val usable = latest ?: previous ?: return null
        usable.copy(previous = if (latest != null) previous?.latest else null)
    }

    fun restoreReadable(): Boolean = synchronized(LOCK) {
        val old = revision ?: return false
        val recovered = recoverable() ?: return false
        runCatching {
            currentText() == old && com.tequila.tumcalendarcontrol.sync.preserveAndReplace(preferences, KEY, old, SourceSnapshotCodec.encode(recovered))
        }.getOrDefault(false)
    }

    /** Hintergrundprüfung darf weder die gelesene Revision noch private Daten verändern. */
    fun peek(): SavedSourceSnapshots = storageRead {
        SourceSnapshotCodec.read(currentText())
    }.required()

    fun requireUnchanged(snapshots: SavedSourceSnapshots) = synchronized(LOCK) {
        if (loaded != snapshots || currentText() != revision) {
            throw com.tequila.tumcalendarcontrol.sync.StorageBlocked(StorageStatus.UNAVAILABLE)
        }
    }

    fun save(snapshots: SavedSourceSnapshots): Boolean = synchronized(LOCK) {
        runCatching {
            val raw = currentText()
            if (loaded == null || raw != revision) return false
            if (snapshots == loaded) return true
            val encoded = SourceSnapshotCodec.encode(snapshots)
            if (SourceSnapshotCodec.read(encoded).value == null) return false
            val upgrading = raw != null && raw.substringBefore('|') != encoded.substringBefore('|')
            val saved = if (upgrading) {
                com.tequila.tumcalendarcontrol.sync.preserveAndReplace(preferences, KEY, checkNotNull(raw), encoded)
            } else runCatching { preferences.edit().putString(KEY, encoded).commit() }.getOrDefault(false)
            if (!saved) {
                if (!upgrading) preferences.edit().putString(KEY, raw).commit()
                return false
            }
            loaded = snapshots
            revision = encoded
            true
        }.getOrDefault(false)
    }

    private companion object {
        const val FILE_NAME = "source_snapshots"
        const val KEY = "saved_source_snapshots_v1"
        val LOCK = Any()
    }
}

/** Die tolerante Teildekodierung ist nur für die Bewertung erhaltener Slots bestimmt. */
internal object SourceSnapshotCodec {
    private const val LEGACY = "v1"
    private const val TYPED = "v2"
    private const val SCOPED = "v3"
    private const val ALIAS = "alias"
    private const val LATEST = "latest"
    private const val PREVIOUS = "previous"
    private const val ACTIVE = "active"
    private const val OCCURRENCE = "occurrence"
    private const val SKIP = "skip"

    fun encode(snapshots: SavedSourceSnapshots): String = buildList {
        val typed = snapshots.singleAliases.isNotEmpty() || listOfNotNull(snapshots.latest, snapshots.previous).any { slot ->
            slot.occurrences.any { it.kind != SourceInstanceKind.LEGACY }
        }
        val version = when {
            snapshots.latest?.scope != null || snapshots.previous?.scope != null -> SCOPED
            typed -> TYPED
            else -> LEGACY
        }
        add(listOf(version, ACTIVE, snapshots.activeSlot.name).joinToString("|"))
        snapshots.singleAliases.toSortedMap().forEach { (uid, key) ->
            add(listOf(version, ALIAS, encodeField(uid), encodeField(key)).joinToString("|"))
        }
        snapshots.latest?.let { addAll(encodeSnapshot(version, LATEST, it)) }
        snapshots.previous?.let { addAll(encodeSnapshot(version, PREVIOUS, it)) }
    }.joinToString("\n")

    /** Beide Schreiber sind deterministisch. Fehlende, doppelte oder fremde Zeilen nie zurückschreiben. */
    fun read(raw: String?): StorageRead<SavedSourceSnapshots> {
        if (raw == null) return StorageRead.initial(SavedSourceSnapshots())
        if (raw.isBlank()) return StorageRead.failed(StorageStatus.DAMAGED)
        val version = raw.substringBefore('|')
        if (version !in setOf(LEGACY, TYPED, SCOPED) || raw.lineSequence().any { it.substringBefore('|') != version }) {
            return StorageRead.failed(StorageStatus.UNSUPPORTED)
        }
        if (version != LEGACY && raw.lineSequence().any {
                val fields = it.split('|')
                when (fields.getOrNull(1)) {
                    ACTIVE -> fields.size > 3
                    ALIAS -> fields.size > 4
                    LATEST, PREVIOUS -> when (fields.getOrNull(2)) {
                        OCCURRENCE -> fields.size > 11 || (fields.size == 11 && SourceInstanceKind.entries.none { kind -> kind.name == fields[10] })
                        "meta" -> fields.size > (if (version == SCOPED) 6 else 5)
                        SKIP -> fields.size > 5
                        else -> true
                    }
                    else -> true
                }
            }) return StorageRead.failed(StorageStatus.UNSUPPORTED)
        val decoded = decode(raw)
        if (raw != encode(decoded) || (decoded.activeSlot == SourceSnapshotSlot.PREVIOUS && decoded.previous == null)) {
            return StorageRead.failed(StorageStatus.DAMAGED)
        }
        if (decoded.singleAliases.any { (uid, key) ->
                uid.isBlank() || uid.startsWith("manual:") || runCatching { Instant.parse(key).toString() }.getOrNull() != key
            }) return StorageRead.failed(StorageStatus.DAMAGED)
        for (slot in listOfNotNull(decoded.latest, decoded.previous)) {
            val groups = slot.occurrences.groupBy { it.sourceUid }
            if (groups.any { (uid, items) ->
                    val alias = decoded.singleAliases[uid]
                    items.any { item ->
                        when (item.kind) {
                            SourceInstanceKind.SINGLE -> items.size != 1 || item.instanceKey != (alias ?: SINGLE_KEY)
                            SourceInstanceKind.SERIES -> alias != null || item.instanceKey == SINGLE_KEY
                            SourceInstanceKind.LEGACY -> item.instanceKey == SINGLE_KEY || alias != null
                        }
                    }
                }) return StorageRead.failed(StorageStatus.DAMAGED)
            if (slot.sourceEventCount < 0 || slot.skippedByReason.values.any { it < 0 } ||
                slot.occurrences.any { it.sourceUid.isBlank() || it.instanceKey.isBlank() || it.endsAt < it.startsAt } ||
                slot.occurrences.distinctBy { it.identity }.size != slot.occurrences.size
            ) return StorageRead.failed(StorageStatus.DAMAGED)
        }
        return StorageRead.valid(decoded, decoded.active == null)
    }

    fun decode(encoded: String?): SavedSourceSnapshots = runCatching {
        if (encoded.isNullOrBlank()) return SavedSourceSnapshots()
        val rows = encoded.lineSequence().filter(String::isNotBlank).map { it.split("|") }.toList()
        require(rows.firstOrNull()?.firstOrNull() in setOf(LEGACY, TYPED, SCOPED))
        val aliases = rows.filter { it.getOrNull(1) == ALIAS }.associate { row ->
            decodeField(row.requireField(2)) to decodeField(row.requireField(3))
        }
        val active = rows.firstOrNull { it.getOrNull(1) == ACTIVE }?.getOrNull(2)
            ?.let(SourceSnapshotSlot::valueOf) ?: SourceSnapshotSlot.LATEST
        val latest = runCatching { decodeSnapshot(rows, LATEST) }.getOrNull()
        val previous = runCatching { decodeSnapshot(rows, PREVIOUS) }.getOrNull()
        SavedSourceSnapshots(latest, previous, if (latest == null && previous != null) SourceSnapshotSlot.PREVIOUS else active, aliases)
    }.getOrElse { SavedSourceSnapshots() }

    private fun encodeSnapshot(version: String, slot: String, snapshot: SavedSourceSnapshot): List<String> = buildList {
        val meta = listOf(version, slot, "meta", snapshot.capturedAt.toEpochMilli(), snapshot.sourceEventCount).joinToString("|")
        add(if (version == SCOPED) meta + "|" + snapshot.scope?.encode().orEmpty() else meta)
        snapshot.skippedByReason.toSortedMap(compareBy(IcalSkipReason::name)).forEach { (reason, count) ->
            add(listOf(version, slot, SKIP, reason.name, count).joinToString("|"))
        }
        snapshot.occurrences.sortedWith(compareBy(SourceCalendarOccurrence::sourceUid).thenBy(SourceCalendarOccurrence::instanceKey)).forEach { occurrence ->
            add(
                listOf(
                    version, slot, OCCURRENCE, encodeField(occurrence.sourceUid), encodeField(occurrence.instanceKey),
                    encodeField(occurrence.title), occurrence.startsAt.toEpochMilli(), occurrence.endsAt.toEpochMilli(),
                    if (occurrence.isCancelled) "1" else "0", encodeField(occurrence.location),
                ).joinToString("|") + if (version != LEGACY) "|" + occurrence.kind.name else "",
            )
        }
    }

    private fun decodeSnapshot(rows: List<List<String>>, slot: String): SavedSourceSnapshot? {
        val slotRows = rows.filter { it.getOrNull(1) == slot }
        val meta = slotRows.firstOrNull { it.getOrNull(2) == "meta" } ?: return null
        val skipped = slotRows.filter { it.getOrNull(2) == SKIP }.associate { row ->
            IcalSkipReason.valueOf(row.requireField(3)) to row.requireField(4).toInt()
        }
        val occurrences = slotRows.filter { it.getOrNull(2) == OCCURRENCE }.map { row ->
            SourceCalendarOccurrence(
                sourceUid = decodeField(row.requireField(3)),
                instanceKey = decodeField(row.requireField(4)),
                title = decodeField(row.requireField(5)),
                startsAt = Instant.ofEpochMilli(row.requireField(6).toLong()),
                endsAt = Instant.ofEpochMilli(row.requireField(7).toLong()),
                isCancelled = row.requireField(8) == "1",
                location = decodeField(row.getOrNull(9) ?: error(message(653))),
                kind = if (row.first() != LEGACY) SourceInstanceKind.valueOf(row.requireField(10)) else SourceInstanceKind.LEGACY,
            )
        }
        return SavedSourceSnapshot(
            capturedAt = Instant.ofEpochMilli(meta.requireField(3).toLong()),
            sourceEventCount = meta.requireField(4).toInt(),
            scope = meta.getOrNull(5)?.takeIf { it.isNotBlank() }?.let(SourceReadScope::decode),
            skippedByReason = skipped,
            occurrences = occurrences,
        )
    }

    private fun List<String>.requireField(index: Int): String = getOrNull(index)?.takeIf(String::isNotBlank) ?: error(message(653))
    private fun encodeField(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))
    private fun decodeField(value: String): String = String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
}

/** Änderungen nur per UID/Instanz; Namen erklären lediglich neue Kurse mit bekanntem/neuem Titel. */
data class SourceSnapshotDifference(
    val addedOccurrenceCount: Int,
    val removedOccurrenceCount: Int,
    val changedOccurrenceCount: Int,
    val sameTitleNewCourseCount: Int,
    val newTitleCourseCount: Int,
) {
    val isEmpty: Boolean get() = addedOccurrenceCount == 0 && removedOccurrenceCount == 0 && changedOccurrenceCount == 0

    fun summary(): String = if (isEmpty) {
        message(654)
    } else {
        message(655, (addedOccurrenceCount), (removedOccurrenceCount), (changedOccurrenceCount), (sameTitleNewCourseCount), (newTitleCourseCount))
    }
}

internal object SourceSnapshotDifferenceModel {
    fun compare(previous: SavedSourceSnapshot, latest: SavedSourceSnapshot): SourceSnapshotDifference {
        val changes = SourceChangeSummary.between(previous.occurrences, latest.occurrences, previous.scope, latest.scope)
        val added = changes.changes.filter { SourceChangeKind.ADDED in it.kinds }.mapTo(mutableSetOf()) { it.identity }
        val removed = changes.count(SourceChangeKind.REMOVED)
        val changed = changes.changes.size - added.size - removed
        val previousUids = previous.occurrences.map(SourceCalendarOccurrence::sourceUid).toSet()
        val previousTitles = previous.occurrences.map { CourseDisplayGroupModel.titleGroupingKey(it.title) }.toSet()
        val addedCourseFirsts = latest.occurrences
            .filter { it.identity in added && it.sourceUid !in previousUids }
            .distinctBy(SourceCalendarOccurrence::sourceUid)
        return SourceSnapshotDifference(
            addedOccurrenceCount = added.size,
            removedOccurrenceCount = removed,
            changedOccurrenceCount = changed,
            sameTitleNewCourseCount = addedCourseFirsts.count { CourseDisplayGroupModel.titleGroupingKey(it.title) in previousTitles },
            newTitleCourseCount = addedCourseFirsts.count { CourseDisplayGroupModel.titleGroupingKey(it.title) !in previousTitles },
        )
    }
}

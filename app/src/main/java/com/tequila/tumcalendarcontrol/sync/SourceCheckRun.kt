/*
 * Aufgabe: Zeitgesteuerte und ausdrücklich gestartete Quellenprüfungen identisch ausführen.
 * Ein-/Ausgabe: Aktivierung, gespeicherte Quelle, bestätigte Aliase und Uhr -> Prüfungsergebnis.
 * Nebenwirkungen: Liest nur den freigegebenen Feed, speichert ausschließlich Prüfstatus und stößt ggf. einen Hinweis an.
 * Nicht zuständig: Kalender, Schreibaufrufe, Planung und Änderungen an den Quellschnappschüssen.
 */
package com.tequila.tumcalendarcontrol.sync

import java.time.Instant

internal enum class CheckOutcome { FINISHED, RETRY, BLOCKED }

internal class SourceCheckRun(
    private val store: SourceCheckSettingsStore,
    private val configuration: () -> StorageRead<PrivateSyncConfiguration>,
    private val aliases: () -> Map<String, String>,
    private val fetch: (String, SourceOutputDateWindow) -> IcalReadOnlyImportResult,
    private val notify: (SourceCheckComparison, List<SourceCalendarOccurrence>) -> Unit,
    private val stopped: () -> Boolean = { false },
    private val now: () -> Instant = Instant::now,
) {
    /** Sofort- und periodische Arbeit dürfen denselben Stand nicht doppelt melden oder rückwärts ersetzen. */
    fun run(): CheckOutcome = synchronized(lock) {
        if (stopped() || !store.loadSettings().enabled) return CheckOutcome.FINISHED
        store.readStatus().required()
        val saved = configuration()
        val config = saved.required()
        val window = config.sourceOutputWindow
        if (!config.hasTumSubscription || window == null) {
            if (saved.status != StorageStatus.ABSENT) store.recordFailure(now(), SourceCheckResult.NEEDS_CONFIGURATION)
            return CheckOutcome.FINISHED
        }
        val url = config.tumSubscriptionUrl
        val initialAliases = aliases()
        if (stopped() || !store.loadSettings().enabled) return CheckOutcome.FINISHED
        val read = fetch(url, window)
        // Eine inzwischen abgewählte Quelle darf weder die Referenz ändern noch einen Hinweis auslösen.
        if (stopped() || !store.loadSettings().enabled) return CheckOutcome.FINISHED
        val current = configuration().required()
        if (current.tumSubscriptionUrl != url || current.sourceOutputWindow != window || aliases() != initialAliases)
            return CheckOutcome.FINISHED
        if (read !is IcalReadOnlyImportResult.Success) {
            store.recordFailure(now(), SourceCheckResult.FAILED)
            return CheckOutcome.RETRY
        }
        val scope = read.preview.scope
        if (scope == null || scope.source != sourceDigest(url)) {
            store.recordFailure(now(), SourceCheckResult.FAILED)
            return CheckOutcome.BLOCKED
        }
        val events = try {
            LegacyIdentityMigration.applyConfirmed(read.preview.occurrences, initialAliases)
        } catch (_: IdentityReviewRequired) {
            store.recordFailure(now(), SourceCheckResult.FAILED)
            return CheckOutcome.BLOCKED
        }
        val baseline = SourceCheckBaseline.from(scope, events)
        if (stopped() || !store.loadSettings().enabled) return CheckOutcome.FINISHED
        val change = store.recordCheck(baseline, now())
        if (!stopped() && change.status.result == SourceCheckResult.CHANGED && store.loadSettings().enabled) notify(change, events)
        CheckOutcome.FINISHED
    }

    private companion object { val lock = Any() }
}

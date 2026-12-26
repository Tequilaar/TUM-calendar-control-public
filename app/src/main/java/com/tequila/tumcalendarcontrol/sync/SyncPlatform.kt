/*
 * Aufgabe: Plattformzugriffe und persistente Prüfpunkte für genau ein Ausgabeziel bereitstellen.
 * Ein-/Ausgabe: geprüfte Konfiguration und Sitzung -> Zielauflösung und passendes Gateway.
 * Nebenwirkungen: Private Präferenzen, Provider oder Google nach expliziter Freigabe.
 * Nicht zuständig: Reihenfolge, Wiederholungen, OAuth-Dialog oder Auswahl der Termine.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import com.tequila.tumcalendarcontrol.i18n.message

internal data class PreparedTarget(val resolution: CalendarTargetResolution, val gateway: OwnedCalendarGateway? = null)

internal interface SyncPlatform {
    val journal: WriteJournal
    fun checkStorage(configuration: PrivateSyncConfiguration, mappings: List<StoredEventMapping>)
    fun save(expected: PrivateSyncConfiguration, next: PrivateSyncConfiguration)
    fun checkpoint(expected: List<StoredEventMapping>, next: List<StoredEventMapping>)
    fun prepare(
        target: OutputTarget, configuration: PrivateSyncConfiguration, token: String?,
        control: WriteControl, beforeCreate: (() -> Unit)?,
    ): PreparedTarget
}

internal class AndroidSyncPlatform(private val context: Context) : SyncPlatform {
    private val ledger = RuleLedgerPreferences(context)
    private val store = PrivateSyncConfigurationStore(context)
    override val journal = WriteRecoveryJournal(context)

    override fun checkStorage(configuration: PrivateSyncConfiguration, mappings: List<StoredEventMapping>) {
        ledger.checkpointIfCurrent(mappings, mappings)
        if (store.load() != configuration) throw StorageBlocked(StorageStatus.UNAVAILABLE)
    }

    override fun save(expected: PrivateSyncConfiguration, next: PrivateSyncConfiguration) = store.save(next, expected)

    override fun checkpoint(expected: List<StoredEventMapping>, next: List<StoredEventMapping>) =
        ledger.checkpointIfCurrent(expected, next)

    /** Ohne Freigabe nur gespeicherte IDs lesen. Die Sperre erst unmittelbar vor der Anlage setzen. */
    override fun prepare(
        target: OutputTarget, configuration: PrivateSyncConfiguration, token: String?,
        control: WriteControl, beforeCreate: (() -> Unit)?,
    ): PreparedTarget {
        control.guard()
        val id = configuration.calendarIdFor(target)
        if (target == OutputTarget.LOCAL_CALENDAR) {
            val adapter = AndroidLocalCalendarTarget(context.contentResolver, control::guard)
            val result = if (beforeCreate == null) adapter.resolveExisting(id) else adapter.ensure(id, true, beforeCreate)
            return PreparedTarget(result, AndroidLocalCalendarGateway(context.contentResolver, control::guard))
        }
        if (token.isNullOrBlank()) return PreparedTarget(CalendarTargetResolution.Failure(message(109)))
        val api = GoogleCalendarRestApi(token, GoogleCalendarHttpTransport(beforeRequest = control::guard))
        val adapter = GoogleCalendarTarget(api)
        val result = if (beforeCreate == null) adapter.resolveExisting(id)
            else adapter.ensure(id, configuration.googleCalendarName, true, beforeCreate)
        return PreparedTarget(result, GoogleCalendarGateway(api))
    }
}

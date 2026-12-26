/*
 * Aufgabe: Aktivierte Quellenprüfung periodisch oder auf Wunsch einmalig anfordern.
 * Ein-/Ausgabe: Aktivierung, Häufigkeit oder Sofortprüfung -> eigene eindeutige WorkManager-Aufträge.
 * Nebenwirkungen: Plant oder entfernt Hintergrundarbeit. Der Worker prüft die Freigabe vor dem Abruf erneut.
 * Nicht zuständig: Inhaltsprüfung, Kontoautorisierung, Synchronisierung oder Anfrage der Benachrichtigungsberechtigung.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class PeriodicSourceCheckScheduler(context: Context) {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    fun apply(settings: SourceCheckSettings) {
        if (!settings.enabled) {
            cancel()
            return
        }
        val request = PeriodicWorkRequest.Builder(
            PeriodicSourceCheckWorker::class.java,
            settings.cadence.intervalHours,
            TimeUnit.HOURS,
        ).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        workManager.enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancel() {
        workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
        workManager.cancelUniqueWork(ONCE_WORK_NAME)
    }

    /** Einmalige lesende Prüfung aus App oder Widget anfordern; der Worker prüft selbst, ob die Prüfung aktiviert ist. */
    fun runOnceNow() {
        val request = OneTimeWorkRequest.Builder(PeriodicSourceCheckWorker::class.java)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        workManager.enqueueUniqueWork(ONCE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    companion object {
        const val UNIQUE_WORK_NAME = "tum_private_source_read_only_check"
        const val ONCE_WORK_NAME = "tum_private_source_read_only_check_once"
    }
}

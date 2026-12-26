/*
 * Aufgabe: Aktivierte periodische iCal-Quelle lesend auf Änderungen prüfen und bereinigten Status speichern.
 * Ein-/Ausgabe: Private Quelle und Prüfeinstellungen -> verschlüsselter Fenstervergleich und allgemeiner Status.
 * Nebenwirkungen: Nur aktivierte lesende Quellenprüfung, verschlüsselte Statusablage und berechtigter Hinweis mit
 *   Änderungszahlen gegenüber der letzten erfolgreichen Prüfung; aufgeklappt und nur entsperrt zusätzlich je Kurs die Arten der
 *   Änderung (Sperrbildschirm: öffentliche Fassung nur mit Zahlen); Antippen öffnet nur die Seite „Kurse lesen“.
 * Nicht zuständig: Speicherung des Quelleninhalts, Kurskatalogaktualisierung, OAuth-/Kalenderberechtigungen, Synchronisierung oder Rücknahme.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.i18n.AppLanguagePreferences
import com.tequila.tumcalendarcontrol.i18n.localizedAppContext
import com.tequila.tumcalendarcontrol.i18n.localizedMessage

import android.Manifest
import android.app.NotificationChannel
import android.app.PendingIntent
import com.tequila.tumcalendarcontrol.ui.AppEntry
import com.tequila.tumcalendarcontrol.ui.AppEntryIntents
import com.tequila.tumcalendarcontrol.ui.SourceSnapshotPreferences
import com.tequila.tumcalendarcontrol.ui.checkCountsText
import com.tequila.tumcalendarcontrol.ui.courseDigest
import com.tequila.tumcalendarcontrol.widget.ScheduleWidgets
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.Worker
import androidx.work.WorkerParameters

class PeriodicSourceCheckWorker(appContext: Context, parameters: WorkerParameters) : Worker(appContext, parameters) {
    override fun doWork(): Result = try {
        checkSource()
    } catch (error: StorageBlocked) {
        if (error.status == StorageStatus.UNAVAILABLE) Result.retry() else Result.failure()
    }

    private fun checkSource(): Result {
        val check = SourceCheckRun(
            SourceCheckSettingsStore(applicationContext),
            PrivateSyncConfigurationStore(applicationContext)::read,
            { SourceSnapshotPreferences(applicationContext).peek().singleAliases },
            ReadOnlyIcalImportService()::preview,
            { comparison, rows ->
                try {
                    notifyPossibleChange(comparison, rows)
                } catch (_: SecurityException) {
                    // Entzogene Benachrichtigungsrechte ändern den bereits gesicherten Prüferfolg nicht.
                }
            },
            { isStopped },
        )
        val result = check.run()
        if (!isStopped) ScheduleWidgets.refreshAll(applicationContext)
        return when (result) {
            CheckOutcome.FINISHED -> Result.success()
            CheckOutcome.RETRY -> Result.retry()
            CheckOutcome.BLOCKED -> Result.failure()
        }
    }

    /** Öffentliche Zahlen und private Details stammen aus derselben Prüfung. */
    private fun notifyPossibleChange(comparison: SourceCheckComparison, rows: List<SourceCalendarOccurrence>) {
        val counts = checkCountsText(comparison.changes.values)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val localized = localizedAppContext(applicationContext, AppLanguagePreferences(applicationContext).load())
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, localizedMessage(localized, message(106)), NotificationManager.IMPORTANCE_DEFAULT))
        val title = localizedMessage(localized, message(33))
        val short = localizedMessage(localized, message(774, counts))
        val open = PendingIntent.getActivity(applicationContext, 0, AppEntryIntents.intent(applicationContext, AppEntry.SourceRange), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun base() = android.app.Notification.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync).setContentTitle(title).setContentText(short).setContentIntent(open).setAutoCancel(true)
        // Kursnamen nur entsperrt: Sperrbildschirm zeigt die öffentliche Fassung mit reinen Zahlen.
        val digest = comparison.currentDetails(rows).courseDigest().map { localizedMessage(localized, it) }
        val notification = base()
            .setVisibility(android.app.Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(base().build())
            .apply { if (digest.isNotEmpty()) setStyle(android.app.Notification.BigTextStyle().bigText((listOf(short) + digest).joinToString("\n"))) }
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val CHANNEL_ID = "tum_source_check"
        const val NOTIFICATION_ID = 4102
    }
}

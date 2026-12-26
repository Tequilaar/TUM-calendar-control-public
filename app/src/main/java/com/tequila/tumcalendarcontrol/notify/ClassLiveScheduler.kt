/*
 * Aufgabe: Live-Kursbenachrichtigung auf den aktuellen Stand bringen: geschriebene Termine und Einstellungen laden,
 *   planen, Benachrichtigung zeigen oder entfernen und den nächsten ungenauen Wecker stellen (ersetzt den vorherigen).
 * Ein-/Ausgabe: Context und Zeit -> Benachrichtigung, AlarmManager-Fenster auf ClassLiveReceiver.
 * Nebenwirkungen: Liest private Zuordnungen, Kurznamen und Einstellungen; setzt bzw. löscht einen weckenden, ungenauen
 *   Wecker ohne Sonderberechtigung (keine Pünktlichkeitszusage). Kein Netzwerk, keine Kalender- oder Regeländerung.
 * Nicht zuständig: Inhalt der Benachrichtigung (ClassLiveNotifier) oder Planungsregeln (ClassLivePlanner).
 */
package com.tequila.tumcalendarcontrol.notify

import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfiguration
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfigurationStore
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.tequila.tumcalendarcontrol.widget.CourseShortNames
import com.tequila.tumcalendarcontrol.widget.ConfirmedSchedule
import java.time.Instant
import java.time.ZoneId

object ClassLiveScheduler {
    internal const val ACTION_REFRESH = "com.tequila.tumcalendarcontrol.notify.CLASS_LIVE_REFRESH"

    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Bei wiederhergestelltem Prozess immer aktuelle Daten verwenden. Kein Wecker enthält Kursdaten. */
    internal fun requestRefresh(context: Context, finished: () -> Unit = {}) {
        val app = context.applicationContext
        worker.execute {
            try {
                refresh(app)
            } finally {
                finished()
            }
        }
    }

    /** Auch nach Programmstart, Neustart, Update und Änderungen der Kalenderzuordnungen. */
    fun refresh(context: Context, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
        refreshBound(context, now, zone) { PrivateSyncConfigurationStore(context.applicationContext).load() }
    }

    /** Nur aktuell gebundene Ziele zulassen. Fehlende Konfiguration darf keine fremde Anzeige freigeben. */
    @Synchronized
    internal fun refreshBound(context: Context, now: Instant, zone: ZoneId, configuration: () -> PrivateSyncConfiguration) {
        val app = context.applicationContext
        val settings = ClassLiveSettingsStore(app).read().value
        val inactive = LivePlan(null, null, false)
        if (settings?.enabled != true || !runCatching { ClassLiveNotifier.canPost(app) }.getOrDefault(false)) {
            ClassLiveNotifier.cancel(app)
            schedule(app, inactive)
            return
        }
        val events = ConfirmedSchedule.read(app, configuration).events
        val plan = ClassLivePlanner.plan(events, settings, now)
        val current = plan.current
        try {
            if (current == null) ClassLiveNotifier.cancel(app)
            else {
                val names = runCatching { CourseShortNames(app).load() }.getOrDefault(emptyMap())
                val name = CourseShortNames.resolve(names, events)[current.event.courseId] ?: current.event.title
                ClassLiveNotifier.show(app, current, name, now, zone)
            }
            schedule(app, if (ClassLiveNotifier.canPost(app)) plan else inactive)
        } catch (_: SecurityException) {
            // Zwischen Prüfung und Zustellung können Rechte entzogen werden.
            ClassLiveNotifier.cancel(app)
            schedule(app, inactive)
        }
    }

    /**
     * Ungenaues Fenster (Android dehnt kürzere Fenster ohnehin auf etwa 10 Minuten): Hinweisbeginn im Fenster davor, Beginn und
     * Ende im Fenster danach. Das System darf verzögern. Gleicher PendingIntent ersetzt den vorherigen Wecker.
     */
    private fun schedule(context: Context, plan: LivePlan) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = PendingIntent.getBroadcast(
            context, 0, Intent(context, ClassLiveReceiver::class.java).setAction(ACTION_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = plan.nextCheck ?: run { alarms.cancel(pending); return }
        val window = ClassLivePlanner.EARLY_TOLERANCE
        val start = if (plan.early) at.minus(window) else at
        alarms.setWindow(AlarmManager.RTC_WAKEUP, start.toEpochMilli(), window.toMillis(), pending)
    }
}

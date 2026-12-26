/*
 * Aufgabe: Einstellungsseite der Live-Kursbenachrichtigung: Erklärung, Schalter, separate Rechteanfrage,
 *   Stand der Live-Updates im System, Vorlauf, „auch blaue Kurse“ und
 *   Testbenachrichtigung mit Anzeige, ob das System sie hochgestuft hat.
 * Ein-/Ausgabe: ClassLiveSettingsStore -> Bedienelemente; Änderungen -> speichern und ClassLiveScheduler.refresh.
 * Nebenwirkungen: Nur private Einstellungen, Systemdialog der Benachrichtigungsberechtigung, Neuplanung von
 *   Benachrichtigung und Wecker; kein Netzwerk, keine Kalender- oder Regeländerung.
 * Nicht zuständig: Planung, Inhalt der Benachrichtigung oder Wecker (notify-Paket).
 */
package com.tequila.tumcalendarcontrol.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.notify.ClassLiveLeadOptions
import com.tequila.tumcalendarcontrol.notify.ClassLiveNotifier
import com.tequila.tumcalendarcontrol.notify.ClassLiveScheduler
import com.tequila.tumcalendarcontrol.notify.ClassLiveSettings
import com.tequila.tumcalendarcontrol.notify.ClassLiveSettingsStore
import com.tequila.tumcalendarcontrol.ui.design.DesignCheck
import com.tequila.tumcalendarcontrol.ui.design.DesignChips
import com.tequila.tumcalendarcontrol.ui.design.DesignPage
import com.tequila.tumcalendarcontrol.ui.design.DesignPillButton
import com.tequila.tumcalendarcontrol.ui.design.DesignSection
import com.tequila.tumcalendarcontrol.ui.design.DesignText
import com.tequila.tumcalendarcontrol.ui.design.LocalDesignColors

private val LiveInset = Modifier.padding(horizontal = 4.dp)

@Composable
fun ClassLiveScreen() {
    val context = LocalContext.current
    val store = remember(context) { ClassLiveSettingsStore(context) }
    var saved by remember(store) { mutableStateOf(store.read().value) }
    val settings = saved
    if (settings == null) {
        DesignPage(contentTag = "class-live-content") {
            DesignText(tr(message(1054)), 13, LiveInset, color = LocalDesignColors.current.danger)
            DesignPillButton(tr(message(958)), Modifier.testTag("class-live-retry"), primary = false) {
                saved = store.read().value
                ClassLiveScheduler.requestRefresh(context)
            }
        }
        return
    }
    var permissionMissing by remember { mutableStateOf(!ClassLiveNotifier.canPost(context)) }
    androidx.compose.runtime.DisposableEffect(context) {
        val owner = context as? androidx.lifecycle.LifecycleOwner
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) permissionMissing = !ClassLiveNotifier.canPost(context)
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    var testSent by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Boolean?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionMissing = !ClassLiveNotifier.canPost(context)
        ClassLiveScheduler.requestRefresh(context)
    }
    fun change(next: ClassLiveSettings) {
        saved = if (store.save(next)) next else null
        ClassLiveScheduler.requestRefresh(context)
    }
    DesignPage(contentTag = "class-live-content") {
        DesignText(tr(message(927)), 12, LiveInset, muted = true)
        DesignCheck(tr(message(926)), settings.enabled, LiveInset.testTag("class-live-enabled")) { enabled ->
            change(settings.copy(enabled = enabled))
        }
        if (settings.enabled && remember(context, settings.enabled) {
                com.tequila.tumcalendarcontrol.widget.ConfirmedSchedule.read(context).needsReview
            }) {
            DesignText(tr(message(1047)), 12, LiveInset.testTag("class-live-review"), muted = true)
        }
        if (permissionMissing) {
            DesignText(tr(message(939)), 12, LiveInset.testTag("class-live-permission"), color = LocalDesignColors.current.danger)
            if (Build.VERSION.SDK_INT >= 33 && !ClassLiveNotifier.hasPermission(context)) {
                DesignPillButton(tr(message(1053)), Modifier.testTag("class-live-request"), primary = false) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        if (settings.enabled && !permissionMissing) {
            DesignText(tr(message(if (ClassLiveNotifier.canPromote(context)) 937 else 938)), 12, LiveInset.testTag("class-live-promotion"), muted = true)
        }
        DesignSection(tr(message(928)), LiveInset)
        DesignChips(ClassLiveLeadOptions.map { tr(message(929, it)) }, ClassLiveLeadOptions.indexOf(settings.leadMinutes), Modifier.testTag("class-live-lead")) {
            change(settings.copy(leadMinutes = ClassLiveLeadOptions[it]))
        }
        DesignCheck(tr(message(930)), settings.includeChooseToAttend, LiveInset.testTag("class-live-choose")) { change(settings.copy(includeChooseToAttend = it)) }

        // Testbenachrichtigung: zeigt auf dem Gerät sofort, ob das System sie als Live-Update hochstuft.
        DesignPillButton(tr(message(944)), Modifier.testTag("class-live-test"), primary = false) {
            permissionMissing = !ClassLiveNotifier.canPost(context)
            if (permissionMissing) return@DesignPillButton
            ClassLiveNotifier.showTest(context)
            testResult = ClassLiveNotifier.isPromoted(context)
            testSent = true
        }
        if (testSent && !permissionMissing) {
            DesignText(tr(message(if (testResult == true) 945 else 946)), 12, LiveInset.testTag("class-live-test-result"), muted = testResult != true)
            DesignText(tr(message(947)), 11, LiveInset, muted = true)
        }
    }
}

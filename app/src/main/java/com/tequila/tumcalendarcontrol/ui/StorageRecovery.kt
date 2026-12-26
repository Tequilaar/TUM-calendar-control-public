/*
 * Aufgabe: Vor dem Start bei unlesbaren Daten einen sicheren Wiederholungsweg anbieten.
 * Ein-/Ausgabe: technische Fehlerklasse -> lokalisierte Meldung und bewusste Wiederholung.
 * Nebenwirkungen: nur Aufruf der übergebenen Aktion.
 * Nicht zuständig: Zurücksetzen, Verbindungsaufbau oder automatische Schreibversuche.
 */
package com.tequila.tumcalendarcontrol.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.tequila.tumcalendarcontrol.i18n.AppLanguage
import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.sync.StorageStatus
import com.tequila.tumcalendarcontrol.ui.design.DesignNote
import com.tequila.tumcalendarcontrol.ui.design.DesignPage
import com.tequila.tumcalendarcontrol.ui.design.DesignPillButton

@Composable
internal fun StorageRecovery(language: AppLanguage, status: StorageStatus, retry: () -> Unit) {
    val reason = when (status) {
        StorageStatus.DAMAGED -> message(955)
        StorageStatus.UNSUPPORTED -> message(956)
        StorageStatus.KEY_MISSING, StorageStatus.DECRYPTION_FAILED -> message(959)
        else -> message(957)
    }
    CompositionLocalProvider(LocalAppLanguage provides LanguageSelection(language)) {
        TumCalendarTheme(ThemeMode.SYSTEM) {
            DesignPage(contentTag = "storage-recovery") {
                DesignNote(tr(message(954)), tr(reason), error = true)
                DesignPillButton(tr(message(958)), onClick = retry)
            }
        }
    }
}

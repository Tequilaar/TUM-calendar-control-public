/*
 * Aufgabe: Bei unlesbaren Daten Wiederholung oder ausdrücklich bestätigte lokale Rettung anbieten.
 * Ein-/Ausgabe: technische Fehlerklasse und geprüfter Entwurf -> Auswahl und lokales Ergebnis.
 * Nebenwirkungen: gewählte SAF-Datei lesen, nach Bestätigung Original sichern und lokal wiederherstellen.
 * Nicht zuständig: Schlüssel ersetzen, externe Kalender, automatische Ausgabe oder Löschen von Sicherungen.
 */
package com.tequila.tumcalendarcontrol.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.tequila.tumcalendarcontrol.i18n.AppLanguage
import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory
import com.tequila.tumcalendarcontrol.sync.RuleLedger
import com.tequila.tumcalendarcontrol.sync.RuleLedgerBackup
import com.tequila.tumcalendarcontrol.sync.RuleLedgerPreferences
import com.tequila.tumcalendarcontrol.sync.StorageStatus
import com.tequila.tumcalendarcontrol.ui.design.DesignConfirmDialog
import com.tequila.tumcalendarcontrol.ui.design.DesignConfirmRequest
import com.tequila.tumcalendarcontrol.ui.design.DesignNote
import com.tequila.tumcalendarcontrol.ui.design.DesignPage
import com.tequila.tumcalendarcontrol.ui.design.DesignPillButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun StorageRecovery(
    language: AppLanguage,
    status: StorageStatus,
    ledger: RuleLedgerPreferences? = null,
    snapshots: SourceSnapshotPreferences? = null,
    retry: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = remember(ledger, status) { ledger?.damagedOriginal() }
    val salvage = remember(snapshots, status) { snapshots?.recoverable() }
    var draft by remember { mutableStateOf<RuleLedgerBackup?>(null) }
    var restoreSnapshot by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var historyBlocked by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            draft = withContext(Dispatchers.IO) { context.contentResolver.readRuleBackup(uri) }
            historyBlocked = draft?.let {
                val ledgerDraft = RuleLedger(rules = it.rules, groupRules = it.groupRules)
                !AttendanceHistory(java.time.Instant.now()).permitsReplacement(RuleLedger(), ledgerDraft)
            } == true
            if (historyBlocked) draft = null
            failed = draft == null
            busy = false
        }
    }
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
                DesignPillButton(tr(message(958)), enabled = !busy, onClick = retry)
                if (original != null) DesignPillButton(tr(message(492)), primary = false, enabled = !busy) {
                    select.launch(arrayOf("text/plain", "application/octet-stream"))
                }
                if (salvage != null) DesignPillButton(tr(message(963)), primary = false) { restoreSnapshot = true }
                if (failed) DesignNote(tr(message(954)), tr(if (historyBlocked) message(1000) else message(267)), error = true)
            }
            val candidate = draft
            val summary = candidate?.summary
            DesignConfirmDialog(if (candidate == null && !restoreSnapshot) null else DesignConfirmRequest(
                kicker = tr(message(719)),
                title = tr(if (summary != null) message(493) else message(963)),
                body = tr(if (summary != null) message(494, summary.ruleCount, summary.groupRuleCount, summary.manualEventCount) else message(964)),
                note = if (candidate == null) "" else tr(message(962)),
                cancelLabel = tr(message(197)), confirmLabel = tr(message(495)), danger = true,
                onCancel = { draft = null; restoreSnapshot = false },
                onConfirm = {
                    val ok = if (candidate != null && original != null) ledger?.restoreDamaged(original, candidate) == true
                        else restoreSnapshot && snapshots?.restoreReadable() == true
                    draft = null
                    restoreSnapshot = false
                    failed = !ok
                    if (ok) retry()
                },
            ))
        }
    }
}

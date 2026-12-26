/*
 * Aufgabe: Alte und neue Einzeltermine vor einer lokalen Aliasbindung gemeinsam zeigen.
 * Ein-/Ausgabe: Flüchtiger Abgleich -> Bestätigung oder Verwerfen des gesamten Vorschlags.
 * Nebenwirkungen: Nur Zustandsrückruf. Keine Ausgabe, Anmeldung oder Zielabfrage.
 * Nicht zuständig: Ermittlung der Zuordnungen oder Ändern der Regeln.
 */
package com.tequila.tumcalendarcontrol.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory
import com.tequila.tumcalendarcontrol.ui.design.DesignFrostCard
import com.tequila.tumcalendarcontrol.ui.design.DesignLine
import com.tequila.tumcalendarcontrol.ui.design.DesignPillButton
import com.tequila.tumcalendarcontrol.ui.design.DesignText
import java.time.format.DateTimeFormatter

/** Lange Listen scrollen innerhalb des Dialogs. UID, Ziel-IDs und Marker werden nicht angezeigt. */
@Composable
internal fun IdentityReviewDialog(state: CalendarControlState) {
    val plan = state.sourceWorkflow.identityReview ?: return
    val pairs = plan.transition.proposals
    val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm XXX").withZone(AttendanceHistory.zone)
    val cancel = { state.resolveIdentityReview(plan, false) }
    Dialog(onDismissRequest = cancel) {
        DesignFrostCard(Modifier.testTag("identity-review")) {
            DesignText(tr(message(1019, pairs.size)), 20, serif = true)
            Column(
                Modifier.weight(1f, fill = false).heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DesignText(tr(message(1020)), 13, muted = true)
                pairs.forEach { pair ->
                    DesignLine()
                    DesignText(pair.old.title, 15)
                    if (pair.old.title != pair.replacement.title) DesignText(pair.replacement.title, 15)
                    DesignText(tr(message(1021, format.format(pair.old.startsAt), format.format(pair.replacement.startsAt))), 13)
                    if (pair.selected) DesignText(tr(message(1024)), 12, muted = true)
                    if (pair.exception) DesignText(tr(message(1025)), 12, muted = true)
                    pair.targets.forEach { target -> DesignText(tr(message(1026, target.outputLabel())), 12, muted = true) }
                }
            }
            DesignPillButton(tr(message(1022)), Modifier.fillMaxWidth().testTag("identity-accept")) {
                state.resolveIdentityReview(plan, true)
            }
            DesignPillButton(tr(message(197)), Modifier.fillMaxWidth().testTag("identity-cancel"), primary = false, onClick = cancel)
        }
    }
}

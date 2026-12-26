/*
 * Aufgabe: Unveränderliche Kennungen, Auswahl, Einzelausnahme und wiederholte Ausgabe prüfen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.sync.IcalFixtures.read
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.single
import org.junit.Assert.*
import org.junit.Test

class IcalIdentityRegressionTest {
    private val later = "DTSTART:20260204T100000Z\nDTEND:20260204T110000Z"

    @Test fun fixedKeysAndPlatformMarkers() {
        assertEquals("ce8e9a1e2295678a2146598044e2591c745868d55962494424787434e2fbcf33",
            ManagedEventIdentity("fixed-course", "2026-09-21T08:00:00Z").opaqueKey())
        assertEquals("425577cb9d475f0fe7ece2bdf7647fe0d5c0626b69fb6aae8a02c359909e4018",
            ManagedEventIdentity("fixed-course", "single:v1").opaqueKey())
        assertEquals("2f4b6cdf614252193bf5ba9cedcf4dbff5224694ced04fda1abf4a94186a9d2b",
            ManagedEventIdentity("manual:seven", "seven").opaqueKey())
    }

    @Test fun twoUnmarkedEventsWithOneUidAreRejectedEvenOutsideTheWindow() {
        assertThrows(IllegalArgumentException::class.java) { read(single, later, until = IcalFixtures.FEB) }
        assertThrows(IllegalArgumentException::class.java) { read(single, single + "\nSUMMARY:alternate") }
    }

    @Test fun manualNamespaceCannotBeClaimedByASource() {
        val input = IcalFixtures.calendar(single).replace("fixed-course", "manual:seven")
        assertThrows(IllegalArgumentException::class.java) {
            IcalSourceParser().parse(input, java.time.Instant.parse(IcalFixtures.JAN), java.time.Instant.parse(IcalFixtures.FEB))
        }
    }
}

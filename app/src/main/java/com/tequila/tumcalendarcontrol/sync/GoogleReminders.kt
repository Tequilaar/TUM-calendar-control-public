/*
 * Aufgabe: Google-Vorgabe, leere Liste und alle einzelnen Erinnerungen unterscheiden.
 * Ein-/Ausgabe: Ereignis-JSON und bestätigte Differenz -> zusammengeführte Erinnerungen.
 * Nebenwirkungen: Ändert nur das übergebene JSON-Objekt im Speicher.
 * Nicht zuständig: HTTP, OAuth und Dialoge.
 */
package com.tequila.tumcalendarcontrol.sync

import org.json.JSONArray
import org.json.JSONObject

internal fun googleInventory(event: JSONObject): ReminderInventory {
    if (!event.has("reminders")) return ReminderInventory(useDefault = true)
    val raw = event.getJSONObject("reminders")
    val defaults = raw.get("useDefault") as Boolean
    val entries = if (raw.has("overrides")) raw.getJSONArray("overrides") else JSONArray()
    require(!defaults || entries.length() == 0)
    return ReminderInventory((0 until entries.length()).map { index ->
        val item = entries.getJSONObject(index)
        val method = item.getString("method")
        val minutes = item.get("minutes") as Int
        require(method in setOf("popup", "email") && minutes in 0..40320)
        ReminderRow(minutes, method)
    }, defaults).canonical()
}

/** Ohne explizite Änderung das Originalobjekt unangetastet lassen, auch bei einer reinen Titeländerung. */
internal fun JSONObject.mergeReminders(delta: ReminderDelta) {
    check(!delta.conflict && googleInventory(this) == delta.before)
    if (!delta.changed) return
    val raw = optJSONObject("reminders") ?: JSONObject()
    val original = raw.optJSONArray("overrides") ?: JSONArray()
    raw.put("useDefault", delta.after.useDefault)
    if (delta.after.useDefault) raw.remove("overrides")
    else {
        val updated = JSONArray()
        for (index in 0 until original.length()) {
            val item = original.getJSONObject(index)
            if (ReminderRow(item.getInt("minutes"), item.getString("method")) != delta.removed) updated.put(item)
        }
        delta.inserted?.let { updated.put(JSONObject().put("method", it.method).put("minutes", it.minutes)) }
        raw.put("overrides", updated)
    }
    put("reminders", raw)
    check(googleInventory(this) == delta.after)
}

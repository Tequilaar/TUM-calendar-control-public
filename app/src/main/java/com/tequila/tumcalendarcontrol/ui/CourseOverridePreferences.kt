/*
 * Aufgabe: Favoriten und lokale Namens-/Zeit-/Ortsänderungen privat speichern.
 * Ein-/Ausgabe: Course-IDs und lokale Änderungen -> private Anzeige-/Favoritenmetadaten.
 * Nebenwirkungen: Nur app-private Anzeige-/Favoritenpräferenzen.
 * Nicht zuständig: Abonnementpersistenz, TUM-Abruf, Originalkursänderungen oder Kalenderausgabe.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.i18n.message

import android.content.Context
import com.tequila.tumcalendarcontrol.sync.StorageRead
import com.tequila.tumcalendarcontrol.sync.StorageStatus
import com.tequila.tumcalendarcontrol.sync.storageRead
import com.tequila.tumcalendarcontrol.domain.Course
import com.tequila.tumcalendarcontrol.domain.CourseLocalOverride
import com.tequila.tumcalendarcontrol.domain.CourseMeetingTime
import com.tequila.tumcalendarcontrol.domain.CourseWeekday

class CourseOverridePreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun applyTo(courses: List<Course>): List<Course> = courses.map { course ->
        val presentation = presentationFor(course.id)
        course.copy(
            isFavorite = presentation.isFavorite ?: course.isFavorite,
            localOverride = presentation.localOverride,
        )
    }

    /** Nur lokale Anzeigemetadaten zurückgeben; keine Quelltitel oder iCal-Inhalte in Präferenzen. */
    internal fun read(): StorageRead<Map<String, CoursePresentation>> = storageRead {
        val fields = preferences.all.keys - TRANSACTION
        if (fields.isEmpty()) return@storageRead StorageRead.initial(emptyMap())
        if (fields.any { courseIdFromKey(it) == null }) return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
        val data = runCatching { loadPresentations() }.getOrElse { return@storageRead StorageRead.failed(StorageStatus.DAMAGED) }
        StorageRead.valid(data, data.isEmpty())
    }

    fun loadPresentations(): Map<String, CoursePresentation> = preferences.all.keys
        .mapNotNull(::courseIdFromKey)
        .toSet()
        .associateWith(::presentationFor)

    /** Quittung und Anzeigeänderungen landen gemeinsam in derselben Datei. */
    fun save(courses: List<Course>, transaction: String? = null): Boolean {
        if (read().value == null) return false
        val before = preferences.all
        val editor = preferences.edit()
        if (transaction != null) editor.putString(TRANSACTION, transaction)
        editor.apply {
            courses.forEach { course ->
                editor.putBoolean(key(course.id, "favorite"), course.isFavorite)
                editor.putString(key(course.id, "title"), course.localOverride.title)
                editor.putString(key(course.id, "schedule"), course.localOverride.schedule)
                editor.putString(key(course.id, "location"), course.localOverride.location)
                course.localOverride.meetingTime?.let { time ->
                    editor.putString(key(course.id, "weekday"), time.weekday.name)
                    editor.putInt(key(course.id, "start_hour"), time.startHour)
                    editor.putInt(key(course.id, "start_minute"), time.startMinute)
                    editor.putInt(key(course.id, "end_hour"), time.endHour)
                    editor.putInt(key(course.id, "end_minute"), time.endMinute)
                } ?: removeMeetingTime(editor, course.id)
            }
        }
        if (runCatching { editor.commit() }.getOrDefault(false)) return true
        val restore = preferences.edit()
        (preferences.all.keys - before.keys).forEach { restore.remove(it) }
        before.forEach { (key, value) ->
            when (value) {
                is Boolean -> restore.putBoolean(key, value)
                is Int -> restore.putInt(key, value)
                is String -> restore.putString(key, value)
            }
        }
        restore.commit()
        return false
    }

    private fun presentationFor(courseId: String): CoursePresentation = CoursePresentation(
        isFavorite = preferences.takeIf { it.contains(key(courseId, "favorite")) }
            ?.getBoolean(key(courseId, "favorite"), false),
        localOverride = CourseLocalOverride(
            title = preferences.getString(key(courseId, "title"), null),
            schedule = preferences.getString(key(courseId, "schedule"), null),
            location = preferences.getString(key(courseId, "location"), null),
            meetingTime = meetingTime(courseId),
        ),
    )

    private fun removeMeetingTime(editor: android.content.SharedPreferences.Editor, courseId: String) {
        listOf("weekday", "start_hour", "start_minute", "end_hour", "end_minute").forEach { field ->
            editor.remove(key(courseId, field))
        }
    }

    private fun courseIdFromKey(preferenceKey: String): String? {
        val prefix = "course_override_"
        val suffix = FIELDS.firstOrNull { preferenceKey.endsWith("_${(it)}") } ?: return null
        return preferenceKey.removePrefix(prefix).removeSuffix("_${(suffix)}").takeIf { preferenceKey.startsWith(prefix) && it.isNotBlank() }
    }

    private fun key(courseId: String, field: String) = "course_override_${(courseId)}_${(field)}"
    private fun meetingTime(courseId: String): CourseMeetingTime? {
        val weekday = preferences.getString(key(courseId, "weekday"), null)
        if (weekday == null) {
            require(listOf("start_hour", "start_minute", "end_hour", "end_minute").none { preferences.contains(key(courseId, it)) })
            return null
        }
        return CourseMeetingTime(CourseWeekday.valueOf(weekday), preferences.getInt(key(courseId, "start_hour"), -1), preferences.getInt(key(courseId, "start_minute"), -1), preferences.getInt(key(courseId, "end_hour"), -1), preferences.getInt(key(courseId, "end_minute"), -1))
    }
    private companion object {
        const val TRANSACTION = "ledger_receipt_v1"
        const val FILE_NAME = "course_overrides"
        val FIELDS = setOf("favorite", "title", "schedule", "location", "weekday", "start_hour", "start_minute", "end_hour", "end_minute")
    }
}

/** Nur lokale Benutzeranzeige speichern; null übernimmt Standardfavorit des Kurses. */
data class CoursePresentation(
    val isFavorite: Boolean? = null,
    val localOverride: CourseLocalOverride = CourseLocalOverride(),
)

package dev.eduartesync.calendar

import android.content.Context
import dev.eduartesync.R
import dev.eduartesync.settings.AppLocale
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A change to the schedule, in words a person can read in a notification. */
data class ScheduleChange(val kind: Kind, val text: String) {
    enum class Kind { ADDED, REMOVED, MOVED, CANCELLED, CHANGED }
}

private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

/** Strings used when describing schedule changes (defaults to English for pure-JVM unit tests). */
data class ChangeLabels(
    val dayFormat: DateTimeFormatter = DAY,
    val isCancelled: (String) -> String = { "$it is cancelled" },
    val noLongerCancelled: (String) -> String = { "$it is no longer cancelled" },
    val roomChanged: (String, String, String) -> String = { where, oldRoom, newRoom -> "$where: room $oldRoom → $newRoom" },
    val roomNone: String = "none",
) {
    companion object {
        fun from(context: Context): ChangeLabels {
            val localized = AppLocale.localize(context)
            return ChangeLabels(
                dayFormat = DateTimeFormatter.ofPattern("EEE d MMM", AppLocale.displayLocale(localized)),
                isCancelled = { localized.getString(R.string.changes_is_cancelled, it) },
                noLongerCancelled = { localized.getString(R.string.changes_no_longer_cancelled, it) },
                roomChanged = { where, oldRoom, newRoom ->
                    localized.getString(R.string.changes_room_changed, where, oldRoom, newRoom)
                },
                roomNone = localized.getString(R.string.changes_room_none),
            )
        }
    }
}

/**
 * Turns a [SyncPlan] into readable changes. Calendar housekeeping is left out: duplicates
 * being removed, events edited on the phone being restored, and color-only or style-only
 * updates. Only lessons starting inside [window] (epoch millis) count, so days that are new
 * to the calendar, or that dropped out of the sync range, aren't reported as changes.
 */
fun describeChanges(
    existing: List<ExistingEvent>,
    plan: SyncPlan,
    zone: ZoneId,
    window: LongRange = Long.MIN_VALUE..Long.MAX_VALUE,
    labels: ChangeLabels = ChangeLabels(),
): List<ScheduleChange> {
    val byRow = existing.associateBy { it.rowId }
    val deleted = plan.deletes.mapNotNull { byRow[it] }
    val keptKeys = existing.filter { it.rowId !in plan.deletes }.mapNotNull { it.key }.toSet()
    val insertedKeys = plan.inserts.map { it.first }.toSet()

    // A real removal is a lesson whose key is gone; anything else was a duplicate or a restore.
    val removed = deleted
        .filter { !it.deleted && it.key != null && it.key !in keptKeys && it.key !in insertedKeys }
        .map { it.fields }
        .filter { it.startMillis in window }
        .toMutableList()
    val restoredKeys = deleted.filter { it.key in insertedKeys }.mapNotNull { it.key }.toSet()
    val added = plan.inserts.filter { it.first !in restoredKeys }.map { it.second }
        .filter { it.startMillis in window }

    val changes = mutableListOf<ScheduleChange>()
    fun day(f: EventFields) = labels.dayFormat.format(Instant.ofEpochMilli(f.startMillis).atZone(zone))
    fun time(millis: Long) = TIME.format(Instant.ofEpochMilli(millis).atZone(zone))
    fun span(f: EventFields) = "${time(f.startMillis)}-${time(f.endMillis)}"
    // The title without the room the "room in title" setting may have added; the room is shown separately.
    fun name(f: EventFields) = if (f.location.isEmpty()) f.title else f.title
        .removeSuffix("$ROOM_SEPARATOR${f.location}")
        .replaceFirst("${f.location}$ROOM_SEPARATOR", "")
    fun subject(f: EventFields) = name(f).removePrefix(CANCELLED_PREFIX)

    for (new in added) {
        // A new time changes the lesson's key, so a move shows up as a removal plus an addition.
        val old = removed.firstOrNull { subject(it) == subject(new) && day(it) == day(new) }
        if (old != null) {
            removed -= old
            changes += ScheduleChange(
                ScheduleChange.Kind.MOVED,
                "${subject(new)} ${day(new)}: ${span(old)} → ${span(new)}",
            )
        } else {
            changes += ScheduleChange(
                ScheduleChange.Kind.ADDED,
                "${name(new)} ${day(new)} ${span(new)}${new.location.let { if (it.isEmpty()) "" else ", $it" }}",
            )
        }
    }
    for (old in removed) {
        changes += ScheduleChange(ScheduleChange.Kind.REMOVED, "${subject(old)} ${day(old)} ${span(old)}")
    }
    for ((rowId, new) in plan.updates) {
        val old = byRow[rowId]?.fields ?: continue
        if (old.startMillis !in window && new.startMillis !in window) continue
        val where = "${subject(new)} ${day(new)} ${time(new.startMillis)}"
        changes += when {
            new.title.startsWith(CANCELLED_PREFIX) && !old.title.startsWith(CANCELLED_PREFIX) ->
                ScheduleChange(ScheduleChange.Kind.CANCELLED, labels.isCancelled(where))
            old.title.startsWith(CANCELLED_PREFIX) && !new.title.startsWith(CANCELLED_PREFIX) ->
                ScheduleChange(ScheduleChange.Kind.CHANGED, labels.noLongerCancelled(where))
            old.location != new.location ->
                ScheduleChange(
                    ScheduleChange.Kind.CHANGED,
                    labels.roomChanged(where, old.location.ifEmpty { labels.roomNone }, new.location.ifEmpty { labels.roomNone }),
                )
            old.startMillis != new.startMillis || old.endMillis != new.endMillis ->
                ScheduleChange(ScheduleChange.Kind.MOVED, "${subject(new)} ${day(new)}: ${span(old)} → ${span(new)}")
            else -> continue
        }
    }
    return changes
}

/** What [summarize] says when nothing changed. */
const val NO_CHANGES = "no changes"

/** "2 added, 1 moved" or "no changes". */
fun summarize(changes: List<ScheduleChange>): String {
    if (changes.isEmpty()) return NO_CHANGES
    return ScheduleChange.Kind.entries
        .mapNotNull { kind ->
            val n = changes.count { it.kind == kind }
            if (n == 0) null else "$n ${kind.name.lowercase()}"
        }
        .joinToString(", ")
}

fun summarize(context: Context, changes: List<ScheduleChange>): String {
    val localized = AppLocale.localize(context)
    if (changes.isEmpty()) return localized.getString(R.string.changes_none)
    return ScheduleChange.Kind.entries
        .mapNotNull { kind ->
            val n = changes.count { it.kind == kind }
            if (n == 0) null else localized.getString(
                when (kind) {
                    ScheduleChange.Kind.ADDED -> R.string.changes_added
                    ScheduleChange.Kind.REMOVED -> R.string.changes_removed
                    ScheduleChange.Kind.MOVED -> R.string.changes_moved
                    ScheduleChange.Kind.CANCELLED -> R.string.changes_cancelled
                    ScheduleChange.Kind.CHANGED -> R.string.changes_changed
                },
                n,
            )
        }
        .joinToString(", ")
}

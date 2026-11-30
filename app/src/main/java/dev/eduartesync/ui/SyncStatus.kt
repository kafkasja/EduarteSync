package dev.eduartesync.ui

import android.content.Context
import dev.eduartesync.R
import dev.eduartesync.calendar.NO_CHANGES
import dev.eduartesync.settings.AppLocale
import dev.eduartesync.settings.SyncOutcome
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The state shown by the colored dot on the settings page. */
enum class SyncState { NEVER, OK, STALE, FAILED, LOGIN_NEEDED, SYNCING, WAITING }

/** What the main button on the status card does. */
enum class StatusAction { SYNC, LOG_IN }

data class StatusSummary(
    val state: SyncState,
    val headline: String,
    val subline: String,
    val action: StatusAction,
)

/** Turns the saved sync status into the plain-language lines on the settings page and the Schedule tab. */
object SyncStatus {
    /** After this long without a successful sync, the calendar may be out of date. */
    private const val STALE_AFTER_MS = 36 * 60 * 60 * 1000L

    /** Opening the app doesn't sync again when the last sync succeeded this recently. */
    private const val FRESH_MS = 2 * 60 * 1000L

    private val dayFormat = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val shortDayFormat = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /**
     * Pure-JVM overload (English), used by unit tests.
     * @param running a sync is running right now.
     * @param waiting a sync is queued but hasn't started, usually because there is no internet.
     */
    fun summarize(
        loggedIn: Boolean,
        lastSyncAt: Long,
        lastResult: String?,
        running: Boolean,
        waiting: Boolean,
        now: Long,
        outcome: SyncOutcome? = null,
    ): StatusSummary {
        if (!loggedIn) {
            return StatusSummary(SyncState.LOGIN_NEEDED, "Not logged in", "Log in to sync your schedule.", StatusAction.LOG_IN)
        }
        if (running) {
            return StatusSummary(SyncState.SYNCING, "Syncing…", "Getting your schedule from Eduarte.", StatusAction.SYNC)
        }
        if (waiting) {
            return StatusSummary(SyncState.WAITING, "Starting sync…", "If you're offline, it starts once you're back online.", StatusAction.SYNC)
        }
        val state = classify(lastSyncAt, lastResult, outcome, now)
        return when (state) {
            SyncState.NEVER ->
                StatusSummary(SyncState.NEVER, "Not synced yet", "Tap Sync now to fill your calendar.", StatusAction.SYNC)
            SyncState.LOGIN_NEEDED ->
                StatusSummary(SyncState.LOGIN_NEEDED, "Login expired", "Log in again to keep syncing.", StatusAction.LOG_IN)
            SyncState.FAILED ->
                StatusSummary(SyncState.FAILED, "Last sync failed", "Tried ${ago(lastSyncAt, now)}.", StatusAction.SYNC)
            SyncState.STALE ->
                StatusSummary(SyncState.STALE, "Might be out of date", "Last synced ${ago(lastSyncAt, now)}.", StatusAction.SYNC)
            else ->
                StatusSummary(SyncState.OK, "Up to date", "Synced ${ago(lastSyncAt, now)}.", StatusAction.SYNC)
        }
    }

    /** Localized status summary for Android UI. */
    fun summarize(
        context: Context,
        loggedIn: Boolean,
        lastSyncAt: Long,
        lastResult: String?,
        running: Boolean,
        waiting: Boolean,
        now: Long,
        outcome: SyncOutcome? = null,
    ): StatusSummary {
        if (!loggedIn) {
            return StatusSummary(
                SyncState.LOGIN_NEEDED,
                context.getString(R.string.status_not_logged_in_title),
                context.getString(R.string.status_not_logged_in_sub),
                StatusAction.LOG_IN,
            )
        }
        if (running) {
            return StatusSummary(
                SyncState.SYNCING,
                context.getString(R.string.status_syncing_title),
                context.getString(R.string.status_syncing_sub),
                StatusAction.SYNC,
            )
        }
        if (waiting) {
            return StatusSummary(
                SyncState.WAITING,
                context.getString(R.string.status_waiting_title),
                context.getString(R.string.status_waiting_sub),
                StatusAction.SYNC,
            )
        }
        return when (classify(lastSyncAt, lastResult, outcome, now)) {
            SyncState.NEVER -> StatusSummary(
                SyncState.NEVER,
                context.getString(R.string.status_never_title),
                context.getString(R.string.status_never_sub),
                StatusAction.SYNC,
            )
            SyncState.LOGIN_NEEDED -> StatusSummary(
                SyncState.LOGIN_NEEDED,
                context.getString(R.string.status_expired_title),
                context.getString(R.string.status_expired_sub),
                StatusAction.LOG_IN,
            )
            SyncState.FAILED -> StatusSummary(
                SyncState.FAILED,
                context.getString(R.string.status_failed_title),
                context.getString(R.string.status_failed_sub, ago(context, lastSyncAt, now)),
                StatusAction.SYNC,
            )
            SyncState.STALE -> StatusSummary(
                SyncState.STALE,
                context.getString(R.string.status_stale_title),
                context.getString(R.string.status_stale_sub, ago(context, lastSyncAt, now)),
                StatusAction.SYNC,
            )
            else -> StatusSummary(
                SyncState.OK,
                context.getString(R.string.status_ok_title),
                context.getString(R.string.status_ok_sub, ago(context, lastSyncAt, now)),
                StatusAction.SYNC,
            )
        }
    }

    private fun classify(lastSyncAt: Long, lastResult: String?, outcome: SyncOutcome?, now: Long): SyncState {
        if (lastSyncAt == 0L) return SyncState.NEVER
        val resolved = outcome ?: inferOutcome(lastResult.orEmpty())
        return when (resolved) {
            SyncOutcome.LOGIN_NEEDED -> SyncState.LOGIN_NEEDED
            SyncOutcome.FAILED -> SyncState.FAILED
            SyncOutcome.OK -> if (now - lastSyncAt > STALE_AFTER_MS) SyncState.STALE else SyncState.OK
        }
    }

    private fun inferOutcome(result: String): SyncOutcome = when {
        isLoginExpired(result) -> SyncOutcome.LOGIN_NEEDED
        isSuccessfulResult(result) -> SyncOutcome.OK
        else -> SyncOutcome.FAILED
    }

    fun isSuccessfulResult(result: String, outcome: SyncOutcome? = null): Boolean {
        if (outcome != null) return outcome == SyncOutcome.OK
        return result.startsWith("Synced") || result.contains("gesynchroniseerd") && !result.startsWith("Niet gesynchroniseerd") && !result.startsWith("Nog niet gesynchroniseerd")
    }

    /** One line for the Schedule tab's status icon (what a screen reader says), e.g. "Up to date · 3 min ago". */
    fun compact(summary: StatusSummary, lastSyncAt: Long, now: Long): String = when (summary.state) {
        SyncState.OK -> "Up to date · ${ago(lastSyncAt, now)}"
        SyncState.STALE -> "Might be out of date · ${ago(lastSyncAt, now)}"
        SyncState.FAILED -> "Last sync failed · ${ago(lastSyncAt, now)}"
        SyncState.LOGIN_NEEDED -> "Log in needed"
        SyncState.NEVER, SyncState.SYNCING, SyncState.WAITING -> summary.headline
    }

    fun compact(context: Context, summary: StatusSummary, lastSyncAt: Long, now: Long): String = when (summary.state) {
        SyncState.OK -> context.getString(R.string.status_compact_ok, ago(context, lastSyncAt, now))
        SyncState.STALE -> context.getString(R.string.status_compact_stale, ago(context, lastSyncAt, now))
        SyncState.FAILED -> context.getString(R.string.status_compact_failed, ago(context, lastSyncAt, now))
        SyncState.LOGIN_NEEDED -> context.getString(R.string.status_compact_login)
        SyncState.NEVER, SyncState.SYNCING, SyncState.WAITING -> summary.headline
    }

    /**
     * Whether the Schedule tab shows the result of a finished sync as a message: always when the
     * user started it ([userStarted]), otherwise only when it failed or the schedule changed.
     */
    fun shouldAnnounce(
        result: String,
        userStarted: Boolean,
        outcome: SyncOutcome? = null,
        noChangesLabel: String = NO_CHANGES,
    ): Boolean = userStarted || !isSuccessfulResult(result, outcome) ||
        (!result.endsWith(": $noChangesLabel") && !result.endsWith(": $NO_CHANGES"))

    /** Opening the app syncs, unless the last sync succeeded moments ago (e.g. reopened right away). */
    fun shouldSyncOnOpen(lastSyncAt: Long, lastResult: String?, now: Long, outcome: SyncOutcome? = null): Boolean =
        !(isSuccessfulResult(lastResult.orEmpty(), outcome) && now - lastSyncAt in 0 until FRESH_MS)

    fun isLoginExpired(result: String): Boolean {
        val text = result.lowercase()
        return (text.startsWith("not synced") &&
            (("login" in text && "expired" in text) || text.startsWith("not synced: log in needed"))) ||
            (text.startsWith("niet gesynchroniseerd") &&
                (("sessie" in text && "verlopen" in text) || text.startsWith("niet gesynchroniseerd: inloggen nodig")))
    }

    /** "just now", "12 min ago", "3 hours ago", "yesterday", "4 days ago". */
    fun ago(at: Long, now: Long): String {
        val minutes = maxOf(0L, now - at) / 60_000
        val hours = minutes / 60
        val days = hours / 24
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            hours == 1L -> "1 hour ago"
            hours < 24 -> "$hours hours ago"
            days == 1L -> "yesterday"
            else -> "$days days ago"
        }
    }

    fun ago(context: Context, at: Long, now: Long): String {
        val minutes = maxOf(0L, now - at) / 60_000
        val hours = minutes / 60
        val days = hours / 24
        return when {
            minutes < 1 -> context.getString(R.string.ago_just_now)
            minutes < 60 -> context.getString(R.string.ago_minutes, minutes)
            hours == 1L -> context.getString(R.string.ago_one_hour)
            hours < 24 -> context.getString(R.string.ago_hours, hours)
            days == 1L -> context.getString(R.string.ago_yesterday)
            else -> context.getString(R.string.ago_days, days)
        }
    }

    /** Which days the calendar covers (English, used by unit tests). */
    fun coverage(syncedUntil: LocalDate?, rangeEnd: LocalDate, today: LocalDate): String =
        if (syncedUntil != null && !syncedUntil.isBefore(today)) {
            if (syncedUntil == today) "Covers today only" else "Covers today until ${syncedUntil.format(dayFormat)}"
        } else {
            if (rangeEnd == today) "Next sync covers today only" else "Next sync covers today until ${rangeEnd.format(dayFormat)}"
        }

    fun coverage(context: Context, syncedUntil: LocalDate?, rangeEnd: LocalDate, today: LocalDate): String {
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM", AppLocale.displayLocale(context))
        return if (syncedUntil != null && !syncedUntil.isBefore(today)) {
            if (syncedUntil == today) context.getString(R.string.coverage_today_only)
            else context.getString(R.string.coverage_until, syncedUntil.format(fmt))
        } else {
            if (rangeEnd == today) context.getString(R.string.coverage_next_today_only)
            else context.getString(R.string.coverage_next_until, rangeEnd.format(fmt))
        }
    }

    /** "Next automatic sync around 23:40", "... tomorrow around 08:10", "... on Tue around 08:10". */
    fun nextSync(nextAt: Long, now: Long, zone: ZoneId): String {
        if (nextAt <= now) return "Next automatic sync soon"
        val time = Instant.ofEpochMilli(nextAt).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val clock = time.format(timeFormat)
        return when (time.toLocalDate()) {
            today -> "Next automatic sync around $clock"
            today.plusDays(1) -> "Next automatic sync tomorrow around $clock"
            else -> "Next automatic sync on ${time.format(shortDayFormat)} around $clock"
        }
    }

    fun nextSync(context: Context, nextAt: Long, now: Long, zone: ZoneId): String {
        if (nextAt <= now) return context.getString(R.string.next_sync_soon)
        val locale = AppLocale.displayLocale(context)
        val time = Instant.ofEpochMilli(nextAt).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val clock = time.format(timeFormat)
        return when (time.toLocalDate()) {
            today -> context.getString(R.string.next_sync_today, clock)
            today.plusDays(1) -> context.getString(R.string.next_sync_tomorrow, clock)
            else -> context.getString(R.string.next_sync_day, time.format(DateTimeFormatter.ofPattern("EEE", locale)), clock)
        }
    }
}

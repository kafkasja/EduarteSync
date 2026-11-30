package dev.eduartesync.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dev.eduartesync.Config
import dev.eduartesync.R
import dev.eduartesync.auth.SessionManager
import dev.eduartesync.calendar.CalendarWriter
import dev.eduartesync.calendar.summarize
import dev.eduartesync.model.Lesson
import dev.eduartesync.settings.AppLocale
import dev.eduartesync.settings.AppSettings
import dev.eduartesync.settings.SyncOutcome
import dev.eduartesync.source.AgendaFormatException
import dev.eduartesync.source.EduarteSource
import dev.eduartesync.source.SessionExpiredException
import dev.eduartesync.source.SignInPageException
import dev.eduartesync.source.mergeConsecutive
import dev.eduartesync.subjects.SubjectStore
import dev.eduartesync.ui.SyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate

/**
 * One sync: read the schedule from Eduarte, update the calendar, tell the user what happened.
 * A sync started by tapping the app icon reports back with a toast; background syncs only
 * notify about schedule changes and problems.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val manual get() = inputData.getBoolean(KEY_MANUAL, false)
    private fun localizedContext() = AppLocale.localize(applicationContext)

    // The periodic and the manual sync are separate jobs. Running them at the same time could
    // insert the same lesson twice, so they take turns.
    override suspend fun doWork(): Result = syncLock.withLock { sync() }

    /** Only used on Android 11 and older, where a manual (expedited) sync runs as a foreground job. */
    override suspend fun getForegroundInfo(): ForegroundInfo = Notifier.syncingForegroundInfo(applicationContext)

    private suspend fun sync(): Result {
        // A sync that just worked makes an automatic one unnecessary. That happens after logging
        // in: the login's sync, the one for opening the app and the background sync (which runs
        // once right away when it is first scheduled) all queue up behind each other.
        val automatic = !manual || inputData.getBoolean(KEY_ON_OPEN, false)
        val last = AppSettings(applicationContext)
        if (automatic && !SyncStatus.shouldSyncOnOpen(last.lastSyncAt, last.lastSyncResult, System.currentTimeMillis(), last.lastSyncOutcome)) {
            Log.i(TAG, "Skipped: synced moments ago")
            return Result.success()
        }
        val context = localizedContext()
        if (!SessionManager.isLoggedIn(context)) {
            Notifier.loginRequired(context)
            return Result.success()
        }
        if (!CalendarWriter.hasPermission(context)) {
            report(context.getString(R.string.sync_no_calendar_access), outcome = SyncOutcome.FAILED)
            return Result.success()
        }

        // From today up to the range picked in settings; days that already passed are never touched.
        val settings = AppSettings(context)
        val from = LocalDate.now(Config.ZONE)
        val to = settings.range.lastDay(from)

        val lessons = try {
            mergeConsecutive(fetch(from, to))
        } catch (e: SessionExpiredException) {
            Notifier.clearApproveSignIn(context)
            Notifier.loginRequired(context, e.reason)
            report(
                context.getString(R.string.sync_login_needed_report, Notifier.loginRequiredText(context, e.reason)),
                outcome = SyncOutcome.LOGIN_NEEDED,
            )
            return Result.success()
        } catch (e: CancellationException) {
            // WorkManager stopped the job (constraints, app update, user): not a failure to report.
            Notifier.clearApproveSignIn(context)
            throw e
        } catch (e: Throwable) {
            Notifier.clearApproveSignIn(context)
            Log.w(TAG, "Sync failed (attempt $runAttemptCount)", e)
            val problem = SyncProblem.from(context, e)
            // A background sync tries again a few times when the connection failed; a manual
            // sync already tried twice and the user sees the result right away.
            if (!manual && e is IOException && runAttemptCount < MAX_RETRIES) {
                saveResult(
                    "${context.getString(R.string.sync_retrying_report, problem.message)}\n(${problem.details})",
                    SyncOutcome.FAILED,
                )
                return Result.retry()
            }
            return failed(problem)
        }
        Notifier.clearApproveSignIn(context)

        val subjects = SubjectStore(context)
        subjects.addSeen(lessons.map { it.subject })
        // Changes are only reported for days the previous sync already covered.
        val reportUntil = settings.syncedUntil?.let { minOf(it, to) }
        val changes = try {
            CalendarWriter(context).sync(lessons, from, subjects.byName(), reportUntil, settings.roomInTitle, settings.shortNames)
        } catch (e: Exception) {
            // E.g. calendar access was taken away during the sync, or the calendar app's storage failed.
            Log.w(TAG, "Writing the calendar failed", e)
            return failed(SyncProblem.fromCalendar(context, e))
        }
        settings.syncedUntil = to

        Notifier.clearProblem(context)
        Notifier.scheduleChanged(context, changes)
        Log.i(TAG, "Synced ${lessons.size} lessons: ${summarize(changes)}")
        report(
            context.getString(
                R.string.sync_done_report,
                lessons.size,
                to.dayOfMonth,
                to.monthValue,
                summarize(context, changes),
            ),
            outcome = SyncOutcome.OK,
        )
        dev.eduartesync.widget.LessonWidget.refresh(context)
        return Result.success()
    }

    /** Reports a failed sync; the user sees [problem] (a toast or a notification), the settings page also the details. */
    private fun failed(problem: SyncProblem): Result {
        val context = localizedContext()
        report(context.getString(R.string.sync_failed_report, problem.message), problem.details, SyncOutcome.FAILED)
        if (!manual) Notifier.syncFailed(context, problem)
        return Result.failure()
    }

    /**
     * Reads the schedule. A manual sync tries a second time with a fresh page when Eduarte was
     * just slow, or showed the agenda half drawn, so a single hiccup doesn't end in an error message.
     */
    private suspend fun fetch(from: LocalDate, to: LocalDate): List<Lesson> {
        val source = EduarteSource(applicationContext, interactive = manual, onApproveSignIn = ::approveSignIn)
        return try {
            source.fetch(from, to)
        } catch (e: Exception) {
            if (!manual || (e !is IOException && e !is AgendaFormatException)) throw e
            // Microsoft said "try again later": right away would only make that worse.
            if (e is SignInPageException) throw e
            Log.w(TAG, "Sync attempt failed, trying once more", e)
            source.fetch(from, to)
        }
    }

    /** Microsoft wants the Authenticator during a sync the user started: tell them what to tap. */
    private fun approveSignIn(number: String?) {
        val context = localizedContext()
        Notifier.approveSignIn(context, number)
        toast(
            if (number != null) context.getString(R.string.sync_auth_toast_number, number)
            else context.getString(R.string.sync_auth_toast_generic)
        )
    }

    /**
     * Saves the result for the settings page, and shows it as a toast for a manual sync, unless
     * it was started from inside the app, which shows the result itself. [details] (the
     * technical error) is only saved, on a second line in brackets, which the settings page shows.
     */
    private fun report(message: String, details: String? = null, outcome: SyncOutcome) {
        saveResult(if (details != null) "$message\n($details)" else message, outcome)
        if (manual && !inputData.getBoolean(KEY_QUIET, false)) toast(message)
    }

    private fun saveResult(message: String, outcome: SyncOutcome) {
        AppSettings(applicationContext).apply {
            lastSyncAt = System.currentTimeMillis()
            lastSyncResult = message
            lastSyncOutcome = outcome
        }
    }

    private fun toast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_QUIET = "quiet"
        const val KEY_ON_OPEN = "on_open"
        private val syncLock = Mutex()
        private const val TAG = "EduarteSync"
        private const val MAX_RETRIES = 3

        /**
         * "Clear calendar" from settings: deletes the app's calendar, waiting for a running sync
         * to finish first, so the sync can't write half of its events into a calendar that is
         * being removed (or recreate it right after). Returns whether there was anything to delete.
         */
        suspend fun clearCalendar(context: Context): Boolean = syncLock.withLock {
            withContext(Dispatchers.IO) {
                val removed = CalendarWriter(context).deleteCalendar() > 0
                AppSettings(context).syncedUntil = null
                removed
            }
        }
    }
}

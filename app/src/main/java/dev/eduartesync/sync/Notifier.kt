package dev.eduartesync.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import dev.eduartesync.R
import dev.eduartesync.auth.LoginActivity
import dev.eduartesync.auth.SavedLogin
import dev.eduartesync.calendar.ScheduleChange
import dev.eduartesync.calendar.summarize
import dev.eduartesync.settings.AppLocale
import dev.eduartesync.source.Reason
import dev.eduartesync.ui.MainActivity

/**
 * Two notification channels, each with its own switch in Android settings:
 * - "Sync problems": login expired or a sync failed.
 * - "Schedule changes": what changed in the schedule. Can be muted with "Ignore".
 */
object Notifier {
    private const val CHANNEL_PROBLEMS = "sync"
    private const val CHANNEL_CHANGES = "changes"
    private const val ID_PROBLEM = 1
    private const val ID_CHANGES = 2
    private const val ID_APPROVE = 3
    private const val ID_SYNCING = 4
    private const val CHANNEL_SIGN_IN = "sign_in"
    private const val CHANNEL_SYNCING = "syncing"
    private const val MAX_LINES = 6

    fun loginRequired(context: Context, reason: Reason? = null) {
        val localized = AppLocale.localize(context)
        show(
            localized, CHANNEL_PROBLEMS, ID_PROBLEM,
            title = localized.getString(R.string.notif_login_title),
            text = localized.getString(R.string.notif_login_tap, loginRequiredText(localized, reason)),
            intent = Intent(localized, LoginActivity::class.java),
        )
    }

    /** Why the user has to log in, in plain words. */
    fun loginRequiredText(context: Context, reason: Reason?): String {
        val localized = AppLocale.localize(context)
        return when {
            // Kept from being tried again and again, see SavedLogin.setPasswordRejected.
            reason != null && SavedLogin.isEnabled(localized) && SavedLogin.isPasswordRejected(localized) ->
                localized.getString(R.string.notif_login_rejected)
            else -> loginRequiredReason(localized, reason)
        }
    }

    private fun loginRequiredReason(context: Context, reason: Reason?): String = when (reason) {
        Reason.PASSWORD -> if (SavedLogin.isEnabled(context)) {
            context.getString(R.string.notif_login_password_saved)
        } else {
            context.getString(R.string.notif_login_password_off)
        }
        Reason.AUTHENTICATOR -> context.getString(R.string.notif_login_authenticator)
        Reason.ERROR -> context.getString(R.string.notif_login_error)
        null -> context.getString(R.string.notif_login_expired)
    }

    fun syncFailed(context: Context, problem: SyncProblem) {
        val localized = AppLocale.localize(context)
        show(
            localized, CHANNEL_PROBLEMS, ID_PROBLEM,
            title = localized.getString(R.string.notif_failed_title),
            text = localized.getString(R.string.portal_error_details, problem.message, problem.details),
            intent = Intent(localized, MainActivity::class.java),
        )
    }

    /**
     * A sync the user started (or a portal page opened in the app) waits for them to approve the
     * sign-in in the Authenticator. [reading] says what is being read, for the text.
     */
    fun approveSignIn(context: Context, number: String?, reading: String? = null) {
        val localized = AppLocale.localize(context)
        val what = reading ?: localized.getString(R.string.notif_approve_reading_schedule)
        show(
            localized, CHANNEL_SIGN_IN, ID_APPROVE,
            title = if (number != null) {
                localized.getString(R.string.notif_approve_title_number, number)
            } else {
                localized.getString(R.string.notif_approve_title_generic)
            },
            text = localized.getString(R.string.notif_approve_text, what),
            intent = Intent(localized, MainActivity::class.java),
            autoCancel = false,
        )
    }

    fun clearApproveSignIn(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(ID_APPROVE)

    /** Shown only on Android 11 and older while a manual sync runs as a foreground job. */
    fun syncingForegroundInfo(context: Context): ForegroundInfo {
        val localized = AppLocale.localize(context)
        ensureChannels(localized)
        val notification = NotificationCompat.Builder(localized, CHANNEL_SYNCING)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(localized.getString(R.string.notif_syncing_title))
            .setOngoing(true)
            .build()
        return ForegroundInfo(ID_SYNCING, notification)
    }

    fun clearProblem(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(ID_PROBLEM)

    /** Lists what changed. Nothing is shown when nothing changed or the user muted these. */
    fun scheduleChanged(context: Context, changes: List<ScheduleChange>) {
        if (changes.isEmpty()) return
        val localized = AppLocale.localize(context)
        val lines = changes.take(MAX_LINES).map { it.text } +
            listOfNotNull(
                if (changes.size > MAX_LINES) localized.getString(R.string.notif_changes_more, changes.size - MAX_LINES) else null
            )

        val ignore = PendingIntent.getBroadcast(
            localized, 0, Intent(localized, IgnoreChangesReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        show(
            localized, CHANNEL_CHANGES, ID_CHANGES,
            title = localized.getString(R.string.notif_changes_title, summarize(localized, changes)),
            text = lines.joinToString("\n"),
            intent = Intent(localized, MainActivity::class.java),
        ) { it.addAction(0, localized.getString(R.string.notif_changes_ignore), ignore) }
    }

    /**
     * "Ignore": turns the "Schedule changes" channel off, the same switch as in Android
     * settings > Apps > Eduarte Sync > Notifications, where it can be turned back on.
     * Returns false if Android didn't allow it, which happens when that switch was changed
     * by hand before.
     */
    fun muteChanges(context: Context): Boolean {
        val localized = AppLocale.localize(context)
        val manager = localized.getSystemService(NotificationManager::class.java)
        manager.cancel(ID_CHANGES)
        manager.createNotificationChannel(changesChannel(localized, NotificationManager.IMPORTANCE_NONE))
        return manager.getNotificationChannel(CHANNEL_CHANGES)?.importance == NotificationManager.IMPORTANCE_NONE
    }

    /** Creating an existing channel never raises its importance, so a muted channel stays muted. */
    fun ensureChannels(context: Context) {
        val localized = AppLocale.localize(context)
        val manager = localized.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PROBLEMS,
                localized.getString(R.string.channel_problems_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = localized.getString(R.string.channel_problems_desc)
            }
        )
        manager.createNotificationChannel(changesChannel(localized, NotificationManager.IMPORTANCE_DEFAULT))
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SIGN_IN,
                localized.getString(R.string.channel_signin_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = localized.getString(R.string.channel_signin_desc)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SYNCING,
                localized.getString(R.string.channel_syncing_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = localized.getString(R.string.channel_syncing_desc)
            }
        )
    }

    /** Whether schedule change notifications can show up at all. */
    fun changesEnabled(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_CHANGES)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Android's own settings screen for the "Schedule changes" notifications. */
    fun changesSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_CHANGES)

    private fun changesChannel(context: Context, importance: Int) =
        NotificationChannel(CHANNEL_CHANGES, context.getString(R.string.channel_changes_name), importance).apply {
            description = context.getString(R.string.channel_changes_desc)
        }

    private fun show(
        context: Context,
        channel: String,
        id: Int,
        title: String,
        text: String,
        intent: Intent,
        autoCancel: Boolean = true,
        extra: (NotificationCompat.Builder) -> Unit = {},
    ) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val manager = context.getSystemService(NotificationManager::class.java)
        ensureChannels(context)

        val pending = PendingIntent.getActivity(
            context, id, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(title)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(autoCancel)
        extra(builder)
        manager.notify(id, builder.build())
    }
}

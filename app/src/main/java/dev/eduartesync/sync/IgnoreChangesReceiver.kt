package dev.eduartesync.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import dev.eduartesync.R
import dev.eduartesync.settings.AppLocale

/** Handles the "Ignore" button on the schedule changes notification. */
class IgnoreChangesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val localized = AppLocale.localize(context)
        val messageRes = if (Notifier.muteChanges(localized)) {
            R.string.notif_muted_ok
        } else {
            R.string.notif_muted_denied
        }
        Toast.makeText(localized, messageRes, Toast.LENGTH_LONG).show()
    }
}

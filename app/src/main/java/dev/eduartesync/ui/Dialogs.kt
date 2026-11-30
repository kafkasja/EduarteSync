package dev.eduartesync.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.eduartesync.R
import dev.eduartesync.auth.LoginLog

/** The login log, opened from the More tab and from Settings, with Copy to share it when a login breaks. */
fun showLoginLog(context: Context) {
    val log = LoginLog.text(context).ifEmpty { context.getString(R.string.login_log_empty) }
    val title = context.getString(R.string.more_login_log)
    MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setMessage(log)
        .setPositiveButton(R.string.common_copy) { _, _ ->
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText(title, log))
            Toast.makeText(context, R.string.common_copied, Toast.LENGTH_SHORT).show()
        }
        .setNeutralButton(R.string.common_clear) { _, _ -> LoginLog.clear(context) }
        .setNegativeButton(R.string.common_close, null)
        .show()
}

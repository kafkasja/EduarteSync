package dev.eduartesync.ui.portal

import android.content.Context
import dev.eduartesync.R
import dev.eduartesync.settings.AppLocale
import dev.eduartesync.source.AgendaFormatException
import dev.eduartesync.source.SessionExpiredException
import dev.eduartesync.sync.Notifier
import java.io.IOException

/**
 * A failed read of a portal page in plain language, like SyncProblem for the sync but without
 * the calendar (nothing is written anywhere when reading these pages fails).
 */
data class PortalProblem(val message: String, val details: String, val needsLogin: Boolean) {
    companion object {
        fun from(context: Context, e: Throwable): PortalProblem {
            val localized = AppLocale.localize(context)
            val message = when (e) {
                is SessionExpiredException -> Notifier.loginRequiredText(localized, e.reason)
                is IOException -> localized.getString(R.string.portal_problem_network)
                is AgendaFormatException -> localized.getString(R.string.portal_problem_format)
                else -> localized.getString(R.string.portal_problem_generic)
            }
            val details = generateSequence(e) { it.cause }.take(3)
                .joinToString(" / caused by ") { "${it.javaClass.simpleName}: ${it.message}" }
            return PortalProblem(message, details, needsLogin = e is SessionExpiredException)
        }
    }
}

package dev.eduartesync.ui

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import dev.eduartesync.Config
import dev.eduartesync.R
import dev.eduartesync.auth.LoginActivity
import dev.eduartesync.auth.SavedLogin
import dev.eduartesync.auth.SessionManager
import dev.eduartesync.settings.AppLanguage
import dev.eduartesync.settings.AppLocale
import dev.eduartesync.settings.AppSettings
import dev.eduartesync.settings.RoomInTitle
import dev.eduartesync.settings.SyncRange
import dev.eduartesync.sync.Notifier
import dev.eduartesync.sync.SyncScheduler
import dev.eduartesync.sync.SyncWorker
import dev.eduartesync.update.Release
import dev.eduartesync.update.UpdateChecker
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Opened from the gear in the app's top bar or the More tab. A status card at the top answers
 * "is my calendar up to date?", the settings are grouped in cards below it.
 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var settings: AppSettings

    // What WorkManager says about the manual and the background sync.
    private var work = SyncWork(running = false, waiting = false, nextPeriodicAt = null)

    // Refreshes the status when a sync finishes while this screen is open.
    private val statusListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { showStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prepareScreen()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        setUpScreen(getString(R.string.common_settings))
        settings = AppSettings(this)

        findViewById<View>(R.id.syncNow).setOnClickListener { SyncScheduler.syncNow(this, quiet = true) }
        findViewById<View>(R.id.logIn).setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }

        observeSyncWork(this, this) {
            work = it
            showStatus()
        }

        val autoSync = findViewById<MaterialSwitch>(R.id.autoSync).apply {
            isChecked = settings.autoSync
            setOnCheckedChangeListener { _, on ->
                settings.autoSync = on
                SyncScheduler.updatePeriodic(this@SettingsActivity)
                showStatus()
            }
        }
        findViewById<View>(R.id.autoSyncRow).setOnClickListener { autoSync.toggle() }

        findViewById<View>(R.id.rangeRow).setOnClickListener {
            choose(
                getString(R.string.settings_range_title),
                SyncRange.entries.map { getString(it.labelRes) },
                SyncRange.entries.indexOf(settings.range),
            ) { i ->
                val option = SyncRange.entries[i]
                if (option == settings.range) return@choose
                settings.range = option
                showChoices()
                SyncScheduler.syncNow(this, quiet = true)
            }
        }

        val shortNames = findViewById<MaterialSwitch>(R.id.shortNames).apply {
            isChecked = settings.shortNames
            setOnCheckedChangeListener { _, on ->
                settings.shortNames = on
                SyncScheduler.syncNow(this@SettingsActivity, quiet = true) // renames the events
            }
        }
        findViewById<View>(R.id.shortNamesRow).setOnClickListener { shortNames.toggle() }

        findViewById<View>(R.id.roomRow).setOnClickListener {
            choose(
                getString(R.string.settings_room_title),
                RoomInTitle.entries.map { getString(it.labelRes) },
                RoomInTitle.entries.indexOf(settings.roomInTitle),
            ) { i ->
                val option = RoomInTitle.entries[i]
                if (option == settings.roomInTitle) return@choose
                settings.roomInTitle = option
                showChoices()
                SyncScheduler.syncNow(this, quiet = true)
            }
        }

        findViewById<View>(R.id.languageRow).setOnClickListener {
            val current = AppLocale.current(this)
            choose(
                getString(R.string.settings_language_title),
                AppLanguage.entries.map { getString(it.labelRes) },
                AppLanguage.entries.indexOf(current),
            ) { i ->
                val chosen = AppLanguage.entries[i]
                if (chosen == current) return@choose
                AppLocale.apply(this, chosen)
            }
        }
        showChoices()

        findViewById<View>(R.id.notificationSettings).setOnClickListener {
            startActivity(Notifier.changesSettingsIntent(this))
        }

        findViewById<Button>(R.id.clearCalendar).setOnClickListener {
            confirm(
                getString(R.string.settings_clear_calendar_title),
                getString(R.string.settings_clear_calendar_message),
            ) {
                // Waits for a sync that is still writing, so the two never run at the same time.
                toast(getString(R.string.settings_clearing_calendar))
                lifecycleScope.launch {
                    val removed = SyncWorker.clearCalendar(this@SettingsActivity)
                    dev.eduartesync.widget.LessonWidget.refresh(this@SettingsActivity)
                    toast(
                        getString(
                            if (removed) R.string.settings_calendar_cleared else R.string.settings_calendar_nothing
                        )
                    )
                }
            }
        }

        findViewById<Button>(R.id.logOut).setOnClickListener {
            confirm(
                getString(R.string.settings_log_out_title),
                getString(R.string.settings_log_out_message),
            ) {
                SessionManager.logOut(this)
                SyncScheduler.cancelPeriodic(this)
                startActivity(Intent(this, LoginActivity::class.java))
                finish()
            }
        }

        val saveLogin = findViewById<MaterialSwitch>(R.id.saveLogin).apply {
            isChecked = SavedLogin.isEnabled(this@SettingsActivity)
            setOnCheckedChangeListener { _, on ->
                SavedLogin.setEnabled(this@SettingsActivity, on)
                if (on) toast(getString(R.string.settings_save_login_toast))
            }
        }
        findViewById<View>(R.id.saveLoginRow).setOnClickListener { saveLogin.toggle() }

        findViewById<View>(R.id.loginLog).setOnClickListener { showLoginLog(this) }

        findViewById<View>(R.id.subjects).setOnClickListener {
            startActivity(Intent(this, SubjectsActivity::class.java))
        }

        loadVersions()
    }

    /** Fills in the current choices under "How far ahead", "Room in the event name" and "Language". */
    private fun showChoices() {
        findViewById<TextView>(R.id.rangeValue).text = getString(settings.range.labelRes)
        findViewById<TextView>(R.id.roomValue).text = getString(settings.roomInTitle.labelRes)
        findViewById<TextView>(R.id.languageValue).text = getString(AppLocale.current(this).labelRes)
    }

    /** Asks GitHub for the releases in the background and fills in the version section. */
    private fun loadVersions() {
        val current = UpdateChecker.currentVersion(this)
        val version = findViewById<TextView>(R.id.version)
        version.text = getString(R.string.settings_version_checking, current)

        Thread {
            val releases = runCatching { UpdateChecker.fetchReleases() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                releases.onFailure {
                    version.text = getString(R.string.settings_version_error, current)
                }
                releases.onSuccess { list -> showVersions(current, list) }
            }
        }.start()
    }

    private fun showVersions(current: String, releases: List<Release>) {
        val version = findViewById<TextView>(R.id.version)
        val latest = releases.firstOrNull()
        if (latest != null && UpdateChecker.isNewer(latest.version, current)) {
            version.text = getString(R.string.settings_version_available, current, latest.version)
            findViewById<Button>(R.id.downloadUpdate).apply {
                text = getString(R.string.settings_version_download, latest.version)
                visibility = View.VISIBLE
                setOnClickListener { open(latest.apkUrl ?: latest.pageUrl) }
            }
        } else {
            version.text = getString(R.string.settings_version_latest, current)
        }

        if (releases.isEmpty()) return
        findViewById<View>(R.id.allVersionsDivider).visibility = View.VISIBLE
        findViewById<View>(R.id.allVersions).apply {
            visibility = View.VISIBLE
            setOnClickListener {
                val labels = releases.map {
                    if (it.version == current) getString(R.string.settings_version_installed, it.version) else it.version
                }
                MaterialAlertDialogBuilder(this@SettingsActivity)
                    .setTitle(R.string.settings_all_versions_title)
                    .setItems(labels.toTypedArray()) { _, i -> open(releases[i].apkUrl ?: releases[i].pageUrl) }
                    .setNegativeButton(R.string.common_close, null)
                    .show()
            }
        }
    }

    private fun open(url: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    override fun onResume() {
        super.onResume()
        settings.registerListener(statusListener)
        showChoices()
        showStatus()
        Notifier.ensureChannels(this)
        findViewById<TextView>(R.id.notificationStatus).text =
            getString(if (Notifier.changesEnabled(this)) R.string.common_on else R.string.common_off)
    }

    override fun onPause() {
        settings.unregisterListener(statusListener)
        super.onPause()
    }

    /** The status card: state dot, headline, which days are covered and the last result. */
    private fun showStatus() {
        val now = System.currentTimeMillis()
        val summary = SyncStatus.summarize(
            context = this,
            loggedIn = SessionManager.isLoggedIn(this),
            lastSyncAt = settings.lastSyncAt,
            lastResult = settings.lastSyncResult,
            running = work.running,
            waiting = work.waiting,
            now = now,
            outcome = settings.lastSyncOutcome,
        )

        findViewById<TextView>(R.id.statusHeadline).text = summary.headline
        findViewById<TextView>(R.id.statusSubline).text = summary.subline
        findViewById<View>(R.id.stateDot).apply {
            setBackgroundResource(R.drawable.state_dot)
            backgroundTintList = ColorStateList.valueOf(getColor(stateColor(summary.state)))
        }
        findViewById<View>(R.id.syncProgress).visibility =
            if (summary.state == SyncState.SYNCING) View.VISIBLE else View.GONE

        val today = LocalDate.now(Config.ZONE)
        findViewById<TextView>(R.id.coverage).text =
            SyncStatus.coverage(this, settings.syncedUntil, settings.range.lastDay(today), today)

        findViewById<TextView>(R.id.nextSync).text = when {
            !settings.autoSync -> getString(R.string.settings_auto_sync_off)
            work.nextPeriodicAt != null -> SyncStatus.nextSync(this, work.nextPeriodicAt!!, now, Config.ZONE)
            else -> getString(R.string.settings_auto_sync_default)
        }

        findViewById<TextView>(R.id.status).apply {
            text = settings.lastSyncResult.orEmpty()
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }

        val logIn = summary.action == StatusAction.LOG_IN
        findViewById<View>(R.id.logIn).visibility = if (logIn) View.VISIBLE else View.GONE
        findViewById<Button>(R.id.syncNow).apply {
            visibility = if (logIn) View.GONE else View.VISIBLE
            val busy = summary.state == SyncState.SYNCING || summary.state == SyncState.WAITING
            isEnabled = !busy
            text = getString(if (busy) R.string.common_syncing else R.string.common_sync_now)
        }
    }

    private fun choose(title: String, labels: List<String>, selected: Int, onChoose: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, i ->
                dialog.dismiss()
                onChoose(i)
            }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun confirm(title: String, message: String, onYes: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.common_yes) { _, _ -> onYes() }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}

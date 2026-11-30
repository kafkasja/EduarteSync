package dev.eduartesync.ui.portal

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dev.eduartesync.R
import dev.eduartesync.auth.LoginActivity
import dev.eduartesync.records.PortalStore
import dev.eduartesync.records.Record
import dev.eduartesync.ui.LoadingLine
import dev.eduartesync.ui.prepareScreen
import dev.eduartesync.ui.setUpScreen
import dev.eduartesync.ui.showUpdated
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * A screen that shows one portal page, opened from the More tab. It works like the Grades
 * tab: what was read last time shows right away (also offline), opening the screen reads the
 * portal again when that is older than [STALE_MS], and pulling down always does.
 *
 * Subclasses say what to read ([fetch]), where to keep it ([record]) and how to show it ([render]).
 */
abstract class PortalListActivity<T> : AppCompatActivity() {
    @get:StringRes
    protected abstract val screenTitleRes: Int
    protected abstract val record: Record<T>
    protected abstract suspend fun fetch(): T
    protected abstract fun isEmpty(value: T): Boolean
    protected abstract fun render(content: LinearLayout, value: T)

    /** Shown when the page was read and has nothing, e.g. "No documents". */
    @get:StringRes
    protected abstract val emptyTitleRes: Int

    @get:StringRes
    protected abstract val emptyMessageRes: Int

    @get:DrawableRes
    protected open val emptyIcon: Int = R.drawable.ic_school

    protected lateinit var store: PortalStore
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var loadingLine: LoadingLine

    /** The last read failed; shown in the empty state when there's nothing to show instead. */
    private var problem: PortalProblem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        prepareScreen()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_portal_list)
        setUpScreen(getString(screenTitleRes))
        store = PortalStore(this)

        refresh = findViewById(R.id.refresh)
        loadingLine = LoadingLine.attach(refresh) { load(userAsked = true) }

        show()
        val stored = store.load(record)
        if (savedInstanceState == null && (stored == null || System.currentTimeMillis() - stored.fetchedAt > STALE_MS)) {
            load(userAsked = false)
        }
    }

    private fun load(userAsked: Boolean) {
        loadingLine.loading = true
        lifecycleScope.launch {
            try {
                store.save(record, fetch(), System.currentTimeMillis())
                problem = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val found = PortalProblem.from(this@PortalListActivity, e)
                problem = found
                // With something on screen, only say so when asked; a login problem always, for its button.
                if (found.needsLogin || (userAsked && store.load(record) != null)) showProblem(found)
            } finally {
                loadingLine.loading = false
                show()
            }
        }
    }

    /** Draws the stored value, or the empty state. Subclasses call it again after a local change. */
    protected fun show() {
        val stored = store.load(record)
        val content = findViewById<LinearLayout>(R.id.content)
        content.removeAllViews()
        val hasContent = stored != null && !isEmpty(stored.value)
        if (stored != null && hasContent) render(content, stored.value)

        showUpdated(stored?.fetchedAt?.takeIf { hasContent })

        val failed = problem
        val (title, message) = when {
            stored != null -> getString(emptyTitleRes) to getString(emptyMessageRes)
            failed != null -> getString(R.string.portal_read_error_title) to getString(R.string.portal_pull_retry, failed.message)
            else -> getString(R.string.portal_reading_title) to getString(R.string.portal_reading_message)
        }
        findViewById<ImageView>(R.id.emptyIcon).setImageResource(emptyIcon)
        findViewById<TextView>(R.id.emptyTitle).text = title
        findViewById<TextView>(R.id.emptyMessage).text = message
        val empty = findViewById<View>(R.id.empty)
        empty.visibility = if (hasContent) View.GONE else View.VISIBLE
        if (failed != null && stored == null) {
            empty.setOnClickListener { showDetails(failed) }
        } else {
            empty.setOnClickListener(null)
            empty.isClickable = false
        }
    }

    /** A short message at the bottom, with "Log in" when only that helps, otherwise "Details". */
    protected fun showProblem(problem: PortalProblem, prefix: String = getString(R.string.portal_update_error_prefix)) {
        val bar = Snackbar.make(findViewById(R.id.root), "$prefix ${problem.message}", Snackbar.LENGTH_LONG)
        if (problem.needsLogin) bar.setAction(R.string.common_log_in) { startActivity(Intent(this, LoginActivity::class.java)) }
        else bar.setAction(R.string.common_details) { showDetails(problem) }
        bar.show()
    }

    private fun showDetails(problem: PortalProblem) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.portal_read_error_title)
            .setMessage(getString(R.string.portal_error_details, problem.message, problem.details))
            .setPositiveButton(R.string.common_close, null)
            .show()
    }

    companion object {
        /** Opening a screen reads the portal again when what it shows is older than this. */
        const val STALE_MS = 60 * 60 * 1000L
    }
}

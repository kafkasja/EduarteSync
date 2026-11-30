package dev.eduartesync.ui.portal

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.viewModels
import androidx.annotation.ColorInt
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import dev.eduartesync.Config
import dev.eduartesync.R
import dev.eduartesync.auth.LoginActivity
import dev.eduartesync.portal.AttendanceEntry
import dev.eduartesync.portal.PerSubjectPresence
import dev.eduartesync.portal.PresencePeriod
import dev.eduartesync.presence.LessonStatus
import dev.eduartesync.presence.PresenceLevel
import dev.eduartesync.presence.PresenceOverview
import dev.eduartesync.presence.PresenceStore
import dev.eduartesync.presence.SubjectPresence
import dev.eduartesync.presence.formatHours
import dev.eduartesync.presence.formatPercent
import dev.eduartesync.presence.lessonStatus
import dev.eduartesync.presence.lessonsByDay
import dev.eduartesync.presence.lowestFirst
import dev.eduartesync.presence.presenceLevel
import dev.eduartesync.presence.presenceNumbers
import dev.eduartesync.settings.AppLocale
import dev.eduartesync.ui.LoadingLine
import dev.eduartesync.ui.prepareScreen
import dev.eduartesync.ui.setUpScreen
import dev.eduartesync.ui.showUpdated
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import com.google.android.material.R as MaterialR

/**
 * Attendance: how much you were there, as the portal's attendance pages show it. A ring with the
 * present percentage for the chosen period, excused and unexcused absence, every subject
 * from lowest percentage up, and recent lessons one by one.
 */
class PresenceActivity : AppCompatActivity() {
    private val model: PresenceViewModel by viewModels()
    private lateinit var store: PresenceStore
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var loadingLine: LoadingLine
    private lateinit var content: LinearLayout

    /** "Show all days" was tapped under the recent lessons. */
    private var allDays = false

    override fun onCreate(savedInstanceState: Bundle?) {
        prepareScreen()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_portal_list)
        setUpScreen(getString(R.string.presence_title))
        store = PresenceStore(this)
        content = findViewById(R.id.content)
        allDays = savedInstanceState?.getBoolean(STATE_ALL_DAYS) ?: false

        refresh = findViewById(R.id.refresh)
        loadingLine = LoadingLine.attach(refresh) { model.refreshAll() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.state.collect(::render) }
                launch { model.messages.collect(::showProblem) }
            }
        }
        if (savedInstanceState == null) model.choose(model.state.value.period)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ALL_DAYS, allDays)
    }

    private var renderedKey: PresenceViewModel.State? = null
    private var progressView: TextView? = null

    private fun progressText(running: PerSubjectPresence?): String =
        if (running != null && running.total > 0) {
            getString(R.string.presence_reading_subjects_progress, running.read, running.total)
        } else {
            getString(R.string.presence_reading_subjects)
        }

    private fun render(state: PresenceViewModel.State) {
        val stored = store.load(state.period)
        val overview = stored?.value
        loadingLine.loading = state.loadingTotals || state.perSubject != null || state.loadingRecent

        // While reading per subject, most updates only move the counter: change just that text.
        // Rebuilding everything twice a second made the bars flicker empty.
        val key = state.copy(perSubject = state.perSubject?.copy(read = 0))
        if (key == renderedKey && progressView != null) {
            progressView?.text = progressText(state.perSubject)
            return
        }
        renderedKey = key
        progressView = null

        showUpdated(stored?.fetchedAt)

        content.removeAllViews()
        content.addView(header(state.period, overview))
        if (overview != null) {
            absenceSection(overview)
            subjectSection(state, overview)
        }
        recentSection(state)
        showEmpty(state, overview == null)
    }

    // ---- Header: ring, hours, period chips ----

    private fun header(period: PresencePeriod, overview: PresenceOverview?): View {
        val view = layoutInflater.inflate(R.layout.view_presence_header, content, false)
        val numbers = overview?.presence
        val percent = numbers?.percent?.takeIf { numbers.hasData }
        val ring = view.findViewById<RingView>(R.id.ring)
        ring.percent = percent
        percent?.let { ring.color = barColor(presenceLevel(it)) }

        val periodPhrase = periodPhrase(period)
        val locale = AppLocale.displayLocale(this)
        view.findViewById<TextView>(R.id.periodLabel).text = periodPhrase.replaceFirstChar { it.titlecase(locale) }
        val present = view.findViewById<TextView>(R.id.presentHours)
        val absent = view.findViewById<TextView>(R.id.absentHours)
        when {
            numbers == null -> {
                present.text = getString(R.string.presence_not_read)
                absent.visibility = View.GONE
            }
            !numbers.hasData -> {
                present.text = getString(R.string.presence_no_lessons)
                absent.visibility = View.GONE
            }
            else -> {
                present.text = numbers.presentHours?.let { getString(R.string.presence_hours_present, hours(it)) }
                    ?: getString(R.string.presence_hours_unknown)
                absent.text = numbers.absentHours?.let { getString(R.string.presence_hours_absent, hours(it)) }
                absent.visibility = if (numbers.absentHours == null) View.GONE else View.VISIBLE
            }
        }
        val level = view.findViewById<TextView>(R.id.level)
        if (percent != null) {
            val l = presenceLevel(percent)
            val text = getString(
                when (l) {
                    PresenceLevel.GOOD -> R.string.presence_level_good
                    PresenceLevel.WARNING -> R.string.presence_level_warning
                    PresenceLevel.LOW -> R.string.presence_level_low
                }
            )
            styleLevel(level, text, l)
        }
        view.findViewById<View>(R.id.summaryArea).apply {
            isFocusable = true
            contentDescription = if (percent != null) {
                "${getString(R.string.more_attendance_summary, formatPercent(percent), periodPhrase)}. ${present.text}. " +
                    if (absent.visibility == View.VISIBLE) absent.text else ""
            } else {
                "$periodPhrase: ${present.text}"
            }
        }

        val chips = view.findViewById<ChipGroup>(R.id.periods)
        for (p in PresencePeriod.entries) {
            val chip = layoutInflater.inflate(R.layout.item_period_chip, chips, false) as Chip
            chip.id = View.generateViewId()
            chip.text = periodLabel(p)
            chip.tag = p
            chips.addView(chip)
            if (p == period) chip.isChecked = true
        }
        chips.setOnCheckedStateChangeListener { group, ids ->
            val chosen = ids.firstOrNull()?.let { group.findViewById<Chip>(it)?.tag as? PresencePeriod } ?: return@setOnCheckedStateChangeListener
            if (chosen != model.state.value.period) model.choose(chosen)
        }
        return view
    }

    // ---- Absence ----

    private fun absenceSection(overview: PresenceOverview) {
        val absence = overview.absence ?: return
        if (listOf(absence.authorizedHours, absence.unauthorizedHours, absence.authorizedReports, absence.unauthorizedReports).all { it == null }) return
        content.addView(sectionHeader(layoutInflater, content, getString(R.string.presence_section_absence)))
        val rows = listOf(
            absenceRow(getString(R.string.presence_excused), absence.authorizedHours, absence.authorizedReports, alarming = false),
            absenceRow(getString(R.string.presence_unexcused), absence.unauthorizedHours, absence.unauthorizedReports, alarming = true),
        )
        content.addView(cardOf(layoutInflater, content, rows))
    }

    private fun absenceRow(title: String, hours: Double?, reports: Double?, alarming: Boolean): View {
        val reportText = reports?.let {
            val n = it.toLong()
            if (n == 1L) getString(R.string.presence_report_one) else getString(R.string.presence_report_many, n)
        }
        return recordRow(
            layoutInflater, content,
            title = title,
            summary = reportText,
            value = hours?.let { hours(it) },
            tone = if (alarming && (hours ?: 0.0) > 0.0) Tone.ERROR else Tone.NEUTRAL,
        )
    }

    // ---- Per subject ----

    private fun subjectSection(state: PresenceViewModel.State, overview: PresenceOverview) {
        content.addView(sectionHeader(layoutInflater, content, getString(R.string.presence_section_per_subject)))
        val running = state.perSubject
        val subjects = overview.subjects
            ?: running?.subjects?.map { SubjectPresence(it.label, presenceNumbers(it.charts)) }

        if (running != null) {
            val note = footnote(layoutInflater, content, progressText(running)).apply { setPadding(paddingLeft, 0, paddingRight, dp(8)) }
            progressView = note as? TextView
            content.addView(note)
        }

        if (!subjects.isNullOrEmpty()) {
            val rows = lowestFirst(subjects).map(::subjectRow)
            content.addView(cardOf(layoutInflater, content, rows))
        }

        val note = when {
            running != null -> null
            state.subjectsFailed && subjects == null -> getString(R.string.presence_subjects_failed)
            subjects == null -> getString(R.string.presence_subjects_not_read)
            overview.subjectsRead < overview.subjectsTotal ->
                getString(R.string.presence_subjects_partial, overview.subjectsRead, overview.subjectsTotal)
            subjects.isEmpty() -> getString(R.string.presence_subjects_empty, periodPhrase(overview.period))
            else -> getString(R.string.presence_subjects_footnote)
        }
        note?.let { content.addView(footnote(layoutInflater, content, it)) }
    }

    private fun subjectRow(subject: SubjectPresence): View {
        val row = layoutInflater.inflate(R.layout.item_subject_presence, content, false)
        val numbers = subject.numbers
        row.findViewById<TextView>(R.id.subject).text = subject.name
        val percentView = row.findViewById<TextView>(R.id.percent)
        val bar = row.findViewById<LinearProgressIndicator>(R.id.bar)
        bar.trackColor = MaterialColors.getColor(bar, MaterialR.attr.colorSurfaceContainerHighest)
        val percent = numbers.percent
        if (percent != null) {
            val level = presenceLevel(percent)
            percentView.text = formatPercent(percent)
            percentView.setTextColor(textColor(level))
            bar.setIndicatorColor(barColor(level))
            bar.setProgressCompat(Math.round(percent).toInt(), false)
        } else {
            percentView.text = "–"
            percentView.setTextColor(MaterialColors.getColor(percentView, MaterialR.attr.colorOnSurfaceVariant))
            bar.setProgressCompat(0, false)
        }
        val hours = listOfNotNull(
            numbers.presentHours?.let { getString(R.string.presence_hours_present, hours(it)) },
            numbers.absentHours?.takeIf { it > 0.0 }?.let { getString(R.string.presence_hours_absent, hours(it)) },
        ).joinToString(" · ")
        row.findViewById<TextView>(R.id.hours).apply {
            text = hours
            visibility = if (hours.isEmpty()) View.GONE else View.VISIBLE
        }
        val pctDesc = percent?.let { getString(R.string.presence_percent_present, formatPercent(it)) }
            ?: getString(R.string.presence_percent_unknown)
        row.contentDescription = "${subject.name}, $pctDesc" + if (hours.isNotEmpty()) ", $hours" else ""
        return row
    }

    // ---- Recent lessons ----

    private fun recentSection(state: PresenceViewModel.State) {
        val stored = store.loadRecent()
        val days = lessonsByDay(stored?.value.orEmpty(), LocalDate.now(Config.ZONE))
        val note = when {
            days.isNotEmpty() -> null
            state.loadingRecent -> getString(R.string.presence_recent_loading)
            state.recentFailed -> getString(R.string.presence_recent_failed)
            stored != null -> getString(R.string.presence_recent_empty)
            else -> null
        }
        if (days.isEmpty() && note == null) return

        content.addView(sectionHeader(layoutInflater, content, getString(R.string.presence_section_recent)))
        note?.let { content.addView(footnote(layoutInflater, content, it)) }
        val shown = if (allDays) days else days.take(DAYS_SHOWN)
        shown.forEachIndexed { i, (date, lessons) ->
            val rows = listOf(dayTitle(date)) + lessons.map(::lessonRow)
            content.addView(cardOf(layoutInflater, content, rows).also { card ->
                if (i > 0) (card.layoutParams as ViewGroup.MarginLayoutParams).topMargin = dp(8)
            })
        }
        if (days.size > DAYS_SHOWN) {
            content.addView(MaterialButton(this, null, MaterialR.attr.borderlessButtonStyle).apply {
                text = if (allDays) getString(R.string.presence_show_fewer) else getString(R.string.presence_show_all, days.size)
                setOnClickListener {
                    allDays = !allDays
                    renderedKey = null // not a progress tick: draw everything again
                    render(model.state.value)
                }
            })
        }
        if (state.loadingRecent && days.isNotEmpty()) {
            content.addView(footnote(layoutInflater, content, getString(R.string.presence_recent_updating)))
        }
    }

    private fun dayTitle(date: LocalDate): View = TextView(this).apply {
        val locale = AppLocale.displayLocale(this@PresenceActivity)
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setPadding(dp(20), dp(14), dp(20), dp(10))
        setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleSmall)
        setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorPrimary))
        text = date.format(DateTimeFormatter.ofPattern("EEEE d MMMM", locale))
            .replaceFirstChar { it.titlecase(locale) }
        isFocusable = true
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun lessonRow(entry: AttendanceEntry): View {
        val status = lessonStatus(entry)
        val time = "${entry.start.format(TIME_FORMAT)} – ${entry.end.format(TIME_FORMAT)}"
        val row = recordRow(
            layoutInflater, content,
            title = entry.lesson.ifEmpty { getString(R.string.presence_lesson_fallback) },
            summary = listOfNotNull(time, entry.reported).joinToString(" · "),
        )
        val label = row.findViewById<TextView>(R.id.value)
        val text = statusLabel(status).ifEmpty { entry.status }
        if (text.isNotEmpty()) styleStatus(label, text, status)
        return row
    }

    // ---- Empty state and messages ----

    private fun showEmpty(state: PresenceViewModel.State, empty: Boolean) {
        val problem = state.problem
        val (title, message) = when {
            problem != null -> getString(R.string.presence_empty_error) to getString(R.string.portal_pull_retry, problem.message)
            else -> getString(R.string.presence_empty_loading) to getString(R.string.portal_reading_message)
        }
        findViewById<TextView>(R.id.emptyTitle).text = title
        findViewById<TextView>(R.id.emptyMessage).text = message
        findViewById<android.widget.ImageView>(R.id.emptyIcon).setImageResource(R.drawable.ic_event_busy)
        findViewById<View>(R.id.empty).visibility = if (empty) View.VISIBLE else View.GONE
    }

    private fun showProblem(problem: PortalProblem) {
        val bar = Snackbar.make(
            findViewById(R.id.root),
            "${getString(R.string.portal_update_error_prefix)} ${problem.message}",
            Snackbar.LENGTH_LONG,
        )
        if (problem.needsLogin) {
            bar.setAction(R.string.common_log_in) { startActivity(Intent(this, LoginActivity::class.java)) }
        } else {
            bar.setAction(R.string.common_details) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.portal_read_error_title)
                    .setMessage(getString(R.string.portal_error_details, problem.message, problem.details))
                    .setPositiveButton(R.string.common_close, null)
                    .show()
            }
        }
        bar.show()
    }

    // ---- Labels & Colors ----

    private fun periodLabel(period: PresencePeriod): String = getString(
        when (period) {
            PresencePeriod.SCHOOL_YEAR -> R.string.presence_period_school_year
            PresencePeriod.THIS_MONTH -> R.string.presence_period_this_month
            PresencePeriod.LAST_MONTH -> R.string.presence_period_last_month
            PresencePeriod.THIS_WEEK -> R.string.presence_period_this_week
            PresencePeriod.LAST_WEEK -> R.string.presence_period_last_week
        }
    )

    private fun periodPhrase(period: PresencePeriod): String = getString(
        when (period) {
            PresencePeriod.SCHOOL_YEAR -> R.string.presence_phrase_school_year
            PresencePeriod.THIS_MONTH -> R.string.presence_phrase_this_month
            PresencePeriod.LAST_MONTH -> R.string.presence_phrase_last_month
            PresencePeriod.THIS_WEEK -> R.string.presence_phrase_this_week
            PresencePeriod.LAST_WEEK -> R.string.presence_phrase_last_week
        }
    )

    private fun statusLabel(status: LessonStatus): String = when (status) {
        LessonStatus.PRESENT -> getString(R.string.presence_status_present)
        LessonStatus.AUTHORIZED -> getString(R.string.presence_status_authorized)
        LessonStatus.UNAUTHORIZED -> getString(R.string.presence_status_unauthorized)
        LessonStatus.ABSENT -> getString(R.string.presence_status_absent)
        LessonStatus.NOT_APPLICABLE -> getString(R.string.presence_status_na)
        LessonStatus.OTHER -> ""
    }

    @ColorInt
    private fun barColor(level: PresenceLevel): Int = ContextCompat.getColor(
        this,
        when (level) {
            PresenceLevel.GOOD -> R.color.state_ok
            PresenceLevel.WARNING -> R.color.state_warning
            PresenceLevel.LOW -> R.color.state_error
        },
    )

    @ColorInt
    private fun textColor(level: PresenceLevel): Int = when (level) {
        PresenceLevel.GOOD -> ContextCompat.getColor(this, R.color.state_ok)
        PresenceLevel.WARNING -> ContextCompat.getColor(this, R.color.presence_warning_text)
        PresenceLevel.LOW -> MaterialColors.getColor(content, MaterialR.attr.colorError)
    }

    private fun styleLevel(view: TextView, text: String, level: PresenceLevel) = when (level) {
        PresenceLevel.GOOD -> paint(view, text, R.color.presence_good_container, R.color.presence_on_good_container)
        PresenceLevel.WARNING -> paint(view, text, R.color.presence_warning_container, R.color.presence_on_warning_container)
        PresenceLevel.LOW -> styleBadge(view, text, Tone.ERROR)
    }

    private fun styleStatus(view: TextView, text: String, status: LessonStatus) = when (status) {
        LessonStatus.PRESENT -> paint(view, text, R.color.presence_good_container, R.color.presence_on_good_container)
        LessonStatus.AUTHORIZED -> paint(view, text, R.color.presence_warning_container, R.color.presence_on_warning_container)
        LessonStatus.UNAUTHORIZED, LessonStatus.ABSENT -> styleBadge(view, text, Tone.ERROR)
        LessonStatus.NOT_APPLICABLE, LessonStatus.OTHER -> styleBadge(view, text, Tone.NEUTRAL)
    }

    private fun paint(view: TextView, text: String, background: Int, foreground: Int) {
        view.text = text
        view.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, background))
        view.setTextColor(ContextCompat.getColor(this, foreground))
        view.visibility = View.VISIBLE
    }

    private fun hours(value: Double) =
        if (value == 1.0) getString(R.string.presence_hour_one) else getString(R.string.presence_hour_many, formatHours(value))

    private fun dp(value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private companion object {
        const val STATE_ALL_DAYS = "all_days"

        /** Days of recent lessons shown before "Show all days". */
        const val DAYS_SHOWN = 5

        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm")
    }
}

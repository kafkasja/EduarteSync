package dev.eduartesync.ui.more

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.fragment.app.Fragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.eduartesync.Config
import dev.eduartesync.R
import dev.eduartesync.portal.PresencePeriod
import dev.eduartesync.presence.PresenceStore
import dev.eduartesync.presence.formatPercent
import dev.eduartesync.ui.MainActivity
import dev.eduartesync.ui.SubjectsActivity
import dev.eduartesync.ui.portal.CoursesActivity
import dev.eduartesync.ui.portal.DocumentsActivity
import dev.eduartesync.ui.portal.DossierActivity
import dev.eduartesync.ui.portal.GroupsActivity
import dev.eduartesync.ui.portal.PresenceActivity
import dev.eduartesync.ui.portal.StudyActivity
import dev.eduartesync.ui.showLoginLog
import dev.eduartesync.update.UpdateChecker

/**
 * More tab: everything that isn't the schedule or grades. Rows are plain data in [sections], so a
 * new portal feature is one more [Entry] in the Eduarte section.
 */
class MoreFragment : Fragment(R.layout.fragment_more) {
    private class Entry(
        @DrawableRes val icon: Int,
        val title: String,
        val summary: String?,
        /** Leaves the app (browser), shown with a different icon than the chevron. */
        val external: Boolean = false,
        val onClick: () -> Unit,
    )

    private class Section(val title: String, val entries: List<Entry>)

    /**
     * Drawn on every resume, not once: the attendance row shows the last read percentage, which
     * changes after visiting that screen (the tab stays alive in the background meanwhile).
     */
    override fun onResume() {
        super.onResume()
        val content = requireView().findViewById<LinearLayout>(R.id.content)
        content.removeAllViews()
        sections().forEachIndexed { i, section -> addSection(content, section, first = i == 0) }
    }

    private fun sections() = listOf(
        Section(getString(R.string.more_section_eduarte), listOf(
            Entry(R.drawable.ic_event_busy, getString(R.string.more_attendance), presenceSummary()) { start(PresenceActivity::class.java) },
            Entry(R.drawable.ic_school, getString(R.string.more_study), getString(R.string.more_study_summary)) { start(StudyActivity::class.java) },
            Entry(R.drawable.ic_book, getString(R.string.more_courses), getString(R.string.more_courses_summary)) { start(CoursesActivity::class.java) },
            Entry(R.drawable.ic_group, getString(R.string.more_groups), getString(R.string.more_groups_summary)) { start(GroupsActivity::class.java) },
            Entry(R.drawable.ic_assignment, getString(R.string.more_dossier), getString(R.string.more_dossier_summary)) { start(DossierActivity::class.java) },
            Entry(R.drawable.ic_description, getString(R.string.more_documents), getString(R.string.more_documents_summary)) { start(DocumentsActivity::class.java) },
            Entry(R.drawable.ic_public, getString(R.string.more_open_browser), Config.PORTAL_HOST, external = true) { open(Config.PORTAL_URL) },
        )),
        Section(getString(R.string.more_section_schedule), listOf(
            Entry(R.drawable.ic_book, getString(R.string.more_custom_subjects), getString(R.string.more_custom_subjects_summary)) {
                startActivity(Intent(requireContext(), SubjectsActivity::class.java))
            },
        )),
        Section(getString(R.string.more_section_app), listOf(
            Entry(R.drawable.ic_settings, getString(R.string.common_settings), getString(R.string.more_settings_summary)) { (requireActivity() as MainActivity).openSettings() },
            Entry(R.drawable.ic_history, getString(R.string.more_login_log), getString(R.string.more_login_log_summary)) { showLoginLog(requireContext()) },
            Entry(R.drawable.ic_info, getString(R.string.more_about), getString(R.string.more_about_version, UpdateChecker.currentVersion(requireContext()))) { showAbout() },
        )),
    )

    private fun addSection(parent: LinearLayout, section: Section, first: Boolean) {
        val inflater = layoutInflater
        val header = inflater.inflate(R.layout.item_section_header, parent, false) as TextView
        header.text = section.title
        // The top bar already leaves room above the first one.
        if (first) header.setPadding(header.paddingLeft, header.paddingBottom, header.paddingRight, header.paddingBottom)
        parent.addView(header)

        val card = inflater.inflate(R.layout.item_card, parent, false) as MaterialCardView
        val rows = card.findViewById<ViewGroup>(R.id.rows)
        section.entries.forEachIndexed { i, entry ->
            if (i > 0) rows.addView(inflater.inflate(R.layout.item_row_divider, rows, false))
            val row = inflater.inflate(R.layout.item_more_row, rows, false)
            row.findViewById<ImageView>(R.id.icon).setImageResource(entry.icon)
            row.findViewById<TextView>(R.id.title).text = entry.title
            row.findViewById<TextView>(R.id.summary).apply {
                text = entry.summary
                visibility = if (entry.summary == null) View.GONE else View.VISIBLE
            }
            if (entry.external) row.findViewById<ImageView>(R.id.trailing).setImageResource(R.drawable.ic_open_in_new)
            row.setOnClickListener { entry.onClick() }
            rows.addView(row)
        }
        parent.addView(card)
    }

    private fun showAbout() {
        val context = requireContext()
        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.app_name))
            .setMessage(getString(R.string.about_message, UpdateChecker.currentVersion(context)))
            .setPositiveButton(R.string.about_source) { _, _ -> open("https://github.com/${Config.GITHUB_REPO}") }
            .setNegativeButton(R.string.common_close, null)
            .show()
    }

    /** "88% present this school year" from the last read, or what the screen is about. */
    private fun presenceSummary(): String {
        val overview = PresenceStore(requireContext()).load(PresencePeriod.SCHOOL_YEAR)?.value
        val percent = overview?.presence?.takeIf { it.hasData }?.percent
            ?: return getString(R.string.more_attendance_default)
        return getString(
            R.string.more_attendance_summary,
            formatPercent(percent),
            getString(R.string.presence_phrase_school_year),
        )
    }

    private fun start(activity: Class<*>) = startActivity(Intent(requireContext(), activity))

    private fun open(url: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}

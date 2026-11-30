package dev.eduartesync.ui.grades

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import dev.eduartesync.R
import dev.eduartesync.grades.Grade
import dev.eduartesync.grades.SubjectGrades
import dev.eduartesync.grades.formatDutch
import dev.eduartesync.grades.formatWeight
import dev.eduartesync.grades.isInsufficient
import dev.eduartesync.settings.AppLocale
import java.time.format.DateTimeFormatter
import com.google.android.material.R as MaterialR

/** One grade row. [showSubject] in the Recent list, where grades of all subjects are mixed. */
internal fun gradeRow(inflater: LayoutInflater, parent: ViewGroup, grade: Grade, showSubject: Boolean): View {
    val row = inflater.inflate(R.layout.item_grade, parent, false)
    val dateFmt = DateTimeFormatter.ofPattern("d MMM", AppLocale.displayLocale(inflater.context))
    row.findViewById<TextView>(R.id.description).text = grade.description.ifBlank { grade.subject }
    val meta = listOfNotNull(
        grade.subject.takeIf { showSubject },
        grade.date?.format(dateFmt),
        grade.period.takeIf { !showSubject },
        formatWeight(grade.weight),
    ).joinToString(" · ")
    row.findViewById<TextView>(R.id.meta).apply {
        text = meta
        visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
    }
    styleValue(row.findViewById(R.id.value), grade.value, insufficient = isInsufficient(grade), numeric = grade.numeric != null)
    return row
}

/** A subject card; the header toggles the list of its grades. */
internal fun subjectCard(
    inflater: LayoutInflater,
    parent: ViewGroup,
    subject: SubjectGrades,
    expanded: Boolean,
    onToggle: () -> Unit,
): View {
    val context = inflater.context
    val card = inflater.inflate(R.layout.item_grade_subject, parent, false)
    card.findViewById<TextView>(R.id.subject).text = subject.subject
    val count = subject.grades.size
    val countLabel = if (count == 1) {
        context.getString(R.string.grades_count_one)
    } else {
        context.getString(R.string.grades_count_many, count)
    }
    card.findViewById<TextView>(R.id.count).text = countLabel

    val average = card.findViewById<TextView>(R.id.average)
    if (subject.average == null) {
        average.visibility = View.GONE
    } else {
        val formatted = formatDutch(subject.average)
        styleValue(average, formatted, insufficient = isInsufficient(subject.average), numeric = true)
        average.contentDescription = context.getString(R.string.grades_average_a11y, formatted)
    }

    val list = card.findViewById<ViewGroup>(R.id.grades)
    if (expanded) {
        subject.grades.forEach { grade ->
            list.addView(inflater.inflate(R.layout.item_row_divider, list, false))
            list.addView(gradeRow(inflater, list, grade, showSubject = false))
        }
    }
    list.visibility = if (expanded) View.VISIBLE else View.GONE
    card.findViewById<View>(R.id.expand).rotation = if (expanded) 180f else 0f

    val stateDesc = context.getString(if (expanded) R.string.common_expanded else R.string.common_collapsed)
    card.findViewById<View>(R.id.header).apply {
        setOnClickListener { onToggle() }
        contentDescription = "${subject.subject}, $countLabel" +
            (subject.average?.let { context.getString(R.string.grades_subject_a11y_avg, formatDutch(it)) } ?: "") +
            ", $stateDesc"
    }
    return card
}

/** Red below 5,5; numbers tinted, letters ("V", "G") neutral. */
private fun styleValue(view: TextView, text: String, insufficient: Boolean, numeric: Boolean) {
    val (background, foreground) = when {
        insufficient -> MaterialR.attr.colorErrorContainer to MaterialR.attr.colorOnErrorContainer
        numeric -> MaterialR.attr.colorSecondaryContainer to MaterialR.attr.colorOnSecondaryContainer
        else -> MaterialR.attr.colorSurfaceContainerHighest to MaterialR.attr.colorOnSurface
    }
    view.text = text
    view.backgroundTintList = ColorStateList.valueOf(MaterialColors.getColor(view, background))
    view.setTextColor(MaterialColors.getColor(view, foreground))
    view.visibility = View.VISIBLE
}

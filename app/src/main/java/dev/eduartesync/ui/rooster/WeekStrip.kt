package dev.eduartesync.ui.rooster

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import dev.eduartesync.R
import dev.eduartesync.settings.AppLocale
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import com.google.android.material.R as MaterialR

/**
 * The row of days under the top bar: the chosen day filled in, today outlined, a dot under
 * days with lessons. Tapping a day picks it.
 */
class WeekStrip(private val container: LinearLayout, private val onPick: (LocalDate) -> Unit) {
    fun show(days: List<LocalDate>, selected: LocalDate, today: LocalDate, lessonCount: (LocalDate) -> Int) {
        container.removeAllViews()
        val context = container.context
        val locale = AppLocale.displayLocale(context)
        val longDay = DateTimeFormatter.ofPattern("EEEE d MMMM", locale)
        val inflater = LayoutInflater.from(context)
        for (day in days) {
            val cell = inflater.inflate(R.layout.item_week_day, container, false)
            val number = cell.findViewById<TextView>(R.id.number)
            val shortDay = day.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
                .trimEnd('.')
                .replaceFirstChar { it.titlecase(locale) }
            cell.findViewById<TextView>(R.id.weekday).text = shortDay
            number.text = day.dayOfMonth.toString()
            style(number, isSelected = day == selected, isToday = day == today)

            val count = lessonCount(day)
            cell.findViewById<View>(R.id.dot).apply {
                visibility = if (count > 0) View.VISIBLE else View.INVISIBLE
                backgroundTintList = ColorStateList.valueOf(color(MaterialR.attr.colorOutline))
            }
            val lessonsLabel = if (count == 1) {
                context.getString(R.string.rooster_lesson_one)
            } else {
                context.getString(R.string.rooster_lesson_many, count)
            }
            cell.contentDescription = buildString {
                append(day.format(longDay))
                if (day == today) append(context.getString(R.string.rooster_a11y_today))
                append(", ")
                append(lessonsLabel)
            }
            cell.isSelected = day == selected
            cell.setOnClickListener { onPick(day) }
            container.addView(cell)
        }
    }

    private fun style(number: TextView, isSelected: Boolean, isToday: Boolean) {
        val circle = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        when {
            isSelected -> {
                circle.setColor(color(MaterialR.attr.colorPrimary))
                number.setTextColor(color(MaterialR.attr.colorOnPrimary))
            }
            isToday -> {
                circle.setStroke(number.resources.displayMetrics.density.toInt() * 2, color(MaterialR.attr.colorPrimary))
                number.setTextColor(color(MaterialR.attr.colorPrimary))
            }
            else -> number.setTextColor(color(MaterialR.attr.colorOnSurface))
        }
        number.background = if (isSelected || isToday) circle else null
    }

    private fun color(attr: Int) = MaterialColors.getColor(container, attr)
}

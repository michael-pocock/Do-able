package com.michaelp.doable.ui

import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

object Format {
    private val dayFormat = DateTimeFormatter.ofPattern("EEE d MMM")
    private val longDay = DateTimeFormatter.ofPattern("EEEE, d MMMM")
    private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

    fun parseDate(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun longDate(date: LocalDate): String = date.format(longDay)

    /** "Today", "Tomorrow", "Overdue, Mon 5 Dec" or "Wed 9 Dec". */
    fun due(text: String?, today: LocalDate = LocalDate.now()): String? {
        val date = parseDate(text) ?: return null
        return when (ChronoUnit.DAYS.between(today, date)) {
            0L -> "Due today"
            1L -> "Due tomorrow"
            -1L -> "Overdue, yesterday"
            else -> if (date.isBefore(today)) "Overdue, ${date.format(dayFormat)}" else "Due ${date.format(dayFormat)}"
        }
    }

    fun isOverdue(text: String?, today: LocalDate = LocalDate.now()) = parseDate(text)?.isBefore(today) == true

    fun reminder(text: String?, today: LocalDate = LocalDate.now()): String? {
        val at = text?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() } ?: return null
        val local = at.atZoneSameInstant(ZoneId.systemDefault())
        val day = local.toLocalDate()
        val clock = local.toLocalTime().format(time)
        return when (ChronoUnit.DAYS.between(today, day)) {
            0L -> "Reminder $clock"
            1L -> "Reminder tomorrow $clock"
            else -> "Reminder ${day.format(dayFormat)} $clock"
        }
    }

    /** A short description of an RRULE we create; anything else is "Repeats". */
    fun repeat(rule: String?): String? = when (rule) {
        null -> null
        Repeat.DAILY -> "Every day"
        Repeat.WEEKDAYS -> "Weekdays"
        Repeat.WEEKLY -> "Every week"
        Repeat.MONTHLY -> "Every month"
        Repeat.YEARLY -> "Every year"
        else -> "Repeats"
    }
}

object Repeat {
    const val DAILY = "FREQ=DAILY"
    const val WEEKDAYS = "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR"
    const val WEEKLY = "FREQ=WEEKLY"
    const val MONTHLY = "FREQ=MONTHLY"
    const val YEARLY = "FREQ=YEARLY"
    val choices = listOf(null to "Never", DAILY to "Daily", WEEKDAYS to "Weekdays", WEEKLY to "Weekly", MONTHLY to "Monthly", YEARLY to "Yearly")
}

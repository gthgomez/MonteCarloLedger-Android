package com.montecarlo.ledger.processing

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import com.montecarlo.ledger.processing.RecurrenceMath

object PaymentSchedule {
    val recurrenceOptions = listOf(
        "One-time",
        "Weekly",
        "Bi-weekly",
        "Semi-monthly",
        "Monthly",
        "Bi-monthly",
        "Quarterly",
        "Semiannual",
        "Annual",
        "Custom",
        "Yearly",
    )

    fun requiresExplicitDueDate(recurrence: String): Boolean {
        return normalize(recurrence) != "monthly"
    }

    /** Vault 2.3 dated recurring schedules never invent unpaid history. */
    fun usesPortableDatedRecurrence(recurrence: String): Boolean = when (normalize(recurrence)) {
        "semimonthly", "bimonthly", "quarterly", "semiannual", "semiannually",
        "annual", "annually", "yearly", "custom" -> true
        else -> false
    }

    fun resolveNextPaymentDate(
        today: LocalDate,
        recurrence: String,
        dueDay: Int?,
        dueDate: LocalDate?,
        intervalDays: Int? = null,
    ): String? {
        if (normalize(recurrence) == "custom" && (intervalDays == null || intervalDays !in 1..730)) return null
        val anchorDay = dueDay ?: dueDate?.dayOfMonth ?: 1
        return when (normalize(recurrence)) {
            "monthly" -> {
                val day = (dueDay ?: dueDate?.dayOfMonth ?: 1).coerceIn(1, 31)
                var next = dueDate ?: run {
                    val thisMonth = today.withDayOfMonth(day.coerceAtMost(today.lengthOfMonth()))
                    if (thisMonth >= today) thisMonth else RecurrenceMath.nextDate(thisMonth, recurrence, day, intervalDays)!!
                }
                while (next.isBefore(today)) {
                    next = RecurrenceMath.nextDate(next, recurrence, day, intervalDays) ?: return null
                }
                next.toString()
            }
            "onetime" -> dueDate?.toString()
            "custom" -> {
                var next = dueDate ?: return null
                if (next.isBefore(today)) {
                    next = customDueOnOrAfter(next, today, intervalDays) ?: return null
                }
                next.toString()
            }
            else -> {
                var next = dueDate ?: return null
                if (normalize(recurrence) == "semimonthly") {
                    next = firstSemiMonthlyOnOrAfter(next, anchorDay)
                }
                while (next.isBefore(today)) {
                    next = RecurrenceMath.nextDate(next, recurrence, anchorDay, intervalDays) ?: return null
                }
                next.toString()
            }
        }
    }

    /** Efficiently advances a persisted Custom cadence without walking every missed date. */
    fun customDueOnOrAfter(start: LocalDate, target: LocalDate, intervalDays: Int?): LocalDate? {
        if (intervalDays == null || intervalDays !in 1..730) return null
        if (!start.isBefore(target)) return start
        val interval = intervalDays.toLong()
        val elapsedDays = ChronoUnit.DAYS.between(start, target)
        val steps = (elapsedDays + interval - 1) / interval
        return start.plusDays(steps * interval)
    }

    /** An empty stored date is reserved for an imported monthly day rule. */
    fun firstDueInOrBeforeWindow(recurrence: String, dueDay: Int?, storedDate: String, asOf: LocalDate): LocalDate? {
        if (storedDate.isNotEmpty()) {
            val start = com.montecarlo.ledger.util.LedgerDate.parseIsoOrNull(storedDate) ?: return null
            return if (normalize(recurrence) == "semimonthly") {
                firstSemiMonthlyOnOrAfter(start, dueDay ?: start.dayOfMonth)
            } else start
        }
        if (normalize(recurrence) != "monthly" || dueDay == null || dueDay !in 1..31) return null
        val thisMonth = asOf.withDayOfMonth(minOf(dueDay, asOf.lengthOfMonth()))
        return if (thisMonth >= asOf) thisMonth else RecurrenceMath.nextDate(thisMonth, recurrence, dueDay)
    }

    fun recurrenceSummary(
        recurrence: String,
        dayOfMonth: Int? = null,
        nextDate: String? = null,
        intervalDays: Int? = null,
    ): String {
        return when (normalize(recurrence)) {
            "weekly" -> "Every week"
            "biweekly" -> "Every 2 weeks"
            "semimonthly" -> "Twice a month"
            "monthly" -> dayOfMonth?.let { "Monthly on the ${ordinalSuffix(it.coerceIn(1, 31))}" } ?: "Monthly"
            "bimonthly" -> "Every 2 months"
            "quarterly" -> "Every 3 months"
            "semiannual", "semiannually" -> "Every 6 months"
            "annual", "annually", "yearly" -> "Yearly"
            "custom" -> intervalDays?.let { "Every $it days" } ?: "Custom interval"
            "onetime" -> nextDate?.let {
                val parsed = runCatching { LocalDate.parse(it) }.getOrNull()
                if (parsed != null) {
                    "One-time due ${parsed.format(displayDateFormatter.withLocale(Locale.getDefault()))}"
                } else {
                    "One-time due $it"
                }
            } ?: "One-time"
            else -> recurrence.replace('-', ' ').replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
    }

    private fun normalize(frequency: String): String {
        return RecurrenceMath.normalizeFrequency(frequency)
    }

    private fun ordinalSuffix(value: Int): String {
        val suffix = when {
            value % 100 in 11..13 -> "th"
            value % 10 == 1 -> "st"
            value % 10 == 2 -> "nd"
            value % 10 == 3 -> "rd"
            else -> "th"
        }
        return "$value$suffix"
    }

    private fun firstSemiMonthlyOnOrAfter(start: LocalDate, anchorDay: Int): LocalDate {
        val monthDays = if (anchorDay < 15) listOf(1, 15) else listOf(15, start.lengthOfMonth())
        monthDays.asSequence()
            .map { start.withDayOfMonth(minOf(it, start.lengthOfMonth())) }
            .firstOrNull { !it.isBefore(start) }
            ?.let { return it }
        val nextMonth = start.plusMonths(1)
        val nextDays = if (anchorDay < 15) listOf(1, 15) else listOf(15, nextMonth.lengthOfMonth())
        return nextDays.asSequence()
            .map { nextMonth.withDayOfMonth(minOf(it, nextMonth.lengthOfMonth())) }
            .first { !it.isBefore(start) }
    }

    private val displayDateFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ROOT)
}

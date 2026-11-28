package com.montecarlo.ledger.processing

import java.time.LocalDate
import java.util.Locale

object RecurrenceMath {

    fun nextDate(
        date: LocalDate,
        frequency: String,
        dayOfMonth: Int? = null,
        customIntervalDays: Int? = null,
    ): LocalDate? {
        val freq = normalizeFrequency(frequency)
        return when (freq) {
            "weekly" -> date.plusWeeks(1)
            "biweekly" -> date.plusWeeks(2)
            "semimonthly" -> {
                val targetFirstDay = dayOfMonth ?: 1
                if (targetFirstDay >= 15) {
                    // 15th and End-of-Month cycle
                    if (date.dayOfMonth < 15) {
                        date.withDayOfMonth(15)
                    } else if (date.dayOfMonth < date.lengthOfMonth()) {
                        date.withDayOfMonth(date.lengthOfMonth())
                    } else {
                        date.plusMonths(1).withDayOfMonth(15)
                    }
                } else {
                    // 1st and 15th cycle
                    if (date.dayOfMonth < 15) {
                        date.withDayOfMonth(15)
                    } else {
                        date.plusMonths(1).withDayOfMonth(1)
                    }
                }
            }
            "monthly" -> monthlyDate(date.plusMonths(1), dayOfMonth ?: date.dayOfMonth)
            "bimonthly" -> date.plusMonths(2).let { monthlyDate(it, dayOfMonth ?: date.dayOfMonth) }
            "quarterly" -> date.plusMonths(3).let { monthlyDate(it, dayOfMonth ?: date.dayOfMonth) }
            "semiannual", "semiannually" -> date.plusMonths(6).let { monthlyDate(it, dayOfMonth ?: date.dayOfMonth) }
            "annual", "annually", "yearly" -> yearlyDate(date.plusYears(1), dayOfMonth ?: date.dayOfMonth)
            "custom" -> customIntervalDays?.takeIf { it in 1..730 }?.toLong()?.let(date::plusDays)
            "onetime" -> null
            else -> null
        }
    }

    fun previousDate(
        date: LocalDate,
        frequency: String,
        dayOfMonth: Int? = null,
        customIntervalDays: Int? = null,
    ): LocalDate? {
        val freq = normalizeFrequency(frequency)
        return when (freq) {
            "weekly" -> date.minusWeeks(1)
            "biweekly" -> date.minusWeeks(2)
            "semimonthly" -> {
                val targetFirstDay = dayOfMonth ?: 1
                if (targetFirstDay >= 15) {
                    // 15th and End-of-Month cycle
                    if (date.dayOfMonth > 15) {
                        date.withDayOfMonth(15)
                    } else {
                        val prevMonth = date.minusMonths(1)
                        prevMonth.withDayOfMonth(prevMonth.lengthOfMonth())
                    }
                } else {
                    // 1st and 15th cycle
                    if (date.dayOfMonth > 15) {
                        date.withDayOfMonth(15)
                    } else if (date.dayOfMonth > 1) {
                        date.withDayOfMonth(1)
                    } else {
                        date.minusMonths(1).withDayOfMonth(15)
                    }
                }
            }
            "monthly" -> monthlyDate(date.minusMonths(1), dayOfMonth ?: date.dayOfMonth)
            "bimonthly" -> date.minusMonths(2).let { monthlyDate(it, dayOfMonth ?: date.dayOfMonth) }
            "quarterly" -> date.minusMonths(3).let { monthlyDate(it, dayOfMonth ?: date.dayOfMonth) }
            "semiannual", "semiannually" -> date.minusMonths(6).let { monthlyDate(it, dayOfMonth ?: date.dayOfMonth) }
            "annual", "annually", "yearly" -> yearlyDate(date.minusYears(1), dayOfMonth ?: date.dayOfMonth)
            "custom" -> customIntervalDays?.takeIf { it in 1..730 }?.toLong()?.let(date::minusDays)
            "onetime" -> null
            else -> null
        }
    }

    internal fun normalizeFrequency(frequency: String): String {
        return frequency.lowercase(Locale.ROOT).replace(" ", "").replace("-", "")
    }

    private fun monthlyDate(baseDate: LocalDate, desiredDay: Int): LocalDate {
        val targetDay = desiredDay.coerceIn(1, baseDate.lengthOfMonth())
        return baseDate.withDayOfMonth(targetDay)
    }

    private fun yearlyDate(baseDate: LocalDate, desiredDay: Int): LocalDate {
        return monthlyDate(baseDate, desiredDay)
    }
}

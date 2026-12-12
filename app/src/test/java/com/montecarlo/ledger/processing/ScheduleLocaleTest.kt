package com.montecarlo.ledger.processing

import com.montecarlo.ledger.ui.formatDateDisplay
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class ScheduleLocaleTest {
    @Test
    fun summaryTracksTheCurrentLocaleAndNumericFieldKeepsItsDateFormat() {
        val previous = Locale.getDefault()
        try {
            val due = LocalDate.of(LocalDate.now().year + 1, 2, 8)
            for (locale in listOf(Locale.US, Locale.FRANCE, Locale.forLanguageTag("ar-EG"))) {
                Locale.setDefault(locale)
                val date = due.format(DateTimeFormatter.ofPattern("MMM d, yyyy", locale))
                assertEquals("One-time due $date", PaymentSchedule.recurrenceSummary("One-time", nextDate = due.toString()))
                assertEquals("02-08-${due.year}", due.formatDateDisplay())
            }
        } finally {
            Locale.setDefault(previous)
        }
    }
}

package com.montecarlo.ledger.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PaymentScheduleTest {

    @Test
    fun monthlyPaymentsStayAnchoredToTheConfiguredDay() {
        val today = LocalDate.of(2026, 4, 20)
        val nextDate = PaymentSchedule.resolveNextPaymentDate(
            today = today,
            recurrence = "Monthly",
            dueDay = 15,
            dueDate = null,
        )

        assertEquals("2026-05-15", nextDate)
        assertFalse(PaymentSchedule.requiresExplicitDueDate("Monthly"))
    }

    @Test
    fun monthlyPaymentsCanStartFromAnExplicitNextDueDate() {
        val today = LocalDate.of(2026, 4, 20)
        val nextDate = PaymentSchedule.resolveNextPaymentDate(
            today = today,
            recurrence = "Monthly",
            dueDay = 12,
            dueDate = LocalDate.of(2026, 6, 12),
        )

        assertEquals("2026-06-12", nextDate)
    }

    @Test
    fun nonMonthlyPaymentsRequireAnExplicitDueDate() {
        val today = LocalDate.of(2026, 4, 20)
        val nextDate = PaymentSchedule.resolveNextPaymentDate(
            today = today,
            recurrence = "Bi-weekly",
            dueDay = null,
            dueDate = LocalDate.of(2026, 4, 27),
        )

        assertEquals("2026-04-27", nextDate)
        assertTrue(PaymentSchedule.requiresExplicitDueDate("Bi-weekly"))
    }

    @Test
    fun pastDueDatesAdvanceToTheNextOccurrence() {
        val today = LocalDate.of(2026, 4, 20)
        val monthly = PaymentSchedule.resolveNextPaymentDate(
            today = today,
            recurrence = "Monthly",
            dueDay = 15,
            dueDate = LocalDate.of(2026, 4, 15),
        )
        val weekly = PaymentSchedule.resolveNextPaymentDate(
            today = today,
            recurrence = "Weekly",
            dueDay = null,
            dueDate = LocalDate.of(2026, 4, 6),
        )

        assertEquals("2026-05-15", monthly)
        assertEquals("2026-04-20", weekly)
    }

    @Test
    fun recurrenceSummary_readsLikePolishedProductCopy() {
        assertEquals("Every week", PaymentSchedule.recurrenceSummary("Weekly"))
        assertEquals("Every 2 weeks", PaymentSchedule.recurrenceSummary("Bi-weekly"))
        assertEquals("Twice a month", PaymentSchedule.recurrenceSummary("Semi-monthly"))
        assertEquals("Monthly on the 15th", PaymentSchedule.recurrenceSummary("Monthly", dayOfMonth = 15))
        assertEquals("One-time due Apr 20, 2026", PaymentSchedule.recurrenceSummary("One-time", nextDate = "2026-04-20"))
        assertEquals("Every 6 months", PaymentSchedule.recurrenceSummary("Semiannual"))
        assertEquals("Every 45 days", PaymentSchedule.recurrenceSummary("Custom", intervalDays = 45))
    }

    @Test
    fun customSchedulesRequireAnIntervalAndAdvancePastDueDates() {
        val today = LocalDate.of(2026, 4, 20)
        assertEquals(
            "2026-04-25",
            PaymentSchedule.resolveNextPaymentDate(
                today, "Custom", null, LocalDate.of(2026, 3, 11), intervalDays = 45,
            ),
        )
        assertEquals(null, PaymentSchedule.resolveNextPaymentDate(today, "Custom", null, today, intervalDays = 0))
        assertTrue(PaymentSchedule.requiresExplicitDueDate("Custom"))
    }

    @Test
    fun clampedQuarterlyScheduleKeepsTheOriginalDayWhenResolvingForward() {
        val resolved = PaymentSchedule.resolveNextPaymentDate(
            today = LocalDate.of(2026, 7, 1),
            recurrence = "Quarterly",
            dueDay = null,
            dueDate = LocalDate.of(2026, 1, 31),
        )
        assertEquals("2026-07-31", resolved)
    }

    @Test
    fun semiMonthlyArbitraryStartMovesToTheNextContractDate() {
        assertEquals(
            "2026-01-15",
            PaymentSchedule.resolveNextPaymentDate(
                LocalDate.of(2026, 1, 10), "Semi-monthly", null, LocalDate.of(2026, 1, 10),
            ),
        )
        assertEquals(
            "2026-01-31",
            PaymentSchedule.resolveNextPaymentDate(
                LocalDate.of(2026, 1, 20), "Semi-monthly", 20, LocalDate.of(2026, 1, 20),
            ),
        )
    }

    @Test
    fun semiMonthlyProjectionKeepsTheOriginalAnchorAfterAligningTheFirstDate() {
        val originalStart = LocalDate.of(2026, 1, 10)
        val firstDue = PaymentSchedule.firstDueInOrBeforeWindow(
            "Semi-monthly", null, originalStart.toString(), originalStart,
        )!!
        val inferredAnchor = originalStart.dayOfMonth
        assertEquals(LocalDate.of(2026, 1, 15), firstDue)
        assertEquals(LocalDate.of(2026, 2, 1), RecurrenceMath.nextDate(firstDue, "Semi-monthly", inferredAnchor))
    }
}

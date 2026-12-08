package com.montecarlo.ledger.processing

import com.montecarlo.ledger.data.BillOccurrenceEntity
import com.montecarlo.ledger.data.IncomeEntity
import com.montecarlo.ledger.data.PaymentEntity
import com.montecarlo.ledger.data.TransactionRuleEntity
import com.montecarlo.ledger.util.LedgerDate
import java.time.LocalDate

object TimelineService {

    fun generateTimeline(
        incomes: List<IncomeEntity>,
        payments: List<PaymentEntity>,
        startDate: LocalDate,
        daysAhead: Int,
        paidOccurrences: List<BillOccurrenceEntity> = emptyList(),
        rules: List<TransactionRuleEntity> = emptyList(),
    ): List<ForecastEvent> {
        if (daysAhead < 0) return emptyList()

        val endDate = startDate.plusDays(daysAhead.toLong())
        val paymentById = payments.associateBy { it.id }
        // A moved bill replaces its original slot even if it lands on another slot's cash date.
        val suppressedSet: Set<Pair<Int, String>> = paidOccurrences
            .map { Pair(it.payment_id, it.original_due_date ?: it.due_date) }
            .toSet()

        val events = mutableListOf<ForecastEvent>()

        incomes.forEach { income ->
            events += generateIncomeEvents(income, startDate, endDate)
        }

        payments.filter { it.is_active != 0 }.forEach { payment ->
            events += generatePaymentEvents(payment, startDate, endDate, suppressedSet, rules)
        }
        events += generatePersistedBillOccurrenceEvents(paidOccurrences, paymentById, startDate, endDate, rules)

        return events.sortedWith(
            compareBy<ForecastEvent> { it.date }
                .thenBy { if (it.type == "income") 0 else 1 }
                .thenBy { it.description },
        )
    }

    private fun generateIncomeEvents(
        income: IncomeEntity,
        startDate: LocalDate,
        endDate: LocalDate,
    ): List<ForecastEvent> {
        val events = mutableListOf<ForecastEvent>()
        var currentDate = LedgerDate.parseIsoOrNull(income.next_date) ?: return emptyList()
        // MCD-0022 / bug B-07: when day_of_month is absent, anchor to the start date's day and
        // keep it across clamped months. Stepping from the already-clamped date would drift
        // (e.g. Jan 31 -> Feb 28 -> Mar 28 instead of Mar 31).
        val anchorDay = income.day_of_month ?: currentDate.dayOfMonth
        var firstOccurrence = true

        // Unpaid occurrences before the window still hit cash today (one-time and recurring).
        while (currentDate < startDate) {
            val amount = if (firstOccurrence && income.expectedAmountCents != null) {
                income.expectedAmountCents
            } else {
                income.amount_cents
            }
            events += ForecastEvent(
                date = startDate,
                description = income.name,
                amount_cents = amount.toLong(),
                type = "income",
            )
            firstOccurrence = false
            currentDate = RecurrenceMath.nextDate(currentDate, income.frequency, anchorDay) ?: return events
        }

        while (currentDate < endDate) {
            if (currentDate >= startDate) {
                val amount = if (firstOccurrence && income.expectedAmountCents != null) {
                    income.expectedAmountCents
                } else {
                    income.amount_cents
                }
                events += ForecastEvent(
                    date = currentDate,
                    description = income.name,
                    amount_cents = amount.toLong(),
                    type = "income",
                )
            }

            firstOccurrence = false
            currentDate = RecurrenceMath.nextDate(currentDate, income.frequency, anchorDay) ?: break
        }

        return events
    }

    private fun generatePaymentEvents(
        payment: PaymentEntity,
        startDate: LocalDate,
        endDate: LocalDate,
        suppressedSet: Set<Pair<Int, String>> = emptySet(),
        rules: List<TransactionRuleEntity> = emptyList(),
    ): List<ForecastEvent> {
        val category = resolveCategory(payment.name, rules)
        val events = mutableListOf<ForecastEvent>()
        var currentDate = PaymentSchedule.firstDueInOrBeforeWindow(
            payment.frequency, payment.day_of_month, payment.next_date, startDate,
        ) ?: return emptyList()
        val usesDatedRecurrence = PaymentSchedule.usesPortableDatedRecurrence(payment.frequency)
        if (RecurrenceMath.normalizeFrequency(payment.frequency) == "custom") {
            currentDate = PaymentSchedule.customDueOnOrAfter(
                currentDate, startDate, payment.interval_days,
            ) ?: return emptyList()
        }
        // MCD-0022 / bug B-07: keep the day-of-month anchor across clamped months.
        val anchorDay = payment.day_of_month
            ?: LedgerDate.parseIsoOrNull(payment.next_date)?.dayOfMonth
            ?: currentDate.dayOfMonth

        // For dated rules, only saved occurrences can carry unpaid bills into this window.
        while (currentDate < startDate) {
            val key = Pair(payment.id, currentDate.toString())
            if (!usesDatedRecurrence && key !in suppressedSet) {
                events += ForecastEvent(
                    date = startDate,
                    description = payment.name,
                    amount_cents = payment.amount_cents.toLong(),
                    type = "bill",
                    recurrenceLabel = PaymentSchedule.recurrenceSummary(
                        payment.frequency,
                        payment.day_of_month,
                        payment.next_date,
                        payment.interval_days,
                    ),
                    category = category,
                )
            }
            currentDate = RecurrenceMath.nextDate(currentDate, payment.frequency, anchorDay, payment.interval_days) ?: return events
        }

        while (currentDate < endDate) {
            if (currentDate >= startDate) {
                // Skip dates that have already been paid
                if (Pair(payment.id, currentDate.toString()) !in suppressedSet) {
                    events += ForecastEvent(
                        date = currentDate,
                        description = payment.name,
                        amount_cents = payment.amount_cents.toLong(),
                        type = "bill",
                        recurrenceLabel = PaymentSchedule.recurrenceSummary(
                            payment.frequency,
                            payment.day_of_month,
                            payment.next_date,
                            payment.interval_days,
                        ),
                        category = category,
                    )
                }
            }

            currentDate = RecurrenceMath.nextDate(currentDate, payment.frequency, anchorDay, payment.interval_days) ?: break
        }

        return events
    }

    /** Categorizes a bill by its name using user rules; null when no rule matches. */
    fun resolveCategory(
        name: String,
        rules: List<TransactionRuleEntity>,
    ): String? {
        val result = CategoryRuleEngine.categorize(name, rules)
        return result.category.takeIf { it != "uncategorized" }
    }

    private fun generatePersistedBillOccurrenceEvents(
        occurrences: List<BillOccurrenceEntity>,
        paymentById: Map<Int, PaymentEntity>,
        startDate: LocalDate,
        endDate: LocalDate,
        rules: List<TransactionRuleEntity> = emptyList(),
    ): List<ForecastEvent> {
        return occurrences.mapNotNull { occurrence ->
            if (occurrence.is_paid != 0) return@mapNotNull null
            val payment = paymentById[occurrence.payment_id]?.takeIf { it.is_active != 0 } ?: return@mapNotNull null
            val dueDate = LedgerDate.parseIsoOrNull(occurrence.due_date) ?: return@mapNotNull null
            val displayDate = if (dueDate < startDate) startDate else dueDate
            if (displayDate >= endDate) return@mapNotNull null

            ForecastEvent(
                date = displayDate,
                description = payment.name,
                amount_cents = occurrence.amount_cents.toLong(),
                type = "bill",
                recurrenceLabel = PaymentSchedule.recurrenceSummary(
                    payment.frequency,
                    payment.day_of_month,
                    occurrence.due_date
                ),
                category = resolveCategory(payment.name, rules),
            )
        }
    }
}

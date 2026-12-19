package com.montecarlo.ledger.processing

import com.montecarlo.ledger.util.safeAddCents
import com.montecarlo.ledger.util.safeNegateCents
import com.montecarlo.ledger.util.safeSubtractCents
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max

// Native events use positive magnitudes for expenses, unlike contract events.
internal val EVENT_COMPARATOR = compareBy<ForecastEvent> { it.date }
    .thenBy { it.type != "income" }
    .thenBy { it.type == "adjustment" }
    .thenBy { it.amount_cents }
    .thenBy(codePointOrder) { it.category.orEmpty() }
    .thenBy(codePointOrder) { it.description }

data class BalanceForecastRow(
    val date: LocalDate,
    val balanceCents: Long,
    val eventName: String? = null,
)

data class ForecastSummary(
    /**
     * Deterministic minimum running balance across the window (MCD-0008 "projected low point").
     * Negative when the forecast goes into overdraft. This is **not** a spendable amount; a
     * spendable value must come from a quantile-based [safeToSpendCents].
     */
    val projectedLowPointCents: Long,
    val lowestBalanceDate: LocalDate?,
    val endingBalanceCents: Long,
    /**
     * `as_of` when the opening balance is already negative, otherwise the first row whose balance
     * dips below zero, or `null` when the projection never goes negative (MCD-0010 / bug B-05).
     */
    val firstNegativeDate: LocalDate?,
    /**
     * Quantile-based safe-to-spend (MCD-0008): the lower-tail trough percentile minus a reserve.
     * The native engine models no distribution, so this is `null` on that path; callers must fall
     * back to [projectedLowPointCents] (labeled as a low point) rather than call it spendable.
     */
    val safeToSpendCents: Long? = null,
    val samplingCaution: Boolean = false,
    val reserveCents: Long = 0L,
) {
    val reserveAtRisk: Boolean get() = reserveCents > 0L &&
        (projectedLowPointCents <= reserveCents || (safeToSpendCents ?: Long.MAX_VALUE) <= 0L)

    val borderline: Boolean get() = (safeToSpendCents ?: -1L) >= 0L &&
        (samplingCaution || projectedLowPointCents <= reserveCents || safeToSpendCents == 0L)
}

data class CashFlowWindow(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val startingBalanceCents: Long,
    val incomeCents: Long,
    val billCents: Long,
    val lowestBalanceCents: Long,
    val endingBalanceCents: Long,
    /**
     * Deterministic buffer for this paycheck window: the lowest projected running
     * balance, clamped at zero. This is NOT the contract's quantile
     * `safe_to_spend_cents`; it models no distribution and is displayed as a
     * per-window pacing figure.
     */
    val safeToSpendCents: Long,
    /** [safeToSpendCents] spread evenly across the window's days. */
    val dailyPacingCents: Long,
    val shortfallCents: Long,
    val days: Int,
    val adjustmentCents: Long = 0L,
)

object ForecastEngine {

    // Returns the minimum running balance across the event window — can be negative (overdraft signal).
    fun calculateSafeToSpend(balanceCents: Long, events: List<ForecastEvent>): Long {
        var runningBalance = balanceCents
        var lowestBalance = balanceCents

        for (event in events.sortedWith(EVENT_COMPARATOR)) {
            runningBalance = event.applyTo(runningBalance)
            lowestBalance = minOf(lowestBalance, runningBalance)
        }

        return lowestBalance
    }

    fun calculateDailySafeSpend(balanceCents: Long, events: List<ForecastEvent>, daysUntilPayday: Int): Long {
        val safeToSpend = calculateSafeToSpend(balanceCents, events)
        if (safeToSpend <= 0L) return 0L
        return if (daysUntilPayday > 0) safeToSpend / daysUntilPayday else safeToSpend
    }

    fun buildCashFlowWindows(
        balanceCents: Long,
        events: List<ForecastEvent>,
        startDate: LocalDate,
        daysAhead: Int,
    ): List<CashFlowWindow> {
        if (daysAhead <= 0) return emptyList()

        val endDate = startDate.plusDays(daysAhead.toLong())
        val sortedEvents = events
            .filter { !it.date.isBefore(startDate) && it.date.isBefore(endDate) }
            .sortedWith(EVENT_COMPARATOR)
        val paycheckDates = sortedEvents
            .filter { it.type == "income" }
            .map { it.date }
            .distinct()
            .sorted()

        val windowStarts = buildList {
            add(startDate)
            paycheckDates
                .filter { it.isAfter(startDate) }
                .forEach { add(it) }
        }

        var runningBalance = balanceCents
        return windowStarts.mapIndexed { index, windowStart ->
            val windowEnd = windowStarts.getOrNull(index + 1) ?: endDate
            val windowEvents = sortedEvents.filter { !it.date.isBefore(windowStart) && it.date.isBefore(windowEnd) }
            val startingBalance = runningBalance
            var incomeCents = 0L
            var billCents = 0L
            var adjustmentCents = 0L
            val openingIncomeEvents = windowEvents.filter { it.date == windowStart && it.type == "income" }
            openingIncomeEvents.forEach { event ->
                incomeCents = safeAddCents(incomeCents, event.amount_cents)
                runningBalance = safeAddCents(runningBalance, event.amount_cents)
            }
            // MCD-0010 / bug B-05: the window's opening balance is itself a low-point candidate.
            // Initialising from `runningBalance` ignored an already-negative opening balance
            // whenever a same-day paycheck moved the balance up first.
            var lowestBalance = startingBalance

            windowEvents.filterNot { it.date == windowStart && it.type == "income" }.forEach { event ->
                when (event.type) {
                    "income" -> incomeCents = safeAddCents(incomeCents, event.amount_cents)
                    "adjustment" -> adjustmentCents = safeAddCents(adjustmentCents, event.amount_cents)
                    else -> billCents = safeAddCents(billCents, event.amount_cents)
                }
                runningBalance = event.applyTo(runningBalance)
                lowestBalance = minOf(lowestBalance, runningBalance)
            }

            val days = ChronoUnit.DAYS.between(windowStart, windowEnd).toInt().coerceAtLeast(1)
            val safeToSpend = lowestBalance.coerceAtLeast(0L)
            CashFlowWindow(
                startDate = windowStart,
                endDate = windowEnd,
                startingBalanceCents = startingBalance,
                incomeCents = incomeCents,
                billCents = billCents,
                lowestBalanceCents = lowestBalance,
                endingBalanceCents = runningBalance,
                safeToSpendCents = safeToSpend,
                dailyPacingCents = safeToSpend / days,
                shortfallCents = if (lowestBalance < 0L) safeNegateCents(lowestBalance) else 0L,
                days = days,
                adjustmentCents = adjustmentCents,
            )
        }
    }

    /**
     * Computes the worst-case buffer improvement that upcoming income events provide
     * over a bills-only scenario.
     */
    fun calculateIncomeContribution(balanceCents: Long, events: List<ForecastEvent>): Long {
        val sorted = events.sortedWith(EVENT_COMPARATOR)
        var runningProjected = balanceCents
        var runningCash = balanceCents
        var lowestProjected = balanceCents
        var minCash = balanceCents

        for (event in sorted) {
            runningProjected = event.applyTo(runningProjected)
            if (event.type != "income") runningCash = event.applyTo(runningCash)
            if (runningProjected < lowestProjected) lowestProjected = runningProjected
            if (runningCash < minCash) minCash = runningCash
        }

        val safeToSpend = maxOf(0L, lowestProjected)
        val currentCashContribution = maxOf(0L, minCash)
        val contribution = safeSubtractCents(safeToSpend, currentCashContribution)
        return maxOf(0L, contribution)
    }

    fun buildBalanceForecast(balanceCents: Long, events: List<ForecastEvent>): List<BalanceForecastRow> {
        var runningBalance = balanceCents
        return events.sortedWith(EVENT_COMPARATOR).map { event ->
            runningBalance = event.applyTo(runningBalance)
            BalanceForecastRow(
                date = event.date,
                balanceCents = runningBalance,
                eventName = event.description,
            )
        }
    }

    /**
     * Deterministic forecast summary. [asOf] is supplied explicitly by the caller and is never read
     * from a clock (MCD-0001); it anchors [ForecastSummary.firstNegativeDate] when the opening
     * balance is already negative (MCD-0010 / bug B-05).
     */
    fun calculateForecastSummary(
        balanceCents: Long,
        events: List<ForecastEvent>,
        asOf: LocalDate,
    ): ForecastSummary {
        val forecastRows = buildBalanceForecast(balanceCents, events)
        val endingBalance = forecastRows.lastOrNull()?.balanceCents ?: balanceCents

        var lowestBalance = balanceCents
        var lowestBalanceDate: LocalDate? = null
        // MCD-0010 / bug B-05: an already-negative opening balance is negative from `as_of`.
        var firstNegativeDate: LocalDate? = if (balanceCents < 0L) asOf else null

        for (row in forecastRows) {
            if (row.balanceCents < lowestBalance) {
                lowestBalance = row.balanceCents
                lowestBalanceDate = row.date
            }
            if (firstNegativeDate == null && row.balanceCents < 0L) {
                firstNegativeDate = row.date
            }
        }

        return ForecastSummary(
            projectedLowPointCents = lowestBalance,
            lowestBalanceDate = lowestBalanceDate,
            endingBalanceCents = endingBalance,
            firstNegativeDate = firstNegativeDate,
        )
    }
}

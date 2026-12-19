package com.montecarlo.ledger.scenario

import com.montecarlo.ledger.adoption.ContractScenarioBridge
import com.montecarlo.ledger.contract.ContractEngine
import com.montecarlo.ledger.contract.ContractEvent
import com.montecarlo.ledger.contract.ContractMoney
import com.montecarlo.ledger.contract.ContractRecurrenceExclusion
import com.montecarlo.ledger.contract.ContractResult
import com.montecarlo.ledger.contract.ContractRunner
import com.montecarlo.ledger.contract.ContractScenario
import com.montecarlo.ledger.domain.DomainRules
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Headline contract conclusions for one scenario, in contract terms only (MC-06b / WS6).
 *
 * Every field is copied straight out of a canonical [ContractResult]; nothing here is recomputed.
 * `safeToSpendCents` and `probabilityNegativePpm` are null when the scenario carried no simulation
 * block, so a caller can never mistake "no risk model ran" for "zero risk".
 */
data class ScenarioHeadline(
    /** `risk.safe_to_spend_cents` — the quantile-based safe-to-spend (MCD-0008); null without a simulation. */
    val safeToSpendCents: Long?,
    /** `forecast.minimum_balance_cents` — the deterministic projected low point. */
    val projectedLowPointCents: Long,
    /** `forecast.minimum_balance_date`. */
    val projectedLowPointDate: LocalDate,
    /** `risk.negative_balance_probability_ppm`; null without a simulation. */
    val probabilityNegativePpm: Long?,
    /** `forecast.first_negative_date`; null when the projection never goes negative. */
    val firstNegativeDate: LocalDate?,
    val samplingCaution: Boolean = false,
    val reserveCents: Long = 0L,
)

/**
 * Modified minus baseline for each headline conclusion.
 *
 * A positive `firstNegativeDateShiftDays` means the modified scenario first goes negative *later*
 * (the same date as the baseline is `0`; earlier is negative). It is null unless both scenarios
 * have a first-negative date, so "appeared" and "disappeared" are never encoded as a fake zero.
 */
data class ScenarioHeadlineDelta(
    val safeToSpendCents: Long?,
    val projectedLowPointCents: Long,
    val probabilityNegativePpm: Long?,
    val firstNegativeDateShiftDays: Long?,
)

/** Baseline vs. baseline-plus-one-purchase, mirroring Python `decisions.simulate_purchase`. */
data class PurchaseSimulation(
    /** The purchase magnitude in cents, always the positive magnitude that was injected. */
    val amountCents: Long,
    val purchaseDate: LocalDate,
    val baseline: ScenarioHeadline,
    val withPurchase: ScenarioHeadline,
    val change: ScenarioHeadlineDelta,
)

/** Baseline vs. next-paycheck-arrives-late, mirroring Python `decisions.simulate_paycheck_delay`. */
data class PaycheckDelaySimulation(
    val delayDays: Int,
    val baseline: ScenarioHeadline,
    val delayed: ScenarioHeadline,
    val change: ScenarioHeadlineDelta,
)

/**
 * Goal-oriented "afford this?" / "what if my paycheck is late?" comparisons (WS6, P2).
 *
 * These are the Kotlin counterparts of Python `monte_carlo_ledger/decisions.py`'
 * `simulate_purchase` / `simulate_paycheck_delay`, and they follow the same division of labour
 * (MCD-0006..0010): this object builds the *current* scenario with
 * [ContractScenarioBridge], expresses the hypothetical as a canonical scenario mutation, and then
 * delegates every financial conclusion to [ContractRunner]. There is deliberately no forecast,
 * probability, or safe-to-spend arithmetic in this file — only the subtraction of two canonical
 * results into [ScenarioHeadlineDelta].
 *
 * Python parity, operation by operation:
 *
 *  - `simulate_purchase` validates the date before expansion, then appends one fixed expense.
 *    Only that expense skips variation and consumes no random draw. Both runs keep the original
 *    simulation settings, including scalar and category variation for other bills.
 *
 *  - `simulate_paycheck_delay` moves the earliest scheduled paycheck in a ledger scenario.
 *    A posted deposit is not a scheduled paycheck. Excluding the original occurrence must also
 *    consume its one-time expected amount, so the next regular payday keeps its normal amount.
 */
object ScenarioOps {

    /** Canonical name of the hypothetical purchase event (identical to Python's). */
    const val PURCHASE_EVENT_NAME = "Planned purchase"

    /**
     * "Can I afford this purchase?": compares the current scenario with the same scenario plus one
     * dated expense of [amountCents] (a positive magnitude — the sign is applied here).
     *
     * @param inputs the current scenario's bridge inputs; the baseline is built with
     *   [ContractScenarioBridge.build] so the comparison starts from exactly the canonical scenario
     *   the rest of the app runs.
     */
    fun simulatePurchase(
        amountCents: Long,
        date: LocalDate,
        inputs: ContractScenarioBridge.Inputs,
    ): PurchaseSimulation = simulatePurchase(amountCents, date, ContractScenarioBridge.build(inputs))

    /** As above, for a caller that already holds the canonical baseline scenario. */
    fun simulatePurchase(
        amountCents: Long,
        date: LocalDate,
        baselineScenario: ContractScenario,
    ): PurchaseSimulation {
        val withPurchaseScenario = applyPurchase(baselineScenario, amountCents, date)
        val baselineHeadline = headline(ContractRunner.run(baselineScenario))
        val withPurchaseHeadline = headline(ContractRunner.run(withPurchaseScenario))
        return PurchaseSimulation(
            amountCents = amountCents,
            purchaseDate = date,
            baseline = baselineHeadline,
            withPurchase = withPurchaseHeadline,
            change = change(baselineHeadline, withPurchaseHeadline),
        )
    }

    /**
     * "What if my next paycheck is [days] late?": compares the current scenario with the same
     * scenario where the next scheduled paycheck lands [days] later.
     */
    fun simulatePaycheckDelay(
        days: Int,
        inputs: ContractScenarioBridge.Inputs,
    ): PaycheckDelaySimulation = simulatePaycheckDelay(days, ContractScenarioBridge.build(inputs))

    /** As above, for a caller that already holds the canonical baseline scenario. */
    fun simulatePaycheckDelay(days: Int, baselineScenario: ContractScenario): PaycheckDelaySimulation {
        val delayedScenario = applyPaycheckDelay(baselineScenario, days)
        require(days == 0 || delayedScenario !== baselineScenario || baselineScenario.productEventOrder == null) {
            "No paycheck is scheduled in this window."
        }
        val baselineHeadline = headline(ContractRunner.run(baselineScenario))
        val delayedHeadline = headline(ContractRunner.run(delayedScenario))
        return PaycheckDelaySimulation(
            delayDays = days,
            baseline = baselineHeadline,
            delayed = delayedHeadline,
            change = change(baselineHeadline, delayedHeadline),
        )
    }

    /** Reject dates the engine would silently filter out before the comparison. */
    fun applyPurchase(
        scenario: ContractScenario,
        amountCents: Long,
        date: LocalDate,
    ): ContractScenario {
        DomainRules.validateAmountPositivity(amountCents, "Purchase amount")
        require(scenario.horizonDays > 0) { "Choose a plan window of at least one day." }
        require(date >= scenario.asOf && date < scenario.windowEndExclusive) {
            "Choose a purchase date from ${scenario.asOf} through ${scenario.windowEndExclusive.minusDays(1)}."
        }
        val purchase = ContractEvent(
            id = null,
            name = PURCHASE_EVENT_NAME,
            date = date,
            amountCents = -amountCents,
            type = "expense",
            sequence = null,
            inputIndex = scenario.events.size,
            fixedAmount = true,
        )
        return scenario.copy(events = scenario.events + purchase)
    }

    /**
     * On the ledger, only generated income occurrences are paychecks. Raw contract scenarios
     * also support explicit income events. Keep the original scenario when there is no target.
     */
    fun applyPaycheckDelay(scenario: ContractScenario, days: Int): ContractScenario {
        require(days >= 0) { "Enter a delay of zero or more days." }
        if (days == 0) return scenario
        val ledger = scenario.productEventOrder != null
        val original = ContractEngine.inWindowBaseEvents(scenario)
        val firstIncome = original.firstOrNull {
            it.type == "income" && (!ledger || it.inputIndex >= scenario.events.size)
        } ?: return scenario
        val shiftedDate = firstIncome.date.plusDays(days.toLong())
        val recurrenceId = firstIncome.id?.takeIf { firstIncome.inputIndex >= scenario.events.size }
        return if (recurrenceId != null) {
            scenario.copy(
                events = scenario.events + ContractEvent(
                    id = null,
                    name = firstIncome.name,
                    date = shiftedDate,
                    amountCents = firstIncome.amountCents,
                    type = "income",
                    // Web and Python move the event after sorting. It precedes later same-day pay.
                    sequence = if (ledger) -1 else null,
                    inputIndex = scenario.events.size,
                    category = firstIncome.category,
                    originalDrawIndex = if (ledger) original.indexOf(firstIncome) else null,
                ),
                // The explicit event already carries the first occurrence's expected amount.
                recurrences = scenario.recurrences.map {
                    if (it.id == recurrenceId) it.copy(expectedAmountCents = null) else it
                },
                // Suppress the occurrence the recurrence still generates at the original date so the
                // paycheck moves rather than duplicates (contract 1.1, MCD-0024).
                occurrenceExclusions = scenario.occurrenceExclusions +
                    ContractRecurrenceExclusion(recurrenceId = recurrenceId, date = firstIncome.date),
            )
        } else {
            // An income event supplied explicitly by the caller is moved in place.
            scenario.copy(
                events = scenario.events.mapIndexed { index, event ->
                    if (index == firstIncome.inputIndex) event.copy(date = shiftedDate) else event
                },
            )
        }
    }

    private fun headline(result: ContractResult) = ScenarioHeadline(
        safeToSpendCents = result.risk?.safeToSpendCents,
        samplingCaution = result.risk?.let { it.safeToSpendCents > 0 && it.samplingCaution } == true,
        reserveCents = result.risk?.reserveCents ?: 0L,
        projectedLowPointCents = result.forecast.minimumBalanceCents,
        projectedLowPointDate = result.forecast.minimumBalanceDate,
        probabilityNegativePpm = result.risk?.negativeBalanceProbabilityPpm,
        firstNegativeDate = result.forecast.firstNegativeDate,
    )

    private fun change(baseline: ScenarioHeadline, modified: ScenarioHeadline) = ScenarioHeadlineDelta(
        // Overflow-checked so a nonsensical pair is an explicit contract money error, not a wrap.
        safeToSpendCents = bothPresent(baseline.safeToSpendCents, modified.safeToSpendCents)
            ?.let { (a, b) -> ContractMoney.checkedSubtract(b, a) },
        projectedLowPointCents = ContractMoney.checkedSubtract(
            modified.projectedLowPointCents,
            baseline.projectedLowPointCents,
        ),
        probabilityNegativePpm = bothPresent(
            baseline.probabilityNegativePpm,
            modified.probabilityNegativePpm,
        )?.let { (a, b) -> ContractMoney.checkedSubtract(b, a) },
        firstNegativeDateShiftDays = bothPresent(baseline.firstNegativeDate, modified.firstNegativeDate)
            ?.let { (a, b) -> ChronoUnit.DAYS.between(a, b) },
    )

    private fun <T> bothPresent(a: T?, b: T?): Pair<T, T>? = if (a != null && b != null) Pair(a, b) else null
}

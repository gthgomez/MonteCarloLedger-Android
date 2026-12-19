package com.montecarlo.ledger.contract

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Monte Carlo overlay of `contracts/simulation.md` and aggregation of `contracts/risk.md`.
 *
 * Draw order is part of the contract and is consumed sequentially from a single [SplitMix64]
 * instance seeded once per simulation. All arithmetic is integer-only.
 */
object ContractSimulation {

    /** A non-normative daily visualization point derived from the canonical simulation paths. */
    data class ContractDailyPoint(
        val dayIndex: Int,
        val date: LocalDate,
        val p10Cents: Long,
        val p50Cents: Long,
        val p90Cents: Long,
    )

    /**
     * Runs the simulation for [scenario] over the canonical in-window [baseEvents] and returns the
     * risk block. [projectedLowPointCents] is the deterministic forecast minimum.
     */
    fun simulate(
        scenario: ContractScenario,
        baseEvents: List<ContractEvent>,
        projectedLowPointCents: Long,
    ): ContractRiskResult = runSimulation(
        scenario = scenario,
        baseEvents = baseEvents,
        projectedLowPointCents = projectedLowPointCents,
        collectDaily = false,
    ).first

    /**
     * Canonical risk **and** daily fan-chart percentiles from the same simulated paths.
     *
     * The chart is a visualization of the canonical model, not a second engine: percentiles are
     * taken from the exact same draws that produce the headline probability and quantiles.
     */
    fun simulateWithDaily(
        scenario: ContractScenario,
        baseEvents: List<ContractEvent>,
        projectedLowPointCents: Long,
    ): Pair<ContractRiskResult, List<ContractDailyPoint>> = runSimulation(
        scenario = scenario,
        baseEvents = baseEvents,
        projectedLowPointCents = projectedLowPointCents,
        collectDaily = true,
    )

    private fun runSimulation(
        scenario: ContractScenario,
        baseEvents: List<ContractEvent>,
        projectedLowPointCents: Long,
        collectDaily: Boolean,
    ): Pair<ContractRiskResult, List<ContractDailyPoint>> {
        val params = scenario.simulation ?: ContractSimulationParams()
        val rng = SplitMix64(params.seed)
        val runs = params.runs
        val endings = LongArray(runs)
        val troughs = LongArray(runs)
        var negativeRuns = 0
        val days = scenario.horizonDays
        val versionThree = scenario.contractVersion == "3.0"
        // The base events are already ordered. A stable sort puts an appended surprise after
        // equal-priority cash events even when filtered rows left gaps in the original indexes.
        val pathOrder = if (versionThree || scenario.productEventOrder != null) {
            ContractEngine.EVENT_PRIORITY
        } else {
            ContractEngine.EVENT_COMPARATOR
        }
        val dailyPerRun: Array<LongArray>? =
            if (collectDaily && runs > 0) Array(runs) { LongArray(days + 1) } else null

        // The moved check still takes its original draw even beyond the horizon. Only
        // cash execution is chronological. This preserves all subsequent expense and surprise draws.
        val moved = scenario.events.singleOrNull { it.originalDrawIndex != null }
        val drawOrder = if (moved == null) baseEvents else baseEvents.toMutableList().apply {
            remove(moved)
            add(requireNotNull(moved.originalDrawIndex), moved)
        }
        val variable = (params.surpriseProbabilityPpm > 0 && days >= params.surpriseCheckIntervalDays) ||
            baseEvents.any { event ->
                when {
                    event.fixedAmount || (versionThree && event.type == "adjustment") -> false
                    event.type == "income" -> params.incomeVariationMin != params.incomeVariationMax
                    else -> event.category?.let { params.expenseCategoryVariation[it] }
                        ?.takeUnless { it.isEmpty() }?.let { it.first != it.last }
                        ?: (params.expenseVariationMin != params.expenseVariationMax)
                }
            }

        for (run in 0 until runs) {
            val events = ArrayList<ContractEvent>(baseEvents.size + 8)

            // Step 2: per-event variation in canonical order. Draws happen only for enabled branches.
            for (event in drawOrder) {
                // Exact amounts bypass both scalar and category variation, consuming no draw.
                if (event.fixedAmount || (versionThree && event.type == "adjustment")) {
                    events.add(event)
                    continue
                }
                var amount = event.amountCents
                if (event.type == "income") {
                    if (params.incomeVariationMin != 0 || params.incomeVariationMax != 0) {
                        val pct = rng.nextInt(params.incomeVariationMin, params.incomeVariationMax)
                        amount = maxOf(0L, ContractMoney.scaleCentsByPercent(amount, pct.toLong()))
                    }
                } else {
                    // Contract 1.2: a matching category range overrides the scalar expense range.
                    val categoryRange = event.category?.let { params.expenseCategoryVariation[it] }
                    if (categoryRange != null && !categoryRange.isEmpty()) {
                        val pct = rng.nextInt(categoryRange.first, categoryRange.last)
                        amount = minOf(0L, ContractMoney.scaleCentsByPercent(amount, pct.toLong()))
                    } else if (params.expenseVariationMin != 0 || params.expenseVariationMax != 0) {
                        val pct = rng.nextInt(params.expenseVariationMin, params.expenseVariationMax)
                        amount = minOf(0L, ContractMoney.scaleCentsByPercent(amount, pct.toLong()))
                    }
                }
                if (event.date < scenario.windowEndExclusive) events.add(event.copy(amountCents = amount))
            }

            // Step 3: surprise checks. `nextPpmHit` always consumes one draw, even at ppm = 0.
            val checks = scenario.horizonDays / params.surpriseCheckIntervalDays
            var appended = 0
            for (i in 0 until checks) {
                if (rng.nextPpmHit(params.surpriseProbabilityPpm)) {
                    val offset = i * params.surpriseCheckIntervalDays +
                        rng.nextInt(0, params.surpriseCheckIntervalDays - 1)
                    val date = scenario.asOf.plusDays(offset.toLong())
                    if (date.isBefore(scenario.windowEndExclusive)) {
                        val amount = -rng.nextInt(params.surpriseAmountMin, params.surpriseAmountMax).toLong()
                        events.add(
                            ContractEvent(
                                id = null,
                                name = null,
                                date = date,
                                amountCents = amount,
                                type = "expense",
                                sequence = 1,
                                inputIndex = baseEvents.size + appended,
                            )
                        )
                        appended++
                    }
                }
            }

            // Step 4 + 5: canonical order, then deterministic forecast.
            val ordered = events.sortedWith(pathOrder)
            val forecast = ContractEngine.forecast(scenario.startingBalanceCents, ordered, scenario.asOf)
            endings[run] = forecast.endingBalanceCents
            troughs[run] = forecast.minimumBalanceCents
            if (forecast.firstNegativeDate != null) negativeRuns++

            val row = dailyPerRun?.get(run)
            if (row != null) {
                row[0] = scenario.startingBalanceCents
                var current = scenario.startingBalanceCents
                var lastIdx = 0
                for (event in ordered) {
                    val idx = ChronoUnit.DAYS.between(scenario.asOf, event.date).toInt() + 1
                    if (idx in 1..days) {
                        // Empty days retain the previous close. Only the event day gets the new balance.
                        for (k in lastIdx + 1 until idx) row[k] = current
                        current = ContractMoney.checkedAdd(current, event.amountCents)
                        row[idx] = current
                        lastIdx = idx
                    }
                }
                for (k in lastIdx + 1..days) row[k] = current
            }
        }

        endings.sort()
        troughs.sort()

        val ppm = ContractMoney.roundHalfAway(
            negativeRuns.toLong() * 1_000_000L,
            runs.toLong(),
        )
        val troughP = { num: Long, den: Long -> percentileNearestRank(troughs, num, den) }
        val endingP = { num: Long, den: Long -> percentileNearestRank(endings, num, den) }
        val lowerTrough = percentileNearestRank(
            troughs,
            params.quantileNum.toLong(),
            params.quantileDen.toLong(),
        )

        val daily = dailyPerRun?.let { buildDailyPercentiles(it, scenario, days) } ?: emptyList()

        val risk = ContractRiskResult(
            negativeBalanceProbabilityPpm = ppm,
            minimumBalanceP10Cents = troughP(1, 10),
            minimumBalanceP50Cents = troughP(1, 2),
            minimumBalanceP90Cents = troughP(9, 10),
            endingBalanceP10Cents = endingP(1, 10),
            endingBalanceP50Cents = endingP(1, 2),
            endingBalanceP90Cents = endingP(9, 10),
            projectedLowPointCents = projectedLowPointCents,
            safeToSpendCents = ContractMoney.checkedSubtract(lowerTrough, params.reserveCents),
            samplingCaution = variable && samplingCaution(troughs, params),
            reserveCents = params.reserveCents,
        )
        return risk to daily
    }

    /**
     * Invert the 95% Dvoretzky–Kiefer–Wolfowitz band at the selected quantile.
     * This guard covers sampling error under independent paths, never model error.
     * For 500 paths at p10 the lower bound is rank 20, versus the point estimate at 50.
     * Floating point determines only the rank. All money comparisons are exact.
     */
    internal fun samplingCaution(sortedTroughs: LongArray, params: ContractSimulationParams): Boolean {
        val n = sortedTroughs.size
        if (n < 30) return true
        val epsilon = kotlin.math.sqrt(kotlin.math.ln(40.0) / (2.0 * n))
        val lower = params.quantileNum.toDouble() / params.quantileDen - epsilon
        if (lower <= 0.0) return true
        return sortedTroughs[kotlin.math.ceil(n * lower).toInt() - 1] <= params.reserveCents
    }

    private fun buildDailyPercentiles(
        rows: Array<LongArray>,
        scenario: ContractScenario,
        days: Int,
    ): List<ContractDailyPoint> {
        if (rows.isEmpty()) return emptyList()
        return (0..days).map { day ->
            val slice = LongArray(rows.size) { rows[it][day] }
            slice.sort()
            val p10 = percentileNearestRank(slice, 1, 10)
            val p50 = percentileNearestRank(slice, 1, 2)
            val p90 = percentileNearestRank(slice, 9, 10)
            val date = if (day == 0) scenario.asOf else scenario.asOf.plusDays((day - 1).toLong())
            ContractDailyPoint(
                dayIndex = day,
                date = date,
                p10Cents = minOf(p10, p50),
                p50Cents = p50,
                p90Cents = maxOf(p90, p50),
            )
        }
    }

    /**
     * The single percentile convention (`contracts/risk.md`): `index = ceil(N * num / den) - 1`,
     * clamped. `P50` for even `N` is the lower middle element; there is no averaging.
     */
    fun percentileNearestRank(sortedAscending: LongArray, num: Long, den: Long): Long {
        require(sortedAscending.isNotEmpty()) { "percentile of empty array" }
        val index = ContractMoney.ceilRatio(sortedAscending.size.toLong(), num, den) - 1L
        return sortedAscending[index.coerceIn(0L, sortedAscending.lastIndex.toLong()).toInt()]
    }
}

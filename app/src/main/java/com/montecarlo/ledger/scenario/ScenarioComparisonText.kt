package com.montecarlo.ledger.scenario

import com.montecarlo.ledger.domain.PurchaseOutlook
import com.montecarlo.ledger.domain.outlook
import com.montecarlo.ledger.util.centsToDisplay
import java.util.Locale

/**
 * Display-only rendering of the WS6 scenario comparisons.
 *
 * These functions format values that already came out of the contract engine — they perform no
 * financial arithmetic of their own, so the numbers shown beside a comparison can never disagree
 * with the canonical [ScenarioHeadline] they were built from. Kept free of Compose types so the
 * wording is unit-testable.
 */
object ScenarioComparisonText {

    /** Plain-language verdict for a purchase comparison. */
    fun verdict(simulation: PurchaseSimulation): String {
        val after = simulation.withPurchase
        val before = simulation.baseline
        return when (simulation.outlook()) {
            PurchaseOutlook.SCHEDULED_SHORTFALL -> {
                val low = centsToDisplay(after.projectedLowPointCents)
                if (before.projectedLowPointCents < 0L) {
                    "Your schedule already runs short. With this purchase, the projected low is $low."
                } else {
                    "With this purchase, your scheduled balance falls to $low on ${after.projectedLowPointDate}."
                }
            }
            PurchaseOutlook.UNAVAILABLE ->
                "Only the scheduled balance is available. There is no estimate of what you can safely spend."
            PurchaseOutlook.ESTIMATED_SHORTFALL -> {
                val remaining = centsToDisplay(checkNotNull(after.safeToSpendCents))
                val warning = if ((before.safeToSpendCents ?: 0L) < 0L) {
                    "Your plan already has an estimated shortfall."
                } else {
                    "This purchase exceeds the spending estimate."
                }
                "$warning The estimated margin after the purchase is $remaining."
            }
            PurchaseOutlook.RESERVE_AT_RISK ->
                "The schedule or simulation leaves no room above your ${centsToDisplay(after.reserveCents)} reserve. " +
                    "The scheduled low is ${centsToDisplay(after.projectedLowPointCents)} on ${after.projectedLowPointDate}."
            PurchaseOutlook.UNCERTAIN ->
                "Too close to call. Another sample could erase the estimated room above " +
                    "${centsToDisplay(after.reserveCents)}. Allow a larger cushion."
            PurchaseOutlook.NO_MARGIN ->
                "This purchase leaves no cushion if costs rise or income arrives late."
            PurchaseOutlook.WITHIN_ESTIMATE ->
                "This purchase fits the estimate. You could still spend " +
                    "${centsToDisplay(checkNotNull(after.safeToSpendCents))} if the plan holds."
        }
    }

    /** Plain-language verdict for a paycheck-delay comparison. */
    fun verdict(simulation: PaycheckDelaySimulation): String {
        val after = simulation.delayed
        val warning = when {
            after.projectedLowPointCents < 0L -> " Your scheduled cash falls below zero on ${after.firstNegativeDate ?: after.projectedLowPointDate}."
            after.reserveCents > 0L && (after.projectedLowPointCents <= after.reserveCents ||
                (after.safeToSpendCents ?: Long.MAX_VALUE) <= 0L) ->
                " Your plan could reach or fall below the ${centsToDisplay(after.reserveCents)} reserve."
            after.samplingCaution -> " Too close to call. Another sample could erase the remaining margin."
            after.safeToSpendCents == 0L || after.projectedLowPointCents == 0L -> " No cushion remains."
            else -> ""
        }
        if (simulation.delayDays == 0) return "No delay applied — the schedules are identical.$warning"
        val safeDelta = simulation.change.safeToSpendCents
        val risk = when {
            safeDelta == null -> "the modeled margin is unavailable"
            safeDelta < 0 -> "the modeled margin falls by ${centsToDisplay(-safeDelta)}"
            safeDelta == 0L -> "the modeled margin does not move"
            else -> "the modeled margin improves by ${centsToDisplay(safeDelta)}"
        }
        val lowPoint = when {
            simulation.change.projectedLowPointCents < 0 ->
                "the projected low point drops by ${centsToDisplay(-simulation.change.projectedLowPointCents)}"
            simulation.change.projectedLowPointCents == 0L -> "the projected low point does not move"
            else ->
                "the projected low point rises by ${centsToDisplay(simulation.change.projectedLowPointCents)}"
        }
        return "A ${simulation.delayDays}-day delay means $risk and $lowPoint.$warning"
    }

    /** Label/value rows for the purchase comparison card. */
    fun rows(simulation: PurchaseSimulation): List<Pair<String, String>> =
        listOf(
            "Modeled margin" to compare(
                simulation.baseline.safeToSpendCents,
                simulation.withPurchase.safeToSpendCents,
                ::centsToDisplay,
            ),
            "Projected low point" to compare(
                simulation.baseline.projectedLowPointCents,
                simulation.withPurchase.projectedLowPointCents,
                ::centsToDisplay,
            ),
            "Odds of going negative" to compare(
                simulation.baseline.probabilityNegativePpm,
                simulation.withPurchase.probabilityNegativePpm,
                ::percentFromPpm,
            ),
            "First negative day" to firstNegativeDays(simulation.baseline, simulation.withPurchase),
        ) + deltaRows(simulation.change) +
            Pair("Purchase", "${centsToDisplay(simulation.amountCents)} on ${simulation.purchaseDate}")

    /** Label/value rows for the paycheck-delay comparison card. */
    fun rows(simulation: PaycheckDelaySimulation): List<Pair<String, String>> =
        listOf(
            "Modeled margin" to
                compare(simulation.baseline.safeToSpendCents, simulation.delayed.safeToSpendCents, ::centsToDisplay),
            "Projected low point" to compare(
                simulation.baseline.projectedLowPointCents,
                simulation.delayed.projectedLowPointCents,
                ::centsToDisplay,
            ),
            "Odds of going negative" to compare(
                simulation.baseline.probabilityNegativePpm,
                simulation.delayed.probabilityNegativePpm,
                ::percentFromPpm,
            ),
            "First negative day" to firstNegativeDays(simulation.baseline, simulation.delayed),
        ) + deltaRows(simulation.change) +
            Pair("Delay", "${simulation.delayDays} day(s)")

    private fun deltaRows(change: ScenarioHeadlineDelta): List<Pair<String, String>> = listOf(
        "Low point change" to signedCents(change.projectedLowPointCents),
        "Modeled margin change" to (change.safeToSpendCents?.let(::signedCents) ?: "—"),
        "First negative change" to (change.firstNegativeDateShiftDays?.let(::signedDays) ?: "—"),
    )

    private fun firstNegativeDays(before: ScenarioHeadline, after: ScenarioHeadline): String =
        "${before.firstNegativeDate ?: "None"} → ${after.firstNegativeDate ?: "None"}"

    private fun <T> compare(baseline: T?, modified: T?, format: (T) -> String): String {
        if (baseline == null || modified == null) return "—"
        return "${format(baseline)} → ${format(modified)}"
    }

    private fun signedCents(cents: Long): String = when {
        cents > 0 -> "+${centsToDisplay(cents)}"
        else -> centsToDisplay(cents)
    }

    private fun signedDays(days: Long): String = when {
        days > 0 -> "+$days day(s) later"
        days < 0 -> "${-days} day(s) earlier"
        else -> "no change"
    }

    private fun percentFromPpm(ppm: Long): String = String.format(Locale.US, "%.1f%%", ppm / 10_000.0)
}

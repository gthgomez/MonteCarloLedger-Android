package com.montecarlo.ledger.domain

import com.montecarlo.ledger.scenario.PurchaseSimulation

internal enum class PurchaseOutlook {
    SCHEDULED_SHORTFALL,
    UNAVAILABLE,
    ESTIMATED_SHORTFALL,
    NO_MARGIN,
    RESERVE_AT_RISK,
    UNCERTAIN,
    WITHIN_ESTIMATE,
}

/** Classify the resulting plan. A decrease alone says nothing about whether it still fits. */
internal fun PurchaseSimulation.outlook(): PurchaseOutlook {
    val low = withPurchase.projectedLowPointCents
    val remaining = withPurchase.safeToSpendCents
    return when {
        low < 0L -> PurchaseOutlook.SCHEDULED_SHORTFALL
        remaining == null || withPurchase.probabilityNegativePpm == null -> PurchaseOutlook.UNAVAILABLE
        withPurchase.reserveCents > 0L && (low <= withPurchase.reserveCents || remaining <= 0L) ->
            PurchaseOutlook.RESERVE_AT_RISK
        remaining < 0L -> PurchaseOutlook.ESTIMATED_SHORTFALL
        low == 0L || remaining == 0L -> PurchaseOutlook.NO_MARGIN
        withPurchase.samplingCaution -> PurchaseOutlook.UNCERTAIN
        else -> PurchaseOutlook.WITHIN_ESTIMATE
    }
}

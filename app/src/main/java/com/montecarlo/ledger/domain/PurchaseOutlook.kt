package com.montecarlo.ledger.domain

import com.montecarlo.ledger.scenario.PurchaseSimulation

internal enum class PurchaseOutlook {
    SCHEDULED_SHORTFALL,
    UNAVAILABLE,
    ESTIMATED_SHORTFALL,
    NO_MARGIN,
    WITHIN_ESTIMATE,
}

/** Classify the resulting plan. A decrease alone says nothing about whether it still fits. */
internal fun PurchaseSimulation.outlook(): PurchaseOutlook {
    val low = withPurchase.projectedLowPointCents
    val remaining = withPurchase.safeToSpendCents
    return when {
        low < 0L -> PurchaseOutlook.SCHEDULED_SHORTFALL
        remaining == null || withPurchase.probabilityNegativePpm == null -> PurchaseOutlook.UNAVAILABLE
        remaining < 0L -> PurchaseOutlook.ESTIMATED_SHORTFALL
        low == 0L || remaining == 0L -> PurchaseOutlook.NO_MARGIN
        else -> PurchaseOutlook.WITHIN_ESTIMATE
    }
}

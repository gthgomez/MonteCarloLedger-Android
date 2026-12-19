package com.montecarlo.ledger.data

internal const val PLANNING_RESERVE = "planning_reserve_cents"

// Older local plans had no reserve. A malformed value must not silently turn into zero.
internal fun planningReserve(raw: String?): Long? =
    if (raw == null) 0L else raw.toLongOrNull()?.takeIf { it >= 0L }

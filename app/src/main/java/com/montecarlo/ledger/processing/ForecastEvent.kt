package com.montecarlo.ledger.processing

import com.montecarlo.ledger.util.safeAddCents
import com.montecarlo.ledger.util.safeSubtractCents
import java.time.LocalDate

// Python and Web compare Unicode code points, not UTF-16 code units or localized names.
internal val codePointOrder = Comparator<String> { left, right ->
    var index = 0
    while (index < left.length && index < right.length) {
        val a = left.codePointAt(index)
        val b = right.codePointAt(index)
        if (a != b) return@Comparator a.compareTo(b)
        index += Character.charCount(a)
    }
    left.length.compareTo(right.length)
}

/**
 * A single event in a forecast or Monte Carlo timeline.
 *
 * @property amount_cents Signed corrections, positive magnitudes for pay and spending.
 * @property type Event classification: "income", "bill", "expense", or "adjustment".
 *   Surprise / unexpected events (e.g. Monte Carlo injected expenses) use "expense"
 *   so that filters, summarizers, and dashboard aggregations handle them without
 *   a dedicated type.
 */
data class ForecastEvent(
    val date: LocalDate,
    val description: String,
    val amount_cents: Long,
    val type: String,
    val recurrenceLabel: String? = null,
    /** Normalized spend category for bill events, used for per-category simulation variance. */
    val category: String? = null,
) {
    internal fun applyTo(balanceCents: Long): Long = when (type) {
        "income", "adjustment" -> safeAddCents(balanceCents, amount_cents)
        else -> safeSubtractCents(balanceCents, amount_cents)
    }
}

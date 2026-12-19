package com.montecarlo.ledger.billing

import java.util.concurrent.atomic.AtomicBoolean

// Expose the exact full renewal price before the user explicitly opts in.
// Only one simple auto-renewing base plan is supported. No trials or discounts.
internal data class PlayOffer(
    val account: String,
    val period: String,
    val currency: String,
    val micros: Long,
    val formattedPrice: String,
) {
    fun supported(): Boolean =
        account.matches(Regex("[a-zA-Z0-9_-]{16,64}")) &&
            currency == "USD" && formattedPrice.isNotBlank() &&
            (period == "P1M" && micros == 4_990_000L || period == "P1Y" && micros == 39_990_000L)
}

internal enum class Launch { Blocked, Started, Canceled, Failed }

internal class PlayOfferGate(private val restore: PlayRestore) {
    private val pending = AtomicBoolean()

    // Keep one instance per purchase host. Clear after a terminal update,
    // including cancellation, or after restoring current provider state.
    fun finished() = pending.set(false)

    suspend fun launch(
        displayed: PlayOffer,
        accepted: PlayOffer?,
        start: () -> Launch,
    ): Launch {
        if (displayed != accepted || !displayed.supported() || !pending.compareAndSet(false, true)) {
            return Launch.Blocked
        }
        var started = false
        try {
            if (!restore.mayOffer(displayed.account)) return Launch.Blocked
            val result = start()
            started = result == Launch.Started
            return result
        } finally {
            if (!started) finished()
        }
    }
}

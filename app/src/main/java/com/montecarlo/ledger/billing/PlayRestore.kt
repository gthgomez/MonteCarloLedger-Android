package com.montecarlo.ledger.billing

internal enum class Outcome { Disabled, Pending, Canceled, Unavailable, Verified, Rejected, RetryAck }

internal class StorePurchase(
    val token: String,
    val purchased: Boolean,
    val acknowledged: Boolean,
    val account: String?,
    val products: List<String>,
)

// Only the authenticated server may validate package, account binding, token,
// product, expiry and revocation with Play and atomically record entitlement.
internal interface SubscriptionService {
    suspend fun verifyAndRecord(subject: String, purchaseToken: String): Boolean
    suspend fun hasSubscription(subject: String): Boolean?
}

internal class PlayRestore(
    private val server: SubscriptionService,
    private val acknowledge: suspend (String) -> Boolean,
    private val testEnabled: Boolean = false,
) {
    suspend fun mayOffer(subject: String): Boolean =
        testEnabled && subject.isNotBlank() && server.hasSubscription(subject) == false

    // Same handler for queryPurchasesAsync after reinstall and live updates.
    suspend fun process(subject: String, purchase: StorePurchase): Outcome {
        if (!testEnabled) return Outcome.Disabled
        if (subject.isBlank() || subject != purchase.account || purchase.token.isBlank() ||
            purchase.products != listOf("ledger_plus")
        ) return Outcome.Rejected
        if (!purchase.purchased) return Outcome.Pending
        if (!server.verifyAndRecord(subject, purchase.token)) return Outcome.Rejected
        if (!purchase.acknowledged && !acknowledge(purchase.token)) return Outcome.RetryAck
        return Outcome.Verified
    }
}

package com.montecarlo.ledger.billing

import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryPurchasesParams
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

// Debug only, never wired on startup. No launchBillingFlow or live purchase.
internal class PlayClient(
    context: Context,
    private val receive: (List<StorePurchase>) -> Unit,
    private val failure: (Outcome) -> Unit,
) : AutoCloseable {
    private val client = BillingClient.newBuilder(context.applicationContext)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .setListener(::handle)
        .build()

    private fun handle(result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> receive(purchases.orEmpty().map {
                StorePurchase(
                    it.purchaseToken,
                    it.purchaseState == Purchase.PurchaseState.PURCHASED,
                    it.isAcknowledged,
                    it.accountIdentifiers?.obfuscatedAccountId,
                    it.products,
                )
            })
            BillingClient.BillingResponseCode.USER_CANCELED -> failure(Outcome.Canceled)
            else -> failure(Outcome.Unavailable)
        }
    }

    fun restore() {
        if (client.isReady) return query()
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) query()
                else failure(Outcome.Unavailable)
            }

            override fun onBillingServiceDisconnected() = failure(Outcome.Unavailable)
        })
    }

    private fun query() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS).build()
        client.queryPurchasesAsync(params, ::handle)
    }

    suspend fun acknowledge(token: String): Boolean = suspendCoroutine { continuation ->
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()
        client.acknowledgePurchase(params) {
            continuation.resume(it.responseCode == BillingClient.BillingResponseCode.OK)
        }
    }

    override fun close() = client.endConnection()
}

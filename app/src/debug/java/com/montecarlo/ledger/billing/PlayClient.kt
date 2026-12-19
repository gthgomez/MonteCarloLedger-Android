package com.montecarlo.ledger.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryPurchasesParams
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

// Debug only. Play has no API switch that guarantees a test payment.
// Keep real SDK dispatch disabled even in debug until license testing is authorized.
private const val LICENSE_TEST_TRACK_AUTHORIZED = false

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

    internal class Quote(
        val offer: PlayOffer,
        val details: ProductDetails,
        val offerToken: String,
    )

    fun quote(account: String, period: String, receiveQuote: (Quote?) -> Unit) {
        if (!LICENSE_TEST_TRACK_AUTHORIZED) return receiveQuote(null)
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId("ledger_plus")
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val query = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        client.queryProductDetailsAsync(query) { result, response ->
            val details = response.productDetailsList.singleOrNull()
            val basePlan = if (period == "P1M") "month" else "year"
            val rate = details?.subscriptionOfferDetails?.singleOrNull {
                it.basePlanId == basePlan && it.offerId == null
            }
            val price = rate?.pricingPhases?.pricingPhaseList?.singleOrNull()
            if (result.responseCode != BillingClient.BillingResponseCode.OK ||
                details == null || rate == null || price == null ||
                price.recurrenceMode != ProductDetails.RecurrenceMode.INFINITE_RECURRING ||
                price.billingPeriod != period || details.productId != "ledger_plus"
            ) {
                receiveQuote(null)
            } else {
                val offer = PlayOffer(account, period, price.priceCurrencyCode, price.priceAmountMicros, price.formattedPrice)
                receiveQuote(if (offer.supported()) Quote(offer, details, rate.offerToken) else null)
            }
        }
    }

    suspend fun launch(activity: Activity, gate: PlayOfferGate, quote: Quote, consent: PlayOffer?): Launch =
        gate.launch(quote.offer, consent) {
            if (!LICENSE_TEST_TRACK_AUTHORIZED || !client.isReady || activity.isFinishing) {
                Launch.Blocked
            } else {
                val product = BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(quote.details).setOfferToken(quote.offerToken).build()
                val params = BillingFlowParams.newBuilder()
                    .setObfuscatedAccountId(quote.offer.account)
                    .setProductDetailsParamsList(listOf(product)).build()
                when (client.launchBillingFlow(activity, params).responseCode) {
                    BillingClient.BillingResponseCode.OK -> Launch.Started
                    BillingClient.BillingResponseCode.USER_CANCELED -> Launch.Canceled
                    else -> Launch.Failed
                }
            }
        }

    fun restore() {
        if (!LICENSE_TEST_TRACK_AUTHORIZED) return failure(Outcome.Disabled)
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
        if (!LICENSE_TEST_TRACK_AUTHORIZED) return@suspendCoroutine continuation.resume(false)
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()
        client.acknowledgePurchase(params) {
            continuation.resume(it.responseCode == BillingClient.BillingResponseCode.OK)
        }
    }

    override fun close() = client.endConnection()
}

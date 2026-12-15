package dk.koster.klar.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import dk.koster.klar.model.Billing
import dk.koster.klar.model.BuyResult
import dk.koster.klar.model.OwnedPurchase
import dk.koster.klar.model.PlanProduct
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

/**
 * [Billing] on Google Play Billing Library: the two subscriptions' base plans, what this Google
 * account owns, buying, and acknowledging (Play refunds a purchase not acknowledged in 3 days).
 *
 * Nothing here throws: no Play Store, no network or products that don't exist yet all come back as
 * "no answer" (null) or "nothing" (empty), and the paywall says so.
 *
 * @param activity the activity in front, which the purchase sheet needs.
 */
class PlayBilling(context: Context, private val activity: () -> Activity?, private val log: (String) -> Unit = {}) : Billing, PurchasesUpdatedListener {
    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    private val details = ConcurrentHashMap<String, Pair<ProductDetails, String>>()
    private val connecting = Mutex()
    @Volatile private var pendingBuy: CompletableDeferred<BuyResult>? = null
    private val _updates = MutableSharedFlow<List<OwnedPurchase>>(extraBufferCapacity = 8)
    override val updates: Flow<List<OwnedPurchase>> = _updates

    private suspend fun ready(): Boolean = connecting.withLock {
        if (client.isReady) return@withLock true
        withTimeoutOrNull(10.seconds) {
            suspendCancellableCoroutine { cont ->
                client.startConnection(object : BillingClientStateListener {
                    override fun onBillingSetupFinished(result: BillingResult) {
                        if (result.responseCode != BillingResponseCode.OK) log("billing: setup ${result.responseCode} ${result.debugMessage}")
                        if (cont.isActive) cont.resume(result.responseCode == BillingResponseCode.OK)
                    }

                    override fun onBillingServiceDisconnected() {
                        if (cont.isActive) cont.resume(false)
                    }
                })
            }
        } ?: false
    }

    override suspend fun products(ids: Collection<String>): List<PlanProduct>? {
        if (!ready()) return null
        val params = QueryProductDetailsParams.newBuilder().setProductList(
            ids.map { QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(BillingClient.ProductType.SUBS).build() },
        ).build()
        val result = client.queryProductDetails(params)
        if (result.billingResult.responseCode != BillingResponseCode.OK) {
            log("billing: products ${result.billingResult.responseCode} ${result.billingResult.debugMessage}")
            return null
        }
        return result.productDetailsList.orEmpty().mapNotNull { product ->
            // The base plan (no offer id): the plain price, which the paywall shows.
            val offers = product.subscriptionOfferDetails.orEmpty()
            val offer = offers.firstOrNull { it.offerId == null } ?: offers.firstOrNull() ?: return@mapNotNull null
            val phase = offer.pricingPhases.pricingPhaseList.lastOrNull() ?: return@mapNotNull null
            details[product.productId] = product to offer.offerToken
            PlanProduct(product.productId, phase.formattedPrice, phase.priceAmountMicros, phase.priceCurrencyCode)
        }
    }

    override suspend fun purchases(): List<OwnedPurchase>? {
        if (!ready()) return null
        val result = client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build())
        if (result.billingResult.responseCode != BillingResponseCode.OK) return null
        return result.purchasesList.map(::owned)
    }

    override suspend fun buy(product: PlanProduct): BuyResult {
        if (!ready()) return BuyResult.Failed(null)
        val (productDetails, offerToken) = details[product.id] ?: return BuyResult.Failed(null)
        val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(
            listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(productDetails).setOfferToken(offerToken).build()),
        ).build()
        val waiting = CompletableDeferred<BuyResult>()
        pendingBuy = waiting
        val launched = withContext(Dispatchers.Main) {
            val front = activity() ?: return@withContext null
            client.launchBillingFlow(front, params)
        }
        if (launched == null || launched.responseCode != BillingResponseCode.OK) {
            pendingBuy = null
            return launched?.let(::failure) ?: BuyResult.Failed(null)
        }
        return waiting.await()
    }

    override suspend fun acknowledge(token: String): Boolean {
        if (!ready()) return false
        val result = client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build())
        return result.responseCode == BillingResponseCode.OK
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        val mapped = purchases.orEmpty().map(::owned)
        val waiting = pendingBuy
        pendingBuy = null
        if (waiting != null) {
            waiting.complete(
                if (result.responseCode == BillingResponseCode.OK) {
                    if (mapped.isNotEmpty() && mapped.none { it.purchased }) BuyResult.Pending else BuyResult.Purchased(mapped)
                } else failure(result),
            )
        } else if (result.responseCode == BillingResponseCode.OK && mapped.isNotEmpty()) {
            _updates.tryEmit(mapped)
        }
    }

    private fun failure(result: BillingResult): BuyResult = when (result.responseCode) {
        BillingResponseCode.USER_CANCELED -> BuyResult.Cancelled
        BillingResponseCode.ITEM_ALREADY_OWNED -> BuyResult.AlreadyOwned
        else -> {
            log("billing: buy ${result.responseCode} ${result.debugMessage}")
            BuyResult.Failed(null)
        }
    }

    private fun owned(p: Purchase) = OwnedPurchase(
        productIds = p.products,
        token = p.purchaseToken,
        purchased = p.purchaseState == Purchase.PurchaseState.PURCHASED,
        acknowledged = p.isAcknowledged,
        suspended = p.isSuspended,
    )
}

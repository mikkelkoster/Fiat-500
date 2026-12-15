package dk.koster.klar.model

import dk.koster.klar.core.RemoteCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Klar's paid part (Unlock.swift). Free to download and to try with the owner's own car:
 * everything to look at (battery, range, where the car is, alerts). A subscription (monthly or
 * yearly) unlocks everything that controls the car: climate, schedules, locking, lights, the boot
 * and charging. Everyone gets all of it free for the first 14 days, with no sign-up.
 *
 * iOS also keeps everything open for good for two older groups (the paid 1.0/1.1 app, and 1.2's
 * one-time unlock). Neither ever existed on Android, so only the subscriptions count here.
 */
object Unlock {
    /** Google Play subscription product ids: the one place they're written. */
    const val MONTHLY_ID = "klar_plus_monthly"
    const val YEARLY_ID = "klar_plus_yearly"
    val subscriptionIds: Set<String> = setOf(MONTHLY_ID, YEARLY_ID)

    /** Days with everything open, counted from the first launch. */
    const val TRIAL_DAYS = 14

    /** Commands anyone may send: stopping the climate, waking the car for fresh numbers, asking where it is. */
    val freeCommands: Set<RemoteCommand> = setOf(RemoteCommand.PRECONDITION_OFF, RemoteCommand.DEEP_REFRESH, RemoteCommand.LOCATE)

    fun isSubscription(productId: String): Boolean = productId in subscriptionIds

    /** Whole days of free use left, counting today; 0 once they are over. A clock set back gives no more than 14. */
    fun trialDaysLeft(start: Instant, now: Instant): Int {
        val left = Duration.between(now, start.plus(Duration.ofDays(TRIAL_DAYS.toLong()))).toMillis() / 1000.0
        return if (left > 0) min(TRIAL_DAYS, ceil(left / 86_400).toInt()) else 0
    }

    /** 18:00 on the day two days before the free days end. */
    fun trialReminderDate(start: Instant, zone: ZoneId = ZoneId.systemDefault()): Instant =
        start.atZone(zone).toLocalDate().plusDays((TRIAL_DAYS - 2).toLong()).atTime(LocalTime.of(18, 0)).atZone(zone).toInstant()

    /** How much cheaper a year is than twelve months, in whole percent; null when it is not cheaper. */
    fun yearlySavingPercent(monthly: Double, yearly: Double): Int? {
        val full = monthly * 12
        if (monthly <= 0 || yearly <= 0 || yearly >= full) return null
        return ((full - yearly) / full * 100).roundToInt()
    }
}

// MARK: - The store, as an interface

/** A subscription as the store offers it to this account, with its price in the store's own format. */
data class PlanProduct(val id: String, val formattedPrice: String, val priceMicros: Long, val currency: String)

/** A purchase the store reports for this account. */
data class OwnedPurchase(
    val productIds: List<String>,
    val token: String,
    /** Paid for; false while it waits (a pending payment, a parent's approval). */
    val purchased: Boolean = true,
    val acknowledged: Boolean = true,
    /** Google Play holds a subscription whose payment failed: owned but not to be used. */
    val suspended: Boolean = false,
)

sealed interface BuyResult {
    data class Purchased(val purchases: List<OwnedPurchase>) : BuyResult
    data object Pending : BuyResult
    data object Cancelled : BuyResult
    data object AlreadyOwned : BuyResult
    /** The store is missing on this phone, or answered with an error. */
    data class Failed(val message: String?) : BuyResult
}

/**
 * Google Play Billing, or a stand-in. Null from [products] and [purchases] means the store didn't
 * answer (offline, no Play Store); an empty list means it answered and there's nothing.
 */
interface Billing {
    /** Purchases that arrive outside [buy]: a pending one approved, a renewal, one made on another phone. */
    val updates: Flow<List<OwnedPurchase>>
    suspend fun products(ids: Collection<String>): List<PlanProduct>?
    suspend fun purchases(): List<OwnedPurchase>?
    suspend fun buy(product: PlanProduct): BuyResult
    /** Google Play refunds a purchase that isn't acknowledged within three days. */
    suspend fun acknowledge(token: String): Boolean
}

/** Where the trial-ending notice goes (the app books a notification; tests record it). */
interface TrialReminder {
    /** Notifications are allowed: Klar doesn't ask for them just for this notice. */
    val allowed: Boolean
    fun schedule(at: Instant)
    fun cancel()
}

/**
 * A pretend store, for tests and debug builds: subscriptions that cost nothing and are kept only
 * while the app runs. Set [available] false to see the paywall with no products, as a release
 * build shows until the products exist in the Play Console.
 */
class FakeBilling(
    var available: Boolean = true,
    var products: List<PlanProduct> = listOf(
        PlanProduct(Unlock.MONTHLY_ID, "19,00 kr.", 19_000_000, "DKK"),
        PlanProduct(Unlock.YEARLY_ID, "149,00 kr.", 149_000_000, "DKK"),
    ),
) : Billing {
    val owned = mutableListOf<OwnedPurchase>()
    /** What the next [buy] does; null buys it. */
    var nextBuy: BuyResult? = null
    /** False: the store doesn't answer at all. */
    var online = true
    val acknowledged = mutableListOf<String>()
    private val _updates = kotlinx.coroutines.flow.MutableSharedFlow<List<OwnedPurchase>>(extraBufferCapacity = 8)
    override val updates: Flow<List<OwnedPurchase>> = _updates

    override suspend fun products(ids: Collection<String>): List<PlanProduct>? =
        if (!online) null else if (!available) emptyList() else products.filter { it.id in ids }

    override suspend fun purchases(): List<OwnedPurchase>? = if (online) owned.toList() else null

    override suspend fun buy(product: PlanProduct): BuyResult {
        nextBuy?.let { nextBuy = null; return it }
        val purchase = OwnedPurchase(listOf(product.id), "fake-${product.id}-${owned.size}", acknowledged = false)
        owned += purchase
        return BuyResult.Purchased(listOf(purchase))
    }

    override suspend fun acknowledge(token: String): Boolean {
        acknowledged += token
        val i = owned.indexOfFirst { it.token == token }
        if (i >= 0) owned[i] = owned[i].copy(acknowledged = true)
        return true
    }

    /** A purchase arriving from outside, as Play's listener delivers it. */
    suspend fun deliver(purchases: List<OwnedPurchase>) {
        for (p in purchases) { owned.removeAll { it.token == p.token }; owned += p }
        _updates.emit(purchases)
    }
}

// MARK: - The state machine

data class UnlockState(
    val subscribed: Boolean = false,
    val trialStart: Instant,
    val monthly: PlanProduct? = null,
    val yearly: PlanProduct? = null,
    /** The store answered the product question (whether or not it found them). */
    val productsChecked: Boolean = false,
    /** Klar has asked the store for the products at least once. */
    val productsTried: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
) {
    fun trialDaysLeft(now: Instant): Int = Unlock.trialDaysLeft(trialStart, now)
    fun inTrial(now: Instant): Boolean = trialDaysLeft(now) > 0
    /** Paid for, as opposed to open for another reason (the trial, the sample car). */
    val owned: Boolean get() = subscribed
    /** Products were asked for and the store has none: the paywall says "not available yet". */
    val notAvailable: Boolean get() = productsChecked && monthly == null && yearly == null

    /**
     * Everything is open: subscribed, in the trial, or the sample car (which is for trying it all).
     * [demoLocked] (a screenshot run) shows the sample car as someone who hasn't paid.
     */
    fun isUnlocked(now: Instant, isDemo: Boolean, demoLocked: Boolean = false): Boolean {
        if (demoLocked) return subscribed
        return subscribed || inTrial(now) || isDemo
    }

    val savingPercent: Int?
        get() {
            val m = monthly ?: return null
            val y = yearly ?: return null
            return Unlock.yearlySavingPercent(m.priceMicros / 1e6, y.priceMicros / 1e6)
        }
}

/**
 * Unlock.swift's state and flows on top of [Billing]: what this account owns, the products, buying,
 * restoring, and the trial reminder. The subscribed flag is cached, so a launch without network
 * keeps what the last answer said.
 */
class UnlockController(
    private val billing: Billing,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val reminder: TrialReminder? = null,
    private val texts: Texts = Texts(),
    private val now: () -> Instant = Instant::now,
    private val log: (String) -> Unit = {},
) {
    data class Texts(
        val storeDidntAnswer: String = "Google Play didn't answer. Check the connection and try again.",
        val notAvailable: String = "Subscriptions aren't available yet. Try again later.",
        val pending: String = "Waiting for approval. Klar unlocks as soon as it's approved.",
        val nothingFound: String = "No subscription found for this Google account.",
        val lockedMessage: String = "Climate, locking and lights are part of Klar's subscription. Open Klar to subscribe.",
    )

    private object Keys {
        const val SUBSCRIBED = "unlock.subscribed"
        const val TRIAL_START = "unlock.trialStart"
    }

    private val _state: MutableStateFlow<UnlockState>
    val state: StateFlow<UnlockState>

    init {
        val saved = settings.getString(Keys.TRIAL_START)?.toLongOrNull()?.let(Instant::ofEpochMilli)
        val start = saved ?: now().also { settings.putString(Keys.TRIAL_START, it.toEpochMilli().toString()) }
        _state = MutableStateFlow(UnlockState(subscribed = settings.getBoolean(Keys.SUBSCRIBED) == true, trialStart = start))
        state = _state.asStateFlow()
    }

    private val current get() = _state.value
    private fun update(block: (UnlockState) -> UnlockState) = _state.update(block)

    /** A screenshot run of the sample car as someone who hasn't paid (launch extras; not kept). */
    var demoLocked: Boolean = false

    fun isUnlocked(isDemo: Boolean): Boolean = current.isUnlocked(now(), isDemo, demoLocked)

    fun allows(command: RemoteCommand, isDemo: Boolean): Boolean = isUnlocked(isDemo) || command in Unlock.freeCommands

    val lockedMessage: String get() = texts.lockedMessage

    private var started = false

    /** Once at launch: listens for purchases made elsewhere and checks what this account owns. */
    fun start() {
        if (started) return
        started = true
        scope.launch { billing.updates.collect { handle(it) } }
        scope.launch {
            refresh()
            loadProducts()
        }
    }

    suspend fun loadProducts() {
        if (current.monthly != null && current.yearly != null) return
        val found = billing.products(Unlock.subscriptionIds)
        update { it.copy(productsTried = true) }
        if (found == null) return
        update { s ->
            s.copy(
                monthly = found.firstOrNull { it.id == Unlock.MONTHLY_ID },
                yearly = found.firstOrNull { it.id == Unlock.YEARLY_ID },
                productsChecked = true,
            )
        }
        if (found.isEmpty()) log("unlock: the store has no subscriptions yet")
    }

    /** Reads what this account owns; with no answer the cached state stays. */
    suspend fun refresh() {
        val owned = billing.purchases()
        if (owned != null) {
            acknowledgeNew(owned)
            setSubscribed(owned.any(::unlocks))
        }
        updateTrialReminder()
    }

    private fun unlocks(p: OwnedPurchase) = p.purchased && !p.suspended && p.productIds.any(Unlock::isSubscription)

    private suspend fun acknowledgeNew(purchases: List<OwnedPurchase>) {
        for (p in purchases) if (p.purchased && !p.acknowledged) {
            if (!billing.acknowledge(p.token)) log("unlock: acknowledge failed")
        }
    }

    private fun setSubscribed(on: Boolean) {
        if (on != current.subscribed) log("unlock: subscribed $on")
        settings.putBoolean(Keys.SUBSCRIBED, on)
        update { it.copy(subscribed = on) }
    }

    /** Purchases arriving from the store's listener: a pending one approved, or one from elsewhere. */
    private suspend fun handle(purchases: List<OwnedPurchase>) {
        acknowledgeNew(purchases)
        if (purchases.any(::unlocks)) {
            setSubscribed(true)
            update { it.copy(message = null) }
            updateTrialReminder()
        }
    }

    /** Buys the subscription the owner picked. */
    suspend fun buy(product: PlanProduct?) {
        update { it.copy(message = null) }
        var chosen = product
        if (chosen == null) {
            loadProducts()
            chosen = current.yearly ?: current.monthly
        }
        if (chosen == null) {
            update { it.copy(message = if (it.productsChecked) texts.notAvailable else texts.storeDidntAnswer) }
            return
        }
        update { it.copy(busy = true) }
        try {
            when (val result = billing.buy(chosen)) {
                is BuyResult.Purchased -> {
                    acknowledgeNew(result.purchases)
                    when {
                        result.purchases.any(::unlocks) -> setSubscribed(true)
                        result.purchases.any { !it.purchased } -> update { it.copy(message = texts.pending) }
                    }
                    updateTrialReminder()
                }
                BuyResult.Pending -> update { it.copy(message = texts.pending) }
                BuyResult.Cancelled -> Unit
                BuyResult.AlreadyOwned -> refresh()
                is BuyResult.Failed -> update { it.copy(message = result.message ?: texts.storeDidntAnswer) }
            }
        } finally {
            update { it.copy(busy = false) }
        }
    }

    /** For the screens: the purchase runs on to the end even if the paywall closes meanwhile. */
    fun launchBuy(product: PlanProduct?) = scope.launch { buy(product) }

    fun launchRestore() = scope.launch { restore() }

    fun launchLoadProducts() = scope.launch { loadProducts() }

    /** Asks the store again for what this account owns. */
    suspend fun restore() {
        update { it.copy(message = null, busy = true) }
        try {
            val owned = billing.purchases()
            if (owned == null) {
                update { it.copy(message = texts.storeDidntAnswer) }
                return
            }
            acknowledgeNew(owned)
            setSubscribed(owned.any(::unlocks))
            updateTrialReminder()
            if (!current.subscribed) update { it.copy(message = texts.nothingFound) }
        } finally {
            update { it.copy(busy = false) }
        }
    }

    /**
     * One notice two days before the free days end, at 18:00, so the end is no surprise. Only if
     * notifications are already allowed, and never for someone who has paid.
     */
    fun updateTrialReminder() {
        val r = reminder ?: return
        r.cancel()
        val at = Unlock.trialReminderDate(current.trialStart)
        if (current.owned || at <= now() || !r.allowed) return
        r.schedule(at)
    }
}

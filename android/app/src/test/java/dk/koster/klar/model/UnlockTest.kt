package dk.koster.klar.model

import dk.koster.klar.core.RemoteCommand
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** UnlockTests in FiatPreheatTests: the rules, independent of any store. */
class UnlockTest {
    private val start = Instant.parse("2026-12-01T09:00:00Z")

    @Test
    fun freeDaysCountDownAndStop() {
        assertEquals(14, Unlock.trialDaysLeft(start, start))
        assertEquals(14, Unlock.trialDaysLeft(start, start.plus(Duration.ofHours(1))))
        assertEquals(13, Unlock.trialDaysLeft(start, start.plus(Duration.ofDays(1)).plusSeconds(1)))
        assertEquals(1, Unlock.trialDaysLeft(start, start.plus(Duration.ofDays(13)).plusSeconds(1)))
        assertEquals(0, Unlock.trialDaysLeft(start, start.plus(Duration.ofDays(14))))
        assertEquals(0, Unlock.trialDaysLeft(start, start.plus(Duration.ofDays(400))))
        // A clock set back doesn't give more than the 14.
        assertEquals(14, Unlock.trialDaysLeft(start, start.minus(Duration.ofDays(30))))
    }

    @Test
    fun theReminderIsAtSixTwoDaysBeforeTheEnd() {
        val zone = ZoneId.of("Europe/Copenhagen")
        val at = Unlock.trialReminderDate(start, zone)
        assertEquals(LocalDateTime.of(2026, 12, 13, 18, 0), at.atZone(zone).toLocalDateTime())
    }

    @Test
    fun yearlySaving() {
        assertEquals(35, Unlock.yearlySavingPercent(19.0, 149.0))
        assertNull(Unlock.yearlySavingPercent(10.0, 120.0))
        assertNull(Unlock.yearlySavingPercent(0.0, 100.0))
    }

    @Test
    fun onlyStoppingRefreshingAndFindingAreFree() {
        assertEquals(setOf(RemoteCommand.PRECONDITION_OFF, RemoteCommand.DEEP_REFRESH, RemoteCommand.LOCATE), Unlock.freeCommands)
        assertFalse(RemoteCommand.PRECONDITION_ON in Unlock.freeCommands)
        assertFalse(RemoteCommand.LOCK in Unlock.freeCommands)
    }

    @Test
    fun onlyTheTwoSubscriptionsUnlock() {
        assertEquals(setOf("klar_plus_monthly", "klar_plus_yearly"), Unlock.subscriptionIds)
        assertTrue(Unlock.isSubscription("klar_plus_yearly"))
        assertFalse(Unlock.isSubscription("klar_unlock"))
    }

    @Test
    fun whoIsUnlocked() {
        val s = UnlockState(trialStart = start)
        assertTrue(s.isUnlocked(start, isDemo = false))
        val later = start.plus(Duration.ofDays(20))
        assertFalse(s.isUnlocked(later, isDemo = false))
        assertTrue("the sample car is for trying everything", s.isUnlocked(later, isDemo = true))
        assertFalse("a locked screenshot run", s.isUnlocked(start, isDemo = true, demoLocked = true))
        assertTrue(s.copy(subscribed = true).isUnlocked(later, isDemo = false))
        assertTrue(s.copy(subscribed = true).isUnlocked(later, isDemo = true, demoLocked = true))
    }
}

private class FakeReminder(override var allowed: Boolean = true) : TrialReminder {
    var at: Instant? = null
    var cancels = 0
    override fun schedule(at: Instant) { this.at = at }
    override fun cancel() { cancels++; at = null }
}

/** The purchase flow on top of [FakeBilling]: the state machine the paywall shows. */
@OptIn(ExperimentalCoroutinesApi::class)
class UnlockControllerTest {
    private val billing = FakeBilling()
    private val settings = MemorySettings()
    private val reminder = FakeReminder()
    private val t0 = Instant.parse("2026-12-15T10:00:00Z")
    private var clock = t0

    private fun TestScope.controller() = UnlockController(billing, settings, backgroundScope, reminder, now = { clock })

    @Test
    fun theTrialStartsOnceAndIsKept() = runTest {
        controller()
        clock = t0.plus(Duration.ofDays(3))
        val again = controller()
        assertEquals(t0, again.state.value.trialStart)
        assertEquals(11, again.state.value.trialDaysLeft(clock))
    }

    @Test
    fun productsLoad() = runTest {
        val c = controller()
        c.loadProducts()
        val s = c.state.value
        assertEquals("klar_plus_monthly", s.monthly?.id)
        assertEquals("klar_plus_yearly", s.yearly?.id)
        assertFalse(s.notAvailable)
        assertEquals(35, s.savingPercent)
    }

    @Test
    fun noProductsInTheStoreIsNotAvailableAndBuyingSaysSo() = runTest {
        billing.products = emptyList()
        val c = controller()
        c.loadProducts()
        assertTrue(c.state.value.notAvailable)
        c.buy(null)
        assertEquals(UnlockController.Texts().notAvailable, c.state.value.message)
        assertFalse(c.state.value.subscribed)
    }

    @Test
    fun noStoreAtAllIsTriedButNotChecked() = runTest {
        billing.online = false
        val c = controller()
        c.loadProducts()
        val s = c.state.value
        assertTrue(s.productsTried)
        assertFalse(s.productsChecked)
        assertFalse(s.notAvailable)
        c.buy(null)
        assertEquals(UnlockController.Texts().storeDidntAnswer, c.state.value.message)
    }

    @Test
    fun aPurchaseUnlocksAndIsAcknowledged() = runTest {
        val c = controller()
        c.loadProducts()
        c.buy(c.state.value.yearly)
        assertTrue(c.state.value.subscribed)
        assertFalse(c.state.value.busy)
        assertEquals(1, billing.acknowledged.size)
        assertEquals("true", settings.getString("unlock.subscribed"))
        // Paid: no trial reminder.
        assertNull(reminder.at)
    }

    @Test
    fun cancelledChangesNothing() = runTest {
        billing.nextBuy = BuyResult.Cancelled
        val c = controller()
        c.loadProducts()
        c.buy(c.state.value.monthly)
        assertFalse(c.state.value.subscribed)
        assertNull(c.state.value.message)
    }

    @Test
    fun aFailureShowsTheStoresMessage() = runTest {
        billing.nextBuy = BuyResult.Failed("Error 5")
        val c = controller()
        c.loadProducts()
        c.buy(c.state.value.monthly)
        assertEquals("Error 5", c.state.value.message)
        billing.nextBuy = BuyResult.Failed(null)
        c.buy(c.state.value.monthly)
        assertEquals(UnlockController.Texts().storeDidntAnswer, c.state.value.message)
    }

    @Test
    fun pendingWaitsThenUnlocksWhenApproved() = runTest {
        billing.nextBuy = BuyResult.Pending
        val c = controller()
        c.start()
        runCurrent()
        c.buy(c.state.value.yearly)
        assertEquals(UnlockController.Texts().pending, c.state.value.message)
        assertFalse(c.state.value.subscribed)
        // Approved later: the store's listener delivers it.
        billing.deliver(listOf(OwnedPurchase(listOf(Unlock.YEARLY_ID), "approved", acknowledged = false)))
        runCurrent()
        assertTrue(c.state.value.subscribed)
        assertNull(c.state.value.message)
        assertEquals(listOf("approved"), billing.acknowledged)
    }

    @Test
    fun alreadyOwnedRefreshes() = runTest {
        billing.owned += OwnedPurchase(listOf(Unlock.MONTHLY_ID), "old")
        billing.nextBuy = BuyResult.AlreadyOwned
        val c = controller()
        c.loadProducts()
        c.buy(c.state.value.yearly)
        assertTrue(c.state.value.subscribed)
    }

    @Test
    fun restoreFindsOrSaysNothingFound() = runTest {
        val c = controller()
        c.restore()
        assertEquals(UnlockController.Texts().nothingFound, c.state.value.message)
        billing.owned += OwnedPurchase(listOf(Unlock.YEARLY_ID), "y")
        c.restore()
        assertTrue(c.state.value.subscribed)
        assertNull(c.state.value.message)
    }

    @Test
    fun offlineKeepsTheCachedAnswer() = runTest {
        settings.putBoolean("unlock.subscribed", true)
        billing.online = false
        val c = controller()
        c.refresh()
        assertTrue(c.state.value.subscribed)
        c.restore()
        assertEquals(UnlockController.Texts().storeDidntAnswer, c.state.value.message)
        // Back online with nothing owned (cancelled and expired): locked again.
        billing.online = true
        c.refresh()
        assertFalse(c.state.value.subscribed)
    }

    @Test
    fun aSuspendedOrUnknownProductDoesNotUnlock() = runTest {
        billing.owned += OwnedPurchase(listOf(Unlock.MONTHLY_ID), "s", suspended = true)
        billing.owned += OwnedPurchase(listOf("something_else"), "x")
        val c = controller()
        c.refresh()
        assertFalse(c.state.value.subscribed)
    }

    @Test
    fun theTrialReminderIsBookedOnlyWhenItMakesSense() = runTest {
        val c = controller()
        c.refresh()
        assertEquals(Unlock.trialReminderDate(t0), reminder.at)
        reminder.allowed = false
        c.updateTrialReminder()
        assertNull(reminder.at)
        reminder.allowed = true
        clock = t0.plus(Duration.ofDays(13))
        c.updateTrialReminder()
        assertNull("already past", reminder.at)
    }

    @Test
    fun theGateLetsTheFreeCommandsThrough() = runTest {
        val c = controller()
        clock = t0.plus(Duration.ofDays(15))
        assertFalse(c.allows(RemoteCommand.PRECONDITION_ON, isDemo = false))
        assertTrue(c.allows(RemoteCommand.PRECONDITION_OFF, isDemo = false))
        assertTrue(c.allows(RemoteCommand.LOCATE, isDemo = false))
        assertTrue(c.allows(RemoteCommand.LOCK, isDemo = true))
        c.demoLocked = true
        assertFalse(c.allows(RemoteCommand.LOCK, isDemo = true))
    }
}

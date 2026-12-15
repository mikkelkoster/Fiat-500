package dk.koster.klar.model

import dk.koster.klar.core.VehicleStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** What the alerts posted and booked, in order. */
private class RecordingPoster(override var canPost: Boolean = true) : AlertPoster {
    data class Posted(val id: String, val title: String, val body: String, val lockAction: Boolean)
    val posted = mutableListOf<Posted>()
    val planned = mutableMapOf<String, Pair<Instant, String>>()
    val cancelled = mutableListOf<String>()
    override fun post(id: String, title: String, body: String, lockAction: Boolean) { posted += Posted(id, title, body, lockAction) }
    override fun plan(id: String, at: Instant, title: String, body: String) { planned[id] = at to title }
    override fun cancel(id: String) { cancelled += id; planned.remove(id) }
}

/** CarAlertsTests in FiatPreheatTests/CarDataTests.swift, and what each alert says. */
class CarAlertsTest {
    private val settings = MemorySettings()
    private val poster = RecordingPoster()
    private val alerts = CarAlerts(settings, poster)
    private val start = Instant.parse("2026-12-15T08:00:00Z")

    private fun status(soc: Double, charging: Boolean, locked: Boolean?, plugged: Boolean = true) =
        VehicleStatus(stateOfCharge = soc, range = soc * 2.6, rangeUnit = "km", isCharging = charging, isPluggedIn = plugged, updatedAt = start, isLocked = locked)

    private fun flag(key: String) = settings.getBoolean(key) == true

    private fun allOn() = CarAlerts.Kind.entries.forEach { alerts.set(it, true) }

    @Test
    fun unlockedWarnsOnlyAfterTheGraceTime() {
        alerts.evaluate(status(80.0, false, false), "500e", "208 km", start)
        assertFalse(flag("alertState.unlockedSent"))
        alerts.evaluate(status(80.0, false, false), "500e", "208 km", start.plusSeconds(11 * 60))
        assertTrue(flag("alertState.unlockedSent"))
        alerts.evaluate(status(80.0, false, true), "500e", "208 km", start.plusSeconds(12 * 60))
        assertFalse("locking resets it", flag("alertState.unlockedSent"))
    }

    @Test
    fun chargedEvenWhenTheWholeChargeHappenedBetweenTwoLooks() {
        fun s(soc: Double, charging: Boolean, plugged: Boolean = true) = status(soc, charging, null, plugged)
        assertTrue(CarAlerts.chargeFinished(true, 70.0, s(100.0, false)))
        assertTrue("missed the whole charge", CarAlerts.chargeFinished(false, 40.0, s(100.0, false)))
        assertFalse("a point or two is noise", CarAlerts.chargeFinished(false, 98.0, s(100.0, false)))
        assertFalse("already unplugged", CarAlerts.chargeFinished(false, 40.0, s(100.0, false, plugged = false)))
        assertFalse("still charging", CarAlerts.chargeFinished(false, 40.0, s(80.0, true)))
        assertFalse("first look", CarAlerts.chargeFinished(false, null, s(100.0, false)))
    }

    @Test
    fun lowWarnsOncePerDip() {
        alerts.evaluate(status(30.0, false, true), "500e", "", start)
        alerts.evaluate(status(18.0, false, true), "500e", "", start)
        assertTrue(flag("alertState.lowSent"))
        alerts.evaluate(status(22.0, false, true), "500e", "", start)
        assertTrue("22 % isn't back over the reset line", flag("alertState.lowSent"))
        alerts.evaluate(status(40.0, false, true), "500e", "", start)
        assertFalse(flag("alertState.lowSent"))
    }

    @Test
    fun serviceWarnsOnceAsItComesDue() {
        var s = status(80.0, false, true).copy(serviceDays = 120.0, serviceKm = 5000.0)
        alerts.evaluate(s, "500e", "", start)
        assertFalse(flag("alertState.serviceSent"))
        s = s.copy(serviceDays = 25.0)
        alerts.evaluate(s, "500e", "", start)
        assertTrue(flag("alertState.serviceSent"))
        s = s.copy(serviceDays = 365.0, serviceKm = 15000.0)
        alerts.evaluate(s, "500e", "", start)
        assertFalse("a service resets it", flag("alertState.serviceSent"))
    }

    @Test
    fun lowTwelveVolt() {
        var s = status(80.0, false, true).copy(auxBatteryVolts = 11.7)
        alerts.evaluate(s, "500e", "", start)
        assertTrue(flag("alertState.lowVoltageSent"))
        s = s.copy(auxBatteryVolts = 14.7)
        alerts.evaluate(s, "500e", "", start)
        assertFalse(flag("alertState.lowVoltageSent"))
    }

    @Test
    fun aGlitchDoesNotSetOffTheLowAlert() {
        val fixed = status(0.0, false, null).copy(range = 165.0).withoutGlitchedCharge(status(72.0, false, null).copy(range = 170.0))
        alerts.evaluate(fixed, "500e", "165 km", start)
        assertFalse(flag("alertState.lowSent"))
    }

    // What gets posted

    @Test
    fun nothingIsPostedForAnAlertThatIsOff() {
        alerts.evaluate(status(80.0, true, true), "500e", "", start)
        alerts.evaluate(status(18.0, false, false), "500e", "", start.plusSeconds(3600))
        assertTrue(poster.posted.isEmpty())
        // ...but the state still moves, so switching on later doesn't fire for an old dip.
        assertTrue(flag("alertState.lowSent"))
    }

    @Test
    fun aFinishedChargeSaysChargedWithTheRange() {
        allOn()
        alerts.evaluate(status(80.0, true, true), "500e", "208 km", start)
        alerts.evaluate(status(100.0, false, true), "500e", "260 km", start.plusSeconds(3600))
        assertEquals(RecordingPoster.Posted("charged", "500e is charged", "100 % · 260 km", false), poster.posted.single())
    }

    @Test
    fun aChargeStoppedShortWhilePluggedInIsAPause() {
        allOn()
        alerts.evaluate(status(60.0, true, true), "500e", "", start)
        alerts.evaluate(status(70.0, false, true), "500e", "182 km", start.plusSeconds(3600))
        val p = poster.posted.single()
        assertEquals("500e stopped charging at 70 %", p.title)
        assertTrue(p.body.startsWith("Still plugged in"))
    }

    @Test
    fun whileChargingTheFinishIsBookedAndWithdrawnWhenItStops() {
        allOn()
        val charging = status(60.0, true, true).copy(minutesToFull = 90.0, reportedAt = start)
        alerts.evaluate(charging, "500e", "", start)
        assertEquals(start.plusSeconds(90 * 60), poster.planned[CarAlerts.PLANNED_CHARGED_ID]?.first)
        assertEquals("500e should be charged by now", poster.planned[CarAlerts.PLANNED_CHARGED_ID]?.second)
        // A read a minute later that says the same doesn't book it again.
        poster.planned.clear()
        alerts.evaluate(charging.copy(minutesToFull = 89.0, reportedAt = start.plusSeconds(60)), "500e", "", start.plusSeconds(60))
        assertTrue(poster.planned.isEmpty())
        // Unplugged before it finished: the booked one is taken back.
        alerts.evaluate(status(70.0, false, true, plugged = false), "500e", "", start.plusSeconds(600))
        assertEquals(listOf(CarAlerts.PLANNED_CHARGED_ID), poster.cancelled)
    }

    @Test
    fun aDeliveredPlannedAlertCoversTheFinish() {
        allOn()
        alerts.evaluate(status(60.0, true, true).copy(minutesToFull = 60.0, reportedAt = start), "500e", "", start)
        // Read again after the booked time: full and done; the booked one already said so.
        alerts.evaluate(status(100.0, false, true), "500e", "", start.plusSeconds(2 * 3600))
        assertTrue(poster.posted.isEmpty())
    }

    @Test
    fun leftUnlockedOffersLock() {
        allOn()
        alerts.evaluate(status(80.0, false, false), "500e", "", start)
        alerts.evaluate(status(80.0, false, false), "500e", "", start.plusSeconds(11 * 60))
        val p = poster.posted.single()
        assertEquals("unlocked", p.id)
        assertEquals("500e is unlocked", p.title)
        assertTrue(p.lockAction)
    }

    @Test
    fun lowSaysTheLevelButNotWhileCharging() {
        allOn()
        alerts.evaluate(status(18.0, true, true), "500e", "47 km", start)
        assertTrue(poster.posted.none { it.id == "low" })
        settings.remove("alertState.lowSent")
        alerts.evaluate(status(18.0, false, true), "500e", "47 km", start)
        assertEquals("500e is at 18 % · 47 km.", poster.posted.single { it.id == "low" }.body)
    }

    @Test
    fun serviceSaysDaysAndDistance() {
        allOn()
        alerts.evaluate(status(80.0, false, true).copy(serviceDays = 20.0, serviceKm = 800.0), "500e", "", start)
        val p = poster.posted.single()
        assertEquals("500e is due a service", p.title)
        assertEquals("In 20 days or 800 km.", p.body)
    }

    @Test
    fun theConfirmationNeedsNotificationsAllowed() {
        poster.canPost = false
        alerts.confirm(CarAlerts.Kind.LOW)
        assertTrue(poster.posted.isEmpty())
        poster.canPost = true
        alerts.confirm(CarAlerts.Kind.LOW)
        assertEquals("Battery low alerts are on", poster.posted.single().title)
    }

    @Test
    fun switchesUseTheIosKeys() {
        alerts.set(CarAlerts.Kind.LOW_VOLTAGE, true)
        assertEquals("true", settings.getString("alert.lowVoltage"))
        assertTrue(alerts.anyOn)
    }
}

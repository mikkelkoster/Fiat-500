package dk.koster.klar.model

import dk.koster.klar.core.VehicleStatus
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Notifications about the car, worked out by comparing each status read with the last one
 * (CarAlerts.swift). There is no server, so they arrive when the app reads the car: while it's
 * open, and on the periodic background read (WorkManager, every half hour; a quarter of an hour
 * while charging). Those reads only ask Fiat what the car last reported; they never wake the car.
 *
 * Platform-free: the notifications go through [AlertPoster], the words come from [AlertTexts],
 * and what was already said is kept in [Settings] under the same keys as the iOS UserDefaults.
 */
class CarAlerts(
    private val settings: Settings,
    private val poster: AlertPoster,
    private val texts: AlertTexts = AlertTexts(),
    private val log: (String) -> Unit = {},
) {
    enum class Kind(val rawValue: String) {
        CHARGED("charged"), LOW("low"), UNLOCKED("unlocked"), SERVICE("service"), LOW_VOLTAGE("lowVoltage"),
    }

    fun isOn(kind: Kind): Boolean = settings.getBoolean("alert.${kind.rawValue}") == true
    fun set(kind: Kind, on: Boolean) = settings.putBoolean("alert.${kind.rawValue}", on)
    val anyOn: Boolean get() = Kind.entries.any(::isOn)

    /** Posted when an alert is switched on, once notifications are allowed: proof they get through. */
    fun confirm(kind: Kind) {
        if (!poster.canPost) return
        poster.post("confirm-${kind.rawValue}", texts.confirmTitle(kind), texts.thisIsHow)
    }

    private object State {
        const val WAS_CHARGING = "alertState.wasCharging"
        const val LOW_SENT = "alertState.lowSent"
        const val UNLOCKED_SINCE = "alertState.unlockedSince"
        const val UNLOCKED_SENT = "alertState.unlockedSent"
        const val SERVICE_SENT = "alertState.serviceSent"
        const val LOW_VOLTAGE_SENT = "alertState.lowVoltageSent"
        const val LAST_SOC = "alertState.lastSoc"
        const val PLANNED_CHARGED = "alertState.plannedCharged"
    }

    private fun flag(key: String) = settings.getBoolean(key) == true
    private fun instant(key: String) = settings.getString(key)?.toLongOrNull()?.let(Instant::ofEpochMilli)
    private fun putInstant(key: String, at: Instant?) = settings.putString(key, at?.toEpochMilli()?.toString())

    /** Call with every fresh status; posts whatever changed into an alert. */
    fun evaluate(status: VehicleStatus, carName: String, rangeText: String, now: Instant = Instant.now()) {
        // Charging finished.
        status.isCharging?.let { charging ->
            val lastSoc = settings.getDouble(State.LAST_SOC)
            val wasCharging = flag(State.WAS_CHARGING)
            val finished = chargeFinished(wasCharging, lastSoc, status)
            if (wasCharging != charging || finished) {
                log("charge: was $wasCharging now $charging plugged ${status.isPluggedIn ?: "?"} soc ${status.stateOfCharge?.toInt() ?: "?"} last ${lastSoc?.toInt() ?: "?"} finished $finished alertOn ${isOn(Kind.CHARGED)}")
            }
            // A planned "should be charged" that has already gone off covers a plain finish.
            val plannedDelivered = instant(State.PLANNED_CHARGED)?.let { it <= now } ?: false
            if (charging && isOn(Kind.CHARGED)) planChargedAlert(status, carName, now) else cancelPlannedCharged(now)
            if (finished && isOn(Kind.CHARGED)) {
                val level = status.stateOfCharge?.let { "${it.toInt()} %" } ?: texts.charged
                val soc = status.stateOfCharge
                if (plannedDelivered && ((soc ?: 100.0) >= 95 || status.isPluggedIn != true)) {
                    log("charged: covered by the planned alert")
                } else if (soc != null && soc < 95 && status.isPluggedIn == true) {
                    // Stopped well short of full and still plugged in: a pause, not a finish. The
                    // charger, a timer or the power company can do that, and neither the car nor
                    // Klar can tell which.
                    poster.post("charged", texts.stoppedChargingAt(carName, level), texts.stillPluggedIn)
                } else {
                    poster.post("charged", texts.isCharged(carName), "$level · $rangeText")
                }
            }
            settings.putBoolean(State.WAS_CHARGING, charging)
        }
        status.stateOfCharge?.let { settings.putDouble(State.LAST_SOC, it) }

        // Low: once per dip under the line.
        status.stateOfCharge?.let { soc ->
            if (soc < LOW_LEVEL && !flag(State.LOW_SENT)) {
                if (isOn(Kind.LOW) && status.isCharging != true) {
                    poster.post("low", texts.batteryLow, texts.isAt(carName, soc.toInt(), rangeText))
                }
                settings.putBoolean(State.LOW_SENT, true)
            } else if (soc >= LOW_RESET) {
                settings.putBoolean(State.LOW_SENT, false)
            }
        }

        // Service: once as it comes due, again after the next service resets the counters.
        if (serviceSoon(status)) {
            if (!flag(State.SERVICE_SENT)) {
                if (isOn(Kind.SERVICE)) {
                    val days = status.serviceDays?.let { texts.days(it.toInt()) }
                    val km = status.serviceKm?.let { "${it.toInt()} km" }
                    val whenText = if (days != null && km != null) texts.or(days, km) else days ?: km ?: ""
                    poster.post("service", texts.dueService(carName), texts.inTime(whenText))
                }
                settings.putBoolean(State.SERVICE_SENT, true)
            }
        } else if ((status.serviceDays ?: 0.0) > SERVICE_SOON_DAYS * 2) {
            settings.putBoolean(State.SERVICE_SENT, false)
        }

        // 12 V battery: once per dip.
        status.auxBatteryVolts?.let { volts ->
            if (volts < LOW_VOLTS && !flag(State.LOW_VOLTAGE_SENT)) {
                if (isOn(Kind.LOW_VOLTAGE)) {
                    poster.post("lowVoltage", texts.lowVoltageTitle(carName), texts.lowVoltageBody("%.1f".format(Locale.getDefault(), volts)))
                }
                settings.putBoolean(State.LOW_VOLTAGE_SENT, true)
            } else if (volts >= VOLTS_RESET) {
                settings.putBoolean(State.LOW_VOLTAGE_SENT, false)
            }
        }

        // Unlocked: only after it has stayed that way a while, so unlocking to get in doesn't warn.
        when (status.isLocked) {
            false -> {
                val since = instant(State.UNLOCKED_SINCE) ?: status.reportedAt ?: now
                putInstant(State.UNLOCKED_SINCE, since)
                if (Duration.between(since, now).seconds >= UNLOCKED_GRACE_SECONDS && !flag(State.UNLOCKED_SENT)) {
                    if (isOn(Kind.UNLOCKED)) {
                        poster.post("unlocked", texts.isUnlocked(carName), texts.since(texts.time(since)), lockAction = true)
                    }
                    settings.putBoolean(State.UNLOCKED_SENT, true)
                }
            }
            true -> {
                settings.remove(State.UNLOCKED_SINCE)
                settings.putBoolean(State.UNLOCKED_SENT, false)
            }
            null -> Unit
        }
    }

    /**
     * Background reads come only now and then, so "charged" can come late. While the car charges
     * and says how long it has left, a notification is booked for then: it arrives even if Klar
     * never reads the car again. Each new read moves it, and it's withdrawn when charging stops.
     */
    private fun planChargedAlert(status: VehicleStatus, carName: String, now: Instant) {
        val minutes = status.minutesToFull?.takeIf { it > 0 } ?: return
        val at = (status.reportedAt ?: now).plusMillis((minutes * 60_000).toLong())
        if (Duration.between(now, at).seconds <= 60) return
        instant(State.PLANNED_CHARGED)?.let { booked -> if (Math.abs(Duration.between(booked, at).seconds) < 120) return }
        putInstant(State.PLANNED_CHARGED, at)
        poster.plan(PLANNED_CHARGED_ID, at, texts.shouldBeCharged(carName), texts.expectedToFinish(texts.time(at)))
        log("charged planned for ${texts.time(at)}")
    }

    private fun cancelPlannedCharged(now: Instant) {
        val booked = instant(State.PLANNED_CHARGED) ?: return
        settings.remove(State.PLANNED_CHARGED)
        if (booked <= now) return
        poster.cancel(PLANNED_CHARGED_ID)
        log("charged plan withdrawn: not charging")
    }

    /** Switching "Charging finished" off takes back a booked one too. */
    fun setChargedOff(now: Instant = Instant.now()) = cancelPlannedCharged(now)

    companion object {
        /** Below this the battery counts as low; it has to climb back over [LOW_RESET] to warn again. */
        const val LOW_LEVEL = 20.0
        const val LOW_RESET = 25.0
        /** How long the car has to sit unlocked before the warning. */
        const val UNLOCKED_GRACE_SECONDS = 10 * 60L
        /** A service counts as due this close to it, by days or distance. */
        const val SERVICE_SOON_DAYS = 30.0
        const val SERVICE_SOON_KM = 1000.0
        /**
         * The 12 V battery is low under this. Resting, a healthy one reads 12.4–12.7 V; while the
         * car charges it, about 14.5 V.
         */
        const val LOW_VOLTS = 12.0
        const val VOLTS_RESET = 12.4

        const val PLANNED_CHARGED_ID = "alert-charged-planned"

        fun serviceSoon(status: VehicleStatus): Boolean =
            (status.serviceDays?.let { it <= SERVICE_SOON_DAYS } ?: false) || (status.serviceKm?.let { it <= SERVICE_SOON_KM } ?: false)

        /**
         * Charging has finished since the last look: Klar saw it charging and now it isn't; or, since
         * Klar looks only now and then, the whole charge happened in between, which shows as a car
         * still plugged in, not charging, and at least 5 points fuller than last time.
         */
        fun chargeFinished(wasCharging: Boolean, lastSoc: Double?, status: VehicleStatus): Boolean {
            if (status.isCharging != false) return false
            if (wasCharging) return true
            val soc = status.stateOfCharge ?: return false
            if (status.isPluggedIn != true || lastSoc == null) return false
            return soc - lastSoc >= 5
        }
    }
}

/** Where alerts go: Android notifications in the app, a list in tests. */
interface AlertPoster {
    /** Notifications are allowed (POST_NOTIFICATIONS granted and the app's notifications on). */
    val canPost: Boolean get() = true
    /** Posts now. [lockAction] adds "Lock" (the car left unlocked). */
    fun post(id: String, title: String, body: String, lockAction: Boolean = false)
    /** Books one for later; booking the same [id] again replaces it. */
    fun plan(id: String, at: Instant, title: String, body: String)
    fun cancel(id: String)
}

/** The alerts' words (English defaults from the iOS catalog; the app passes its translations). */
open class AlertTexts {
    open fun title(kind: CarAlerts.Kind): String = when (kind) {
        CarAlerts.Kind.CHARGED -> "Charging finished"
        CarAlerts.Kind.LOW -> "Battery low"
        CarAlerts.Kind.UNLOCKED -> "Left unlocked"
        CarAlerts.Kind.SERVICE -> "Service due"
        CarAlerts.Kind.LOW_VOLTAGE -> "12 V battery low"
    }
    open fun confirmTitle(kind: CarAlerts.Kind): String = "${title(kind)} alerts are on"
    open val thisIsHow: String get() = "This is how they'll arrive."
    open val charged: String get() = "Charged"
    open fun stoppedChargingAt(car: String, level: String) = "$car stopped charging at $level"
    open val stillPluggedIn: String get() = "Still plugged in. If you didn't expect it, your charger or power company may have paused it."
    open fun isCharged(car: String) = "$car is charged"
    open val batteryLow: String get() = "Battery low"
    open fun isAt(car: String, soc: Int, range: String) = "$car is at $soc % · $range."
    open fun days(n: Int) = if (n == 1) "$n day" else "$n days"
    open fun or(a: String, b: String) = "$a or $b"
    open fun dueService(car: String) = "$car is due a service"
    open fun inTime(text: String) = "In $text."
    open fun lowVoltageTitle(car: String) = "$car: 12 V battery low"
    open fun lowVoltageBody(volts: String) = "It reads $volts V. Driving or charging the car tops it up."
    open fun isUnlocked(car: String) = "$car is unlocked"
    open fun since(time: String) = "Since $time."
    open fun shouldBeCharged(car: String) = "$car should be charged by now"
    open fun expectedToFinish(time: String) = "The car expected to finish at $time. Open Klar to see the battery."
    /** A time of day, the way the phone writes it. */
    open fun time(at: Instant): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.getDefault()).format(at.atZone(ZoneId.systemDefault()))
}

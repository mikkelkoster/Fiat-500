package dk.koster.klar.ui

import android.content.Context
import android.text.format.DateUtils
import dk.koster.klar.R
import dk.koster.klar.core.OperationResult
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.core.VehicleStatus
import dk.koster.klar.model.CarState
import dk.koster.klar.model.CommandState
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The words the home screen builds from the state (HomeScreen.swift's computed strings). */
object Texts {
    private fun clock(at: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.getDefault()).format(at.atZone(zone))

    /** "14:05", "yesterday 14:05" or "4 Dec 14:05". */
    private fun time(context: Context, at: Instant, now: Instant): String {
        val zone = ZoneId.systemDefault()
        val day = at.atZone(zone).toLocalDate()
        val today = now.atZone(zone).toLocalDate()
        val clock = clock(at, zone)
        return when (day) {
            today -> clock
            today.minusDays(1) -> context.getString(R.string.yesterday_at, clock)
            else -> DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()).format(day) + " " + clock
        }
    }

    /** When the car's last report is over a day old: its date. A car silent that long has usually lost its connection. */
    fun reportDays(state: CarState, now: Instant): Boolean {
        if (state.isSample) return false
        val reported = state.status?.let { it.reportedAt ?: it.updatedAt } ?: return false
        return Duration.between(reported, now).toHours() >= 24
    }

    /** When the report is over a day old: "yesterday" (true) or its date ("4 Nov"); otherwise null. */
    fun reportSince(state: CarState, now: Instant): Pair<String, Boolean>? {
        if (!reportDays(state, now)) return null
        val reported = state.status?.let { it.reportedAt ?: it.updatedAt } ?: return null
        val zone = ZoneId.systemDefault()
        val day = reported.atZone(zone).toLocalDate()
        if (day == now.atZone(zone).toLocalDate().minusDays(1)) return "" to true
        return DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()).format(day) to false
    }

    /**
     * The numbers are only as new as the car's last report. Say that plainly: a fresh report is
     * "Updated", an old one "Reported", and over an hour old, how old.
     */
    fun statusLine(context: Context, state: CarState, now: Instant): String {
        if (state.isSample) return context.getString(R.string.nothing_sent)
        val reported = state.status?.let { it.reportedAt ?: it.updatedAt }
            ?: return context.getString(if (state.statusError == null) R.string.loading else R.string.couldnt_reach_pull)
        val time = time(context, reported, now)
        if (!state.isStale(now)) return context.getString(R.string.updated_at, time)
        if (reportDays(state, now)) return context.getString(R.string.old_numbers, time)
        val age = Duration.between(reported, now)
        val today = reported.atZone(ZoneId.systemDefault()).toLocalDate() == LocalDate.now()
        if (age.seconds <= 3600 || !today) return context.getString(R.string.reported_at, time)
        val hours = age.toHours().toInt()
        return context.resources.getQuantityString(R.plurals.last_report_hours, hours, time, hours)
    }

    /** "seen 12 minutes ago". */
    fun seen(context: Context, at: Instant, now: Instant): String = context.getString(
        R.string.seen_ago,
        DateUtils.getRelativeTimeSpanString(at.toEpochMilli(), now.toEpochMilli(), DateUtils.MINUTE_IN_MILLIS).toString(),
    )

    /** "4°" in the owner's unit (°F by default in the US). */
    fun degrees(celsius: Double, fahrenheit: Boolean): String {
        val v = if (fahrenheit) celsius * 9 / 5 + 32 else celsius
        return "${Math.round(v)}°"
    }

    /** "4.3 km" below 10, "47 km" above; in miles when the owner chose them. */
    fun distance(km: Double, miles: Boolean): String {
        val value = if (miles) km / 1.609 else km
        val unit = if (miles) "mi" else "km"
        return if (value < 10) "%.1f %s".format(Locale.getDefault(), value, unit) else "%,d %s".format(Locale.getDefault(), Math.round(value), unit)
    }

    /** "44 min", "1 hr, 5 min": the phone's own words for a duration. */
    fun duration(seconds: Double): String {
        val total = Math.round(seconds / 60).toInt().coerceAtLeast(1)
        val h = total / 60
        val m = total % 60
        val format = android.icu.text.MeasureFormat.getInstance(Locale.getDefault(), android.icu.text.MeasureFormat.FormatWidth.SHORT)
        val parts = buildList {
            if (h > 0) add(android.icu.util.Measure(h, android.icu.util.MeasureUnit.HOUR))
            if (m > 0 || h == 0) add(android.icu.util.Measure(m, android.icu.util.MeasureUnit.MINUTE))
        }
        return format.formatMeasures(*parts.toTypedArray())
    }

    /** Below this, unplugged, a refused climate is most likely the car saving its charge for driving. */
    private const val LOW_FOR_HEATING = 30.0

    /** What a finished command says (ToastItem.init in the Swift); null while it's under way. */
    fun toast(context: Context, state: CommandState, status: VehicleStatus?): ToastItem? = when (state) {
        CommandState.Idle, is CommandState.Sending, is CommandState.WaitingForCar -> null
        is CommandState.Failed -> ToastItem(context.getString(R.string.toast_couldnt_reach), state.message, isError = true)
        is CommandState.Done -> when (state.result) {
            OperationResult.FAILED ->
                if (state.command == RemoteCommand.PRECONDITION_ON && status?.isPluggedIn != true && (status?.stateOfCharge ?: 100.0) < LOW_FOR_HEATING) {
                    ToastItem(context.getString(R.string.toast_battery_too_low), context.getString(R.string.toast_battery_too_low_detail), isError = true)
                } else {
                    ToastItem(
                        context.getString(R.string.toast_not_accepted),
                        context.getString(if (state.command == RemoteCommand.PRECONDITION_ON) R.string.toast_climate_blocked else R.string.toast_asleep),
                        isError = true,
                    )
                }
            OperationResult.SUCCEEDED -> ToastItem(context.getString(confirmed[state.command] ?: R.string.done))
            OperationResult.UNKNOWN -> ToastItem(context.getString(sent[state.command] ?: R.string.sent), context.getString(R.string.not_confirmed))
        }
    }

    private val confirmed = mapOf(
        RemoteCommand.PRECONDITION_ON to R.string.ok_climate_on, RemoteCommand.PRECONDITION_OFF to R.string.ok_climate_off,
        RemoteCommand.LOCK to R.string.ok_locked, RemoteCommand.UNLOCK to R.string.ok_unlocked,
        RemoteCommand.LIGHTS to R.string.ok_lights, RemoteCommand.TRUNK_UNLOCK to R.string.ok_boot_unlocked,
        RemoteCommand.TRUNK_LOCK to R.string.ok_boot_locked, RemoteCommand.LIFTGATE_UNLOCK to R.string.ok_liftgate_unlocked,
        RemoteCommand.LIFTGATE_LOCK to R.string.ok_liftgate_locked, RemoteCommand.HORN_LIGHTS to R.string.ok_horn,
        RemoteCommand.CHARGE_NOW to R.string.ok_charging, RemoteCommand.DEEP_REFRESH to R.string.ok_refresh,
        RemoteCommand.LOCATE to R.string.ok_locate,
    )

    private val sent = mapOf(
        RemoteCommand.PRECONDITION_ON to R.string.sent_climate_on, RemoteCommand.PRECONDITION_OFF to R.string.sent_climate_off,
        RemoteCommand.LOCK to R.string.sent_lock, RemoteCommand.UNLOCK to R.string.sent_unlock,
        RemoteCommand.LIGHTS to R.string.sent_lights, RemoteCommand.TRUNK_UNLOCK to R.string.sent_boot_unlock,
        RemoteCommand.TRUNK_LOCK to R.string.sent_boot_lock, RemoteCommand.LIFTGATE_UNLOCK to R.string.sent_liftgate_unlock,
        RemoteCommand.LIFTGATE_LOCK to R.string.sent_liftgate_lock, RemoteCommand.HORN_LIGHTS to R.string.sent_horn,
        RemoteCommand.CHARGE_NOW to R.string.sent_charge, RemoteCommand.DEEP_REFRESH to R.string.sent_refresh,
        RemoteCommand.LOCATE to R.string.sent_locate,
    )
}

package dk.koster.klar.background

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dk.koster.klar.MainActivity
import dk.koster.klar.R
import dk.koster.klar.model.AlertPoster
import dk.koster.klar.model.AlertTexts
import dk.koster.klar.model.CarAlerts
import dk.koster.klar.model.TrialReminder
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Klar's notifications (UserNotifications on iOS): two channels, alerts about the car and
 * schedule reminders, posted now or booked for later with WorkManager.
 */
class Notifier(context: Context) : AlertPoster {
    private val app = context.applicationContext
    private val manager = NotificationManagerCompat.from(app)

    /** Allowed: the runtime permission (Android 13+) and the app's notifications switched on. */
    override val canPost: Boolean
        get() = permissionGranted(app) && manager.areNotificationsEnabled()

    fun createChannels() {
        val system = app.getSystemService(NotificationManager::class.java)
        system.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_ALERTS, app.getString(R.string.alerts), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(CHANNEL_SCHEDULES, app.getString(R.string.schedule), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(CHANNEL_WORK, app.getString(R.string.climate), NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CHANNEL_TRIP, app.getString(R.string.trip), NotificationManager.IMPORTANCE_LOW),
            ),
        )
    }

    override fun post(id: String, title: String, body: String, lockAction: Boolean) {
        val builder = builder(CHANNEL_ALERTS, title, body)
        if (lockAction) builder.addAction(0, app.getString(R.string.lock), actionIntent(ACTION_LOCK, id))
        show("alert-$id", builder)
    }

    /** "Climate for 07:30 – Start now": a schedule Klar couldn't start on its own. */
    fun postScheduleReminder(scheduleId: String, start: Instant, readyTime: String) {
        val builder = builder(CHANNEL_SCHEDULES, app.getString(R.string.climate_for, readyTime), app.getString(R.string.tap_start_now))
            .addAction(0, app.getString(R.string.start_now), actionIntent(ACTION_START, "preheat-$scheduleId", scheduleId, start))
        show("preheat-$scheduleId", builder)
    }

    fun cancelScheduleReminder(scheduleId: String) = manager.cancel("preheat-$scheduleId", 0)

    override fun plan(id: String, at: Instant, title: String, body: String) {
        val delay = Duration.between(Instant.now(), at).toMillis().coerceAtLeast(0)
        val work = OneTimeWorkRequestBuilder<NotifyWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(NotifyWorker.ID to id, NotifyWorker.TITLE to title, NotifyWorker.BODY to body))
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(id, ExistingWorkPolicy.REPLACE, work)
    }

    override fun cancel(id: String) {
        WorkManager.getInstance(app).cancelUniqueWork(id)
    }

    /** Shows a booked one when its time comes (NotifyWorker). */
    fun postPlanned(id: String, title: String, body: String) = show(id, builder(CHANNEL_ALERTS, title, body))

    /** The trial's end, two days ahead, at 18:00. */
    val trialReminder = object : TrialReminder {
        override val allowed: Boolean get() = canPost
        override fun schedule(at: Instant) = plan(TRIAL_ID, at, app.getString(R.string.app_name), app.getString(R.string.trial_two_days_left))
        override fun cancel() = cancel(TRIAL_ID)
    }

    /** What a background job shows on Android 11 and older while it starts the climate or locks. */
    fun working() = builder(CHANNEL_WORK, app.getString(R.string.app_name), app.getString(R.string.connecting))
        .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true).build()

    private fun builder(channel: String, title: String, body: String) = NotificationCompat.Builder(app, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .setContentIntent(
            PendingIntent.getActivity(
                app, 0,
                Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )

    private fun show(tag: String, builder: NotificationCompat.Builder) {
        if (!canPost) return
        try {
            manager.notify(tag, 0, builder.build())
        } catch (_: SecurityException) {
            // The permission was taken back between the check and here.
        }
    }

    private fun actionIntent(action: String, tag: String, scheduleId: String? = null, start: Instant? = null): PendingIntent {
        val intent = Intent(app, NotificationActionReceiver::class.java).setAction(action)
            .putExtra(NotificationActionReceiver.TAG, tag)
            .putExtra(ScheduledPreheatWorker.SCHEDULE_ID, scheduleId)
            .putExtra(ScheduledPreheatWorker.START, start?.toEpochMilli() ?: 0L)
        return PendingIntent.getBroadcast(app, tag.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * Why alerts that are switched on can't arrive, in the owner's words (AlertReadiness), or null
     * when nothing stops them. Not asked yet counts as nothing: switching an alert on asks.
     */
    fun problem(asked: Boolean): String? {
        if (!permissionGranted(app)) return if (asked) app.getString(R.string.notifications_off_android) else null
        if (!manager.areNotificationsEnabled()) return app.getString(R.string.notifications_off_android)
        val am = app.getSystemService(ActivityManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && am.isBackgroundRestricted) return app.getString(R.string.background_restricted)
        if (app.getSystemService(PowerManager::class.java).isPowerSaveMode) return app.getString(R.string.battery_saver_on)
        return null
    }

    companion object {
        const val CHANNEL_ALERTS = "alerts"
        const val CHANNEL_SCHEDULES = "schedules"
        const val CHANNEL_WORK = "work"
        const val CHANNEL_TRIP = "trip"
        const val ACTION_LOCK = "dk.koster.klar.action.LOCK"
        const val ACTION_START = "dk.koster.klar.action.START_NOW"
        const val TRIAL_ID = "trial-reminder"

        fun permissionGranted(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}

/** The alerts' words from the app's string resources. */
class AndroidAlertTexts(context: Context) : AlertTexts() {
    private val res = context.applicationContext.resources
    override fun title(kind: CarAlerts.Kind): String = res.getString(
        when (kind) {
            CarAlerts.Kind.CHARGED -> R.string.alert_charged
            CarAlerts.Kind.LOW -> R.string.alert_low
            CarAlerts.Kind.UNLOCKED -> R.string.alert_unlocked
            CarAlerts.Kind.SERVICE -> R.string.alert_service
            CarAlerts.Kind.LOW_VOLTAGE -> R.string.alert_low_voltage
        },
    )
    override fun confirmTitle(kind: CarAlerts.Kind): String = res.getString(
        when (kind) {
            CarAlerts.Kind.CHARGED -> R.string.confirm_charged
            CarAlerts.Kind.LOW -> R.string.confirm_low
            CarAlerts.Kind.UNLOCKED -> R.string.confirm_unlocked
            CarAlerts.Kind.SERVICE -> R.string.confirm_service
            CarAlerts.Kind.LOW_VOLTAGE -> R.string.confirm_low_voltage
        },
    )
    override val thisIsHow: String get() = res.getString(R.string.this_is_how)
    override val charged: String get() = res.getString(R.string.charged)
    override fun stoppedChargingAt(car: String, level: String) = res.getString(R.string.stopped_charging_at, car, level)
    override val stillPluggedIn: String get() = res.getString(R.string.still_plugged_in)
    override fun isCharged(car: String) = res.getString(R.string.is_charged, car)
    override val batteryLow: String get() = res.getString(R.string.alert_low)
    override fun isAt(car: String, soc: Int, range: String) = res.getString(R.string.is_at, car, soc, range)
    override fun days(n: Int) = res.getQuantityString(R.plurals.n_days, n, n)
    override fun or(a: String, b: String) = res.getString(R.string.a_or_b, a, b)
    override fun dueService(car: String) = res.getString(R.string.due_service, car)
    override fun inTime(text: String) = res.getString(R.string.in_time, text)
    override fun lowVoltageTitle(car: String) = res.getString(R.string.low_voltage_title, car)
    override fun lowVoltageBody(volts: String) = res.getString(R.string.low_voltage_body, volts)
    override fun isUnlocked(car: String) = res.getString(R.string.is_unlocked, car)
    override fun since(time: String) = res.getString(R.string.since_time, time)
    override fun shouldBeCharged(car: String) = res.getString(R.string.should_be_charged, car)
    override fun expectedToFinish(time: String) = res.getString(R.string.expected_to_finish, time)
}

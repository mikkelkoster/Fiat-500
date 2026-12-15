package dk.koster.klar.background

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dk.koster.klar.KlarApplication
import dk.koster.klar.core.PreheatSchedule
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.model.ScheduleReminders
import dk.koster.klar.model.ScheduleTiming
import dk.koster.klar.model.ScheduledOutcome
import dk.koster.klar.model.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

// Background work (ScheduleCoordinator.swift and the background half of CarAlerts.swift).
//
// - Schedules the car keeps in its own timers need nothing here: they run on the car's clock.
// - The others (a car without timers, more schedules than slots, a save that failed) get one alarm
//   at the next start. Unlike iOS, Android lets Klar run then, so the alarm starts the climate
//   itself; only if that can't go out does a "Start now" notification ask the owner.
// - Alerts: a periodic job reads the car's last report (never a wake-up) every half hour, and a
//   quarter of an hour after a read that found it charging.

private val Context.graph get() = (applicationContext as KlarApplication).graph

private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

/** One alarm at the next start of the schedules Klar starts itself. */
class ScheduleAlarms(context: Context, private val settings: Settings) : ScheduleReminders {
    private val app = context.applicationContext
    private val alarms = app.getSystemService(AlarmManager::class.java)

    override fun reschedule(schedules: List<PreheatSchedule>) {
        val pending = intent(null, null, PendingIntent.FLAG_NO_CREATE)
        if (pending != null) alarms.cancel(pending)
        // Past the start just handled, so an alarm that came a little early doesn't come again.
        val last = settings.getString(LAST_ALARM)?.toLongOrNull()?.let(Instant::ofEpochMilli)
        val now = Instant.now()
        val after = if (last != null && last.plusSeconds(60) > now) last.plusSeconds(60) else now
        val next = ScheduleTiming.next(schedules, after) ?: return
        val at = next.start.toEpochMilli()
        val operation = intent(next.schedule.id, next.start, PendingIntent.FLAG_UPDATE_CURRENT)!!
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
        } else {
            // Without "Alarms & reminders" allowed: somewhere in the ten minutes before the start,
            // which the start window accepts as on time (iOS's background look works the same way).
            val early = ScheduleTiming.EARLY_SECONDS * 1000
            alarms.setWindow(AlarmManager.RTC_WAKEUP, at - early, early, operation)
        }
    }

    private fun intent(id: UUID?, start: Instant?, flags: Int): PendingIntent? {
        val intent = Intent(app, ScheduleAlarmReceiver::class.java)
        if (id != null) intent.putExtra(ScheduledPreheatWorker.SCHEDULE_ID, id.toString())
        if (start != null) intent.putExtra(ScheduledPreheatWorker.START, start.toEpochMilli())
        return PendingIntent.getBroadcast(app, 0, intent, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        const val LAST_ALARM = "schedule.lastAlarm"
        /** When a scheduled start last went out (ScheduleCoordinator's firedKey). */
        const val LAST_FIRED = "lastScheduledPreheat"
    }
}

class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ScheduledPreheatWorker.SCHEDULE_ID) ?: return
        val start = intent.getLongExtra(ScheduledPreheatWorker.START, 0L)
        context.graph.settings.putString(ScheduleAlarms.LAST_ALARM, start.toString())
        ScheduledPreheatWorker.enqueue(context, id, start, fromAction = false)
    }
}

/** "Start now" and "Lock" on a notification: the work runs in the background without opening Klar. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra(TAG)?.let { NotificationManagerCompat.from(context).cancel(it, 0) }
        when (intent.action) {
            Notifier.ACTION_LOCK -> CommandWorker.enqueue(context, RemoteCommand.LOCK)
            Notifier.ACTION_START -> {
                val id = intent.getStringExtra(ScheduledPreheatWorker.SCHEDULE_ID) ?: return
                ScheduledPreheatWorker.enqueue(context, id, intent.getLongExtra(ScheduledPreheatWorker.START, 0L), fromAction = true)
            }
        }
    }

    companion object {
        const val TAG = "tag"
    }
}

/** Alarms don't survive a restart, an update or a clock change: set them again. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "reschedule", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<RescheduleWorker>().build(),
        )
    }
}

class RescheduleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        withContext(Dispatchers.Main) {
            graph.ensureStarted()
            graph.rescheduleAll()
        }
        return Result.success()
    }
}

/** Starts one schedule's climate, from its alarm or a "Start now" tap. */
class ScheduledPreheatWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext)

    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        val id = inputData.getString(SCHEDULE_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return Result.success()
        val start = Instant.ofEpochMilli(inputData.getLong(START, 0L))
        val fromAction = inputData.getBoolean(FROM_ACTION, false)
        withContext(Dispatchers.Main) {
            graph.ensureStarted()
            val controller = graph.controller
            val state = controller.state.value
            try {
                if (state.isDemo || !state.hasAccount) return@withContext
                // A wake-up long after the start (the phone was off) no longer has the car ready on time.
                if (!fromAction && Duration.between(start, Instant.now()).seconds > TOO_LATE_SECONDS) return@withContext
                val lastFired = graph.settings.getString(ScheduleAlarms.LAST_FIRED)?.toLongOrNull()?.let(Instant::ofEpochMilli)
                if (ScheduleTiming.alreadyFired(lastFired, start)) return@withContext
                val schedule = state.schedules.firstOrNull { it.id == id }
                when (controller.scheduledPreheat(id)) {
                    ScheduledOutcome.SENT -> {
                        graph.settings.putString(ScheduleAlarms.LAST_FIRED, start.toEpochMilli().toString())
                        graph.notifier.cancelScheduleReminder(id.toString())
                    }
                    // Couldn't go out (no network, Fiat down, the trial over): the owner can try with a tap.
                    ScheduledOutcome.FAILED -> if (schedule != null) graph.notifier.postScheduleReminder(id.toString(), start, schedule.readyTimeText)
                    ScheduledOutcome.NOT_FOUND, ScheduledOutcome.NOT_PLUGGED_IN -> Unit
                }
            } finally {
                if (!fromAction) graph.reminders.reschedule(controller.state.value.reminderSchedules.takeIf { !state.isDemo } ?: emptyList())
            }
        }
        return Result.success()
    }

    companion object {
        const val SCHEDULE_ID = "scheduleId"
        const val START = "start"
        const val FROM_ACTION = "fromAction"
        /** A tap on Start now still counts this long after the start (ScheduleCoordinator.tapWindow). */
        const val TOO_LATE_SECONDS = 15 * 60L

        fun enqueue(context: Context, id: String, start: Long, fromAction: Boolean) {
            val work = OneTimeWorkRequestBuilder<ScheduledPreheatWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(online)
                .setInputData(workDataOf(SCHEDULE_ID to id, START to start, FROM_ACTION to fromAction))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("preheat-$id", ExistingWorkPolicy.KEEP, work)
        }
    }
}

/** One command from a notification ("Lock" on "left unlocked"); paid commands still need the unlock. */
class CommandWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext)

    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        val command = RemoteCommand.entries.firstOrNull { it.rawValue == inputData.getString(COMMAND) } ?: return Result.success()
        withContext(Dispatchers.Main) {
            graph.ensureStarted()
            if (!graph.controller.state.value.isDemo) graph.controller.run(command, waitForCar = false)
        }
        return Result.success()
    }

    companion object {
        const val COMMAND = "command"

        fun enqueue(context: Context, command: RemoteCommand) {
            val work = OneTimeWorkRequestBuilder<CommandWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(online)
                .setInputData(workDataOf(COMMAND to command.rawValue))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("command-${command.rawValue}", ExistingWorkPolicy.REPLACE, work)
        }
    }
}

/**
 * Reads the car for the alerts. Only Fiat's copy of what the car last reported, the same read the
 * home screen does: it never sends a wake-up (DEEPREFRESH) or anything else to the car.
 */
class AlertsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        withContext(Dispatchers.Main) {
            graph.ensureStarted()
            val state = graph.controller.state.value
            if (state.isDemo || !state.hasAccount || !graph.alerts.anyOn) return@withContext
            graph.controller.refreshStatus()
            // Sooner while it charges, so "charged" comes close to when it happens.
            if (graph.controller.state.value.status?.isCharging == true) AlertWork.soon(applicationContext)
        }
        return Result.success()
    }
}

object AlertWork {
    private const val PERIODIC = "alerts"
    private const val SOON = "alerts-soon"

    /** On while any alert is on; off otherwise. */
    fun update(context: Context, anyOn: Boolean) {
        val work = WorkManager.getInstance(context)
        if (!anyOn) {
            work.cancelUniqueWork(PERIODIC)
            work.cancelUniqueWork(SOON)
            return
        }
        val request = PeriodicWorkRequestBuilder<AlertsWorker>(30, TimeUnit.MINUTES).setConstraints(online).build()
        work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun soon(context: Context) {
        val request = OneTimeWorkRequestBuilder<AlertsWorker>().setInitialDelay(15, TimeUnit.MINUTES).setConstraints(online).build()
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
    }
}

/** Shows a notification booked for later: "should be charged by now", the trial's end. */
class NotifyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(ID) ?: return Result.success()
        applicationContext.graph.notifier.postPlanned(id, inputData.getString(TITLE) ?: "", inputData.getString(BODY) ?: "")
        return Result.success()
    }

    companion object {
        const val ID = "id"
        const val TITLE = "title"
        const val BODY = "body"
    }
}

/**
 * Expedited work runs as a short foreground service on Android 11 and older (an expedited job from
 * Android 12 on, with no service); this is its notification there.
 */
private fun foregroundInfo(context: Context): ForegroundInfo = ForegroundInfo(7, context.graph.notifier.working())

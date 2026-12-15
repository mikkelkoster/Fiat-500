package dk.koster.klar

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import dk.koster.klar.background.AlertWork
import dk.koster.klar.background.AndroidAlertTexts
import dk.koster.klar.background.Notifier
import dk.koster.klar.background.ScheduleAlarms
import dk.koster.klar.billing.PlayBilling
import dk.koster.klar.core.KlarText
import dk.koster.klar.core.UconnectClient
import dk.koster.klar.data.AndroidKlarStrings
import dk.koster.klar.data.KeystoreAccountStore
import dk.koster.klar.data.SharedPrefsSettings
import dk.koster.klar.model.Billing
import dk.koster.klar.model.CarAlerts
import dk.koster.klar.model.CarController
import dk.koster.klar.model.DemoOptions
import dk.koster.klar.model.FakeBilling
import dk.koster.klar.model.UconnectCarClient
import dk.koster.klar.model.UnlockController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.lang.ref.WeakReference

class KlarApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        KlarText.strings = AndroidKlarStrings(this)
        graph = AppGraph(this)
        graph.notifier.createChannels()
    }
}

/**
 * The one car controller, unlock and notifier for the whole process, shared by the screens and the
 * background jobs (a schedule's alarm, the alerts' read, a notification's Lock).
 */
class AppGraph(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val log: (String) -> Unit = { line -> Log.i("Klar", line) }
    val settings = SharedPrefsSettings(app)
    val notifier = Notifier(app)
    val reminders = ScheduleAlarms(app, settings)

    /** The activity in front, for Google Play's purchase sheet. */
    var activity: WeakReference<Activity>? = null

    /**
     * Debug builds use a pretend store (there are no products in a Play Console yet, and a debug
     * build can't buy from Google Play anyway); release builds use Google Play.
     */
    val isDebug = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val billing: Billing = if (isDebug) FakeBilling() else PlayBilling(app, { activity?.get() }, log)

    val alerts = CarAlerts(settings, notifier, AndroidAlertTexts(app), log)

    val unlock = UnlockController(
        billing = billing,
        settings = settings,
        scope = scope,
        reminder = notifier.trialReminder,
        texts = UnlockController.Texts(
            storeDidntAnswer = app.getString(R.string.play_didnt_answer),
            notAvailable = app.getString(R.string.not_available_yet),
            pending = app.getString(R.string.waiting_for_approval),
            nothingFound = app.getString(R.string.no_subscription_found),
            lockedMessage = app.getString(R.string.locked_message),
        ),
        log = log,
    )

    val controller = CarController(
        client = UconnectCarClient(UconnectClient(log = log)),
        accounts = KeystoreAccountStore(app),
        settings = settings,
        scope = scope,
        texts = CarController.Texts(
            defaultCarName = app.getString(R.string.my_car),
            sampleCarName = app.getString(R.string.sample_car),
            statusTimeout = app.getString(R.string.fiat_didnt_answer),
            lockedMessage = app.getString(R.string.locked_message),
            carDidntTakeTimers = app.getString(R.string.car_didnt_take_timers),
        ),
        log = log,
        allows = { command, demo -> unlock.allows(command, demo) },
        alerts = alerts,
        reminders = reminders,
    )

    private val starting = Mutex()
    private var started = false

    /**
     * Reads the stored account once per process, whoever comes first: the screen, or a background
     * job. [launch] (intent extras) opens on the sample car.
     */
    suspend fun ensureStarted(launch: DemoOptions? = null) = starting.withLock {
        val demo = launch?.takeIf { it.launched }
        if (demo != null) {
            unlock.demoLocked = demo.locked
            (billing as? FakeBilling)?.available = !demo.noProducts
        }
        if (!started) {
            controller.start(demo)
            unlock.start()
            AlertWork.update(app, alerts.anyOn)
            started = true
        } else if (demo != null) {
            controller.openDemo(demo)
        }
    }

    /** After a restart, an update or a clock change: the next schedule's alarm and the alerts' job again. */
    fun rescheduleAll() {
        val state = controller.state.value
        reminders.reschedule(if (state.isDemo || !state.hasAccount) emptyList() else state.reminderSchedules)
        AlertWork.update(app, alerts.anyOn)
        unlock.updateTrialReminder()
    }
}

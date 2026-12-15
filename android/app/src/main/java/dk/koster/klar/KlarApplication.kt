package dk.koster.klar

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import android.content.pm.PackageManager
import android.os.Build
import dk.koster.klar.background.AlertWork
import dk.koster.klar.background.AndroidPositionFollower
import dk.koster.klar.background.GeocoderLookup
import dk.koster.klar.core.GoogleRouting
import dk.koster.klar.core.OkHttpSession
import dk.koster.klar.core.OpenMeteoWeather
import dk.koster.klar.core.Routing
import dk.koster.klar.core.StraightLineRouting
import dk.koster.klar.model.Demo
import dk.koster.klar.model.TripLearning
import dk.koster.klar.model.TripTracker
import java.security.MessageDigest
import java.util.Locale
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

    /** What finished trips have taught about how much this car really uses. */
    val learning = TripLearning(settings)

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
        onStatus = { s -> learning.carReported(s.stateOfCharge, s.isCharging, s.reportedAt ?: s.updatedAt) },
        weather = OpenMeteoWeather(OkHttpSession()),
        fahrenheitByDefault = Locale.getDefault().country in setOf("US", "LR", "MM"),
    )

    /** A Google Maps key is built in: real routes, place search and map tiles. */
    val hasMapsKey: Boolean = BuildConfig.MAPS_API_KEY.isNotBlank()

    private val realRouting: Routing by lazy {
        if (hasMapsKey) GoogleRouting(BuildConfig.MAPS_API_KEY, OkHttpSession(), androidPackage = app.packageName, androidCert = signingSha1(app))
        else StraightLineRouting(GeocoderLookup(app))
    }

    /** The sample car searches a fixed list of places and asks nobody for routes. */
    private val demoRouting = StraightLineRouting(Demo.placeLookup)

    val routing: Routing get() = if (controller.state.value.isDemo) demoRouting else realRouting

    val trips = TripTracker(
        car = controller,
        settings = settings,
        learning = learning,
        scope = scope,
        routing = { routing },
        follower = { if (controller.state.value.isDemo) null else AndroidPositionFollower(app) },
        log = { line -> Log.i("KlarTrip", line) },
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

/** The app's signing certificate as Google's API-key restriction wants it (SHA-1, hex, no colons). */
private fun signingSha1(app: Application): String? = runCatching {
    val pm = app.packageManager
    val cert = if (Build.VERSION.SDK_INT >= 28) {
        pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.firstOrNull()
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
    } ?: return null
    MessageDigest.getInstance("SHA-1").digest(cert.toByteArray()).joinToString("") { "%02X".format(it) }
}.getOrNull()

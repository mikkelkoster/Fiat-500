package dk.koster.klar.background

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dk.koster.klar.KlarApplication
import dk.koster.klar.MainActivity
import dk.koster.klar.R
import dk.koster.klar.core.LatLng
import dk.koster.klar.core.Place
import dk.koster.klar.core.PlaceLookup
import dk.koster.klar.model.Fix
import dk.koster.klar.model.PositionFollower
import dk.koster.klar.model.TripState
import dk.koster.klar.ui.Texts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Locale
import kotlin.coroutines.resume

/**
 * A trip under way, while Google Maps or Waze is in front: follows the phone's position for the
 * distance left and the arrival (CLLocationManager with background updates on iOS), and keeps the
 * arrival charge in its ongoing notification, where iOS shows a Live Activity.
 *
 * Started from the trip sheet while Klar is open, so Android allows it without background location.
 */
class TripService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var locations: LocationManager? = null
    private var lastText: String? = null

    private val listener = LocationListener { location -> tracker().moved(location.toFix()) }

    private fun tracker() = (application as KlarApplication).graph.trips

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_END) {
            tracker().end()
            stop()
            return START_NOT_STICKY
        }
        val state = tracker().state.value
        if (!state.isActive || !allowed(this)) {
            stop()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(state),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
            )
        } catch (e: Exception) {
            // Started from the background (Android 12+ refuses that): the trip keeps its start estimate.
            stopSelf()
            return START_NOT_STICKY
        }
        if (locations == null) follow()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun follow() {
        val manager = getSystemService(LocationManager::class.java) ?: return
        locations = manager
        // GPS for the drive; the network position as well, for a start indoors or in a car park.
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (manager.allProviders.contains(provider)) {
                runCatching { manager.requestLocationUpdates(provider, 2_000L, 10f, listener, Looper.getMainLooper()) }
            }
        }
        scope.launch {
            tracker().state.collect { state ->
                if (!state.isActive) {
                    stop()
                    return@collect
                }
                val text = notificationText(state)
                if (text != lastText) {
                    lastText = text
                    runCatching { NotificationManagerCompat.from(this@TripService).notify(NOTIFICATION_ID, notification(state)) }
                }
            }
        }
        // A parked phone sends few positions: look again every ten seconds.
        scope.launch {
            while (isActive) {
                delay(10_000)
                tracker().tick()
            }
        }
    }

    private fun stop() {
        locations?.removeUpdates(listener)
        locations = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        locations?.removeUpdates(listener)
        scope.cancel()
        super.onDestroy()
    }

    private fun notificationText(state: TripState): String {
        val e = state.estimate ?: return getString(R.string.under_way)
        val graph = (application as KlarApplication).graph
        val miles = graph.controller.state.value.useMiles
        val charge = if (e.kmShort != null) getString(R.string.not_enough) else getString(R.string.about_percent, e.rounded.arrival)
        val left = state.remainingKm?.let { getString(R.string.to_go, Texts.distance(it, miles)) }
        return listOfNotNull(charge, left).joinToString(" · ")
    }

    private fun notification(state: TripState): Notification {
        val open = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_SHEET, "trip")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val end = PendingIntent.getService(
            this, 2, Intent(this, TripService::class.java).setAction(ACTION_END),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, Notifier.CHANNEL_TRIP)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(state.plan?.let { getString(R.string.to_place, it.name) } ?: getString(R.string.trip))
            .setContentText(notificationText(state))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(open)
            .addAction(0, getString(R.string.end_trip), end)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 4711
        private const val ACTION_END = "dk.koster.klar.action.END_TRIP"

        fun allowed(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
}

private fun Location.toFix() = Fix(
    position = LatLng(latitude, longitude),
    accuracyM = if (hasAccuracy()) accuracy.toDouble() else 50.0,
    speedMps = if (hasSpeed()) speed.toDouble() else null,
    at = Instant.ofEpochMilli(time),
)

/** Starts and stops [TripService]. */
class AndroidPositionFollower(private val context: Context) : PositionFollower {
    override fun start(): Boolean {
        if (!TripService.allowed(context)) return false
        return runCatching { ContextCompat.startForegroundService(context, Intent(context, TripService::class.java)) }.isSuccess
    }

    override fun stop() {
        context.stopService(Intent(context, TripService::class.java))
    }
}

/** Search with the phone's own geocoder (no key, nothing of Klar's in between). */
class GeocoderLookup(private val context: Context) : PlaceLookup {
    override suspend fun search(query: String, near: LatLng?): List<Place> {
        if (query.isBlank() || !Geocoder.isPresent()) return emptyList()
        val geocoder = Geocoder(context, Locale.getDefault())
        // Near the car first: a box of about 200 km around it, as iOS's search region.
        val box = near?.let { doubleArrayOf(it.latitude - 1.0, it.longitude - 1.6, it.latitude + 1.0, it.longitude + 1.6) }
        val found: List<android.location.Address> = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                suspendCancellableCoroutine { cont ->
                    val listener = object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<android.location.Address>) { if (cont.isActive) cont.resume(addresses) }
                        override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(emptyList()) }
                    }
                    if (box != null) geocoder.getFromLocationName(query, 8, box[0], box[1], box[2], box[3], listener)
                    else geocoder.getFromLocationName(query, 8, listener)
                }
            } else {
                withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    (if (box != null) geocoder.getFromLocationName(query, 8, box[0], box[1], box[2], box[3]) else geocoder.getFromLocationName(query, 8))
                        ?: emptyList()
                }
            }
        }.getOrDefault(emptyList())
        // Nothing near the car: anywhere.
        val results = if (found.isEmpty() && box != null) {
            runCatching {
                withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    geocoder.getFromLocationName(query, 8) ?: emptyList()
                }
            }.getOrDefault(emptyList())
        } else found
        return results.filter { it.hasLatitude() && it.hasLongitude() }.map { a ->
            val name = a.featureName?.takeIf { it.isNotBlank() && it != a.subThoroughfare } ?: listOfNotNull(a.thoroughfare, a.subThoroughfare).joinToString(" ").ifBlank { query }
            val line = (0..a.maxAddressLineIndex).mapNotNull { a.getAddressLine(it) }.joinToString(", ")
            Place(name, line.ifBlank { listOfNotNull(a.locality, a.countryName).joinToString(", ") }, a.latitude, a.longitude)
        }
    }
}

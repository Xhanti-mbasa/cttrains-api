package za.co.cttrains.app.scheduling

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import za.co.cttrains.app.MainActivity
import za.co.cttrains.app.R
import za.co.cttrains.app.data.BusTimingStore
import za.co.cttrains.app.data.FeatureStore
import za.co.cttrains.core.BusRideEvidence
import za.co.cttrains.core.BusRideFix
import za.co.cttrains.core.BusRideStage
import za.co.cttrains.core.BusStopTiming
import za.co.cttrains.core.GeoPoint
import za.co.cttrains.core.NearbySuggestions
import java.util.UUID

/** Location is sampled for one rider-started trip. No full GPS trace is persisted. */
class BusRideService : Service(), LocationListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val locations by lazy { getSystemService(LocationManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var plan: BusStopTiming? = null
    private var evidence: BusRideEvidence? = null
    private var token = ""
    private var expiry: Job? = null
    private var alertExpiry: Job? = null
    private var gpsStart: Job? = null
    private var coarseApproach = false
    private var saving = false
    private var prompt: BusRideStage? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != START) {
            if (token.isNotBlank() && intent?.getStringExtra(TOKEN) == token && !saving) {
                when (intent.action) {
                    STOP -> stopSelf()
                    BOARD -> if (evidence?.stage == BusRideStage.BOARD_PROMPT) {
                        evidence?.confirmBoarding()
                        prompt = null
                        alertExpiry?.cancel()
                        notifications.cancel(QUESTION)
                        updateSampling(riding = true)
                        display()
                    }
                    ARRIVE -> save()
                }
            }
            return START_NOT_STICKY
        }
        if (plan != null) return START_NOT_STICKY
        val incoming = intent.getStringExtra(PLAN)?.let { runCatching { Json.decodeFromString<BusStopTiming>(it) }.getOrNull() }
        val now = System.currentTimeMillis()
        if (incoming == null || !canStart(this, incoming, now)) {
            stopSelf()
            return START_NOT_STICKY
        }
        plan = incoming
        evidence = BusRideEvidence(incoming)
        token = UUID.randomUUID().toString()
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Penelope ride monitoring", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(PROMPTS, "Penelope ride confirmations", NotificationManager.IMPORTANCE_DEFAULT))
        try {
            startForeground(STATUS, statusNotification())
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        activeRide.value = incoming.corridor
        sampleApproach(incoming, now)
        expiry = scope.launch {
            delay((incoming.boardingAt + 8 * MINUTE - System.currentTimeMillis()).coerceAtLeast(0))
            if (evidence?.stage == BusRideStage.WAITING) stopSelf()
            else {
                delay((minOf(incoming.alightingAt + 35 * MINUTE, now + 3 * 60 * MINUTE) - System.currentTimeMillis()).coerceAtLeast(0))
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun sampleApproach(timing: BusStopTiming, now: Long) {
        if (timing.boardingAt - now <= 12 * MINUTE || !locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            updateSampling(riding = false)
            return
        }
        try {
            coarseApproach = true
            locations.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 25_000L, 0f, this, Looper.getMainLooper())
            gpsStart = scope.launch {
                delay((timing.boardingAt - 12 * MINUTE - System.currentTimeMillis()).coerceAtLeast(0))
                updateSampling(riding = false)
            }
        } catch (_: SecurityException) { stopSelf() }
        catch (_: IllegalArgumentException) { updateSampling(riding = false) }
    }

    @SuppressLint("MissingPermission")
    private fun updateSampling(riding: Boolean) {
        coarseApproach = false
        try {
            locations.removeUpdates(this)
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, if (riding) 20_000 else 12_000, 0f, this, Looper.getMainLooper())
        } catch (_: SecurityException) {
            stopSelf()
        } catch (_: IllegalArgumentException) {
            stopSelf()
        }
    }

    override fun onLocationChanged(location: Location) {
        val monitor = evidence ?: return
        if (SystemClock.elapsedRealtime() - location.elapsedRealtimeNanos / 1_000_000 !in 0..35_000) return
        val point = GeoPoint(location.latitude, location.longitude)
        if (coarseApproach) {
            if (location.hasAccuracy() && location.accuracy <= 150 && plan?.board?.point?.let { NearbySuggestions.distance(point, it) <= 350 } == true) {
                gpsStart?.cancel()
                updateSampling(riding = false)
            }
            return
        }
        if (location.provider != LocationManager.GPS_PROVIDER) return
        val at = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - location.elapsedRealtimeNanos / 1_000_000)
        val stage = monitor.check(BusRideFix(point, at,
            if (location.hasAccuracy()) location.accuracy.toDouble() else Double.NaN,
            location.speed.toDouble().takeIf { location.hasSpeed() && (!location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond <= 2.5f) }))
        if (stage == BusRideStage.BOARD_PROMPT && prompt != stage) ask(stage, "Are you on the bus?", "Confirm to learn this ride’s travel time.", BOARD)
        if (stage == BusRideStage.ARRIVAL_PROMPT && prompt != stage) {
            locations.removeUpdates(this)
            ask(stage, "Have you arrived?", plan?.alight?.label.orEmpty(), ARRIVE)
        }
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) stopSelf()
        else if (coarseApproach) {
            gpsStart?.cancel()
            updateSampling(riding = false)
        }
    }

    private fun ask(stage: BusRideStage, title: String, detail: String, yes: String) {
        prompt = stage
        if (!notificationsAllowed(this) || notifications.getNotificationChannel(PROMPTS).importance == NotificationManager.IMPORTANCE_NONE) {
            stopSelf()
            return
        }
        try {
            notifications.notify(QUESTION, NotificationCompat.Builder(this, PROMPTS).setSmallIcon(R.drawable.ic_train)
                .setContentTitle(title).setContentText(detail).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .addAction(0, "Yes", action(yes)).addAction(0, "No", action(STOP)).setDeleteIntent(action(STOP))
                .setTimeoutAfter(5 * MINUTE).setOnlyAlertOnce(true).build())
        } catch (_: SecurityException) {
            stopSelf()
            return
        }
        alertExpiry?.cancel()
        alertExpiry = scope.launch { delay(5 * MINUTE); stopSelf() }
    }

    private fun save() {
        val sample = evidence?.confirmedSample() ?: return
        saving = true
        alertExpiry?.cancel()
        expiry?.cancel()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { BusTimingStore(FeatureStore(this@BusRideService)).save(sample) }
            } finally {
                stopSelf()
            }
        }
    }

    private fun display() {
        try { notifications.notify(STATUS, statusNotification()) } catch (_: SecurityException) { stopSelf() }
    }

    private fun statusNotification(): android.app.Notification {
        val open = PendingIntent.getActivity(this, STATUS, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_train).setContentTitle("Penelope · bus trip")
            .setContentText(if (evidence?.stage == BusRideStage.RIDING) "Watching for your stop" else "Checking for boarding near your stop")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open)
            .setOngoing(true).addAction(0, "Stop", action(STOP)).build()
    }

    private fun action(name: String) = PendingIntent.getService(this, name.hashCode(),
        Intent(this, BusRideService::class.java).setAction(name).putExtra(TOKEN, token),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    override fun onDestroy() {
        runCatching { locations.removeUpdates(this) }
        scope.cancel()
        notifications.cancel(STATUS)
        notifications.cancel(QUESTION)
        activeRide.value = null
        super.onDestroy()
    }

    companion object {
        private const val START = "start-bus-monitor"
        private const val STOP = "stop-bus-monitor"
        private const val BOARD = "confirm-bus-board"
        private const val ARRIVE = "confirm-bus-arrival"
        private const val PLAN = "plan"
        private const val TOKEN = "token"
        private const val CHANNEL = "bus-monitor"
        private const val PROMPTS = "bus-confirmation"
        private const val STATUS = 1920
        private const val QUESTION = 1921
        private const val MINUTE = 60_000L
        private val activeRide = MutableStateFlow<String?>(null)
        val active = activeRide.asStateFlow()

        fun inWindow(plan: BusStopTiming, now: Long): Boolean = plan.boardingAt - now in (-5 * MINUTE)..(20 * MINUTE)

        private fun canStart(context: Context, plan: BusStopTiming, now: Long) =
            inWindow(plan, now) && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                notificationsAllowed(context) && context.getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.GPS_PROVIDER)

        fun start(context: Context, plan: BusStopTiming): Boolean {
            if (activeRide.value != null || !canStart(context, plan, System.currentTimeMillis())) return false
            return runCatching {
                ContextCompat.startForegroundService(context, Intent(context, BusRideService::class.java).setAction(START)
                    .putExtra(PLAN, Json.encodeToString(plan)))
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) { context.stopService(Intent(context, BusRideService::class.java)) }
    }
}

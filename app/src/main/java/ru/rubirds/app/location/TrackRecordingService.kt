package ru.rubirds.app.location

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.rubirds.app.MainActivity
import ru.rubirds.app.R
import ru.rubirds.app.RuBirdsApp
import java.util.Locale

data class LiveTrackState(
    val activeCardId: String? = null,
    val isRecording: Boolean = false,
    val lastLat: Double? = null,
    val lastLon: Double? = null,
    val lastAccuracyM: Float? = null,
    val distanceKm: Double = 0.0,
    val acceptedPoints: Int = 0,
    val startedAtMs: Long = 0L,
)

class TrackRecordingService : Service(), LocationListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var locationManager: LocationManager? = null
    private var activeCardId: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val cardId = intent.getStringExtra(EXTRA_CARD_ID).orEmpty()
                if (cardId.isNotBlank()) {
                    activeCardId = cardId
                    _liveState.value = LiveTrackState(
                        activeCardId = cardId,
                        isRecording = true,
                        startedAtMs = System.currentTimeMillis(),
                    )
                    startForeground(NOTIF_ID, buildNotification("Поиск спутников GPS..."))
                    runCatching {
                        locationManager?.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            3000L,
                            5f,
                            this,
                        )
                    }
                    runCatching {
                        if (locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true) {
                            locationManager?.requestLocationUpdates(
                                LocationManager.NETWORK_PROVIDER,
                                8000L,
                                20f,
                                this,
                            )
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        runCatching {
                            if (locationManager?.isProviderEnabled(LocationManager.FUSED_PROVIDER) == true) {
                                locationManager?.requestLocationUpdates(
                                    LocationManager.FUSED_PROVIDER,
                                    4000L,
                                    10f,
                                    this,
                                )
                            }
                        }
                    }
                    runCatching {
                        val lm = locationManager
                        if (lm != null) {
                            val nowNs = android.os.SystemClock.elapsedRealtimeNanos()
                            val best = LocationFixSelector.lastKnownProviders(lm).mapNotNull { p ->
                                runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { it to LocationFixSelector.toCandidate(it, nowNs) }
                            }.filter { (_, c) -> LocationFixSelector.isAcceptable(c, 60_000L, 60f) }
                                .minByOrNull { (_, c) -> c.accuracyM }?.first
                            if (best != null) onLocationChanged(best)
                        }
                    }
                }
            }
            ACTION_STOP -> {
                stopTracking()
            }
        }
        return START_STICKY
    }

    override fun onLocationChanged(location: Location) {
        val cardId = activeCardId ?: return
        val app = application as? RuBirdsApp ?: return
        scope.launch {
            val bundleBefore = app.container.db.cardDao().getCardWithDetails(cardId)
            if (bundleBefore != null && !ru.rubirds.app.data.repository.isCardForToday(bundleBefore.card.dateIso)) {
                withContext(Dispatchers.Main) { stopTracking() }
                return@launch
            }
            val accepted = app.container.repository.appendTrackPoint(
                cardLocalId = cardId,
                lat = location.latitude,
                lon = location.longitude,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else 20f,
                speedMps = if (location.hasSpeed()) location.speed else 0f,
            )
            val bundle = app.container.db.cardDao().getCardWithDetails(cardId)
            val dist = bundle?.card?.routeLengthKm ?: _liveState.value.distanceKm
            val pts = bundle?.trackPoints?.size ?: _liveState.value.acceptedPoints
            if (accepted) {
                _liveState.value = _liveState.value.copy(
                    lastLat = location.latitude,
                    lastLon = location.longitude,
                    lastAccuracyM = if (location.hasAccuracy()) location.accuracy else null,
                    distanceKm = dist,
                    acceptedPoints = pts,
                )
            }
            val txt = String.format(Locale.US, "%.2f км · %d точек трека", dist, pts)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(txt))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    private fun stopTracking() {
        runCatching { locationManager?.removeUpdates(this) }
        _liveState.value = LiveTrackState()
        activeCardId = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { locationManager?.removeUpdates(this) }
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.track_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
            mgr.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RU-BIRDS: активный учёт")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "rubirds_track_channel"
        private const val NOTIF_ID = 4102
        const val ACTION_START = "ru.rubirds.app.TRACK_START"
        const val ACTION_STOP = "ru.rubirds.app.TRACK_STOP"
        const val EXTRA_CARD_ID = "card_local_id"

        private val _liveState = MutableStateFlow(LiveTrackState())
        val liveState: StateFlow<LiveTrackState> = _liveState.asStateFlow()

        fun start(context: Context, cardLocalId: String) {
            val intent = Intent(context, TrackRecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_CARD_ID, cardLocalId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TrackRecordingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}

package sk.skczplde.observer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class RadarMonitorService : Service(), LocationListener {

    private var locationManager: LocationManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private var toneGen: ToneGenerator? = null

    private var lastAlertedRadarKey: String? = null
    private var alertedOverSpeedForCurrent = false

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        try {
            toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
        } catch (_: Exception) {
        }
        thread {
            RadarDatabase.ensureLoaded(applicationContext)
            RadarWidgetProvider.updateWidgets(
                applicationContext,
                speedKmh = 0,
                hasGps = false,
                nearest = null,
                totalRadars = RadarDatabase.totalCount
            )
        }
        startGpsTracking()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        thread {
            RadarDatabase.ensureLoaded(applicationContext, forceReload = true)
            RadarWidgetProvider.updateWidgets(
                applicationContext,
                speedKmh = 0,
                hasGps = false,
                nearest = null,
                totalRadars = RadarDatabase.totalCount
            )
        }
        startGpsTracking()
        return START_STICKY
    }

    private fun playSoftChime(isOverSpeedWarning: Boolean) {
        try {
            val tg = toneGen ?: return
            if (!isOverSpeedWarning) {
                // Jemné dvojité "ding-ding" pri objavení radaru pred autom
                tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 140)
            } else {
                // Krátky vyšší dvoj-tón ak si nad limitom
                tg.startTone(ToneGenerator.TONE_PROP_ACK, 180)
            }
        } catch (_: Exception) {
        }
    }

    private fun startGpsTracking() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        if (locationManager == null) {
            locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        }

        try {
            locationManager?.removeUpdates(this)
            if (locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, this)
            }
            if (locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true) {
                locationManager?.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 5f, this)
            }
        } catch (_: SecurityException) {
        }
    }

    override fun onLocationChanged(location: Location) {
        val speedKmh = if (location.hasSpeed()) {
            (location.speed * 3.6f).roundToInt().coerceAtLeast(0)
        } else {
            0
        }

        val nearest = RadarDatabase.findNearestAhead(location, maxRadiusMeters = 800f)

        if (nearest != null) {
            val radarKey = "${nearest.radar.lat}_${nearest.radar.lon}"
            val limit = nearest.radar.maxSpeed
            val isOverSpeed = (limit > 0 && speedKmh > limit)

            if (radarKey != lastAlertedRadarKey) {
                lastAlertedRadarKey = radarKey
                alertedOverSpeedForCurrent = isOverSpeed
                playSoftChime(isOverSpeedWarning = isOverSpeed)
            } else if (isOverSpeed && !alertedOverSpeedForCurrent) {
                alertedOverSpeedForCurrent = true
                playSoftChime(isOverSpeedWarning = true)
            }
        } else {
            lastAlertedRadarKey = null
            alertedOverSpeedForCurrent = false
        }

        RadarWidgetProvider.updateWidgets(
            applicationContext,
            speedKmh = speedKmh,
            hasGps = true,
            nearest = nearest,
            totalRadars = RadarDatabase.totalCount
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    private fun startForegroundNotification() {
        val channelId = "skczplde_radar_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "SKCZPLDE Radar Observer", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = builder
            .setContentTitle("SKCZPLDE Observer")
            .setContentText("Offline databáza radarov aktívna")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(205, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(205, notification)
        }
    }

    override fun onDestroy() {
        try {
            locationManager?.removeUpdates(this)
        } catch (_: Exception) {
        }
        try {
            toneGen?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

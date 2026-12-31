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

    // Premenné pre plynulé zrýchľujúce pípanie (beží cez Handler nezávisle od 1s GPS)
    private var currentNearest: NearestRadarResult? = null
    private var currentSpeedMps: Float = 0f
    private var lastRadarKey: String? = null
    private var lastEffectiveDistance: Float = Float.MAX_VALUE
    private var lastBeepTimeMs: Long = 0L

    private val beepRunnable = object : Runnable {
        override fun run() {
            processProximityBeep()
            handler.postDelayed(this, 50L) // Kontrola každých 50 ms pre plynulé zrýchlenie a jednoliaty tón
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        try {
            toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
        } catch (_: Exception) {
        }
        handler.post(beepRunnable)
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

    private fun processProximityBeep() {
        val nearest = currentNearest ?: return
        val tg = toneGen ?: return

        val radarKey = "${nearest.radar.lat}_${nearest.radar.lon}"
        if (radarKey != lastRadarKey) {
            lastRadarKey = radarKey
            lastEffectiveDistance = Float.MAX_VALUE
        }

        // 1. Posun o 10 metrov skôr (kompenzácia oneskorenia GPS)
        val distance = (nearest.distanceMeters - 10f).coerceAtLeast(0f)

        // Pípame iba vtedy, ak sa k bodu približujeme (tolerancia 2m na kolísanie GPS)
        val isApproaching = distance <= lastEffectiveDistance + 2f
        lastEffectiveDistance = distance

        if (!isApproaching || distance <= 0f) {
            return
        }

        // 2. Režim Diaľnica (od 800 m) vs. Mesto (od 250 m)
        val speedKmh = currentSpeedMps * 3.6f
        val limit = nearest.radar.maxSpeed
        val isHighway = (speedKmh > 90f || limit > 90)
        val alertStartDistance = if (isHighway) 800f else 250f

        if (distance > alertStartDistance) {
            return
        }

        // 3. Dynamická zóna pre jednoliaty tón na konci (posledná cca 1.2 sekundy jazdy, min. 12 metrov)
        val solidToneDistance = (currentSpeedMps * 1.2f).coerceAtLeast(12f)
        val now = System.currentTimeMillis()

        try {
            if (distance <= solidToneDistance) {
                // Jednoliaty zvuk (prekrývajúce sa tóny každých 135 ms s dĺžkou 150 ms)
                if (now - lastBeepTimeMs >= 135L) {
                    tg.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                    lastBeepTimeMs = now
                }
            } else {
                // 4. Plynulé zrýchľovanie pípania (od 1100 ms na začiatku zóny po 85 ms pred jednoliatym tónom)
                val ratio = ((distance - solidToneDistance) / (alertStartDistance - solidToneDistance)).coerceIn(0f, 1f)
                val intervalMs = (85L + (ratio * 1015L)).toLong()

                if (now - lastBeepTimeMs >= intervalMs) {
                    tg.startTone(ToneGenerator.TONE_PROP_BEEP, 60)
                    lastBeepTimeMs = now
                }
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
        val speedMps = if (location.hasSpeed()) location.speed.coerceAtLeast(0f) else 0f
        val speedKmh = (speedMps * 3.6f).roundToInt().coerceAtLeast(0)

        // Hľadáme do 820m, aby po -10m posune bol čistý 800m limit na diaľnici
        val nearest = RadarDatabase.findNearestAhead(location, maxRadiusMeters = 820f)

        currentSpeedMps = speedMps
        currentNearest = nearest

        if (nearest == null) {
            lastRadarKey = null
            lastEffectiveDistance = Float.MAX_VALUE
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
            val ch = NotificationChannel(channelId, "SKCZPLDE Observer", NotificationManager.IMPORTANCE_LOW)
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
            .setContentText("Mýtne brány")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(205, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(205, notification)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(beepRunnable)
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

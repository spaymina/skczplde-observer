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
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class RadarMonitorService : Service(), LocationListener {

    private var locationManager: LocationManager? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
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
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

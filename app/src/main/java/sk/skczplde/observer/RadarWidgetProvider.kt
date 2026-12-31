package sk.skczplde.observer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.widget.RemoteViews

class RadarWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_REFRESH = "sk.skczplde.observer.ACTION_REFRESH"

        fun startServiceSafe(context: Context) {
            val intent = Intent(context, RadarMonitorService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        fun updateWidgets(
            context: Context,
            speedKmh: Int,
            hasGps: Boolean,
            nearest: NearestRadarResult?,
            totalRadars: Int
        ) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RadarWidgetProvider::class.java))
            if (ids.isEmpty()) return

            val views = RemoteViews(context.packageName, R.layout.radar_widget_layout)

            // 3. STĹPEC: Aktuálna rýchlosť
            views.setTextViewText(R.id.txt_current_speed, if (hasGps) "$speedKmh" else "--")
            views.setTextViewText(R.id.txt_gps_sats, if (hasGps) "GPS OK" else "Hľadám GPS")

            if (nearest != null) {
                val radar = nearest.radar
                // Posun o 10 metrov skôr pre presnejší odpočet
                val dist = (nearest.distanceMeters - 10).coerceAtLeast(0)
                val limit = radar.maxSpeed
                val isOverSpeed = (limit > 0 && speedKmh > limit)

                // 1. STĹPEC: Kamuflážny popisok a povolený limit
                views.setTextViewText(R.id.txt_radar_type, "MÝTO")
                views.setTextViewText(R.id.txt_speed_limit, if (limit > 0) "$limit" else "!")
                views.setTextColor(
                    R.id.txt_speed_limit,
                    if (isOverSpeed) Color.parseColor("#FF6B6B") else Color.parseColor("#FBBF24")
                )
                views.setTextViewText(R.id.txt_db_info, if (limit > 0) "LIMIT KM/H" else "POZOR")

                // 2. STĹPEC: Odpočítavanie vzdialenosti
                views.setTextViewText(R.id.txt_dist_label, "BRÁNA")
                views.setTextViewText(R.id.txt_distance, "${dist}m")
                views.setTextColor(
                    R.id.txt_distance,
                    if (isOverSpeed) Color.parseColor("#FF6B6B") else Color.parseColor("#38BDF8")
                )
                views.setTextViewText(
                    R.id.txt_direction_hint,
                    if (isOverSpeed) "SPOMAĽ!" else "V limite"
                )
                views.setTextColor(
                    R.id.txt_current_speed,
                    if (isOverSpeed) Color.parseColor("#FF6B6B") else Color.parseColor("#FFFFFF")
                )
            } else {
                // Pokojový režim (žiadny bod v dosahu)
                views.setTextViewText(R.id.txt_radar_type, "OBSERVER")
                views.setTextViewText(R.id.txt_speed_limit, "OK")
                views.setTextColor(R.id.txt_speed_limit, Color.parseColor("#4ADE80"))
                views.setTextViewText(
                    R.id.txt_db_info,
                    if (totalRadars > 0) "$totalRadars zón" else "SK•CZ•PL•DE"
                )

                views.setTextViewText(R.id.txt_dist_label, "MÝTO")
                views.setTextViewText(R.id.txt_distance, "---")
                views.setTextColor(R.id.txt_distance, Color.parseColor("#38BDF8"))
                views.setTextViewText(
                    R.id.txt_direction_hint,
                    if (hasGps) "Čistá cesta" else "Čakám na GPS"
                )
                views.setTextColor(R.id.txt_current_speed, Color.parseColor("#FFFFFF"))
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val clickIntent = Intent(context, RadarWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val pending = PendingIntent.getBroadcast(context, 1, clickIntent, flags)
            views.setOnClickPendingIntent(R.id.widget_root, pending)

            manager.updateAppWidget(ids, views)
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        startServiceSafe(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        startServiceSafe(context)
        updateWidgets(context, 0, hasGps = false, nearest = null, totalRadars = RadarDatabase.totalCount)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_REFRESH) {
            startServiceSafe(context)
        }
    }
}

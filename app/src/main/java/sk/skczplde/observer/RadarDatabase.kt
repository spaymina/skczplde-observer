package sk.skczplde.observer

import android.content.Context
import android.location.Location
import android.os.Environment
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

data class RadarPoint(
    val lat: Double,
    val lon: Double,
    val type: String,
    val maxSpeed: Int
)

data class NearestRadarResult(
    val radar: RadarPoint,
    val distanceMeters: Int
)

object RadarDatabase {

    private val grid = HashMap<Int, ArrayList<RadarPoint>>()

    @Volatile
    var totalCount: Int = 0
        private set

    @Volatile
    private var isLoaded = false

    fun getExternalDbFile(): File {
        val docsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val obrDir = File(docsDir, "OBR-DB")
        if (!obrDir.exists()) {
            obrDir.mkdirs()
        }
        return File(obrDir, "radars.json")
    }

    fun ensureLoaded(context: Context, forceReload: Boolean = false) {
        if (isLoaded && !forceReload) return
        synchronized(this) {
            if (isLoaded && !forceReload) return
            try {
                val externalFile = getExternalDbFile()

                // Ak súbor v Documents/OBR-DB/radars.json neexistuje alebo je prázdny, skopíruj ho z APK
                if (!externalFile.exists() || externalFile.length() < 50L) {
                    try {
                        context.assets.open("radars.json").use { input ->
                            externalFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                val jsonText = if (externalFile.exists() && externalFile.length() > 10L) {
                    externalFile.readText()
                } else {
                    context.assets.open("radars.json").bufferedReader().use { it.readText() }
                }

                val root = JSONObject(jsonText)
                val elements = root.optJSONArray("elements") ?: return

                grid.clear()
                var count = 0

                for (i in 0 until elements.length()) {
                    val obj = elements.optJSONObject(i) ?: continue
                    val center = obj.optJSONObject("center")
                    val lat = if (center != null) center.optDouble("lat", Double.NaN) else obj.optDouble("lat", Double.NaN)
                    val lon = if (center != null) center.optDouble("lon", Double.NaN) else obj.optDouble("lon", Double.NaN)
                    if (lat.isNaN() || lon.isNaN()) continue

                    val tags = obj.optJSONObject("tags")
                    val enforcement = tags?.optString("enforcement", "") ?: ""
                    val temporary = tags?.optString("temporary", "") ?: ""

                    val type = when {
                        enforcement == "traffic_signals" -> "SEMAFOR"
                        enforcement == "average_speed" -> "ÚSEK"
                        temporary == "yes" -> "HLIADKA"
                        else -> "RADAR"
                    }

                    val speedRaw = tags?.optString("maxspeed", "") ?: ""
                    val maxSpeed = speedRaw.filter { it.isDigit() }.toIntOrNull() ?: 0

                    val point = RadarPoint(lat, lon, type, maxSpeed)
                    val key = gridKey(lat, lon)
                    grid.getOrPut(key) { ArrayList() }.add(point)
                    count++
                }
                totalCount = count
                isLoaded = true
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun findNearestAhead(location: Location, maxRadiusMeters: Float = 800f): NearestRadarResult? {
        if (!isLoaded || totalCount == 0) return null

        val lat = location.latitude
        val lon = location.longitude
        val hasBearing = location.hasBearing() && location.speed > 2.0f
        val carBearing = if (hasBearing) location.bearing else -1f

        val baseLat = lat.toInt()
        val baseLon = lon.toInt()
        val distBuf = FloatArray(2)

        var bestRadar: RadarPoint? = null
        var bestDist = maxRadiusMeters

        for (dLat in -1..1) {
            for (dLon in -1..1) {
                val cell = grid[(baseLat + dLat) * 1000 + (baseLon + dLon)] ?: continue
                for (radar in cell) {
                    Location.distanceBetween(lat, lon, radar.lat, radar.lon, distBuf)
                    val dist = distBuf[0]
                    if (dist > bestDist) continue

                    if (hasBearing) {
                        val bearingToRadar = (distBuf[1] + 360f) % 360f
                        if (angleDiff(carBearing, bearingToRadar) > 85f) continue
                    }

                    bestDist = dist
                    bestRadar = radar
                }
            }
        }

        return bestRadar?.let { NearestRadarResult(it, bestDist.toInt()) }
    }

    private fun gridKey(lat: Double, lon: Double): Int {
        return lat.toInt() * 1000 + lon.toInt()
    }

    private fun angleDiff(a: Float, b: Float): Float {
        val diff = abs(a - b) % 360f
        return if (diff > 180f) 360f - diff else diff
    }
}

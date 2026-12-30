package sk.skczplde.observer

import android.content.Context
import android.location.Location
import org.json.JSONObject
import kotlin.math.abs

data class RadarPoint(
    val lat: Double,
    val lon: Double,
    val type: String,      // "RADAR", "SEMAFOR", "ÚSEK", "HLIADKA"
    val maxSpeed: Int,     // 0 ak nie je v OSM uvedené
    val direction: Float   // -1f ak sníma oba smery alebo smer chýba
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

    fun ensureLoaded(context: Context) {
        if (isLoaded) return
        synchronized(this) {
            if (isLoaded) return
            try {
                val jsonText = context.assets.open("radars.json").bufferedReader().use { it.readText() }
                val root = JSONObject(jsonText)
                val elements = root.optJSONArray("elements") ?: return
                var count = 0

                for (i in 0 until elements.length()) {
                    val obj = elements.optJSONObject(i) ?: continue
                    val lat = obj.optDouble("lat", Double.NaN)
                    val lon = obj.optDouble("lon", Double.NaN)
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

                    val dirRaw = tags?.optString("direction", "") ?: ""
                    val direction = parseDirection(dirRaw)

                    val point = RadarPoint(lat, lon, type, maxSpeed, direction)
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
                        // Radar musí byť pred autom (v kuželi ±70° od smeru jazdy)
                        if (angleDiff(carBearing, bearingToRadar) > 70f) continue

                        // Ak má radar známy smer snímania, nesmie mieriť presne do protismeru
                        if (radar.direction >= 0f) {
                            val oppositeCar = (carBearing + 180f) % 360f
                            val diffSame = angleDiff(radar.direction, carBearing)
                            val diffOpp = angleDiff(radar.direction, oppositeCar)
                            if (diffSame > 55f && diffOpp > 55f) continue
                        }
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

    private fun parseDirection(raw: String): Float {
        if (raw.isEmpty()) return -1f
        val first = raw.split(";", ",").firstOrNull()?.trim() ?: return -1f
        first.toFloatOrNull()?.let { return (it + 360f) % 360f }
        return when (first.uppercase()) {
            "N" -> 0f
            "NE" -> 45f
            "E" -> 90f
            "SE" -> 135f
            "S" -> 180f
            "SW" -> 225f
            "W" -> 270f
            "NW" -> 315f
            else -> -1f
        }
    }
}

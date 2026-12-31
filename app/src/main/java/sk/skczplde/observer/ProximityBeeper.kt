package sk.skczplde.observer

import android.media.AudioManager
import android.media.ToneGenerator

class ProximityBeeper {
    private val toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
    private var lastBeepTime = 0L
    private var lastRadarId: String? = null
    private var lastDistance = Float.MAX_VALUE

    /**
     * @param radarId unikátne ID alebo súradnice bodu (aby sa resetovalo sledovanie pri novom bode)
     * @param rawDistanceMeters reálna GPS vzdialenosť k bodu v metroch
     * @param speedMps aktuálna rýchlosť z GPS v m/s (location.speed)
     * @param limitKmh povolený rýchlostný limit bodu (0 ak nie je známy)
     */
    fun update(radarId: String, rawDistanceMeters: Float, speedMps: Float, limitKmh: Int) {
        // Ak ide o nový bod, resetujeme predchádzajúcu vzdialenosť
        if (radarId != lastRadarId) {
            lastRadarId = radarId
            lastDistance = Float.MAX_VALUE
        }

        // 1. Posun o 10 metrov skôr (kompenzácia oneskorenia GPS)
        val distance = (rawDistanceMeters - 10f).coerceAtLeast(0f)

        // Kontrola, či sa k bodu približujeme (ak sme ho už minuli a vzdialenosť rastie, nepípame)
        val isApproaching = distance <= lastDistance + 1.5f // +1.5m tolerancia pre drobné kolísanie GPS
        lastDistance = distance

        if (!isApproaching || distance <= 0f) {
            return
        }

        // 2. Určenie začiatku pípania: Diaľnica (800 m) vs. Mesto (250 m)
        val speedKmh = speedMps * 3.6f
        val isHighway = (speedKmh > 90f || limitKmh > 90)
        val alertStartDistance = if (isHighway) 800f else 250f

        if (distance > alertStartDistance) {
            return
        }

        // 3. Dynamická zóna pre jednoliaty zvuk na konci (cca posledná 1.2 s jazdy, min. 12 m)
        val solidToneDistance = (speedMps * 1.2f).coerceAtLeast(12f)
        val now = System.currentTimeMillis()

        if (distance <= solidToneDistance) {
            // Jednoliaty tón (opakuje sa každých 140 ms s 150 ms dĺžkou)
            if (now - lastBeepTime >= 140L) {
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                lastBeepTime = now
            }
        } else {
            // 4. Plynulé zrýchľovanie pípania (od 1100 ms na začiatku zóny po 90 ms pred jednoliatym tónom)
            val ratio = ((distance - solidToneDistance) / (alertStartDistance - solidToneDistance)).coerceIn(0f, 1f)
            val intervalMs = (90L + (ratio * 1010L)).toLong()

            if (now - lastBeepTime >= intervalMs) {
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 65)
                lastBeepTime = now
            }
        }
    }

    fun reset() {
        lastRadarId = null
        lastDistance = Float.MAX_VALUE
    }

    fun release() {
        try {
            toneGen.release()
        } catch (_: Exception) {
        }
    }
}

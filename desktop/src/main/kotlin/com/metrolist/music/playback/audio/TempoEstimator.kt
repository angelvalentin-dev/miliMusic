/**
 * miliMusic - Modo DJ: calcula el tempo (pulsaciones por minuto) de la canción que suena.
 * Lógica pura, sin Android, para poder probarla.
 */

package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Recibe muestras mono (-1 a 1). Cada 10 ms mide la energía de los graves, saca cuánto sube respecto a la ventana
 * anterior y, con los últimos 10 segundos, busca el retardo que más se repite (autocorrelación) entre 70 y 200 BPM.
 */
class TempoEstimator(sampleRate: Int) {
    private val lowPassK = (1.0 - exp(-2.0 * PI * LOW_PASS_HZ / sampleRate)).toFloat()
    private val windowSize = (sampleRate / 100).coerceAtLeast(1)
    private val flux = FloatArray(BUFFER)
    private var filled = 0
    private var pos = 0
    private var low = 0f
    private var windowCount = 0
    private var windowEnergy = 0.0
    private var previous = 0f
    private var windowsSinceEstimate = 0
    private var totalFrames = 0L

    /** Último resultado: BPM (0 si aún no se sabe) y qué tan claro es el ritmo (0 a 1). */
    var bpm: Float = 0f
        private set
    var confidence: Float = 0f
        private set

    private val recent = FloatArray(5)
    private var recentCount = 0

    /** Devuelve true cuando hay un resultado nuevo en [bpm] y [confidence]. */
    fun push(sample: Float): Boolean {
        low += (sample - low) * lowPassK
        windowEnergy += (low * low).toDouble()
        windowCount++
        if (windowCount < windowSize) return false

        val level = sqrt(windowEnergy / windowCount).toFloat()
        windowCount = 0
        windowEnergy = 0.0
        flux[pos] = max(0f, level - previous)
        previous = level
        pos = (pos + 1) % BUFFER
        if (filled < BUFFER) filled++
        totalFrames++

        windowsSinceEstimate++
        if (windowsSinceEstimate < ESTIMATE_EVERY) return false
        windowsSinceEstimate = 0
        return estimate()
    }

    fun reset() {
        flux.fill(0f)
        filled = 0
        pos = 0
        low = 0f
        windowCount = 0
        windowEnergy = 0.0
        previous = 0f
        windowsSinceEstimate = 0
        totalFrames = 0L
        bpm = 0f
        confidence = 0f
        recentCount = 0
    }

    /** Instante (ms desde que empezó a escuchar) del último dato recibido. */
    fun endTimeMs(): Double = (totalFrames - 1).coerceAtLeast(0L) * BeatGrid.FRAME_MS

    /**
     * Cuadrícula de tiempos y compases de lo que ha escuchado hasta ahora (usa el tempo ya calculado).
     * Nulo si aún no hay tempo o los golpes no son claros.
     */
    fun beatGrid(): BeatGrid? {
        if (bpm <= 0f || filled < MIN_FILLED) return null
        val n = filled
        val start = (pos - n + BUFFER) % BUFFER
        val x = FloatArray(n) { flux[(start + it) % BUFFER] }
        val grid = BeatGridFinder.find(x, endTimeMs(), bpm) ?: return null
        return if (grid.confidence >= BeatGrid.MIN_CONFIDENCE) grid else null
    }

    private fun estimate(): Boolean {
        if (filled < MIN_FILLED) return false
        val n = filled
        val x = FloatArray(n)
        val start = (pos - n + BUFFER) % BUFFER
        var mean = 0.0
        for (i in 0 until n) {
            x[i] = flux[(start + i) % BUFFER]
            mean += x[i]
        }
        mean /= n
        var variance = 0.0
        for (i in 0 until n) {
            x[i] = (x[i] - mean).toFloat()
            variance += (x[i] * x[i]).toDouble()
        }
        variance /= n
        if (variance < 1e-12) return false

        val r = DoubleArray(MAX_LAG + 2)
        for (lag in MIN_LAG - 1..MAX_LAG + 1) {
            var sum = 0.0
            for (i in lag until n) sum += (x[i] * x[i - lag]).toDouble()
            r[lag] = sum / (n - lag)
        }
        var best = MIN_LAG
        for (lag in MIN_LAG..MAX_LAG) if (r[lag] > r[best]) best = lag
        // Un tempo y su mitad se repiten casi igual de fuerte: se prefiere el retardo más corto si es casi igual de claro.
        while (best / 2 >= MIN_LAG && r[best / 2] >= 0.9 * r[best]) best /= 2
        var lag = best.toDouble()
        val denominator = r[best - 1] - 2 * r[best] + r[best + 1]
        if (denominator < 0) lag += 0.5 * (r[best - 1] - r[best + 1]) / denominator
        var value = 6000.0 / lag
        if (value > 175.0 && best * 2 <= MAX_LAG && r[best * 2] >= 0.8 * r[best]) value /= 2.0
        val clarity = (r[best] / variance).coerceIn(0.0, 1.0).toFloat()

        // Mediana de los últimos 5 resultados para que el número no salte.
        recent[recentCount % recent.size] = value.toFloat()
        recentCount++
        val count = minOf(recentCount, recent.size)
        val sorted = recent.copyOf(count).sorted()
        bpm = sorted[count / 2]
        confidence = clarity
        return true
    }

    private companion object {
        const val LOW_PASS_HZ = 150.0
        const val BUFFER = 1000 // 10 s
        const val MIN_FILLED = 500 // 5 s
        const val ESTIMATE_EVERY = 100 // 1 s
        const val MIN_LAG = 30 // 200 BPM
        const val MAX_LAG = 86 // 70 BPM
    }
}

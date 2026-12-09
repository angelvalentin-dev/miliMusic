/**
 * miliMusic - Detector de ritmo para el modo fiesta. Lógica pura (sin Android) para poder probarla.
 */

package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.exp

/**
 * Recibe muestras mono (-1 a 1) y avisa cuando suena un golpe de graves (bombo).
 * Compara la energía de los graves de cada 10 ms con el promedio del último segundo.
 * Nunca avisa más de una vez por [MIN_INTERVAL_MS]: así la linterna da como máximo unos 2 destellos por segundo,
 * por debajo del límite de 3 por segundo que se considera seguro para personas sensibles a las luces.
 */
class BeatDetector(private val sampleRate: Int) {
    private val lowPassK = (1.0 - exp(-2.0 * PI * LOW_PASS_HZ / sampleRate)).toFloat()
    private val windowSize = (sampleRate / 100).coerceAtLeast(1)
    private val history = FloatArray(HISTORY_WINDOWS)

    private var low = 0f
    private var windowCount = 0
    private var windowEnergy = 0.0
    private var historyCount = 0
    private var historyPos = 0
    private var historySum = 0.0
    private var windowsSinceBeat = MIN_INTERVAL_MS / 10

    /** Devuelve true en la muestra donde termina la ventana en la que se detectó un golpe. */
    fun push(sample: Float): Boolean {
        low += (sample - low) * lowPassK
        windowEnergy += (low * low).toDouble()
        windowCount++
        if (windowCount < windowSize) return false

        val energy = (windowEnergy / windowCount).toFloat()
        windowCount = 0
        windowEnergy = 0.0
        windowsSinceBeat++

        val average = if (historyCount > 0) (historySum / historyCount).toFloat() else 0f
        val beat =
            historyCount >= MIN_HISTORY_WINDOWS &&
                energy > MIN_ENERGY &&
                energy > average * THRESHOLD_RATIO &&
                windowsSinceBeat >= MIN_INTERVAL_MS / 10
        if (beat) windowsSinceBeat = 0

        if (historyCount == HISTORY_WINDOWS) historySum -= history[historyPos] else historyCount++
        history[historyPos] = energy
        historySum += energy
        historyPos = (historyPos + 1) % HISTORY_WINDOWS
        return beat
    }

    fun reset() {
        low = 0f
        windowCount = 0
        windowEnergy = 0.0
        historyCount = 0
        historyPos = 0
        historySum = 0.0
        windowsSinceBeat = MIN_INTERVAL_MS / 10
    }

    companion object {
        const val MIN_INTERVAL_MS = 400
        private const val LOW_PASS_HZ = 150.0
        private const val HISTORY_WINDOWS = 100
        private const val MIN_HISTORY_WINDOWS = 20
        private const val THRESHOLD_RATIO = 1.5f
        private const val MIN_ENERGY = 0.0005f
    }
}

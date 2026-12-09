/**
 * miliMusic - DJ real: la cuadrícula de tiempos y compases de una canción. Lógica pura (se prueba sin Android).
 *
 * A partir de los golpes de graves (cada 10 ms) y del tempo ya calculado, busca en qué momento caen los tiempos
 * (la fase) y cuál de cada 4 es el primero del compás (el que suele traer el bombo más fuerte).
 * Licensed under GPL-3.0
 */

package com.metrolist.music.playback.audio

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * [periodMs]: duración de un tiempo. [anchorMs]: instante de un primer tiempo de compás (en el reloj del analizador).
 * [confidence]: de 0 a 1, qué tan marcada es la cuadrícula.
 */
data class BeatGrid(
    val periodMs: Double,
    val anchorMs: Double,
    val confidence: Float,
    val beatsPerBar: Int = DjMixPlan.BEATS_PER_BAR,
) {
    val barMs: Double get() = periodMs * beatsPerBar

    /** Instante del primer tiempo de compás más cercano que no sea anterior a [timeMs]. */
    fun nextDownbeatAtOrAfter(timeMs: Double): Double {
        val k = Math.ceil((timeMs - anchorMs) / barMs - 1e-9)
        return anchorMs + k * barMs
    }

    /** Cuántos milisegundos faltan, contados desde [timeMs], para el siguiente primer tiempo de compás. */
    fun msToNextDownbeat(timeMs: Double): Double = nextDownbeatAtOrAfter(timeMs) - timeMs

    /** Dónde cae el primer tiempo de compás dentro de la canción: posición entre 0 y un compás, medida desde el inicio. */
    fun firstDownbeatInTrackMs(): Double {
        val m = anchorMs % barMs
        return if (m < 0) m + barMs else m
    }

    companion object {
        const val FRAME_MS = 10.0
        const val MIN_CONFIDENCE = 0.25f
    }
}

object BeatGridFinder {
    /**
     * [flux]: golpes de graves, un valor cada 10 ms, del más viejo al más nuevo. [endTimeMs]: instante (reloj del
     * analizador) del último valor. [bpm]: el tempo ya calculado. Devuelve nulo si no hay datos suficientes.
     */
    fun find(
        flux: FloatArray,
        endTimeMs: Double,
        bpm: Float,
        beatsPerBar: Int = DjMixPlan.BEATS_PER_BAR,
    ): BeatGrid? {
        if (bpm < 40f || bpm > 240f) return null
        val n = flux.size
        val period = 6000.0 / bpm // en cuadros de 10 ms
        if (n < period * beatsPerBar * 2) return null

        // 1) Fase: el desplazamiento (en cuadros, con medios cuadros) donde más golpes caen sobre los tiempos.
        var bestOffset = 0.0
        var bestSum = -1.0
        var total = 0.0
        var tries = 0
        var offset = 0.0
        while (offset < period) {
            val sum = combSum(flux, offset, period)
            total += sum
            tries++
            if (sum > bestSum) {
                bestSum = sum
                bestOffset = offset
            }
            offset += 0.5
        }
        val mean = if (tries > 0) total / tries else 0.0
        if (bestSum <= 0.0 || mean <= 0.0) return null
        val confidence = (((bestSum / mean) - 1.0) / 1.5).coerceIn(0.0, 1.0).toFloat()

        // 2) Compás: de cada [beatsPerBar] tiempos, el que acumula más fuerza es el primero.
        val perBeat = DoubleArray(beatsPerBar)
        var k = 0
        while (true) {
            val pos = bestOffset + k * period
            if (pos > n - 1) break
            perBeat[k % beatsPerBar] += sample(flux, pos)
            k++
        }
        var downbeatIndex = 0
        for (j in 1 until beatsPerBar) if (perBeat[j] > perBeat[downbeatIndex]) downbeatIndex = j

        val startTimeMs = endTimeMs - (n - 1) * BeatGrid.FRAME_MS
        val anchorFrame = bestOffset + downbeatIndex * period
        return BeatGrid(
            periodMs = period * BeatGrid.FRAME_MS,
            anchorMs = startTimeMs + anchorFrame * BeatGrid.FRAME_MS,
            confidence = confidence,
            beatsPerBar = beatsPerBar,
        )
    }

    private fun sample(
        flux: FloatArray,
        pos: Double,
    ): Double {
        // Un golpe puede caer entre dos cuadros: se toma el mayor de los dos vecinos.
        val i = floor(pos).toInt().coerceIn(0, flux.size - 1)
        val j = (i + 1).coerceAtMost(flux.size - 1)
        val frac = pos - floor(pos)
        return if (frac < 0.5) maxOf(flux[i].toDouble(), 0.5 * flux[j]) else maxOf(flux[j].toDouble(), 0.5 * flux[i])
    }

    private fun combSum(
        flux: FloatArray,
        offset: Double,
        period: Double,
    ): Double {
        var sum = 0.0
        var pos = offset
        while (pos <= flux.size - 1) {
            sum += sample(flux, pos)
            pos += period
        }
        return sum
    }

    internal fun roundFrames(value: Double): Int = value.roundToInt()
}

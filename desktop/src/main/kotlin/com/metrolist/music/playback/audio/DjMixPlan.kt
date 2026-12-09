/**
 * miliMusic - Modo DJ: cuánto dura cada mezcla. Lógica pura (se prueba sin Android).
 *  - Con tempo conocido, la mezcla dura un número de tiempos y, si se pide, se ajusta a compases completos (4 tiempos).
 *  - En canciones cortas la mezcla se acorta para no comerse media canción.
 *  - Sin tempo (o con la música inteligente apagada) se usa la duración fija.
 * Licensed under GPL-3.0
 */

package com.metrolist.music.playback.audio

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

object DjMixPlan {
    /** Tiempos por compás. */
    const val BEATS_PER_BAR = 4

    /** En canciones cortas la mezcla no pasa de esta parte de la canción. */
    const val SHORT_SONG_FRACTION = 5L

    const val MIN_FADE_MS = 1_000L

    fun tempoKnown(
        bpm: Float,
        confidence: Float,
    ): Boolean = bpm in 60f..200f && confidence >= 0.25f

    fun fadeLengthMs(
        bpm: Float,
        confidence: Float,
        beats: Int,
        minMs: Long,
        maxMs: Long,
        fallbackMs: Long,
        smart: Boolean,
        snapBars: Boolean,
        shortCap: Boolean,
        durationMs: Long,
    ): Long {
        val high = maxOf(minMs, maxMs)
        val useTempo = smart && tempoKnown(bpm, confidence)
        var length = if (useTempo) (beats * 60_000f / bpm).toLong() else fallbackMs
        if (useTempo && snapBars) {
            val barMs = BEATS_PER_BAR * 60_000.0 / bpm
            var bars = maxOf(1L, (length / barMs).roundToLong())
            val lowBars = ceil(minMs / barMs).toLong().coerceAtLeast(1L)
            val highBars = floor(high / barMs).toLong()
            if (lowBars <= highBars) bars = bars.coerceIn(lowBars, highBars)
            length = (bars * barMs).roundToLong()
        }
        length = length.coerceIn(minMs, high)
        if (smart && shortCap && durationMs > 0L) {
            length = minOf(length, maxOf(MIN_FADE_MS, durationMs / SHORT_SONG_FRACTION))
        }
        return length
    }
}

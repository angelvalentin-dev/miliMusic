/**
 * miliMusic - DJ real: cuadrar la entrada de la canción siguiente con la que sale. Lógica pura (se prueba sin Android).
 *  - Cuándo empezar la mezcla para que caiga justo en el primer tiempo de un compás de la canción que sale.
 *  - Cuánto acelerar o frenar la que entra para que lleve el mismo tempo.
 *  - Desde dónde arrancar la que entra para que su primer tiempo de compás coincida con el de la que sale.
 * Licensed under GPL-3.0
 */

package com.metrolist.music.playback.audio

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

object DjSync {
    /** Lo más que se acelera o frena la canción que entra (en %), para que no suene raro. */
    const val DEFAULT_MAX_STRETCH_PCT = 6

    /** Cuánto antes de lo previsto se empieza a buscar el primer tiempo (para alcanzar uno antes del final). */
    fun searchWindowMs(bpm: Float): Long = (DjMixPlan.BEATS_PER_BAR * 60_000.0 / bpm).roundToLong()

    data class AlignedStart(
        val delayMs: Long,
        val fadeMs: Long,
    )

    /**
     * Decide cuándo empezar la mezcla para que arranque justo en un primer tiempo de compás.
     * [toNextDownbeatMs]: cuánto falta (en tiempo real) para el próximo primer tiempo. [barMs]: duración de un compás
     * (en tiempo real). [remainingMs]: cuánto falta para que termine la canción. [fadeMs]: duración pedida de la mezcla.
     * Devuelve nulo si no se puede alinear sin comerse demasiado de la mezcla (se empieza ya, sin alinear).
     */
    fun alignedStart(
        toNextDownbeatMs: Double,
        barMs: Double,
        remainingMs: Long,
        fadeMs: Long,
    ): AlignedStart? {
        if (barMs <= 0.0 || toNextDownbeatMs < 0.0 || fadeMs <= 0L) return null
        // El último primer tiempo con tiempo para toda la mezcla.
        val slack = remainingMs - fadeMs - toNextDownbeatMs
        val delay =
            if (slack >= 0.0) {
                toNextDownbeatMs + floor(slack / barMs) * barMs
            } else {
                toNextDownbeatMs
            }
        val lengthLeft = remainingMs - delay.roundToLong()
        // Si ya casi no queda canción, la mezcla se acorta; si quedaría menos de la mitad, no se alinea.
        if (lengthLeft < DjMixPlan.MIN_FADE_MS || lengthLeft < fadeMs / 2) return null
        return AlignedStart(delay.roundToLong().coerceAtLeast(0L), minOf(fadeMs, lengthLeft))
    }

    /**
     * Velocidad para la canción que entra: tempo de la que sale / tempo de la que entra, aceptando que una vaya al doble o
     * a la mitad de la otra. Nulo si ya van igual (menos de 0,3 %) o si el cambio pasa de [maxPct].
     */
    fun tempoRatio(
        outBpm: Float,
        inBpm: Float,
        maxPct: Int = DEFAULT_MAX_STRETCH_PCT,
    ): Float? {
        if (outBpm !in 55f..210f || inBpm !in 55f..210f) return null
        val candidates = listOf(inBpm, inBpm * 2f, inBpm / 2f)
        val best = candidates.minByOrNull { abs(it - outBpm) } ?: return null
        val ratio = outBpm / best
        val limit = maxPct / 100f
        if (abs(ratio - 1f) < 0.003f || abs(ratio - 1f) > limit) return null
        return ratio
    }

    /**
     * Posición de arranque de la canción que entra: su primer tiempo de compás (el más cercano al inicio), para que
     * coincida con el de la que sale. Se salta como mucho un compás de la introducción. 0 si no se conoce.
     * [speed] es la velocidad con que va a sonar (el compás real dura barMs / speed, pero la posición se mide en la canción).
     */
    fun incomingStartMs(
        firstDownbeatMs: Double,
        barMs: Double,
        introSkipMs: Long,
    ): Long {
        if (barMs <= 0.0 || firstDownbeatMs < 0.0) return 0L
        val inFirstBar = firstDownbeatMs % barMs
        // Si la primera pulsación está pasada de un compás, se arranca en el primer tiempo del primer compás completo.
        val start = inFirstBar.roundToLong()
        return if (start > introSkipMs) 0L else start
    }
}

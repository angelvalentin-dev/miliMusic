/**
 * miliMusic - Modo DJ: curvas de la mezcla entre dos canciones.
 */

package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object DjMixCurves {
    /** Curva original de la transición suave (cuadrática). */
    const val CLASSIC = -1
    const val EQUAL_POWER = 1
    const val LINEAR = 2
    const val SWAP = 3

    /** Cambio suave en forma de S: despacio al principio y al final, más rápido en medio. */
    const val COSINE = 4

    /** Corte rápido: casi no se superponen, para ritmos marcados. */
    const val QUICK_CUT = 5

    /** Entrada lenta: la nueva sube poco a poco mientras la anterior se va con potencia constante. */
    const val SLOW_IN = 6

    fun fadeIn(progress: Float, mode: Int): Float =
        when (mode) {
            EQUAL_POWER -> sin(progress * PI.toFloat() / 2f)
            LINEAR -> progress
            SWAP -> smooth((progress - 0.25f) / 0.4f)
            COSINE -> (1f - cos(progress * PI.toFloat())) / 2f
            QUICK_CUT -> smooth((progress - 0.4f) / 0.6f)
            SLOW_IN -> Math.pow(progress.toDouble(), 1.6).toFloat()
            else -> 1.0f - (1.0f - progress) * (1.0f - progress)
        }

    fun fadeOut(progress: Float, mode: Int): Float =
        when (mode) {
            EQUAL_POWER -> cos(progress * PI.toFloat() / 2f)
            LINEAR -> 1f - progress
            SWAP -> 1f - smooth((progress - 0.45f) / 0.4f)
            COSINE -> (1f + cos(progress * PI.toFloat())) / 2f
            QUICK_CUT -> 1f - smooth(progress / 0.6f)
            SLOW_IN -> cos(progress * PI.toFloat() / 2f)
            else -> (1.0f - progress) * (1.0f - progress)
        }

    private fun smooth(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

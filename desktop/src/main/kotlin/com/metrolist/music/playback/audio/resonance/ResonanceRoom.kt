package com.metrolist.music.playback.audio.resonance

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Materiales de las superficies de la sala con su coeficiente de absorción en 9 bandas de octava
 * (31,25 / 62,5 / 125 / 250 / 500 / 1000 / 2000 / 4000 / 8000 Hz). Valores de room_effects_utils.cc de Resonance Audio.
 */
enum class ResonanceMaterial(internal val absorption: DoubleArray) {
    TRANSPARENT(doubleArrayOf(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0)),
    ACOUSTIC_CEILING_TILES(doubleArrayOf(0.672, 0.675, 0.7, 0.66, 0.72, 0.92, 0.88, 0.75, 1.0)),
    BRICK_BARE(doubleArrayOf(0.03, 0.03, 0.03, 0.03, 0.03, 0.04, 0.05, 0.07, 0.14)),
    BRICK_PAINTED(doubleArrayOf(0.006, 0.007, 0.01, 0.01, 0.02, 0.02, 0.02, 0.03, 0.06)),
    CONCRETE_BLOCK_COARSE(doubleArrayOf(0.36, 0.36, 0.36, 0.44, 0.31, 0.29, 0.39, 0.25, 0.5)),
    CONCRETE_BLOCK_PAINTED(doubleArrayOf(0.092, 0.09, 0.1, 0.05, 0.06, 0.07, 0.09, 0.08, 0.16)),
    CURTAIN_HEAVY(doubleArrayOf(0.073, 0.106, 0.14, 0.35, 0.55, 0.72, 0.7, 0.65, 1.0)),
    FIBER_GLASS_INSULATION(doubleArrayOf(0.193, 0.22, 0.22, 0.82, 0.99, 0.99, 0.99, 0.99, 1.0)),
    GLASS_THIN(doubleArrayOf(0.18, 0.169, 0.18, 0.06, 0.04, 0.03, 0.02, 0.02, 0.04)),
    GLASS_THICK(doubleArrayOf(0.35, 0.35, 0.35, 0.25, 0.18, 0.12, 0.07, 0.04, 0.08)),
    GRASS(doubleArrayOf(0.05, 0.05, 0.15, 0.25, 0.4, 0.55, 0.6, 0.6, 0.6)),
    LINOLEUM_ON_CONCRETE(doubleArrayOf(0.02, 0.02, 0.02, 0.03, 0.03, 0.03, 0.03, 0.02, 0.04)),
    MARBLE(doubleArrayOf(0.01, 0.01, 0.01, 0.01, 0.01, 0.01, 0.02, 0.02, 0.04)),
    METAL(doubleArrayOf(0.03, 0.035, 0.04, 0.04, 0.05, 0.05, 0.05, 0.07, 0.09)),
    PARQUET_ON_CONCRETE(doubleArrayOf(0.028, 0.03, 0.04, 0.04, 0.07, 0.06, 0.06, 0.07, 0.14)),
    PLASTER_ROUGH(doubleArrayOf(0.017, 0.018, 0.02, 0.03, 0.04, 0.05, 0.04, 0.03, 0.06)),
    PLASTER_SMOOTH(doubleArrayOf(0.011, 0.012, 0.013, 0.015, 0.02, 0.03, 0.04, 0.05, 0.1)),
    PLYWOOD_PANEL(doubleArrayOf(0.4, 0.34, 0.28, 0.22, 0.17, 0.09, 0.1, 0.11, 0.22)),
    POLISHED_CONCRETE_OR_TILE(doubleArrayOf(0.008, 0.008, 0.01, 0.01, 0.015, 0.02, 0.02, 0.02, 0.04)),
    SHEETROCK(doubleArrayOf(0.29, 0.279, 0.29, 0.1, 0.05, 0.04, 0.07, 0.09, 0.18)),
    WATER_OR_ICE_SURFACE(doubleArrayOf(0.006, 0.006, 0.008, 0.008, 0.013, 0.015, 0.02, 0.025, 0.05)),
    WOOD_CEILING(doubleArrayOf(0.15, 0.147, 0.15, 0.11, 0.1, 0.07, 0.06, 0.07, 0.14)),
    WOOD_PANEL(doubleArrayOf(0.28, 0.28, 0.28, 0.22, 0.17, 0.09, 0.1, 0.11, 0.22)),
    UNIFORM(doubleArrayOf(0.5, 0.5, 0.5, 0.5, 0.5, 0.5, 0.5, 0.5, 0.5)),
    ;
}

/**
 * Sala en forma de caja de zapatos (ancho, alto y fondo en metros) con un material para las cuatro paredes, uno para
 * el suelo y uno para el techo. El oyente está en el centro. De aquí salen, como en Resonance Audio, los tiempos de
 * reverberación por banda (fórmula de Eyring con absorción del aire) y los coeficientes de las seis primeras
 * reflexiones.
 */
data class ResonanceRoom(
    val width: Float,
    val height: Float,
    val depth: Float,
    val walls: ResonanceMaterial,
    val floor: ResonanceMaterial,
    val ceiling: ResonanceMaterial,
) {
    /** Materiales por superficie en el orden de Resonance: izquierda, derecha, suelo, techo, frente, fondo. */
    internal fun surfaceMaterials(): Array<ResonanceMaterial> = arrayOf(walls, walls, floor, ceiling, walls, walls)

    private fun surfaceAreas(): DoubleArray {
        val leftRight = height.toDouble() * depth
        val topBottom = width.toDouble() * depth
        val frontBack = width.toDouble() * height
        return doubleArrayOf(leftRight, leftRight, topBottom, topBottom, frontBack, frontBack)
    }

    /** RT60 en segundos para cada una de las 9 bandas de octava (Eyring), sin ajustes del usuario. */
    internal fun rt60Values(): DoubleArray {
        val out = DoubleArray(BANDS)
        val volume = width.toDouble() * height * depth
        if (volume < 1e-7) return out
        val areas = surfaceAreas()
        val totalArea = areas.sum()
        val materials = surfaceMaterials()
        for (band in 0 until BANDS) {
            var absorbing = 0.0
            for (surface in 0 until 6) absorbing += materials[surface].absorption[band] * areas[surface]
            val mean = min(absorbing / totalArea, 1.0)
            val denominator = -totalArea * ln(1.0 - mean) + 4.0 * AIR_ABSORPTION[band] * volume
            // Con absorción total (log de cero) el denominador es infinito y el tiempo es cero.
            out[band] = if (mean >= 1.0 || denominator.isInfinite() || denominator <= 0.0) 0.0 else EYRING * volume / denominator
        }
        return out
    }

    /**
     * Pre-retardo sugerido de la reverberación, en milisegundos: lo que tarda el sonido en recorrer el camino libre medio
     * de la sala (4 × volumen / superficie). Una sala grande tarda más en devolver el eco y por eso se siente más grande.
     */
    fun suggestedPreDelayMs(): Double {
        val volume = width.toDouble() * height * depth
        val areas = surfaceAreas()
        val area = areas.sum()
        if (volume < 1e-7 || area < 1e-7) return 0.0
        val meanFreePath = 4.0 * volume / area
        return (meanFreePath / SPEED_OF_SOUND * 1000.0).coerceIn(0.0, MAX_SUGGESTED_PRE_DELAY_MS)
    }

    /** Coeficiente de reflexión de cada superficie, promediando las bandas de 500 Hz, 1 kHz y 2 kHz. */
    internal fun reflectionCoefficients(): DoubleArray {
        val materials = surfaceMaterials()
        return DoubleArray(6) { surface ->
            val a = materials[surface].absorption
            val average = (a[4] + a[5] + a[6]) / 3.0
            min(1.0, sqrt(1.0 - average))
        }
    }

    companion object {
        const val BANDS = 9
        private const val EYRING = 0.161
        private const val SPEED_OF_SOUND = 343.0
        const val MAX_SUGGESTED_PRE_DELAY_MS = 90.0
        private val AIR_ABSORPTION = doubleArrayOf(0.0006, 0.0006, 0.0007, 0.0008, 0.0010, 0.0015, 0.0026, 0.0060, 0.0207)
    }
}

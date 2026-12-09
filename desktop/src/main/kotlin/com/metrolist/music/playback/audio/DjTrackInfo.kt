/**
 * miliMusic - DJ real: lo que se sabe del ritmo de una canción (tempo y dónde cae el primer compás). Se guarda para
 * conocer la canción antes de mezclarla la próxima vez. Lógica pura de codificación (se prueba sin Android).
 * Licensed under GPL-3.0
 */

package com.metrolist.music.playback.audio

data class DjTrackInfo(
    val bpm: Float,
    /** Posición (ms) del primer tiempo de compás, entre 0 y un compás. */
    val firstDownbeatMs: Double,
    val barMs: Double,
    val confidence: Float,
    val savedAtMs: Long,
) {
    fun encode(): String = listOf(bpm, firstDownbeatMs, barMs, confidence, savedAtMs).joinToString("|")

    companion object {
        fun decode(text: String?): DjTrackInfo? {
            val p = text?.split('|') ?: return null
            if (p.size != 5) return null
            val info =
                runCatching { DjTrackInfo(p[0].toFloat(), p[1].toDouble(), p[2].toDouble(), p[3].toFloat(), p[4].toLong()) }
                    .getOrNull() ?: return null
            return if (info.bpm in 40f..240f && info.barMs > 0.0 && info.firstDownbeatMs >= 0.0) info else null
        }

        /** Conserva las [max] más recientes. */
        fun prune(
            all: Map<String, DjTrackInfo>,
            max: Int,
        ): Map<String, DjTrackInfo> =
            if (all.size <= max) all else all.entries.sortedByDescending { it.value.savedAtMs }.take(max).associate { it.key to it.value }
    }
}

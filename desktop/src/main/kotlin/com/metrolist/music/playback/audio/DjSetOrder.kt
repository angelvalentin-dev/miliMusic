/**
 * miliMusic - DJ real: ordena las canciones que vienen como un set de DJ (de tempo parecido una tras otra). Lógica pura.
 * Solo se mueven las canciones de las que ya se conoce el tempo; las demás se quedan en su lugar.
 * Licensed under GPL-3.0
 */

package com.metrolist.music.playback.audio

import kotlin.math.abs

object DjSetOrder {
    /** Distancia entre dos tempos contando que uno puede ir al doble o a la mitad del otro. */
    fun distance(
        a: Float,
        b: Float,
    ): Float = minOf(abs(a - b), abs(a * 2f - b), abs(a / 2f - b))

    /**
     * Devuelve el nuevo orden de [bpms] (índices). Las posiciones con tempo desconocido (nulo) no cambian. Las conocidas se
     * encadenan: la siguiente es la de tempo más cercano a la anterior; si hay empate, la que venía antes.
     * [startBpm] es el tempo de la canción que suena justo antes (si se sabe). [maxJump]: si el siguiente salto sería
     * mayor, se prefiere conservar el orden original de ese tramo.
     */
    fun order(
        bpms: List<Float?>,
        startBpm: Float? = null,
        maxJump: Float = 25f,
    ): List<Int> {
        val known = bpms.indices.filter { bpms[it] != null }
        if (known.size < 3) return bpms.indices.toList()
        val remaining = known.toMutableList()
        val chain = ArrayList<Int>(known.size)
        var current = startBpm
        while (remaining.isNotEmpty()) {
            val next =
                if (current == null) {
                    remaining.first()
                } else {
                    remaining.minWithOrNull(compareBy<Int> { distance(current!!, bpms[it]!!) }.thenBy { it })!!
                }
            // Si ni la más cercana está dentro del salto permitido, se sigue con la primera en el orden original.
            val chosen = if (current != null && distance(current!!, bpms[next]!!) > maxJump) remaining.first() else next
            remaining.remove(chosen)
            chain.add(chosen)
            current = bpms[chosen]
        }
        val out = bpms.indices.toMutableList()
        for ((slot, original) in known.withIndex()) out[original] = chain[slot]
        return out
    }
}

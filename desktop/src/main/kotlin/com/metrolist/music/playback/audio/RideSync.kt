package com.metrolist.music.playback.audio

import java.util.concurrent.ConcurrentLinkedQueue

/**
 * miliMusic - Puente entre el motor 8D y "Escuchar juntos" para los juegos mecánicos.
 *
 * Anfitrión: el motor deja aquí la posición actual de cada capa del juego y los sonidos sueltos al azar que dispara
 * (crujidos, golpes, chispas...). Invitado: el motor lee de aquí la posición del anfitrión en lugar de calcular su
 * propio recorrido, y reproduce los mismos sonidos sueltos. Así los dos oyen el mismo juego, moviéndose igual.
 * Es un objeto simple porque el motor corre en el hilo de audio y no puede esperar por nada.
 */
object RideSync {
    /** Igual que MAX_BANDS del motor (su companion es privado). */
    private const val MAX_LAYERS = 8
    private const val REMOTE_FRESH_MS = 1_500L
    private const val MAX_QUEUED_SFX = 32

    // ---- Anfitrión: el motor escribe, SharedAudioManager lee.
    /** Verdadero mientras este teléfono es anfitrión y comparte su audio. */
    @Volatile
    var hosting = false

    /** Capas del juego publicadas (0 = no hay juego sonando). */
    @Volatile
    var outLayers = 0

    /** Por capa: derecha, delante, arriba, distancia. */
    val outPose = DoubleArray(MAX_LAYERS * 4)
    private val outSfx = ConcurrentLinkedQueue<Long>()

    // ---- Invitado: SharedAudioManager escribe, el motor lee.
    @Volatile
    var remoteLayers = 0
    val remotePose = DoubleArray(MAX_LAYERS * 4)

    @Volatile
    private var remoteAt = 0L
    private val inSfx = ConcurrentLinkedQueue<Long>()

    /** Verdadero si el invitado debe seguir el juego del anfitrión (llegó posición hace menos de 1,5 s). */
    fun isRemoteFresh(): Boolean =
        remoteLayers > 0 && System.currentTimeMillis() - remoteAt <= REMOTE_FRESH_MS

    fun setRemote(layers: Int, values: DoubleArray) {
        val n = layers.coerceIn(0, MAX_LAYERS)
        val count = minOf(n * 4, values.size)
        for (i in 0 until count) remotePose[i] = values[i]
        remoteLayers = count / 4
        remoteAt = System.currentTimeMillis()
    }

    fun clearRemote() {
        remoteLayers = 0
        inSfx.clear()
    }

    fun publishPose(layers: Int) {
        outLayers = layers.coerceIn(0, MAX_LAYERS)
    }

    fun clearOut() {
        outLayers = 0
        outSfx.clear()
    }

    // ---- Sonidos sueltos (se codifican en un Long: tipo y fuerza).
    fun publishSfx(kind: Int, intensity: Double) {
        if (!hosting || outSfx.size >= MAX_QUEUED_SFX) return
        outSfx.add(encode(kind, intensity))
    }

    /** Saca los sonidos sueltos del anfitrión pendientes de enviar. */
    inline fun drainOut(block: (kind: Int, intensity: Double) -> Unit) {
        while (true) {
            val value = pollOut() ?: return
            block(kindOf(value), intensityOf(value))
        }
    }

    fun pollOut(): Long? = outSfx.poll()

    fun pushRemoteSfx(kind: Int, intensity: Double) {
        if (inSfx.size >= MAX_QUEUED_SFX) return
        inSfx.add(encode(kind, intensity))
    }

    fun pollRemoteSfx(): Long? = inSfx.poll()

    fun encode(kind: Int, intensity: Double): Long =
        (kind.toLong() shl 32) or (intensity.coerceIn(0.0, 3.0) * 1000.0).toLong()

    fun kindOf(value: Long): Int = (value ushr 32).toInt()

    fun intensityOf(value: Long): Double = (value and 0xFFFFFFFFL).toDouble() / 1000.0
}

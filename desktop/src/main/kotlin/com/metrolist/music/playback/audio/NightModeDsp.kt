/**
 * miliMusic - Modo noche: comprime el volumen para que los pasajes fuertes no sobresalten y los suaves se oigan.
 * Lógica pura (se prueba sin Android).
 */

package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** Estado que lee el procesador de audio; MusicService lo mantiene al día con los ajustes. */
object NightModeState {
    @Volatile var enabled: Boolean = false

    /** 0 a 100: cuánto se comprime el volumen. */
    @Volatile var strength: Int = 50

    /** 0 = no tocar los graves, 1 = suavizarlos, 2 = suavizarlos más. */
    @Volatile var bassSoften: Int = 1

    @Volatile var scheduleEnabled: Boolean = false

    /** Hora de inicio y de fin del horario (0 a 23). */
    @Volatile var startHour: Int = 22

    @Volatile var endHour: Int = 7

    @Volatile private var cachedAtMs: Long = 0L

    @Volatile private var cachedInWindow: Boolean = true

    /** ¿Hay que comprimir ahora? Con horario, se mira la hora como mucho cada 30 segundos. */
    fun isActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!enabled) return false
        if (!scheduleEnabled) return true
        if (nowMs < cachedAtMs || nowMs - cachedAtMs > 30_000L) {
            val now = java.time.LocalTime.now()
            cachedInWindow = NightModeLogic.inWindow(now.hour, startHour, endHour)
            cachedAtMs = nowMs
        }
        return cachedInWindow
    }
}

object NightModeLogic {
    /** Horario por horas enteras; si el inicio es mayor que el fin cruza la medianoche (22 a 7). */
    fun inWindow(
        hour: Int,
        start: Int,
        end: Int,
    ): Boolean =
        when {
            start == end -> true
            start < end -> hour in start until end
            else -> hour >= start || hour < end
        }

    /** Reducción de graves según el nivel elegido (0 a 2): parte de los graves que se quita. */
    fun bassCut(level: Int): Float =
        when (level) {
            1 -> 0.35f
            2 -> 0.6f
            else -> 0f
        }
}

/**
 * Compresor estéreo con una sola ganancia para los dos canales (así la imagen estéreo no se mueve).
 * La ganancia se calcula cada pocos fotogramas y se suaviza, para que sea barato y no tenga saltos.
 */
class NightCompressor(sampleRate: Int) {
    private val attack = (1.0 - exp(-1.0 / (0.010 * sampleRate))).toFloat()
    private val release = (1.0 - exp(-1.0 / (0.250 * sampleRate))).toFloat()
    private val smooth = (1.0 - exp(-1.0 / (0.020 * sampleRate))).toFloat()
    private val bassK = (1.0 - exp(-2.0 * PI * BASS_HZ / sampleRate)).toFloat()

    private var env = 0f
    private var gain = 1f
    private var target = 1f
    private var counter = 0
    private var bassL = 0f
    private var bassR = 0f

    private var lastStrength = -1f
    private var thresholdDb = -20f
    private var ratio = 4f
    private var makeupDb = 0f

    /** Devuelve (izquierda, derecha) ya procesadas; [strength] y [bassCut] van de 0 a 1. */
    fun process(
        left: Float,
        right: Float,
        strength: Float,
        bassCut: Float,
        out: FloatArray,
    ) {
        if (strength != lastStrength) updateCurve(strength)

        bassL += (left - bassL) * bassK
        bassR += (right - bassR) * bassK
        val l = left - bassCut * bassL
        val r = right - bassCut * bassR

        val detect = max(abs(l), abs(r))
        env += (detect - env) * (if (detect > env) attack else release)
        if (counter <= 0) {
            counter = BLOCK
            target = gainFor(env)
        } else {
            counter--
        }
        gain += (target - gain) * smooth

        out[0] = (l * gain).coerceIn(-1f, 1f)
        out[1] = (r * gain).coerceIn(-1f, 1f)
    }

    fun reset() {
        env = 0f
        gain = 1f
        target = 1f
        counter = 0
        bassL = 0f
        bassR = 0f
    }

    private fun updateCurve(strength: Float) {
        val s = strength.coerceIn(0f, 1f)
        lastStrength = strength
        thresholdDb = -10f - 20f * s
        ratio = 2f + 6f * s
        // Se recupera la mitad de lo que se baja en el umbral, para que lo suave se oiga sin subir de más.
        makeupDb = -thresholdDb * (1f - 1f / ratio) * 0.5f
    }

    private fun gainFor(level: Float): Float {
        val db = 20f * log10(level.coerceAtLeast(MIN_LEVEL))
        val reductionDb = if (db > thresholdDb) (1f - 1f / ratio) * (db - thresholdDb) else 0f
        return 10f.pow((makeupDb - reductionDb) / 20f)
    }

    private companion object {
        const val BLOCK = 16
        const val BASS_HZ = 120.0
        const val MIN_LEVEL = 0.000001f
    }
}

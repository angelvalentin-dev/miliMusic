package com.metrolist.music.eq.audio

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Limitador de picos con anticipación (lookahead), última etapa del motor de audio.
 *
 * En vez de bajar la ganancia de golpe cuando llega un pico (lo que deforma la onda y se oye como aspereza),
 * retrasa el audio unos 1,5 ms, mira hacia adelante y baja la ganancia con una rampa suave que ya llegó
 * al valor necesario justo cuando el pico sale. Así ninguna muestra pasa del techo, pero la reducción es
 * continua y no genera chasquidos ni armónicos nuevos. La recuperación es lenta (100 ms) para no "bombear".
 *
 * Funcionamiento: se toma el mínimo de la ganancia necesaria en una ventana de L muestras, se le aplica una
 * recuperación lenta y se promedia sobre L muestras; con un retraso de L-1 muestras el promedio nunca supera
 * la ganancia que necesita cada muestra.
 *
 * Trabaja en doble precisión, sin crear objetos por muestra. Con el limitador apagado el audio solo se retrasa.
 */
class LookaheadLimiter(
    sampleRate: Int,
    private val channels: Int,
) {
    private val lookahead = max(2, (sampleRate * LOOKAHEAD_SECONDS).roundToInt())

    /** Retraso que añade el limitador, en tramas. */
    val delayFrames: Int = lookahead - 1

    private val delayLine = DoubleArray(delayFrames * channels)
    private var delayPos = 0

    // Mínimo móvil con cola monótona: guarda solo los candidatos que pueden ser el mínimo de la ventana.
    private val capacity = lookahead + 1
    private val dequeValues = DoubleArray(capacity)
    private val dequeIndex = LongArray(capacity)
    private var dequeHead = 0L
    private var dequeTail = 0L
    private var frameCounter = 0L

    private val average = DoubleArray(lookahead) { 1.0 }
    private var averagePos = 0
    private var averageSum = lookahead.toDouble()
    private var envelope = 1.0
    private val releaseCoef = 1.0 - exp(-1.0 / (sampleRate * RELEASE_SECONDS))

    /**
     * Procesa [frames] tramas de [work] (muestras intercaladas) y escribe en [out] el audio retrasado como
     * flotante de 32 bits (o 16 bits si [outputFloat] es falso), ya multiplicado por la ganancia del limitador y por la rampa [gainStart]→[gainEnd].
     * Devuelve verdadero si el limitador estuvo reduciendo la señal en este bloque.
     */
    fun processBlock(
        work: DoubleArray,
        frames: Int,
        limiterOn: Boolean,
        gainStart: Double,
        gainEnd: Double,
        out: ByteBuffer,
        outputFloat: Boolean = true,
    ): Boolean {
        val gainStep = if (frames > 0) (gainEnd - gainStart) / frames else 0.0
        var gain = gainStart
        var reduced = false
        var idx = 0
        for (f in 0 until frames) {
            gain += gainStep
            var peak = 0.0
            for (c in 0 until channels) {
                val a = abs(work[idx + c])
                if (a > peak) peak = a
            }
            val required = if (limiterOn && peak > CEILING) CEILING / peak else 1.0
            val limiterGain = nextGain(required)
            if (limiterGain < 0.999) reduced = true
            val total = limiterGain * gain
            val base = delayPos * channels
            for (c in 0 until channels) {
                val delayed = delayLine[base + c]
                delayLine[base + c] = work[idx + c]
                var v = delayed * total
                if (v.isNaN()) v = 0.0
                val clamped = v.coerceIn(-1.0, 1.0)
                if (outputFloat) {
                    out.putFloat(clamped.toFloat())
                } else {
                    // 16 bits: ganancia unitaria exacta (x * 32768) con redondeo y tope en el rango de 16 bits.
                    out.putShort((clamped * 32768.0).roundToInt().coerceIn(-32768, 32767).toShort())
                }
            }
            delayPos++
            if (delayPos == delayFrames) delayPos = 0
            idx += channels
        }
        return reduced
    }

    /** Ganancia a aplicar a la muestra que sale del retraso, dada la ganancia que necesita la que entra. */
    private fun nextGain(required: Double): Double {
        while (dequeTail > dequeHead && dequeValues[((dequeTail - 1) % capacity).toInt()] >= required) dequeTail--
        val slot = (dequeTail % capacity).toInt()
        dequeValues[slot] = required
        dequeIndex[slot] = frameCounter
        dequeTail++
        while (dequeIndex[(dequeHead % capacity).toInt()] <= frameCounter - lookahead) dequeHead++
        val windowMin = dequeValues[(dequeHead % capacity).toInt()]
        frameCounter++

        // Ataque inmediato sobre el mínimo (la rampa la da el promedio) y recuperación lenta.
        envelope = if (windowMin < envelope) windowMin else envelope + (windowMin - envelope) * releaseCoef

        averageSum += envelope - average[averagePos]
        average[averagePos] = envelope
        averagePos = if (averagePos + 1 == lookahead) 0 else averagePos + 1
        return (averageSum / lookahead).coerceAtMost(1.0)
    }

    /** Vacía el retraso y la memoria (al buscar una posición o empezar una pista). */
    fun reset() {
        delayLine.fill(0.0)
        delayPos = 0
        dequeHead = 0L
        dequeTail = 0L
        frameCounter = 0L
        average.fill(1.0)
        averagePos = 0
        averageSum = lookahead.toDouble()
        envelope = 1.0
    }

    companion object {
        /** Techo: -0,3 dBFS. */
        const val CEILING = 0.966

        private const val LOOKAHEAD_SECONDS = 0.0015
        private const val RELEASE_SECONDS = 0.1
    }
}

package com.metrolist.music.playback.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Limitador de picos estéreo con anticipación (lookahead), sin dependencias de Android.
 *
 * Sustituye al recorte suave (tanh) que deformaba la onda y se oía como saturación: retrasa el audio 2 ms, mira
 * hacia adelante y baja la ganancia con una rampa continua que ya llegó al valor necesario justo cuando sale el pico.
 * Ninguna muestra pasa del [ceiling], pero la reducción es suave y no genera armónicos nuevos. La recuperación es
 * lenta (120 ms) para no "bombear".
 *
 * Método: mínimo móvil de la ganancia necesaria en una ventana de L muestras, recuperación lenta y promedio de L
 * muestras; con un retraso de L-1 muestras el promedio nunca supera la ganancia que necesita cada muestra.
 */
internal class StereoPeakLimiter(
    sampleRate: Int,
    private val ceiling: Double = DEFAULT_CEILING,
) {
    private val lookahead = max(2, (sampleRate * LOOKAHEAD_SECONDS).roundToInt())

    /** Retraso que añade el limitador, en tramas. */
    val delayFrames: Int = lookahead - 1

    private val delayL = DoubleArray(delayFrames)
    private val delayR = DoubleArray(delayFrames)
    private var delayPos = 0

    // Mínimo móvil con cola monótona: solo guarda los candidatos que pueden ser el mínimo de la ventana.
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

    var outL = 0.0
        private set
    var outR = 0.0
        private set

    /** Menor ganancia aplicada en la última trama (1 = sin reducción); sirve para medir cuánto trabaja. */
    var lastGain = 1.0
        private set

    fun process(inL: Double, inR: Double) {
        val l = if (inL.isNaN()) 0.0 else inL
        val r = if (inR.isNaN()) 0.0 else inR
        val peak = max(abs(l), abs(r))
        val required = if (peak > ceiling) ceiling / peak else 1.0
        val gain = nextGain(required)
        lastGain = gain

        val delayedL = delayL[delayPos]
        val delayedR = delayR[delayPos]
        delayL[delayPos] = l
        delayR[delayPos] = r
        delayPos++
        if (delayPos == delayFrames) delayPos = 0

        outL = (delayedL * gain).coerceIn(-1.0, 1.0)
        outR = (delayedR * gain).coerceIn(-1.0, 1.0)
    }

    private fun nextGain(required: Double): Double {
        while (dequeTail > dequeHead && dequeValues[((dequeTail - 1) % capacity).toInt()] >= required) dequeTail--
        val slot = (dequeTail % capacity).toInt()
        dequeValues[slot] = required
        dequeIndex[slot] = frameCounter
        dequeTail++
        while (dequeIndex[(dequeHead % capacity).toInt()] <= frameCounter - lookahead) dequeHead++
        val windowMin = dequeValues[(dequeHead % capacity).toInt()]
        frameCounter++

        envelope = if (windowMin < envelope) windowMin else envelope + (windowMin - envelope) * releaseCoef

        averageSum += envelope - average[averagePos]
        average[averagePos] = envelope
        averagePos = if (averagePos + 1 == lookahead) 0 else averagePos + 1
        return (averageSum / lookahead).coerceAtMost(1.0)
    }

    fun reset() {
        delayL.fill(0.0)
        delayR.fill(0.0)
        delayPos = 0
        dequeHead = 0L
        dequeTail = 0L
        frameCounter = 0L
        average.fill(1.0)
        averagePos = 0
        averageSum = lookahead.toDouble()
        envelope = 1.0
        lastGain = 1.0
        outL = 0.0
        outR = 0.0
    }

    companion object {
        /** Techo: -0,3 dBFS. */
        const val DEFAULT_CEILING = 0.966
        private const val LOOKAHEAD_SECONDS = 0.002
        private const val RELEASE_SECONDS = 0.12
    }
}

/**
 * Protección de salida de los efectos de audio: evita que un efecto suene más fuerte (o sature) que el audio original.
 *
 * Dos etapas: (1) un control de nivel lento, solo hacia abajo, que impide que la energía de salida supere la de la
 * entrada y que los picos pasen de [softCeiling] y (2) el limitador rápido [StereoPeakLimiter] para los
 * transitorios sueltos. [softCeiling] sube para los efectos que casi no añaden picos (filtros), así un ajuste plano no
 * baja el volumen. Con música normal el limitador casi no trabaja, así que no se oye aspereza ni bombeo.
 *
 * El audio sale con [delayFrames] muestras de retraso.
 */
internal class OutputGuard(sampleRate: Int, private val softCeiling: Double = DEFAULT_SOFT_CEILING) {
    private val limiter = StereoPeakLimiter(sampleRate)
    private val energyCoefficient = 1.0 - exp(-1.0 / (ENERGY_SECONDS * sampleRate))
    private val levelAttack = 1.0 - exp(-1.0 / (LEVEL_ATTACK_SECONDS * sampleRate))
    private val levelRelease = 1.0 - exp(-1.0 / (LEVEL_RELEASE_SECONDS * sampleRate))
    private val peakDecay = exp(-1.0 / (PEAK_HOLD_SECONDS * sampleRate))
    private var inputEnergy = 0.0
    private var outputEnergy = 0.0
    private var peakEnvelope = 0.0
    private var autoGain = 1.0

    /** Retraso total que añade la protección, en tramas. */
    val delayFrames: Int get() = limiter.delayFrames

    /** Ganancia que aplica ahora el limitador rápido (1 = sin reducción). */
    val limiterGain: Double get() = limiter.lastGain

    /** Ganancia del control de nivel lento (1 = sin reducción). */
    val levelControlGain: Double get() = autoGain

    var outL = 0.0
        private set
    var outR = 0.0
        private set

    /**
     * [inL] y [inR] son el audio original (referencia de nivel); [rawL] y [rawR] el audio con el efecto;
     * [userGain] es la ganancia lineal que eligió la persona, que se aplica después del control de nivel.
     */
    fun process(inL: Double, inR: Double, rawL: Double, rawR: Double, userGain: Double) {
        inputEnergy += (0.5 * (inL * inL + inR * inR) - inputEnergy) * energyCoefficient
        outputEnergy += (0.5 * (rawL * rawL + rawR * rawR) - outputEnergy) * energyCoefficient
        peakEnvelope = max(max(abs(rawL), abs(rawR)), peakEnvelope * peakDecay)
        val energyWanted = if (inputEnergy > SILENCE_ENERGY && outputEnergy > inputEnergy) sqrt(inputEnergy / outputEnergy) else 1.0
        val peakWanted = if (peakEnvelope > softCeiling) softCeiling / peakEnvelope else 1.0
        val wanted = max(min(energyWanted, peakWanted), MIN_AUTO_GAIN)
        autoGain += (wanted - autoGain) * (if (wanted < autoGain) levelAttack else levelRelease)

        val gain = autoGain * userGain
        limiter.process(rawL * gain, rawR * gain)
        outL = limiter.outL
        outR = limiter.outR
    }

    fun reset() {
        limiter.reset()
        inputEnergy = 0.0
        outputEnergy = 0.0
        peakEnvelope = 0.0
        autoGain = 1.0
        outL = 0.0
        outR = 0.0
    }

    companion object {
        /** Techo del control de nivel lento para efectos que añaden mucho pico (espacialización). */
        const val DEFAULT_SOFT_CEILING = 0.9
        private const val ENERGY_SECONDS = 0.4
        private const val LEVEL_ATTACK_SECONDS = 0.05
        private const val LEVEL_RELEASE_SECONDS = 0.8
        private const val PEAK_HOLD_SECONDS = 1.5
        private const val SILENCE_ENERGY = 1e-6
        private const val MIN_AUTO_GAIN = 0.2
    }
}

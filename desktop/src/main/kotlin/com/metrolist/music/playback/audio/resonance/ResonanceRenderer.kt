package com.metrolist.music.playback.audio.resonance

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

private const val SPEED_OF_SOUND = 343.0

/** Reflexiones tempranas de Resonance: seis rebotes (paredes, suelo, techo) codificados en 1.er orden. */
internal class ResonanceReflections(private val sampleRate: Int) {
    private val block = RESONANCE_BLOCK
    private val size = 32768
    private val mask = size - 1
    private val ring = FloatArray(size)
    private var writePos = 0
    private val lowPassCoefficient = (sampleRate / (2.0 * PI * 800.0 + sampleRate)).toFloat()
    private var lowPassState = 0f
    private val delays = IntArray(6)
    private val gains = FloatArray(6)
    private val newDelays = IntArray(6)
    private val newGains = FloatArray(6)
    private var pending = false
    private val filtered = FloatArray(block)

    /** Calcula retardos y magnitudes con el oyente en el centro de la sala (ShoeBoxRoom de Resonance). */
    fun update(room: ResonanceRoom?, scalar: Float) {
        if (room == null) {
            for (i in 0 until 6) {
                newDelays[i] = 0
                newGains[i] = 0f
            }
        } else {
            val coefficients = room.reflectionCoefficients()
            val halves = doubleArrayOf(room.width / 2.0, room.width / 2.0, room.height / 2.0, room.height / 2.0, room.depth / 2.0, room.depth / 2.0)
            for (i in 0 until 6) {
                val distance = halves[i] + 1.0
                newDelays[i] = min((distance / SPEED_OF_SOUND * sampleRate).toInt(), size - block - 2)
                newGains[i] = (coefficients[i] / distance * scalar).toFloat()
            }
        }
        pending = true
    }

    fun reset() {
        ring.fill(0f)
        lowPassState = 0f
        pending = true
    }

    /** Suma las reflexiones del envío mono [input] a los canales 0 a 3 (W, Y, Z, X) de [field]. */
    fun processAdd(input: FloatArray, field: Array<FloatArray>) {
        for (i in 0 until block) {
            lowPassState = input[i] + lowPassCoefficient * (lowPassState - input[i])
            filtered[i] = lowPassState
            ring[(writePos + i) and mask] = lowPassState
        }
        for (s in 0 until 6) {
            val od = delays[s]
            val og = gains[s]
            val nd = newDelays[s]
            val ng = newGains[s]
            if (!pending && og == 0f) continue
            if (pending && og == 0f && ng == 0f) continue
            for (i in 0 until block) {
                val oldSample = ring[(writePos + i - od) and mask] * og
                val value = if (pending) {
                    val t = (i + 1f) / block
                    oldSample * (1f - t) + ring[(writePos + i - nd) and mask] * ng * t
                } else {
                    oldSample
                }
                field[0][i] += value
                when (s) {
                    0 -> field[1][i] += value
                    1 -> field[1][i] -= value
                    2 -> field[2][i] -= value
                    3 -> field[2][i] += value
                    4 -> field[3][i] += value
                    else -> field[3][i] -= value
                }
            }
        }
        if (pending) {
            newDelays.copyInto(delays)
            newGains.copyInto(gains)
            pending = false
        }
        writePos = (writePos + block) and mask
    }
}

/** Efecto de campo cercano de Resonance: refuerzo de graves (+6 dB bajo 1 kHz) repartido en estéreo. */
private class NearFieldChannel(private val sampleRate: Int) {
    private val block = RESONANCE_BLOCK
    private val delaySamples = max(0, (0.00066667 * sampleRate).toInt() - 1)
    private val ring = FloatArray(1024)
    private var writePos = 0
    private var lx1 = 0.0
    private var lx2 = 0.0
    private var ly1 = 0.0
    private var ly2 = 0.0
    private var hx1 = 0.0
    private var hx2 = 0.0
    private var hy1 = 0.0
    private var hy2 = 0.0
    private var leftGain = 0f
    private var rightGain = 0f
    private val lb0: Double
    private val lb1: Double
    private val la1: Double
    private val la2: Double
    private val hb0: Double
    private val hb1: Double

    init {
        val k = tan(PI * 1000.0 / sampleRate)
        val k2 = k * k
        val d = k2 + 2.0 * k + 1.0
        lb0 = k2 / d
        lb1 = 2.0 * k2 / d
        hb0 = 1.0 / d
        hb1 = -2.0 / d
        la1 = 2.0 * (k2 - 1.0) / d
        la2 = (k2 - 2.0 * k + 1.0) / d
    }

    fun reset() {
        ring.fill(0f)
        lx1 = 0.0; lx2 = 0.0; ly1 = 0.0; ly2 = 0.0
        hx1 = 0.0; hx2 = 0.0; hy1 = 0.0; hy2 = 0.0
        leftGain = 0f
        rightGain = 0f
    }

    val silent: Boolean get() = leftGain == 0f && rightGain == 0f

    /** Suma al estéreo de salida la señal [input] con las ganancias objetivo de cada oído. */
    fun processAdd(input: FloatArray, targetLeft: Float, targetRight: Float, outLeft: FloatArray, outRight: FloatArray) {
        val dl = (targetLeft - leftGain) / block
        val dr = (targetRight - rightGain) / block
        for (i in 0 until block) {
            val x = input[i].toDouble()
            val low = lb0 * x + lb1 * lx1 + lb0 * lx2 - la1 * ly1 - la2 * ly2
            lx2 = lx1; lx1 = x; ly2 = ly1; ly1 = low
            val high = hb0 * x + hb1 * hx1 + hb0 * hx2 - la1 * hy1 - la2 * hy2
            hx2 = hx1; hx1 = x; hy2 = hy1; hy1 = high
            val shelf = (high - 2.0 * low).toFloat()
            ring[(writePos + i) and 1023] = shelf
            val delayed = ring[(writePos + i - delaySamples) and 1023]
            leftGain += dl
            rightGain += dr
            outLeft[i] += delayed * leftGain
            outRight[i] += delayed * rightGain
        }
        leftGain = targetLeft
        rightGain = targetRight
        writePos = (writePos + block) and 1023
    }
}

/** Modelo de atenuación por distancia. */
enum class ResonanceRolloff { LOGARITHMIC, LINEAR, NONE }

/**
 * Sistema completo de Resonance Audio para un oyente fijo en el origen: cada fuente se atenúa por distancia, se
 * codifica en ambisónico (hasta 3.er orden), se le añaden las reflexiones tempranas (1.er orden) y se decodifica con
 * las HRIR; la reverberación de cola y el efecto de campo cercano se suman al estéreo ya decodificado.
 *
 * Uso por muestra: [setInput] de cada fuente y luego [advance]; la salida queda en [outL] y [outR] con un retardo de
 * [latencyFrames] muestras (un bloque). Los parámetros de cada fuente se actualizan con [setSource].
 */
internal class ResonanceRenderer(private val sampleRate: Int, val maxSources: Int) {
    private val block = RESONANCE_BLOCK
    val latencyFrames: Int get() = block

    private var order = 3
    private var decoder = AmbisonicBinauralDecoder(order, sampleRate)
    private val reflections = ResonanceReflections(sampleRate)
    private val reverb = ResonanceReverb(sampleRate)
    private val nearFields = Array(maxSources) { NearFieldChannel(sampleRate) }

    private var speakerMode = false
    private var room: ResonanceRoom? = null
    private var reflectionsEnabled = false
    private var reverbEnabled = false
    private var reverbSend = 0f

    // Pre-retardo de la reverberación: el envío a la cola se retrasa estas muestras (0 = sin retardo).
    private val preDelayLine = FloatArray((sampleRate * MAX_PRE_DELAY_SECONDS).toInt() + 2)
    private var preDelayFrames = 0
    private var preDelayIndex = 0

    // Estado de cada fuente.
    private val coefficients = Array(maxSources) { FloatArray(AmbisonicEncoder.MAX_CHANNELS) }
    private val deltas = Array(maxSources) { FloatArray(AmbisonicEncoder.MAX_CHANNELS) }
    private val targets = DoubleArray(AmbisonicEncoder.MAX_CHANNELS)
    private val gainCurrent = FloatArray(maxSources)
    private val gainDelta = FloatArray(maxSources)
    private val nearTarget = FloatArray(maxSources)
    private val nearPanLeft = FloatArray(maxSources)
    private val nearPanRight = FloatArray(maxSources)
    private val sourceActive = BooleanArray(maxSources)
    // Peso del envío de reverberación de cada fuente (1 = igual que antes; con la sala viva cambia con la distancia).
    private val reverbWeight = FloatArray(maxSources) { 1f }
    private val inputs = FloatArray(maxSources)
    private val initialized = BooleanArray(maxSources)
    private var reflectionScalar = 1f

    // Bloques.
    private val field = Array(AmbisonicEncoder.MAX_CHANNELS) { FloatArray(block) }
    private val reflectionSend = FloatArray(block)
    private val reverbSendBuffer = FloatArray(block)
    private val sourceBuffers = Array(maxSources) { FloatArray(block) }
    private val decodedL = FloatArray(block)
    private val decodedR = FloatArray(block)
    private val wetL = FloatArray(block)
    private val wetR = FloatArray(block)
    private var pos = 0
    private val readyL = FloatArray(block)
    private val readyR = FloatArray(block)

    var outL = 0f
        private set
    var outR = 0f
        private set

    /**
     * Configura el sistema. [room] null desactiva sala (sin reflexiones ni reverberación). [reverbTimeScale] y
     * [brightness] ajustan los RT60 como en Resonance (brillo de -1 a 1).
     */
    fun configure(
        newOrder: Int,
        speakers: Boolean,
        newRoom: ResonanceRoom?,
        reflectionsGain: Float,
        reverbGain: Float,
        reverbTimeScale: Float,
        brightness: Float,
        preDelayMs: Float = 0f,
    ) {
        val wantedFrames = (preDelayMs.coerceIn(0f, MAX_PRE_DELAY_SECONDS * 1000f) / 1000.0 * sampleRate).toInt()
            .coerceIn(0, preDelayLine.size - 1)
        if (wantedFrames != preDelayFrames) {
            preDelayFrames = wantedFrames
            preDelayIndex = 0
            preDelayLine.fill(0f)
        }
        val clamped = newOrder.coerceIn(1, AmbisonicEncoder.MAX_ORDER)
        if (clamped != order) {
            order = clamped
            decoder = AmbisonicBinauralDecoder(order, sampleRate)
        }
        speakerMode = speakers
        room = newRoom
        reflectionsEnabled = newRoom != null && reflectionsGain > 0f
        reverbEnabled = newRoom != null && reverbGain > 0f
        reflectionScalar = reflectionsGain
        reflections.update(if (reflectionsEnabled) newRoom else null, reflectionsGain)
        if (newRoom != null) {
            val rt60 = newRoom.rt60Values()
            for (band in rt60.indices) {
                rt60[band] *= (1.0 + brightness * (band + 1.0) / ResonanceRoom.BANDS) * reverbTimeScale
            }
            val gain = DEFAULT_REVERB_GAIN * reverbGain
            reverb.update(rt60, gain)
            reverbSend = gain
        } else {
            reverbSend = 0f
        }
    }

    fun reset() {
        decoder.reset()
        reflections.reset()
        reverb.reset()
        preDelayLine.fill(0f)
        preDelayIndex = 0
        for (n in nearFields) n.reset()
        for (f in field) f.fill(0f)
        for (b in sourceBuffers) b.fill(0f)
        readyL.fill(0f)
        readyR.fill(0f)
        pos = 0
        outL = 0f
        outR = 0f
        initialized.fill(false)
        inputs.fill(0f)
    }

    /**
     * Coloca la fuente [i]: dirección ([azimuth] positivo a la izquierda, [elevation]), [distance] en metros,
     * apertura [spreadDegrees], fuerza espacial [strength] (0 = omnidireccional, 1 = completa), modelo de caída,
     * cantidad de campo cercano (0 a 1), [rampFrames] muestras para llegar al nuevo valor y [reverbDistanceBias]
     * (0 a 1) para que la reverberación crezca con la distancia (sala viva).
     */
    fun setSource(
        i: Int,
        azimuth: Double,
        elevation: Double,
        distance: Double,
        spreadDegrees: Double,
        strength: Double,
        rolloff: ResonanceRolloff,
        nearFieldAmount: Double,
        rampFrames: Int,
        reverbDistanceBias: Double = 0.0,
    ) {
        val direct = directGain(distance, rolloff)
        // Sala viva: lejos llega más reverberación que sonido directo y cerca menos (de 0,1 a 2,5 veces el envío base).
        reverbWeight[i] = if (reverbDistanceBias <= 0.0) {
            1f
        } else {
            (1.0 + reverbDistanceBias * ln(distance.coerceIn(0.25, 8.0)) / ln(4.0)).coerceIn(0.1, 2.5).toFloat()
        }
        AmbisonicEncoder.encode(order, azimuth, elevation, spreadDegrees, targets)
        val channels = AmbisonicEncoder.channelsFor(order)
        val ramp = max(1, rampFrames).toFloat()
        val cur = coefficients[i]
        val del = deltas[i]
        if (!initialized[i]) {
            for (c in 0 until channels) cur[c] = (targets[c] * direct * (if (c == 0) 1.0 else strength)).toFloat()
            gainCurrent[i] = direct.toFloat()
            gainDelta[i] = 0f
            for (c in 0 until channels) del[c] = 0f
            initialized[i] = true
        } else {
            for (c in 0 until channels) {
                val t = (targets[c] * direct * (if (c == 0) 1.0 else strength)).toFloat()
                del[c] = (t - cur[c]) / ramp
            }
            gainDelta[i] = (direct.toFloat() - gainCurrent[i]) / ramp
        }
        sourceActive[i] = true

        // Campo cercano: (1/max(d, 0.1) - 1) dentro de 1 m, repartido con la ley de paneo estéreo de Resonance.
        if (nearFieldAmount > 0.0 && distance < NEAR_FIELD_THRESHOLD) {
            val g = (1.0 / max(distance, 0.1) - 1.0) * nearFieldAmount
            val ce = cos(elevation)
            nearTarget[i] = g.toFloat()
            nearPanLeft[i] = (0.5 * (1.0 + sin(azimuth) * ce)).toFloat()
            nearPanRight[i] = (0.5 * (1.0 - sin(azimuth) * ce)).toFloat()
        } else {
            nearTarget[i] = 0f
        }
    }

    fun setInput(i: Int, x: Float) {
        inputs[i] = x
    }

    fun deactivateSource(i: Int) {
        sourceActive[i] = false
        initialized[i] = false
        reverbWeight[i] = 1f
    }

    /** Procesa una muestra de cada fuente activa y avanza la salida. */
    fun advance() {
        val channels = AmbisonicEncoder.channelsFor(order)
        var reflectionMix = 0f
        var reverbMix = 0f
        for (s in 0 until maxSources) {
            if (!sourceActive[s]) {
                sourceBuffers[s][pos] = 0f
                continue
            }
            val x = inputs[s]
            sourceBuffers[s][pos] = x
            val cur = coefficients[s]
            val del = deltas[s]
            for (c in 0 until channels) {
                field[c][pos] += x * cur[c]
                cur[c] += del[c]
            }
            reflectionMix += x * gainCurrent[s]
            reverbMix += x * reverbWeight[s]
            gainCurrent[s] += gainDelta[s]
        }
        reflectionSend[pos] = reflectionMix
        val send = reverbMix * reverbSend
        if (preDelayFrames > 0) {
            val delayed = preDelayLine[preDelayIndex]
            preDelayLine[preDelayIndex] = send
            preDelayIndex++
            if (preDelayIndex >= preDelayFrames) preDelayIndex = 0
            reverbSendBuffer[pos] = delayed
        } else {
            reverbSendBuffer[pos] = send
        }

        outL = readyL[pos]
        outR = readyR[pos]
        pos++
        if (pos == block) {
            processBlock()
            pos = 0
        }
    }

    private fun processBlock() {
        if (reflectionsEnabled) reflections.processAdd(reflectionSend, field)

        if (speakerMode) {
            for (i in 0 until block) {
                decodedL[i] = 0.5f * (field[0][i] + field[1][i])
                decodedR[i] = 0.5f * (field[0][i] - field[1][i])
            }
        } else {
            decoder.process(field, decodedL, decodedR)
        }

        if (reverbEnabled) {
            reverb.process(reverbSendBuffer, wetL, wetR)
            for (i in 0 until block) {
                decodedL[i] += wetL[i]
                decodedR[i] += wetR[i]
            }
        }

        for (s in 0 until maxSources) {
            val nf = nearFields[s]
            if (!sourceActive[s] || (nearTarget[s] == 0f && nf.silent)) continue
            nf.processAdd(sourceBuffers[s], nearTarget[s] * nearPanLeft[s], nearTarget[s] * nearPanRight[s], decodedL, decodedR)
        }

        decodedL.copyInto(readyL)
        decodedR.copyInto(readyR)
        for (c in 0 until AmbisonicEncoder.MAX_CHANNELS) field[c].fill(0f)
        reflectionSend.fill(0f)
        reverbSendBuffer.fill(0f)
    }

    private fun directGain(distance: Double, rolloff: ResonanceRolloff): Double {
        val minAllowed = NEAR_FIELD_THRESHOLD
        return when (rolloff) {
            ResonanceRolloff.NONE -> 1.0
            ResonanceRolloff.LOGARITHMIC -> attenuation(distance, minAllowed, LOG_MAX_DISTANCE, true)
            ResonanceRolloff.LINEAR -> attenuation(distance, minAllowed, LINEAR_MAX_DISTANCE, false)
        }
    }

    private fun attenuation(distance: Double, minAllowed: Double, maxDistance: Double, logarithmic: Boolean): Double {
        if (distance > maxDistance) return 0.0
        if (distance > minAllowed) {
            val interval = maxDistance - minAllowed
            if (interval > 1e-6) {
                if (logarithmic) {
                    val a = 1.0 / (distance - minAllowed + 1.0)
                    val aMax = 1.0 / (1.0 + interval)
                    return (a - aMax) / (1.0 - aMax)
                }
                return (maxDistance - distance) / interval
            }
        }
        return 1.0
    }

    companion object {
        const val NEAR_FIELD_THRESHOLD = 1.0
        const val LOG_MAX_DISTANCE = 500.0
        const val LINEAR_MAX_DISTANCE = 12.0
        const val DEFAULT_REVERB_GAIN = 0.045f
        const val MAX_PRE_DELAY_SECONDS = 0.2f
    }
}

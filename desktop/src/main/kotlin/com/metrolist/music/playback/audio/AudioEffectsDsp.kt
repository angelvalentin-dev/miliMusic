package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Bloques de procesado de señal de los efectos de audio. Todo el cálculo interno es en doble precisión.
 * Los algoritmos se validaron numéricamente antes de pasarlos a Kotlin (suma plana de las tres bandas,
 * retardo y ganancia del sobremuestreo, armónicos del exciter y los graves, tiempo de caída y estabilidad
 * de la reverberación).
 */

internal const val BUTTERWORTH_Q = 0.7071067811865476
private const val DENORMAL_LIMIT = 1e-20
private const val HALF_BAND_LENGTH = 31

/** Retardo, en muestras a la frecuencia original, de subir y bajar con el sobremuestreo x2. */
internal const val HALF_BAND_DELAY_SAMPLES = (HALF_BAND_LENGTH - 1) / 2

/** Coeficientes de un filtro de segundo orden (fórmulas RBJ), ya normalizados. */
internal class BiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    companion object {
        fun lowPass(sampleRate: Int, frequencyHz: Double, q: Double = BUTTERWORTH_Q): BiquadCoefficients {
            val w = 2.0 * PI * frequencyHz.coerceIn(1.0, sampleRate * 0.45) / sampleRate
            val cosW = cos(w)
            val alpha = sin(w) / (2.0 * q)
            val a0 = 1.0 + alpha
            return BiquadCoefficients(
                (1.0 - cosW) / 2.0 / a0,
                (1.0 - cosW) / a0,
                (1.0 - cosW) / 2.0 / a0,
                -2.0 * cosW / a0,
                (1.0 - alpha) / a0,
            )
        }

        fun highPass(sampleRate: Int, frequencyHz: Double, q: Double = BUTTERWORTH_Q): BiquadCoefficients {
            val w = 2.0 * PI * frequencyHz.coerceIn(1.0, sampleRate * 0.45) / sampleRate
            val cosW = cos(w)
            val alpha = sin(w) / (2.0 * q)
            val a0 = 1.0 + alpha
            return BiquadCoefficients(
                (1.0 + cosW) / 2.0 / a0,
                -(1.0 + cosW) / a0,
                (1.0 + cosW) / 2.0 / a0,
                -2.0 * cosW / a0,
                (1.0 - alpha) / a0,
            )
        }
    }
}

/** Filtro de segundo orden, forma directa II transpuesta. */
internal class Biquad(private val c: BiquadCoefficients) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Double): Double {
        val y = c.b0 * x + z1
        z1 = c.b1 * x - c.a1 * y + z2
        z2 = c.b2 * x - c.a2 * y
        if (abs(z1) < DENORMAL_LIMIT) z1 = 0.0
        if (abs(z2) < DENORMAL_LIMIT) z2 = 0.0
        return y
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }
}

/** Filtro Linkwitz-Riley de 4.º orden (24 dB/octava): dos Butterworth iguales en serie. */
internal class LinkwitzRiley4(c: BiquadCoefficients) {
    private val first = Biquad(c)
    private val second = Biquad(c)

    fun process(x: Double): Double = second.process(first.process(x))

    fun reset() {
        first.reset()
        second.reset()
    }
}

/** Saturación suave impar x / (1 + |x|) y su pendiente en x. */
private fun softSaturate(x: Double): Double = x / (1.0 + abs(x))

private fun softSaturateSlope(x: Double): Double {
    val d = 1.0 + abs(x)
    return 1.0 / (d * d)
}

/**
 * Sobremuestreo x2 con filtro de media banda de 31 coeficientes (ventana Blackman). Evita que los armónicos
 * que genera el exciter se plieguen (aliasing) dentro de la banda audible. El retardo total de subir y bajar es
 * de [HALF_BAND_DELAY_SAMPLES] muestras a la frecuencia de muestreo original.
 */
internal class HalfBandOversampler {
    private class Fir(private val tapIndex: IntArray, private val tapValue: DoubleArray) {
        private val history = DoubleArray(HALF_BAND_LENGTH)
        private var pos = 0

        fun push(v: Double): Double {
            pos = if (pos == 0) HALF_BAND_LENGTH - 1 else pos - 1
            history[pos] = v
            var sum = 0.0
            for (k in tapIndex.indices) {
                var idx = pos + tapIndex[k]
                if (idx >= HALF_BAND_LENGTH) idx -= HALF_BAND_LENGTH
                sum += tapValue[k] * history[idx]
            }
            return sum
        }

        fun clear() {
            history.fill(0.0)
            pos = 0
        }
    }

    private val up: Fir
    private val down: Fir

    init {
        val center = (HALF_BAND_LENGTH - 1) / 2
        val taps = DoubleArray(HALF_BAND_LENGTH)
        for (j in 0 until HALF_BAND_LENGTH) {
            val n = j - center
            val ideal = when {
                n == 0 -> 0.5
                n % 2 == 0 -> 0.0
                else -> 0.5 * sin(PI * n / 2.0) / (PI * n / 2.0)
            }
            val window = 0.42 + 0.5 * cos(PI * n / center) + 0.08 * cos(2.0 * PI * n / center)
            taps[j] = ideal * window
        }
        val sum = taps.sum()
        for (j in 0 until HALF_BAND_LENGTH) taps[j] /= sum
        val indices = (0 until HALF_BAND_LENGTH).filter { taps[it] != 0.0 }
        val index = indices.toIntArray()
        val value = DoubleArray(index.size) { taps[index[it]] }
        up = Fir(index, value)
        down = Fir(index, value)
    }

    /** Convierte una muestra en dos (a doble frecuencia) y las escribe en [out]. */
    fun upsample(x: Double, out: DoubleArray) {
        out[0] = 2.0 * up.push(x)
        out[1] = 2.0 * up.push(0.0)
    }

    /** Convierte dos muestras (a doble frecuencia) en una. */
    fun downsample(a: Double, b: Double): Double {
        down.push(a)
        return down.push(b)
    }

    fun reset() {
        up.clear()
        down.clear()
    }

}

/**
 * Graves psicoacústicos. Toma la banda de graves (por debajo de ~110 Hz), genera sus armónicos con una
 * saturación suave normalizada por la envolvente (el resultado no depende del volumen) y devuelve SOLO los
 * armónicos (de 110 a 450 Hz): el grave original no se toca ni sube de nivel, pero el oído "reconstruye" el
 * fundamental que una bocina pequeña no reproduce.
 */
internal class BassHarmonics(sampleRate: Int) {
    private val bandLow = LinkwitzRiley4(BiquadCoefficients.lowPass(sampleRate, 110.0))
    private val subCut = Biquad(BiquadCoefficients.highPass(sampleRate, 35.0))
    private val harmonicHigh = LinkwitzRiley4(BiquadCoefficients.highPass(sampleRate, 110.0))
    private val harmonicLow = Biquad(BiquadCoefficients.lowPass(sampleRate, 450.0))
    private val attack = 1.0 - exp(-1.0 / (0.005 * sampleRate))
    private val release = 1.0 - exp(-1.0 / (0.08 * sampleRate))
    private val norm = DRIVE * softSaturateSlope(BIAS)
    private var envelope = 0.0

    fun process(x: Double): Double {
        val band = subCut.process(bandLow.process(x))
        val a = abs(band)
        envelope += (a - envelope) * (if (a > envelope) attack else release)
        val e = max(envelope, 1e-4)
        val shaped = (softSaturate(DRIVE * band / e + BIAS) - softSaturate(BIAS)) / norm
        return harmonicLow.process(harmonicHigh.process(shaped * e))
    }

    fun reset() {
        bandLow.reset()
        subCut.reset()
        harmonicHigh.reset()
        harmonicLow.reset()
        envelope = 0.0
    }

    private companion object {
        const val DRIVE = 3.0
        const val BIAS = 0.15
    }
}

/**
 * Exciter de armónicos ("aire"). Toma la banda de 2,5 a 8 kHz, la sobremuestrea x2, genera armónicos con una
 * saturación suave asimétrica normalizada por la envolvente y devuelve solo los productos de distorsión por
 * encima de 6 kHz. Con el sobremuestreo no hay aliasing audible (medido por debajo de -100 dB).
 * Su retardo es [HALF_BAND_DELAY_SAMPLES]: la señal principal se retrasa lo mismo para que no haya
 * cancelaciones.
 */
internal class HarmonicExciter(sampleRate: Int) {
    private val bandHigh = LinkwitzRiley4(BiquadCoefficients.highPass(sampleRate, 2500.0))
    private val bandLow = LinkwitzRiley4(BiquadCoefficients.lowPass(sampleRate, 8000.0))
    private val outputHigh = LinkwitzRiley4(BiquadCoefficients.highPass(sampleRate, 6000.0))
    private val resampler = HalfBandOversampler()
    private val upsampled = DoubleArray(2)
    private val attack = 1.0 - exp(-1.0 / (0.001 * sampleRate))
    private val release = 1.0 - exp(-1.0 / (0.05 * sampleRate))
    private val norm = DRIVE * softSaturateSlope(BIAS)
    private var envelope = 0.0

    fun process(x: Double): Double {
        val band = bandLow.process(bandHigh.process(x))
        val a = abs(band)
        envelope += (a - envelope) * (if (a > envelope) attack else release)
        val e = max(envelope, 1e-4)
        resampler.upsample(band, upsampled)
        val biasOut = softSaturate(BIAS)
        var d0 = 0.0
        var d1 = 0.0
        for (k in 0 until 2) {
            val xn = upsampled[k] / e
            val shaped = (softSaturate(DRIVE * xn + BIAS) - biasOut) / norm
            val distortion = (shaped - xn) * e
            if (k == 0) d0 = distortion else d1 = distortion
        }
        return outputHigh.process(resampler.downsample(d0, d1))
    }

    fun reset() {
        bandHigh.reset()
        bandLow.reset()
        outputHigh.reset()
        resampler.reset()
        envelope = 0.0
    }

    private companion object {
        const val DRIVE = 2.5
        const val BIAS = 0.2
    }
}

/**
 * Compresor multibanda de 3 bandas (graves / medios / agudos) con cruces Linkwitz-Riley de 4.º orden en 160 Hz y
 * 3 kHz. La suma de las bandas sin compresión es plana (0,00 dB); la banda de graves lleva un pasa-todo para
 * conservar la fase. Detector RMS enlazado entre canales (no cambia la imagen estéreo), codo suave de 6 dB,
 * ataque y recuperación distintos por banda (graves lentos, agudos rápidos) y compensación automática moderada.
 */
internal class MultibandCompressor(private val sampleRate: Int) {
    private class BandSplit(
        lowPass1: BiquadCoefficients,
        highPass1: BiquadCoefficients,
        lowPass2: BiquadCoefficients,
        highPass2: BiquadCoefficients,
    ) {
        private val lowLp = LinkwitzRiley4(lowPass1)
        private val restHp = LinkwitzRiley4(highPass1)
        private val midLp = LinkwitzRiley4(lowPass2)
        private val highHp = LinkwitzRiley4(highPass2)
        private val alignLp = LinkwitzRiley4(lowPass2)
        private val alignHp = LinkwitzRiley4(highPass2)
        val bands = DoubleArray(3)

        fun split(x: Double) {
            val low = lowLp.process(x)
            val rest = restHp.process(x)
            bands[1] = midLp.process(rest)
            bands[2] = highHp.process(rest)
            bands[0] = alignLp.process(low) + alignHp.process(low)
        }

        fun reset() {
            lowLp.reset()
            restHp.reset()
            midLp.reset()
            highHp.reset()
            alignLp.reset()
            alignHp.reset()
        }
    }

    private val lowPass1 = BiquadCoefficients.lowPass(sampleRate, CROSSOVER_LOW_HZ)
    private val highPass1 = BiquadCoefficients.highPass(sampleRate, CROSSOVER_LOW_HZ)
    private val lowPass2 = BiquadCoefficients.lowPass(sampleRate, CROSSOVER_HIGH_HZ)
    private val highPass2 = BiquadCoefficients.highPass(sampleRate, CROSSOVER_HIGH_HZ)
    private val splitLeft = BandSplit(lowPass1, highPass1, lowPass2, highPass2)
    private val splitRight = BandSplit(lowPass1, highPass1, lowPass2, highPass2)

    private val powerCoefficient = 1.0 - exp(-1.0 / (0.008 * sampleRate))
    private val attackCoefficient = DoubleArray(3) { 1.0 - exp(-1.0 / (ATTACK_S[it] * sampleRate)) }
    private val releaseCoefficient = DoubleArray(3) { 1.0 - exp(-1.0 / (RELEASE_S[it] * sampleRate)) }
    private val power = DoubleArray(3) { 1e-9 }
    private val reductionDb = DoubleArray(3)
    private val thresholdDb = DoubleArray(3)
    private var slope = 0.0
    private var makeupDb = 0.0

    var outL = 0.0
        private set
    var outR = 0.0
        private set

    /** Intensidad de 0 (suave) a 1 (fuerte): baja el umbral, sube la razón y la compensación. */
    fun setStrength(strength: Double) {
        val s = strength.coerceIn(0.0, 1.0)
        for (k in 0 until 3) thresholdDb[k] = BASE_THRESHOLD_DB[k] - 10.0 * s
        val ratio = 1.5 + 2.5 * s
        slope = 1.0 / ratio - 1.0
        makeupDb = -thresholdDb[1] * (1.0 - 1.0 / ratio) * 0.22
    }

    fun process(l: Double, r: Double) {
        splitLeft.split(l)
        splitRight.split(r)
        var sumL = 0.0
        var sumR = 0.0
        for (k in 0 until 3) {
            val bl = splitLeft.bands[k]
            val br = splitRight.bands[k]
            power[k] += (0.5 * (bl * bl + br * br) - power[k]) * powerCoefficient
            val levelDb = DB_PER_POWER_NEPER * ln(max(power[k], 1e-12))
            val over = levelDb - thresholdDb[k]
            val target = when {
                2.0 * over < -KNEE_DB -> 0.0
                2.0 * abs(over) <= KNEE_DB -> {
                    val t = over + KNEE_DB * 0.5
                    slope * t * t / (2.0 * KNEE_DB)
                }
                else -> slope * over
            }
            reductionDb[k] += (target - reductionDb[k]) *
                (if (target < reductionDb[k]) attackCoefficient[k] else releaseCoefficient[k])
            val gain = exp((reductionDb[k] + makeupDb) * DB_TO_NEPER)
            sumL += bl * gain
            sumR += br * gain
        }
        outL = sumL
        outR = sumR
    }

    fun reset() {
        splitLeft.reset()
        splitRight.reset()
        power.fill(1e-9)
        reductionDb.fill(0.0)
    }

    private companion object {
        const val CROSSOVER_LOW_HZ = 160.0
        const val CROSSOVER_HIGH_HZ = 3000.0
        val BASE_THRESHOLD_DB = doubleArrayOf(-20.0, -22.0, -26.0)
        val ATTACK_S = doubleArrayOf(0.020, 0.010, 0.003)
        val RELEASE_S = doubleArrayOf(0.250, 0.150, 0.080)
        const val KNEE_DB = 6.0
        /** 10 / ln(10): potencia (cuadrado de la señal) a decibelios. */
        const val DB_PER_POWER_NEPER = 4.342944819032518
        /** ln(10) / 20: decibelios a ganancia lineal con exp(). */
        const val DB_TO_NEPER = 0.11512925464970229
    }
}

/**
 * Reverberación de red de retardos realimentados (FDN) de 8 líneas con mezcla Householder, la base de las
 * reverberaciones de estudio:
 *  - retardos modulados muy despacio (sin coloración metálica),
 *  - amortiguación de agudos por línea (el aire apaga los agudos antes que los graves),
 *  - difusión de entrada con 3 filtros pasa-todo, pre-retardo y reflexiones tempranas distintas por canal,
 *  - salidas de los dos canales con signos ortogonales (canales casi sin correlación: 0,03).
 * El tamaño de la sala cambia retardos, pre-retardo, reflexiones y tiempo de caída (RT60).
 */
internal class FdnReverb(private val sampleRate: Int) {
    private val rateScale = sampleRate / 48000.0
    private val modulationDepth = 3.0 * rateScale
    private val buffers = Array(LINES) {
        DoubleArray((BASE_DELAY[it] * MAX_ROOM_SCALE * rateScale + modulationDepth + 8.0).toInt())
    }
    private val writePos = IntArray(LINES)
    private val length = DoubleArray(LINES)
    private val gain = DoubleArray(LINES)
    private val damp = DoubleArray(LINES)
    private val state = DoubleArray(LINES)
    private val lineOut = DoubleArray(LINES)
    private val phase = DoubleArray(LINES) { it / LINES.toDouble() }
    private val phaseStep = DoubleArray(LINES) { LFO_HZ[it] / sampleRate }

    private val preSize = (0.06 * sampleRate).toInt() + 8
    private val preBuffer = DoubleArray(preSize)
    private var prePos = 0
    private var preDelay = 0
    private val earlyDelayL = IntArray(EARLY_COUNT)
    private val earlyDelayR = IntArray(EARLY_COUNT)

    private val diffuserLength = IntArray(DIFFUSERS) { max(8, (DIFFUSER_BASE[it] * rateScale).roundToInt()) }
    private val diffuserBuffer = Array(DIFFUSERS) { DoubleArray(diffuserLength[it] + 2) }
    private val diffuserPos = IntArray(DIFFUSERS)

    private val wetHighL = Biquad(BiquadCoefficients.highPass(sampleRate, 100.0))
    private val wetHighR = Biquad(BiquadCoefficients.highPass(sampleRate, 100.0))

    var wetL = 0.0
        private set
    var wetR = 0.0
        private set

    /** [decayScale] alarga o acorta la cola de la sala (1 = duración normal de la sala). */
    fun configure(room: ReverbRoom, decayScale: Double = 1.0) {
        val params = when (room) {
            ReverbRoom.SMALL -> RoomParams(0.30, 0.45, 0.0, 0.5)
            ReverbRoom.MEDIUM -> RoomParams(0.75, 1.2, 8.0, 1.0)
            ReverbRoom.CONCERT -> RoomParams(1.5, 2.6, 20.0, 1.8)
            ReverbRoom.STUDIO -> RoomParams(0.22, 0.25, 0.0, 0.4)
            ReverbRoom.CATHEDRAL -> RoomParams(1.9, 5.0, 30.0, 2.0)
            ReverbRoom.TILED -> RoomParams(0.28, 0.9, 0.0, 0.45)
        }
        val roomScale = params.roomScale
        val rt60 = params.rt60 * decayScale.coerceIn(0.25, 4.0)
        val preMs = params.preDelayMs
        val earlyScale = params.earlyScale
        for (i in 0 until LINES) {
            length[i] = BASE_DELAY[i] * roomScale * rateScale
            val lowGain = 10.0.pow(-3.0 * length[i] / (rt60 * sampleRate))
            val highGain = 10.0.pow(-3.0 * length[i] / (rt60 * HIGH_FREQUENCY_RT_RATIO * sampleRate))
            val ratio = highGain / lowGain
            gain[i] = lowGain
            damp[i] = (1.0 - ratio) / (1.0 + ratio)
        }
        preDelay = (preMs / 1000.0 * sampleRate).toInt()
        for (k in 0 until EARLY_COUNT) {
            earlyDelayL[k] = (EARLY_TIME_L_S[k] * earlyScale * sampleRate).toInt()
            earlyDelayR[k] = (EARLY_TIME_R_S[k] * earlyScale * sampleRate).toInt()
        }
        clear()
    }

    fun clear() {
        buffers.forEach { it.fill(0.0) }
        writePos.fill(0)
        state.fill(0.0)
        preBuffer.fill(0.0)
        prePos = 0
        diffuserBuffer.forEach { it.fill(0.0) }
        diffuserPos.fill(0)
        wetHighL.reset()
        wetHighR.reset()
        wetL = 0.0
        wetR = 0.0
    }

    fun process(input: Double) {
        preBuffer[prePos] = input
        val delayed = preBuffer[Math.floorMod(prePos - preDelay, preSize)]
        var earlyL = 0.0
        var earlyR = 0.0
        for (k in 0 until EARLY_COUNT) {
            earlyL += EARLY_GAIN[k] * preBuffer[Math.floorMod(prePos - earlyDelayL[k], preSize)]
            earlyR += EARLY_GAIN[k] * preBuffer[Math.floorMod(prePos - earlyDelayR[k], preSize)]
        }
        prePos = if (prePos + 1 >= preSize) 0 else prePos + 1

        // Difusión de entrada (3 pasa-todo en serie)
        var v = delayed
        for (i in 0 until DIFFUSERS) {
            val buf = diffuserBuffer[i]
            val pos = diffuserPos[i]
            val o = buf[pos]
            buf[pos] = v + o * DIFFUSER_FEEDBACK
            diffuserPos[i] = if (pos + 1 >= diffuserLength[i]) 0 else pos + 1
            v = o - v * DIFFUSER_FEEDBACK
        }

        // Lectura modulada de las 8 líneas y amortiguación de agudos
        var total = 0.0
        for (i in 0 until LINES) {
            val buf = buffers[i]
            val n = buf.size
            val modulation = sin(2.0 * PI * phase[i]) * modulationDepth
            phase[i] += phaseStep[i]
            if (phase[i] >= 1.0) phase[i] -= 1.0
            val readPos = writePos[i] - (length[i] + modulation)
            val i0 = floor(readPos)
            val fraction = readPos - i0
            val k0 = Math.floorMod(i0.toInt(), n)
            val k1 = if (k0 + 1 >= n) 0 else k0 + 1
            val read = buf[k0] * (1.0 - fraction) + buf[k1] * fraction
            state[i] = (1.0 - damp[i]) * gain[i] * read + damp[i] * state[i]
            lineOut[i] = state[i]
            total += state[i]
        }

        // Mezcla Householder (I - 2/N·11ᵀ), escritura y salidas estéreo
        val feedback = total * (2.0 / LINES)
        var outLeft = 0.0
        var outRight = 0.0
        for (i in 0 until LINES) {
            val buf = buffers[i]
            buf[writePos[i]] = v * INPUT_GAIN + lineOut[i] - feedback
            writePos[i] = if (writePos[i] + 1 >= buf.size) 0 else writePos[i] + 1
            outLeft += SIGN_L[i] * lineOut[i]
            outRight += SIGN_R[i] * lineOut[i]
        }
        wetL = wetHighL.process(outLeft * OUTPUT_GAIN + earlyL * EARLY_LEVEL)
        wetR = wetHighR.process(outRight * OUTPUT_GAIN + earlyR * EARLY_LEVEL)
    }

    private class RoomParams(
        val roomScale: Double,
        val rt60: Double,
        val preDelayMs: Double,
        val earlyScale: Double,
    )

    private companion object {
        const val LINES = 8
        const val MAX_ROOM_SCALE = 2.0
        const val HIGH_FREQUENCY_RT_RATIO = 0.35
        const val INPUT_GAIN = 0.35
        const val OUTPUT_GAIN = 0.2
        const val EARLY_LEVEL = 0.6
        const val DIFFUSERS = 3
        const val DIFFUSER_FEEDBACK = 0.6
        const val EARLY_COUNT = 4
        val BASE_DELAY = doubleArrayOf(1031.0, 1327.0, 1523.0, 1801.0, 2111.0, 2437.0, 2801.0, 3203.0)
        val LFO_HZ = doubleArrayOf(0.13, 0.17, 0.23, 0.29, 0.31, 0.37, 0.41, 0.47)
        val SIGN_L = doubleArrayOf(1.0, 1.0, -1.0, -1.0, 1.0, 1.0, -1.0, -1.0)
        val SIGN_R = doubleArrayOf(1.0, -1.0, -1.0, 1.0, 1.0, -1.0, -1.0, 1.0)
        val DIFFUSER_BASE = doubleArrayOf(142.0, 107.0, 379.0)
        val EARLY_TIME_L_S = doubleArrayOf(0.0043, 0.0097, 0.0151, 0.0229)
        val EARLY_TIME_R_S = doubleArrayOf(0.0061, 0.0113, 0.0187, 0.0257)
        val EARLY_GAIN = doubleArrayOf(0.5, 0.35, 0.25, 0.18)
    }
}

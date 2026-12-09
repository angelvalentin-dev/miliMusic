package com.metrolist.music.playback.audio.resonance

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Codificador ambisónico de hasta 3.er orden, igual que el de Resonance Audio: armónicos esféricos reales con
 * normalización SN3D y orden de canales ACN (formato AmbiX). Resonance los lee de una tabla con pasos de 1 grado;
 * aquí se calculan directamente con las fórmulas cerradas (comprobado: coinciden con la definición general de
 * Resonance con un error menor de 1e-13).
 *
 * Convención de ángulos: azimut 0 al frente y POSITIVO HACIA LA IZQUIERDA (sentido antihorario visto desde arriba);
 * elevación positiva hacia arriba.
 */
internal object AmbisonicEncoder {
    const val MAX_ORDER = 3
    const val MAX_CHANNELS = 16

    private val MIN_SPREADS = intArrayOf(361, 54, 40, 31)
    private val SPREAD_OFFSETS = intArrayOf(0, 1, 615, 1578)
    private val CHANNEL_ORDER = IntArray(MAX_CHANNELS) { sqrt(it.toDouble()).toInt() }

    private val S3 = sqrt(3.0)
    private val S58 = sqrt(5.0 / 8.0)
    private val S38 = sqrt(3.0 / 8.0)
    private val S15 = sqrt(15.0)

    fun channelsFor(order: Int): Int = (order + 1) * (order + 1)

    /**
     * Escribe en [out] los coeficientes de codificación de una fuente en ([azimuth], [elevation]) (radianes) para un
     * campo sonoro de [order]. [spreadDegrees] abre la fuente puntual hasta 360 grados con las ganancias por orden de
     * Resonance (kSpreadCoeffs). Los canales por encima del orden quedan en cero.
     */
    fun encode(order: Int, azimuth: Double, elevation: Double, spreadDegrees: Double, out: DoubleArray) {
        val ce = cos(elevation)
        val x = cos(azimuth) * ce
        val y = sin(azimuth) * ce
        val z = sin(elevation)
        out[0] = 1.0
        out[1] = y
        out[2] = z
        out[3] = x
        out[4] = S3 * x * y
        out[5] = S3 * y * z
        out[6] = 0.5 * (3.0 * z * z - 1.0)
        out[7] = S3 * x * z
        out[8] = 0.5 * S3 * (x * x - y * y)
        out[9] = S58 * (3.0 * x * x * y - y * y * y)
        out[10] = S15 * x * y * z
        out[11] = S38 * y * (5.0 * z * z - 1.0)
        out[12] = 0.5 * z * (5.0 * z * z - 3.0)
        out[13] = S38 * x * (5.0 * z * z - 1.0)
        out[14] = 0.5 * S15 * z * (x * x - y * y)
        out[15] = S58 * (x * x * x - 3.0 * x * y * y)

        val channels = channelsFor(order)
        for (c in channels until MAX_CHANNELS) out[c] = 0.0

        val spread = spreadDegrees.coerceIn(0.0, 360.0)
        if (order >= 1 && spread >= MIN_SPREADS[order]) {
            val table = ResonanceTables.spreadCoefficients
            val low = floor(spread).toInt()
            val high = min(low + 1, 360)
            val fraction = spread - low
            val base = SPREAD_OFFSETS[order]
            val stride = order + 1
            for (c in 0 until channels) {
                val degree = CHANNEL_ORDER[c]
                val a = table[base + stride * (low - MIN_SPREADS[order]) + degree]
                val b = table[base + stride * (high - MIN_SPREADS[order]) + degree]
                out[c] *= a + (b - a) * fraction
            }
        }
    }
}

/**
 * Decodificador binaural ambisónico de Resonance Audio: cada canal del campo sonoro se filtra con su HRIR en
 * armónicos esféricos (base de datos SADIE, sujeto 002) y se suman las contribuciones; los armónicos de grado
 * negativo (los asimétricos) se suman al oído izquierdo y se restan del derecho. La convolución se hace por
 * bloques con FFT (solape y guarda) en [RESONANCE_BLOCK] muestras.
 */
internal class AmbisonicBinauralDecoder(order: Int, sampleRate: Int) {
    val channels = AmbisonicEncoder.channelsFor(order)
    private val block = RESONANCE_BLOCK
    private val fftSize = 2 * block
    private val fft = ResonanceFft(fftSize)
    private val partitions: Int
    private val filterRe: Array<Array<FloatArray>>
    private val filterIm: Array<Array<FloatArray>>
    private val historyRe: Array<Array<FloatArray>>
    private val historyIm: Array<Array<FloatArray>>
    private val previous = Array(channels) { FloatArray(block) }
    private val negative = BooleanArray(channels)
    private var head = 0

    private val sumPosRe = FloatArray(fftSize)
    private val sumPosIm = FloatArray(fftSize)
    private val sumNegRe = FloatArray(fftSize)
    private val sumNegIm = FloatArray(fftSize)
    private val leftRe = FloatArray(fftSize)
    private val leftIm = FloatArray(fftSize)
    private val rightRe = FloatArray(fftSize)
    private val rightIm = FloatArray(fftSize)

    init {
        val wav = WavData.parse(ResonanceTables.shHrirWav(order))
        require(wav.channels.size == channels) { "HRIR con ${wav.channels.size} canales, se esperaban $channels" }
        val hrirs = Array(channels) { ResonanceResampler.resample(wav.channels[it], wav.sampleRate, sampleRate) }
        val length = hrirs[0].size
        partitions = (length + block - 1) / block
        filterRe = Array(channels) { Array(partitions) { FloatArray(fftSize) } }
        filterIm = Array(channels) { Array(partitions) { FloatArray(fftSize) } }
        historyRe = Array(channels) { Array(partitions) { FloatArray(fftSize) } }
        historyIm = Array(channels) { Array(partitions) { FloatArray(fftSize) } }
        for (c in 0 until channels) {
            val acnOrder = sqrt(c.toDouble()).toInt()
            negative[c] = (c - acnOrder * (acnOrder + 1)) < 0
            for (p in 0 until partitions) {
                val re = filterRe[c][p]
                val im = filterIm[c][p]
                val start = p * block
                val end = min(length, start + block)
                for (i in start until end) re[i - start] = hrirs[c][i]
                fft.transform(re, im, false)
            }
        }
    }

    fun reset() {
        for (c in 0 until channels) {
            previous[c].fill(0f)
            for (p in 0 until partitions) {
                historyRe[c][p].fill(0f)
                historyIm[c][p].fill(0f)
            }
        }
        head = 0
    }

    /** Decodifica un bloque: [input] tiene [channels] arreglos de [RESONANCE_BLOCK] muestras. */
    fun process(input: Array<FloatArray>, outLeft: FloatArray, outRight: FloatArray) {
        head = (head + 1) % partitions
        sumPosRe.fill(0f)
        sumPosIm.fill(0f)
        sumNegRe.fill(0f)
        sumNegIm.fill(0f)
        for (c in 0 until channels) {
            val xr = historyRe[c][head]
            val xi = historyIm[c][head]
            val prev = previous[c]
            val cur = input[c]
            for (i in 0 until block) {
                xr[i] = prev[i]
                xr[block + i] = cur[i]
                prev[i] = cur[i]
            }
            xi.fill(0f)
            fft.transform(xr, xi, false)

            val accRe = if (negative[c]) sumNegRe else sumPosRe
            val accIm = if (negative[c]) sumNegIm else sumPosIm
            for (p in 0 until partitions) {
                val slot = (head - p + partitions) % partitions
                val ar = historyRe[c][slot]
                val ai = historyIm[c][slot]
                val hr = filterRe[c][p]
                val hi = filterIm[c][p]
                for (k in 0 until fftSize) {
                    accRe[k] += ar[k] * hr[k] - ai[k] * hi[k]
                    accIm[k] += ar[k] * hi[k] + ai[k] * hr[k]
                }
            }
        }
        for (k in 0 until fftSize) {
            leftRe[k] = sumPosRe[k] + sumNegRe[k]
            leftIm[k] = sumPosIm[k] + sumNegIm[k]
            rightRe[k] = sumPosRe[k] - sumNegRe[k]
            rightIm[k] = sumPosIm[k] - sumNegIm[k]
        }
        fft.transform(leftRe, leftIm, true)
        fft.transform(rightRe, rightIm, true)
        val scale = 1f / fftSize
        for (i in 0 until block) {
            outLeft[i] = leftRe[block + i] * scale
            outRight[i] = rightRe[block + i] * scale
        }
    }
}

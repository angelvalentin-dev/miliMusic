package com.metrolist.music.playback.audio.resonance

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Piezas básicas del motor Resonance Audio (portado de Google, Apache License 2.0): FFT, lectura de WAV,
 * remuestreo de las HRIR y generadores de ruido deterministas iguales a los del proyecto original.
 * No depende de Android.
 */

/** Tamaño de bloque con el que trabaja todo el motor (como el frames_per_buffer de Resonance Audio). */
internal const val RESONANCE_BLOCK = 256

/** FFT compleja radix-2 en el lugar y sin escalar (la inversa tampoco divide por N). */
internal class ResonanceFft(val size: Int) {
    private val cosTable = FloatArray(size / 2)
    private val sinTable = FloatArray(size / 2)
    private val reverse = IntArray(size)

    init {
        require(size >= 2 && (size and (size - 1)) == 0) { "El tamaño de la FFT debe ser potencia de 2" }
        for (i in 0 until size / 2) {
            val angle = 2.0 * PI * i / size
            cosTable[i] = cos(angle).toFloat()
            sinTable[i] = sin(angle).toFloat()
        }
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) reverse[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = size
        for (i in 0 until n) {
            val j = reverse[i]
            if (j > i) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }
        var length = 2
        while (length <= n) {
            val half = length shr 1
            val step = n / length
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + half) {
                    val wr = cosTable[k]
                    val wi = if (inverse) sinTable[k] else -sinTable[k]
                    val xr = re[j + half]
                    val xi = im[j + half]
                    val tr = xr * wr - xi * wi
                    val ti = xr * wi + xi * wr
                    re[j + half] = re[j] - tr
                    im[j + half] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                start += length
            }
            length = length shl 1
        }
    }
}

/** Contenido de un WAV de 16 bits: un arreglo de muestras (de -1 a 1) por canal. */
internal class WavData(val sampleRate: Int, val channels: Array<FloatArray>) {
    val frames: Int get() = if (channels.isEmpty()) 0 else channels[0].size

    companion object {
        fun parse(bytes: ByteArray): WavData {
            fun u16(p: Int) = (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8)
            fun u32(p: Int) = u16(p) or (u16(p + 2) shl 16)
            require(bytes.size > 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "WAV no válido" }
            var position = 12
            var channelCount = 0
            var rate = 0
            var bits = 0
            var dataStart = -1
            var dataSize = 0
            while (position + 8 <= bytes.size) {
                val id = String(bytes, position, 4, Charsets.US_ASCII)
                val size = u32(position + 4)
                val body = position + 8
                if (id == "fmt ") {
                    channelCount = u16(body + 2)
                    rate = u32(body + 4)
                    bits = u16(body + 14)
                } else if (id == "data") {
                    dataStart = body
                    dataSize = min(size, bytes.size - body)
                    break
                }
                position = body + size + (size and 1)
            }
            require(dataStart >= 0 && channelCount > 0 && bits == 16) { "Solo se admite WAV de 16 bits" }
            val frames = dataSize / (2 * channelCount)
            val out = Array(channelCount) { FloatArray(frames) }
            var p = dataStart
            for (f in 0 until frames) {
                for (c in 0 until channelCount) {
                    out[c][f] = (u16(p).toShort().toInt()) / 32768f
                    p += 2
                }
            }
            return WavData(rate, out)
        }
    }
}

/** Remuestreo con sinc ventaneada (Blackman). Conserva el valor de las muestras, como el remuestreador de Resonance. */
internal object ResonanceResampler {
    fun resample(input: FloatArray, sourceRate: Int, targetRate: Int): FloatArray {
        if (sourceRate == targetRate) return input.copyOf()
        val ratio = targetRate.toDouble() / sourceRate
        val outLength = Math.ceil(input.size * ratio).toInt()
        val cutoff = min(1.0, ratio)
        val halfWidth = 24.0 / cutoff
        val out = FloatArray(outLength)
        for (n in 0 until outLength) {
            val t = n / ratio
            val first = max(0, floor(t - halfWidth).toInt() + 1)
            val last = min(input.size - 1, floor(t + halfWidth).toInt())
            var sum = 0.0
            for (m in first..last) {
                val u = t - m
                val arg = PI * cutoff * u
                val sinc = if (abs(arg) < 1e-9) 1.0 else sin(arg) / arg
                val x = u / halfWidth // de -1 a 1
                val window = 0.42 + 0.5 * cos(PI * x) + 0.08 * cos(2.0 * PI * x)
                sum += input[m] * cutoff * sinc * window
            }
            out[n] = sum.toFloat()
        }
        return out
    }
}

/** Ruido determinista igual al de dsp/utils.cc de Resonance Audio (congruencial lineal y Box-Muller). */
internal object ResonanceNoise {
    private const val MULTIPLIER = 1664525L
    private const val INCREMENT = 1013904223L
    private const val INT32_TO_FLOAT = 1.0 / 4294967295.0

    fun uniform(min: Float, max: Float, seed: Long, out: FloatArray) {
        var state = seed and 0xFFFFFFFFL
        val scale = INT32_TO_FLOAT * (max - min)
        for (i in out.indices) {
            state = (state * MULTIPLIER + INCREMENT) and 0xFFFFFFFFL
            out[i] = (min + state * scale).toFloat()
        }
    }

    fun gaussian(seed: Long, out: FloatArray) {
        uniform(0f, 1f, seed, out)
        val n = out.size
        var i = 0
        while (i < n - 1) {
            val partOne = sqrt(-2.0 * kotlin.math.ln(max(out[i].toDouble(), 1e-30)))
            val partTwo = 2.0 * PI * out[i + 1]
            out[i] = (partOne * cos(partTwo)).toFloat()
            out[i + 1] = (partOne * sin(partTwo)).toFloat()
            i += 2
        }
        if (n % 2 > 0) out[n - 1] = out[0]
    }

    /** Ruido gaussiano filtrado con un pasa-banda de una octava (biquad de Resonance Audio). */
    fun bandLimitedGaussian(centerHz: Double, sampleRate: Int, seed: Long, out: FloatArray) {
        gaussian(seed, out)
        val w0 = 2.0 * PI * centerHz / sampleRate
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 * kotlin.math.sinh(0.34657359027997264 * w0 / sinW0)
        val a0 = 1.0 + alpha
        val a1 = -2.0 * cosW0 / a0
        val a2 = (1.0 - alpha) / a0
        val b0 = alpha / a0
        val b2 = -alpha / a0
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in out.indices) {
            val x = out[i].toDouble()
            val y = b0 * x + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            out[i] = y.toFloat()
        }
    }
}

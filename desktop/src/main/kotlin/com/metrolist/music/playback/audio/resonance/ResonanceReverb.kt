package com.metrolist.music.playback.audio.resonance

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Reverberación de cola de Resonance Audio (Google, Apache License 2.0): reverberación espectral (STFT de 4096
 * muestras con realimentación de la magnitud por banda y fase aleatoria) más el compensador del inicio de la
 * reverberación (un filtro estéreo de 6144 muestras hecho con ruido por octavas). Las tablas son las originales.
 */

private val OCTAVE_CENTRES = doubleArrayOf(31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0)
private const val DEFAULT_SAMPLE_RATE = 48000.0
private const val MIN_REVERB_TIME_48K = 0.15
private const val TIME_STEP_48K = 0.01
private const val NUM_FEEDBACK_VALUES = 2485
private const val REVERB_LOOKUP_OFFSET = 15 // 0,15 s / 0,01 s

/** Índice de la tabla de realimentación para un RT60, o -1 si es demasiado corto para la reverberación espectral. */
private fun feedbackIndexFromRt60(rt60: Double, sampleRate: Int): Int {
    val scale = sampleRate / DEFAULT_SAMPLE_RATE
    if (rt60 * scale < MIN_REVERB_TIME_48K) return -1
    val raw = ((rt60 * scale) / TIME_STEP_48K).toInt() - REVERB_LOOKUP_OFFSET
    return raw.coerceIn(0, NUM_FEEDBACK_VALUES - 1)
}

private fun octaveBandCount(sampleRate: Int): Int =
    min(OCTAVE_CENTRES.size, log2(0.5 * sampleRate / 31.25).roundToInt())

/** Reverberación espectral: entrada mono, salida estéreo con retardo de 1024 muestras como en Resonance. */
internal class SpectralReverb(private val sampleRate: Int) {
    private val fft = ResonanceFft(FFT_SIZE)
    private val cosPhase = FloatArray(NOISE_LENGTH)
    private val sinPhase = FloatArray(NOISE_LENGTH)
    private val unscaledWindow = FloatArray(FFT_SIZE)
    private val window = FloatArray(FFT_SIZE)
    private val feedback = FloatArray(MAG_LENGTH)
    private val compensation = FloatArray(MAG_LENGTH)
    private val magnitudeDelay = Array(MAGNITUDE_DELAY) { FloatArray(MAG_LENGTH) }
    private var magnitudeIndex = 0
    private val inputWindow = FloatArray(FFT_SIZE)
    private val pending = FloatArray(OVERLAP)
    private var pendingCount = 0
    private val accumulators = Array(2) { Array(NUM_OVERLAP) { FloatArray(OVERLAP) } }
    private var overlapIndex = 0
    private val rings = Array(2) { FloatArray(RING_SIZE) }
    private var ringRead = 0
    private var ringWrite = OVERLAP // relleno inicial de ceros: 1024 muestras de retardo
    private var randomState = 12345L

    private val magnitude = FloatArray(MAG_LENGTH)
    private val scaledMagnitude = FloatArray(MAG_LENGTH)
    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)
    private val outTime = Array(4) { FloatArray(FFT_SIZE) }

    private var gainNearZero = false
    private var feedbackNearZero = false

    init {
        val phases = FloatArray(NOISE_LENGTH)
        ResonanceNoise.uniform(0f, PI.toFloat(), 1L, phases)
        for (i in phases.indices) {
            cosPhase[i] = cos(phases[i].toDouble()).toFloat()
            sinPhase[i] = sin(phases[i].toDouble()).toFloat()
        }
        // Ventana "tukey" hecha con tres Hann solapadas, con el escalado de la FFT inversa.
        val hann = FloatArray(MAG_LENGTH) { (0.75 * 0.5 * (1.0 - cos(2.0 * PI * it / (MAG_LENGTH - 1)))).toFloat() }
        var offset = 0
        while (offset < FFT_SIZE - OVERLAP) {
            for (i in 0 until MAG_LENGTH) {
                val target = offset + i
                if (target < FFT_SIZE) unscaledWindow[target] += hann[i]
            }
            offset += OVERLAP
        }
        for (i in 0 until FFT_SIZE) unscaledWindow[i] /= FFT_SIZE.toFloat()
        unscaledWindow.copyInto(window)
    }

    fun setGain(gain: Float) {
        for (i in 0 until FFT_SIZE) window[i] = unscaledWindow[i] * gain
        gainNearZero = gain <= 0.001f
        if (gainNearZero || feedbackNearZero) clearInput()
    }

    fun setRt60PerOctaveBand(rt60: DoubleArray) {
        feedback.fill(0f)
        compensation.fill(0f)
        val table = ResonanceTables.reverbFeedback
        val comp = ResonanceTables.reverbMagnitudeCompensation
        val frequencyStep = sampleRate.toDouble() / FFT_SIZE
        var index = feedbackIndexFromRt60(rt60[0], sampleRate)
        var currentFeedback = if (index < 0) 0f else table[index]
        var currentCompensation = if (index < 0) 0f else comp[index]
        val maxBin = min((OCTAVE_CENTRES[OCTAVE_CENTRES.size - 1] * sqrt(2.0) / frequencyStep).toInt(), MAG_LENGTH)
        var upperEdge = OCTAVE_CENTRES[0] * sqrt(2.0)
        var band = 0
        for (i in 0 until maxBin) {
            val frequency = i * frequencyStep
            if (frequency > upperEdge && band < OCTAVE_CENTRES.size - 1) {
                band++
                upperEdge = OCTAVE_CENTRES[band] * sqrt(2.0)
                index = feedbackIndexFromRt60(rt60[band], sampleRate)
                currentFeedback = if (index < 0) 0f else table[index]
                currentCompensation = if (index < 0) 0f else comp[index]
            }
            feedback[i] = currentFeedback
            compensation[i] = currentCompensation
        }
        var sum = 0f
        for (v in feedback) sum += v
        feedbackNearZero = sum < table[0]
        if (gainNearZero || feedbackNearZero) clearInput()
    }

    fun reset() {
        clearInput()
        for (m in magnitudeDelay) m.fill(0f)
        for (a in accumulators) for (b in a) b.fill(0f)
        for (r in rings) r.fill(0f)
        inputWindow.fill(0f)
        magnitudeIndex = 0
        overlapIndex = 0
        ringRead = 0
        ringWrite = OVERLAP
    }

    private fun clearInput() {
        pendingCount = 0
        pending.fill(0f)
    }

    /** Procesa un bloque mono y escribe el estéreo en [outLeft] y [outRight]. */
    fun process(input: FloatArray, outLeft: FloatArray, outRight: FloatArray) {
        val n = input.size
        if (gainNearZero || feedbackNearZero) {
            outLeft.fill(0f, 0, n)
            outRight.fill(0f, 0, n)
            return
        }
        var i = 0
        while (i < n) {
            val take = min(n - i, OVERLAP - pendingCount)
            System.arraycopy(input, i, pending, pendingCount, take)
            pendingCount += take
            i += take
            if (pendingCount == OVERLAP) {
                hop()
                pendingCount = 0
            }
        }
        for (k in 0 until n) {
            val p = (ringRead + k) and (RING_SIZE - 1)
            outLeft[k] = rings[0][p]
            outRight[k] = rings[1][p]
        }
        ringRead = (ringRead + n) and (RING_SIZE - 1)
    }

    private fun hop() {
        System.arraycopy(inputWindow, OVERLAP, inputWindow, 0, FFT_SIZE - OVERLAP)
        System.arraycopy(pending, 0, inputWindow, FFT_SIZE - OVERLAP, OVERLAP)
        System.arraycopy(inputWindow, 0, re, 0, FFT_SIZE)
        im.fill(0f)
        fft.transform(re, im, false)
        magnitude[0] = abs(re[0])
        for (k in 1 until MAG_LENGTH - 1) magnitude[k] = sqrt(re[k] * re[k] + im[k] * im[k])
        magnitude[MAG_LENGTH - 1] = abs(re[MAG_LENGTH - 1])
        for (k in 0 until MAG_LENGTH) scaledMagnitude[k] = magnitude[k] * compensation[k]

        nextReverbBlock(magnitudeIndex, outTime[0], outTime[1])
        magnitudeIndex = (magnitudeIndex + 1) % MAGNITUDE_DELAY
        nextReverbBlock(magnitudeIndex, outTime[2], outTime[3])

        for (ch in 0 until 2) {
            val a = outTime[ch]
            val b = outTime[ch + 2]
            for (k in 0 until FFT_SIZE) a[k] = (a[k] + b[k]) * window[k]
            for (part in 0 until NUM_OVERLAP) {
                val target = accumulators[ch][(overlapIndex + part) % NUM_OVERLAP]
                val base = part * OVERLAP
                for (k in 0 until OVERLAP) target[k] += a[base + k]
            }
            val ready = accumulators[ch][overlapIndex]
            val ring = rings[ch]
            for (k in 0 until OVERLAP) ring[(ringWrite + k) and (RING_SIZE - 1)] = ready[k]
            ready.fill(0f)
        }
        ringWrite = (ringWrite + OVERLAP) and (RING_SIZE - 1)
        overlapIndex = (overlapIndex + 1) % NUM_OVERLAP
    }

    private fun nextReverbBlock(delayIndex: Int, left: FloatArray, right: FloatArray) {
        val delay = magnitudeDelay[delayIndex]
        for (k in 0 until MAG_LENGTH) {
            val value = scaledMagnitude[k] + delay[k] * feedback[k]
            scaledTemp[k] = value
            delay[k] = value
        }
        for (ch in 0 until 2) {
            val offset = nextRandomOffset()
            re.fill(0f)
            im.fill(0f)
            re[0] = scaledTemp[0]
            re[MAG_LENGTH - 1] = -scaledTemp[MAG_LENGTH - 1]
            for (k in 1 until MAG_LENGTH - 1) {
                val m = scaledTemp[k]
                val r = m * cosPhase[offset + k]
                val q = m * sinPhase[offset + k]
                re[k] = r
                im[k] = q
                re[FFT_SIZE - k] = r
                im[FFT_SIZE - k] = -q
            }
            fft.transform(re, im, true)
            System.arraycopy(re, 0, if (ch == 0) left else right, 0, FFT_SIZE)
        }
    }

    private val scaledTemp = FloatArray(MAG_LENGTH)

    private fun nextRandomOffset(): Int {
        randomState = (randomState * 1664525L + 1013904223L) and 0xFFFFFFFFL
        return ((randomState ushr 8) % (NOISE_LENGTH - MAG_LENGTH)).toInt()
    }

    private companion object {
        const val FFT_SIZE = 4096
        const val MAG_LENGTH = FFT_SIZE / 2 + 1
        const val NUM_OVERLAP = 4
        const val OVERLAP = FFT_SIZE / NUM_OVERLAP
        const val MAGNITUDE_DELAY = 3
        const val NOISE_LENGTH = 16384
        const val RING_SIZE = 8192
    }
}

/**
 * Compensador del inicio de la reverberación: la reverberación espectral tarda en "arrancar", así que se le suma la
 * entrada retardada 1024 muestras y filtrada con un núcleo estéreo de 6144 muestras (ruido por octavas con la
 * envolvente de las curvas de corrección de Resonance).
 */
internal class ReverbOnsetCompensator(private val sampleRate: Int) {
    private val block = RESONANCE_BLOCK
    private val fftSize = 2 * block
    private val fft = ResonanceFft(fftSize)
    private val partitions = KERNEL_LENGTH / block
    private val bands = octaveBandCount(sampleRate)

    private val noiseLeft = Array(bands) { FloatArray(KERNEL_LENGTH) }
    private val noiseRight = Array(bands) { FloatArray(KERNEL_LENGTH) }
    private val baseLow = FloatArray(KERNEL_LENGTH)
    private val baseHigh = FloatArray(KERNEL_LENGTH)

    private val kernelRe = Array(2) { Array(partitions) { FloatArray(fftSize) } }
    private val kernelIm = Array(2) { Array(partitions) { FloatArray(fftSize) } }
    private val historyRe = Array(partitions) { FloatArray(fftSize) }
    private val historyIm = Array(partitions) { FloatArray(fftSize) }
    private val previous = FloatArray(block)
    private var head = 0
    private val delayLine = FloatArray(DELAY_RING)
    private var delayWrite = 0
    private val delayed = FloatArray(block)
    private val accRe = Array(2) { FloatArray(fftSize) }
    private val accIm = Array(2) { FloatArray(fftSize) }
    private val kernelLeft = FloatArray(KERNEL_LENGTH)
    private val kernelRight = FloatArray(KERNEL_LENGTH)
    private var hasKernel = false

    init {
        for (band in 0 until bands) {
            ResonanceNoise.bandLimitedGaussian(OCTAVE_CENTRES[band], sampleRate, 1L, noiseLeft[band])
            ResonanceNoise.bandLimitedGaussian(OCTAVE_CENTRES[band], sampleRate, 2L, noiseRight[band])
            var peakLeft = 0f
            var peakRight = 0f
            for (i in 0 until KERNEL_LENGTH) {
                peakLeft = max(peakLeft, abs(noiseLeft[band][i]))
                peakRight = max(peakRight, abs(noiseRight[band][i]))
            }
            // Igual que Resonance: el ruido de cada banda se multiplica por su pico máximo.
            val scale = max(peakLeft, peakRight)
            for (i in 0 until KERNEL_LENGTH) {
                noiseLeft[band][i] *= scale
                noiseRight[band][i] *= scale
            }
        }
        val offset = 3584.5
        val curveScale = 0.00027897893709025
        val high = doubleArrayOf(0.207891278205479, -0.32101050261694, 0.124608132159297, 0.0119620847734548, -0.0093840571415877)
        val low = doubleArrayOf(0.0277040197264401, -0.0394421854392145, 0.0519110103856154, -0.0778183422829366, 0.0343221444553963)
        for (i in 0 until KERNEL_LENGTH) {
            val t = (i - offset) * curveScale
            var h = high[0]
            var l = low[0]
            var power = t
            for (k in 1 until high.size) {
                h += power * high[k]
                l += power * low[k]
                power *= t
            }
            baseHigh[i] = max(h, 0.0).toFloat()
            baseLow[i] = max(l, 0.0).toFloat()
        }
    }

    /** Reconstruye el núcleo para los RT60 (9 bandas) y la ganancia dados. */
    fun update(rt60: DoubleArray, gain: Float) {
        kernelLeft.fill(0f)
        kernelRight.fill(0f)
        val multipliers = ResonanceTables.onsetCurveMultipliers
        val highCurve = ResonanceTables.onsetHighCurve
        val lowCurve = ResonanceTables.onsetLowCurve
        for (band in 0 until bands) {
            val index = feedbackIndexFromRt60(rt60[band], sampleRate)
            val nl = noiseLeft[band]
            val nr = noiseRight[band]
            if (index >= 0) {
                val scale = multipliers[index]
                val useHigh = index >= CURVE_CHANGEOVER_INDEX
                val base = if (useHigh) baseHigh else baseLow
                val adder = if (useHigh) highCurve else lowCurve
                for (t in 0 until KERNEL_LENGTH) {
                    val envelope = base[t] + scale * adder[t]
                    kernelLeft[t] += envelope * gain * nl[t]
                    kernelRight[t] += envelope * gain * nr[t]
                }
            } else {
                // RT60 tan corto que la reverberación espectral no actúa: el núcleo es solo una caída exponencial.
                val minTime = MIN_REVERB_TIME_48K * (sampleRate / DEFAULT_SAMPLE_RATE)
                val effective = if (rt60[band] <= minTime) rt60[band] else 0.0
                val exponent = if (abs(effective) > 1e-6) exp(-ln(1000.0) / (sampleRate * effective)) else 0.0
                var coefficient = exponent
                for (t in 0 until KERNEL_LENGTH) {
                    kernelLeft[t] += (coefficient * gain * nl[t]).toFloat()
                    kernelRight[t] += (coefficient * gain * nr[t]).toFloat()
                    coefficient *= exponent
                }
            }
        }
        for (ch in 0 until 2) {
            val source = if (ch == 0) kernelLeft else kernelRight
            for (p in 0 until partitions) {
                val re = kernelRe[ch][p]
                val im = kernelIm[ch][p]
                re.fill(0f)
                im.fill(0f)
                System.arraycopy(source, p * block, re, 0, block)
                fft.transform(re, im, false)
            }
        }
        hasKernel = true
    }

    fun reset() {
        previous.fill(0f)
        delayLine.fill(0f)
        for (p in 0 until partitions) {
            historyRe[p].fill(0f)
            historyIm[p].fill(0f)
        }
        head = 0
        delayWrite = 0
    }

    /** Suma al [outLeft] y [outRight] el inicio de la reverberación de un bloque mono. */
    fun processAdd(input: FloatArray, outLeft: FloatArray, outRight: FloatArray) {
        for (i in 0 until block) {
            delayLine[(delayWrite + i) and (DELAY_RING - 1)] = input[i]
        }
        for (i in 0 until block) {
            delayed[i] = delayLine[(delayWrite + i - ONSET_DELAY) and (DELAY_RING - 1)]
        }
        delayWrite = (delayWrite + block) and (DELAY_RING - 1)
        if (!hasKernel) return

        head = (head + 1) % partitions
        val xr = historyRe[head]
        val xi = historyIm[head]
        for (i in 0 until block) {
            xr[i] = previous[i]
            xr[block + i] = delayed[i]
            previous[i] = delayed[i]
        }
        xi.fill(0f)
        fft.transform(xr, xi, false)
        for (ch in 0 until 2) {
            val ar = accRe[ch]
            val ai = accIm[ch]
            ar.fill(0f)
            ai.fill(0f)
            for (p in 0 until partitions) {
                val slot = (head - p + partitions) % partitions
                val hr = historyRe[slot]
                val hi = historyIm[slot]
                val kr = kernelRe[ch][p]
                val ki = kernelIm[ch][p]
                for (k in 0 until fftSize) {
                    ar[k] += hr[k] * kr[k] - hi[k] * ki[k]
                    ai[k] += hr[k] * ki[k] + hi[k] * kr[k]
                }
            }
            fft.transform(ar, ai, true)
        }
        val scale = 1f / fftSize
        for (i in 0 until block) {
            outLeft[i] += accRe[0][block + i] * scale
            outRight[i] += accRe[1][block + i] * scale
        }
    }

    private companion object {
        const val KERNEL_LENGTH = 6144
        const val ONSET_DELAY = 1024
        const val DELAY_RING = 4096
        const val CURVE_CHANGEOVER_INDEX = 51
    }
}

/** Reverberación completa de Resonance Audio: espectral + compensador del inicio. Trabaja por bloques. */
internal class ResonanceReverb(sampleRate: Int) {
    private val spectral = SpectralReverb(sampleRate)
    private val onset = ReverbOnsetCompensator(sampleRate)
    private val rt60 = DoubleArray(ResonanceRoom.BANDS)
    private var gain = 0f
    private var configured = false

    /** Cambia los tiempos (9 bandas) y la ganancia; solo reconstruye lo que cambió. */
    fun update(newRt60: DoubleArray, newGain: Float) {
        val sameTimes = configured && newRt60.indices.all { abs(newRt60[it] - rt60[it]) < 1e-6 }
        val sameGain = configured && newGain == gain
        if (sameTimes && sameGain) return
        for (i in rt60.indices) rt60[i] = newRt60[i]
        gain = newGain
        configured = true
        spectral.setRt60PerOctaveBand(rt60)
        spectral.setGain(gain)
        onset.update(rt60, gain)
    }

    fun reset() {
        spectral.reset()
        onset.reset()
    }

    /** [input] es el envío mono ya escalado; el estéreo resultante queda en [outLeft] y [outRight]. */
    fun process(input: FloatArray, outLeft: FloatArray, outRight: FloatArray) {
        spectral.process(input, outLeft, outRight)
        onset.processAdd(input, outLeft, outRight)
    }
}

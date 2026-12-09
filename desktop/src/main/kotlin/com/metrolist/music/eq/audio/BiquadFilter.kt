package com.metrolist.music.eq.audio

import com.metrolist.music.eq.data.FilterType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Biquad filter implementation for EQ
 * Supports peaking (PK), low-shelf (LSC), and high-shelf (HSC) filters
 * Based on Robert Bristow-Johnson's Audio EQ Cookbook
 */
class BiquadFilter(
    private val sampleRate: Int,
    private val frequency: Double,
    private val gain: Double,
    private val q: Double = 1.41,
    private val filterType: FilterType = FilterType.PK
) {
    // Filter coefficients
    private var a0 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var b0 = 0.0
    private var b1 = 0.0
    private var b2 = 0.0

    // State variables for filtering (per channel)
    private var x1L = 0.0
    private var x2L = 0.0
    private var y1L = 0.0
    private var y2L = 0.0

    private var x1R = 0.0
    private var x2R = 0.0
    private var y1R = 0.0
    private var y2R = 0.0

    // Coeficientes que se están usando mientras dura la transición suave, y su paso por muestra.
    private var rampRemaining = 0
    private var cb0 = 0.0
    private var cb1 = 0.0
    private var cb2 = 0.0
    private var ca1 = 0.0
    private var ca2 = 0.0
    private var db0 = 0.0
    private var db1 = 0.0
    private var db2 = 0.0
    private var da1 = 0.0
    private var da2 = 0.0

    init {
        calculateCoefficients()
    }

    /**
     * Calculate biquad filter coefficients based on filter type
     * Based on Robert Bristow-Johnson's Audio EQ Cookbook
     */
    private fun calculateCoefficients() {
        when (filterType) {
            FilterType.PK -> calculatePeakingCoefficients()
            FilterType.LSC -> calculateLowShelfCoefficients()
            FilterType.HSC -> calculateHighShelfCoefficients()
            else -> {
                // Handle any unexpected filter type
                calculatePeakingCoefficients()
            }
        }
    }

    /**
     * Calculate peaking EQ coefficients (PK)
     * Boosts or cuts around a center frequency
     */
    private fun calculatePeakingCoefficients() {
        val A = 10.0.pow(gain / 40.0) // Gain in linear scale
        val omega = 2.0 * PI * frequency / sampleRate
        val sinOmega = sin(omega)
        val cosOmega = cos(omega)
        val alpha = sinOmega / (2.0 * q)

        // Peaking EQ coefficients
        b0 = 1.0 + alpha * A
        b1 = -2.0 * cosOmega
        b2 = 1.0 - alpha * A
        a0 = 1.0 + alpha / A
        a1 = -2.0 * cosOmega
        a2 = 1.0 - alpha / A

        // Normalize coefficients
        b0 /= a0
        b1 /= a0
        b2 /= a0
        a1 /= a0
        a2 /= a0
        a0 = 1.0
    }

    /**
     * Calculate low-shelf coefficients (LSC)
     * Boosts or cuts frequencies below the cutoff frequency
     */
    private fun calculateLowShelfCoefficients() {
        val A = sqrt(10.0.pow(gain / 20.0)) // Gain amplitude
        val omega = 2.0 * PI * frequency / sampleRate
        val sinOmega = sin(omega)
        val cosOmega = cos(omega)
        val S = 1.0 // Shelf slope parameter (could be made adjustable)
        val alpha = sinOmega / 2.0 * sqrt((A + 1.0 / A) * (1.0 / S - 1.0) + 2.0)
        val sqrtA = sqrt(A)

        // Low-shelf coefficients
        val aPlusOne = A + 1.0
        val aMinusOne = A - 1.0
        val twoSqrtAAlpha = 2.0 * sqrtA * alpha

        b0 = A * (aPlusOne - aMinusOne * cosOmega + twoSqrtAAlpha)
        b1 = 2.0 * A * (aMinusOne - aPlusOne * cosOmega)
        b2 = A * (aPlusOne - aMinusOne * cosOmega - twoSqrtAAlpha)
        a0 = aPlusOne + aMinusOne * cosOmega + twoSqrtAAlpha
        a1 = -2.0 * (aMinusOne + aPlusOne * cosOmega)
        a2 = aPlusOne + aMinusOne * cosOmega - twoSqrtAAlpha

        // Normalize coefficients
        b0 /= a0
        b1 /= a0
        b2 /= a0
        a1 /= a0
        a2 /= a0
        a0 = 1.0
    }

    /**
     * Calculate high-shelf coefficients (HSC)
     * Boosts or cuts frequencies above the cutoff frequency
     */
    private fun calculateHighShelfCoefficients() {
        val A = sqrt(10.0.pow(gain / 20.0)) // Gain amplitude
        val omega = 2.0 * PI * frequency / sampleRate
        val sinOmega = sin(omega)
        val cosOmega = cos(omega)
        val S = 1.0 // Shelf slope parameter (could be made adjustable)
        val alpha = sinOmega / 2.0 * sqrt((A + 1.0 / A) * (1.0 / S - 1.0) + 2.0)
        val sqrtA = sqrt(A)

        // High-shelf coefficients
        val aPlusOne = A + 1.0
        val aMinusOne = A - 1.0
        val twoSqrtAAlpha = 2.0 * sqrtA * alpha

        b0 = A * (aPlusOne + aMinusOne * cosOmega + twoSqrtAAlpha)
        b1 = -2.0 * A * (aMinusOne + aPlusOne * cosOmega)
        b2 = A * (aPlusOne + aMinusOne * cosOmega - twoSqrtAAlpha)
        a0 = aPlusOne - aMinusOne * cosOmega + twoSqrtAAlpha
        a1 = 2.0 * (aMinusOne - aPlusOne * cosOmega)
        a2 = aPlusOne - aMinusOne * cosOmega - twoSqrtAAlpha

        // Normalize coefficients
        b0 /= a0
        b1 /= a0
        b2 /= a0
        a1 /= a0
        a2 /= a0
        a0 = 1.0
    }

    /**
     * Process a single sample (mono)
     */
    fun processSample(input: Double): Double {
        val output = b0 * input + b1 * x1L + b2 * x2L - a1 * y1L - a2 * y2L

        // Update state
        x2L = x1L
        x1L = input
        y2L = y1L
        y1L = output

        return output
    }

    /**
     * Process stereo samples (left and right channels)
     */
    fun processStereo(inputLeft: Double, inputRight: Double): Pair<Double, Double> {
        // Left channel
        val outputLeft = b0 * inputLeft + b1 * x1L + b2 * x2L - a1 * y1L - a2 * y2L
        x2L = x1L
        x1L = inputLeft
        y2L = y1L
        y1L = outputLeft

        // Right channel
        val outputRight = b0 * inputRight + b1 * x1R + b2 * x2R - a1 * y1R - a2 * y2R
        x2R = x1R
        x1R = inputRight
        y2R = y1R
        y1R = outputRight

        return Pair(outputLeft, outputRight)
    }

    /** Indica si este filtro corresponde a la misma banda (frecuencia y tipo). */
    fun isSameBand(otherFrequency: Double, otherType: FilterType): Boolean =
        frequency == otherFrequency && filterType == otherType

    /**
     * Copia la memoria interna de otro filtro de la misma banda. Así, al mover una banda en vivo,
     * las demás no se reinician y no se oyen chasquidos.
     */
    fun copyStateFrom(other: BiquadFilter) {
        x1L = other.x1L
        x2L = other.x2L
        y1L = other.y1L
        y2L = other.y2L
        x1R = other.x1R
        x2R = other.x2R
        y1R = other.y1R
        y2R = other.y2R
        if (other.sampleRate == sampleRate) startRampFrom(other)
    }

    /** Empieza con los coeficientes que el otro filtro tiene ahora y los lleva a los nuevos en unos 12 ms. */
    private fun startRampFrom(other: BiquadFilter) {
        val ramping = other.rampRemaining > 0
        val f0 = if (ramping) other.cb0 else other.b0
        val f1 = if (ramping) other.cb1 else other.b1
        val f2 = if (ramping) other.cb2 else other.b2
        val g1 = if (ramping) other.ca1 else other.a1
        val g2 = if (ramping) other.ca2 else other.a2
        if (f0 == b0 && f1 == b1 && f2 == b2 && g1 == a1 && g2 == a2) return
        val frames = max(1, (sampleRate * RAMP_SECONDS).roundToInt())
        cb0 = f0
        cb1 = f1
        cb2 = f2
        ca1 = g1
        ca2 = g2
        db0 = (b0 - f0) / frames
        db1 = (b1 - f1) / frames
        db2 = (b2 - f2) / frames
        da1 = (a1 - g1) / frames
        da2 = (a2 - g2) / frames
        rampRemaining = frames
    }

    /**
     * Reset filter state (clears history)
     */
    fun reset() {
        rampRemaining = 0
        x1L = 0.0
        x2L = 0.0
        y1L = 0.0
        y2L = 0.0
        x1R = 0.0
        x2R = 0.0
        y1R = 0.0
        y2R = 0.0
    }

    /**
     * Procesa en sitio un bloque de muestras (mono o estéreo intercalado) sin crear objetos,
     * para poder encadenar muchas bandas (hasta 32) sin carga de memoria ni de CPU excesiva.
     */
    fun processBlock(buffer: DoubleArray, frames: Int, channels: Int) {
        var start = 0
        if (rampRemaining > 0) {
            val n = min(frames, rampRemaining)
            processRamping(buffer, n, channels)
            start = n
        }
        if (start < frames) processSteady(buffer, start, frames - start, channels)
    }

    /**
     * Tramo en el que los coeficientes pasan poco a poco de los anteriores a los nuevos. Mover una banda en vivo
     * ya no cambia el filtro de golpe, así que no se oye el "zumbido" de escalones al arrastrar un deslizador.
     */
    private fun processRamping(buffer: DoubleArray, count: Int, channels: Int) {
        var c0 = cb0
        var c1 = cb1
        var c2 = cb2
        var c3 = ca1
        var c4 = ca2
        var idx = 0
        for (i in 0 until count) {
            c0 += db0
            c1 += db1
            c2 += db2
            c3 += da1
            c4 += da2
            val xl = buffer[idx]
            var yl = c0 * xl + c1 * x1L + c2 * x2L - c3 * y1L - c4 * y2L
            if (abs(yl) < DENORMAL_FLOOR) yl = 0.0
            x2L = x1L
            x1L = xl
            y2L = y1L
            y1L = yl
            buffer[idx] = yl
            if (channels > 1) {
                val xr = buffer[idx + 1]
                var yr = c0 * xr + c1 * x1R + c2 * x2R - c3 * y1R - c4 * y2R
                if (abs(yr) < DENORMAL_FLOOR) yr = 0.0
                x2R = x1R
                x1R = xr
                y2R = y1R
                y1R = yr
                buffer[idx + 1] = yr
            }
            idx += channels
        }
        rampRemaining -= count
        cb0 = c0
        cb1 = c1
        cb2 = c2
        ca1 = c3
        ca2 = c4
    }

    private fun processSteady(buffer: DoubleArray, startFrame: Int, count: Int, channels: Int) {
        if (channels == 1) {
            var x1 = x1L
            var x2 = x2L
            var y1 = y1L
            var y2 = y2L
            for (i in startFrame until startFrame + count) {
                val x = buffer[i]
                var y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                if (abs(y) < DENORMAL_FLOOR) y = 0.0
                x2 = x1
                x1 = x
                y2 = y1
                y1 = y
                buffer[i] = y
            }
            x1L = x1
            x2L = x2
            y1L = y1
            y2L = y2
        } else {
            var lx1 = x1L
            var lx2 = x2L
            var ly1 = y1L
            var ly2 = y2L
            var rx1 = x1R
            var rx2 = x2R
            var ry1 = y1R
            var ry2 = y2R
            var idx = startFrame * 2
            for (i in 0 until count) {
                val xl = buffer[idx]
                val xr = buffer[idx + 1]
                var yl = b0 * xl + b1 * lx1 + b2 * lx2 - a1 * ly1 - a2 * ly2
                var yr = b0 * xr + b1 * rx1 + b2 * rx2 - a1 * ry1 - a2 * ry2
                if (abs(yl) < DENORMAL_FLOOR) yl = 0.0
                if (abs(yr) < DENORMAL_FLOOR) yr = 0.0
                lx2 = lx1
                lx1 = xl
                ly2 = ly1
                ly1 = yl
                rx2 = rx1
                rx1 = xr
                ry2 = ry1
                ry1 = yr
                buffer[idx] = yl
                buffer[idx + 1] = yr
                idx += 2
            }
            x1L = lx1
            x2L = lx2
            y1L = ly1
            y2L = ly2
            x1R = rx1
            x2R = rx2
            y1R = ry1
            y2R = ry2
        }
    }

    /**
     * Respuesta en magnitud (dB) de este filtro a una frecuencia dada.
     */
    fun magnitudeDb(freqHz: Double): Double {
        val w = 2.0 * PI * freqHz / sampleRate
        val cos1 = cos(w)
        val sin1 = sin(w)
        val cos2 = cos(2.0 * w)
        val sin2 = sin(2.0 * w)
        val nr = b0 + b1 * cos1 + b2 * cos2
        val ni = -(b1 * sin1 + b2 * sin2)
        val dr = 1.0 + a1 * cos1 + a2 * cos2
        val di = -(a1 * sin1 + a2 * sin2)
        val num = nr * nr + ni * ni
        val den = dr * dr + di * di
        if (den <= 0.0 || num <= 0.0) return -200.0
        return 10.0 * log10(num / den)
    }

    private companion object {
        const val DENORMAL_FLOOR = 1e-25

        /** Duración de la transición suave entre dos ajustes de la misma banda. */
        const val RAMP_SECONDS = 0.012
    }
}

package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Motor del emulador de bocinas (sin dependencias de Android): da al audio el carácter de una bocina distinta
 * (grande o pequeña, de fiesta, de celular, de radio...) con una cadena de filtros, el ancho estéreo de esa bocina y la
 * mezcla con el audio original. Termina con la protección de salida ([OutputGuard]) para que ninguna bocina emulada
 * suene más fuerte que el original ni sature.
 *
 * El audio sale con [latencyFrames] muestras de retraso (el limitador).
 */
internal class SpeakerEmulatorEngine(private val sampleRate: Int) {
    private val left = Array(MAX_SECTIONS) { SpeakerBiquad() }
    private val right = Array(MAX_SECTIONS) { SpeakerBiquad() }
    private val guard = OutputGuard(sampleRate)

    private var settings = SpeakerEmulatorSettings()
    private var activeSections = 0
    private var width = 1.0
    private var widthTarget = 1.0
    private var profileWidth = 1.0
    private var preserveImage = false
    private var amount = 1.0
    private var levelGain = 1.0

    var outL = 0.0
        private set
    var outR = 0.0
        private set

    /** Muestras de retardo entre la entrada y la salida. */
    val latencyFrames: Int get() = guard.delayFrames

    internal val limiterGain: Double get() = guard.limiterGain

    fun setSettings(value: SpeakerEmulatorSettings) {
        if (value === settings) return
        settings = value
        val sections = buildSections(value)
        activeSections = sections.size
        for (i in sections.indices) {
            left[i].configure(sections[i], sampleRate)
            right[i].configure(sections[i], sampleRate)
        }
        profileWidth = (value.profile.width(value.size) + value.widthAdjust * WIDTH_RANGE).coerceIn(0.0, MAX_WIDTH)
        widthTarget = if (preserveImage) 1.0 else profileWidth
        amount = value.amount.toDouble()
        levelGain = 10.0.pow(value.levelDb / 20.0)
    }

    /**
     * Con un efecto 8D activo se respeta su imagen estéreo: el ancho de la bocina no se aplica (queda en 1) para que el
     * giro del 8D no se estreche hacia el centro; la respuesta en frecuencia de la bocina sí sigue aplicándose.
     */
    fun setPreserveImage(value: Boolean) {
        if (value == preserveImage) return
        preserveImage = value
        widthTarget = if (value) 1.0 else profileWidth
    }

    fun reset() {
        width = widthTarget
        for (b in left) b.reset()
        for (b in right) b.reset()
        guard.reset()
    }

    /** Procesa una trama estéreo de entrada (valores de -1 a 1 aproximadamente). */
    fun process(inL: Double, inR: Double) {
        // El ancho cambia poco a poco (sin saltos) cuando se enciende o apaga un efecto 8D.
        width += (widthTarget - width) * WIDTH_SMOOTHING
        // Ancho estéreo (medio/lados): 0 = mono, 1 = igual, más de 1 = más ancho.
        val mid = 0.5 * (inL + inR)
        val side = 0.5 * (inL - inR) * width
        var l = mid + side
        var r = mid - side
        for (i in 0 until activeSections) {
            l = left[i].process(l)
            r = right[i].process(r)
        }
        val mixL = inL + (l - inL) * amount
        val mixR = inR + (r - inR) * amount
        guard.process(inL, inR, mixL, mixR, levelGain)
        outL = guard.outL
        outR = guard.outR
    }

    /** Respuesta en frecuencia de la cadena de filtros, en decibelios (sin ancho estéreo ni mezcla). Sirve para pruebas. */
    fun magnitudeDb(frequencyHz: Double): Double {
        var total = 1.0
        for (i in 0 until activeSections) total *= left[i].magnitude(frequencyHz, sampleRate)
        return 20.0 * log10(total.coerceAtLeast(1e-9))
    }

    private fun buildSections(s: SpeakerEmulatorSettings): List<SpeakerSection> {
        val list = ArrayList<SpeakerSection>(MAX_SECTIONS)
        list.addAll(s.profile.sections(s.size).take(MAX_SECTIONS - 2))
        if (kotlin.math.abs(s.bassDb) > 0.05f) list.add(SpeakerSection(SpeakerFilterType.LOW_SHELF, 110.0, 0.7, s.bassDb.toDouble()))
        if (kotlin.math.abs(s.trebleDb) > 0.05f) list.add(SpeakerSection(SpeakerFilterType.HIGH_SHELF, 7000.0, 0.7, s.trebleDb.toDouble()))
        return list
    }

    /** Filtro de segundo orden con coeficientes que se pueden cambiar sin perder el estado (fórmulas RBJ). */
    private class SpeakerBiquad {
        private var b0 = 1.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private var z1 = 0.0
        private var z2 = 0.0

        fun configure(section: SpeakerSection, sampleRate: Int) {
            val w0 = 2.0 * PI * section.frequencyHz.coerceIn(10.0, sampleRate * 0.45) / sampleRate
            val cosW = cos(w0)
            val sinW = sin(w0)
            val q = section.q.coerceIn(0.1, 10.0)
            val a = 10.0.pow(section.gainDb / 40.0)
            val nb0: Double
            val nb1: Double
            val nb2: Double
            val na0: Double
            val na1: Double
            val na2: Double
            when (section.type) {
                SpeakerFilterType.LOW_PASS -> {
                    val alpha = sinW / (2.0 * q)
                    nb0 = (1.0 - cosW) / 2.0; nb1 = 1.0 - cosW; nb2 = nb0
                    na0 = 1.0 + alpha; na1 = -2.0 * cosW; na2 = 1.0 - alpha
                }
                SpeakerFilterType.HIGH_PASS -> {
                    val alpha = sinW / (2.0 * q)
                    nb0 = (1.0 + cosW) / 2.0; nb1 = -(1.0 + cosW); nb2 = nb0
                    na0 = 1.0 + alpha; na1 = -2.0 * cosW; na2 = 1.0 - alpha
                }
                SpeakerFilterType.PEAK -> {
                    val alpha = sinW / (2.0 * q)
                    nb0 = 1.0 + alpha * a; nb1 = -2.0 * cosW; nb2 = 1.0 - alpha * a
                    na0 = 1.0 + alpha / a; na1 = -2.0 * cosW; na2 = 1.0 - alpha / a
                }
                SpeakerFilterType.LOW_SHELF -> {
                    val alpha = sinW / 2.0 * sqrt(2.0)
                    val k = 2.0 * sqrt(a) * alpha
                    nb0 = a * ((a + 1.0) - (a - 1.0) * cosW + k)
                    nb1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW)
                    nb2 = a * ((a + 1.0) - (a - 1.0) * cosW - k)
                    na0 = (a + 1.0) + (a - 1.0) * cosW + k
                    na1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW)
                    na2 = (a + 1.0) + (a - 1.0) * cosW - k
                }
                SpeakerFilterType.HIGH_SHELF -> {
                    val alpha = sinW / 2.0 * sqrt(2.0)
                    val k = 2.0 * sqrt(a) * alpha
                    nb0 = a * ((a + 1.0) + (a - 1.0) * cosW + k)
                    nb1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW)
                    nb2 = a * ((a + 1.0) + (a - 1.0) * cosW - k)
                    na0 = (a + 1.0) - (a - 1.0) * cosW + k
                    na1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW)
                    na2 = (a + 1.0) - (a - 1.0) * cosW - k
                }
            }
            b0 = nb0 / na0
            b1 = nb1 / na0
            b2 = nb2 / na0
            a1 = na1 / na0
            a2 = na2 / na0
        }

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            if (kotlin.math.abs(z1) < DENORMAL) z1 = 0.0
            if (kotlin.math.abs(z2) < DENORMAL) z2 = 0.0
            return y
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        /** Módulo (lineal) de la respuesta del filtro a [frequencyHz]. */
        fun magnitude(frequencyHz: Double, sampleRate: Int): Double {
            val w = 2.0 * PI * frequencyHz / sampleRate
            val c1 = cos(w)
            val s1 = sin(w)
            val c2 = cos(2.0 * w)
            val s2 = sin(2.0 * w)
            val numRe = b0 + b1 * c1 + b2 * c2
            val numIm = -(b1 * s1 + b2 * s2)
            val denRe = 1.0 + a1 * c1 + a2 * c2
            val denIm = -(a1 * s1 + a2 * s2)
            return hypot(numRe, numIm) / hypot(denRe, denIm).coerceAtLeast(1e-12)
        }
    }

    private companion object {
        const val MAX_SECTIONS = 10
        const val MAX_WIDTH = 1.8
        const val WIDTH_RANGE = 0.6
        const val WIDTH_SMOOTHING = 0.0005
        const val DENORMAL = 1e-20
    }
}

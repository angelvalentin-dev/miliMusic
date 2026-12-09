package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * Cadena de efectos de audio estéreo, en doble precisión. Orden:
 * ensanchador (con graves protegidos) → crossfeed → graves psicoacústicos → exciter → compresor multibanda →
 * calidez → coro → eco → reverberación → balance/mono → recorte suave (solo si algún efecto puede subir el nivel).
 *
 * - Cada valor cambia con una rampa lineal a lo largo del bloque de audio: sin chasquidos al activar, desactivar o
 *   mover un control. Un efecto apagado (y ya en reposo) deja la señal intacta.
 * - La señal principal lleva siempre el retardo del sobremuestreo del exciter ([HALF_BAND_DELAY_SAMPLES] muestras,
 *   unos 0,3 ms), también cuando no hay efectos, para que el audio no salte al activar o desactivar efectos.
 */
internal class EffectsEngine(private val sampleRate: Int) {
    var outL = 0.0
        private set
    var outR = 0.0
        private set

    // Valores que se están aplicando (se acercan a los deseados con rampa)
    private var width = 1.0
    private var cross = 0.0
    private var bass = 0.0
    private var exciter = 0.0
    private var comp = 0.0
    private var reverbMix = 0.0
    private var balL = 1.0
    private var balR = 1.0
    private var mono = 0.0
    private var echoMix = 0.0
    private var chorusMix = 0.0
    private var tone = 0.0

    // Valores deseados y paso de la rampa por muestra
    private var tWidth = 1.0
    private var tCross = 0.0
    private var tBass = 0.0
    private var tExciter = 0.0
    private var tComp = 0.0
    private var tReverb = 0.0
    private var tBalL = 1.0
    private var tBalR = 1.0
    private var tMono = 0.0
    private var tEcho = 0.0
    private var tChorus = 0.0
    private var tTone = 0.0
    private var dEcho = 0.0
    private var dChorus = 0.0
    private var dTone = 0.0
    private var dWidth = 0.0
    private var dCross = 0.0
    private var dBass = 0.0
    private var dExciter = 0.0
    private var dComp = 0.0
    private var dReverb = 0.0
    private var dBalL = 0.0
    private var dBalR = 0.0
    private var dMono = 0.0
    private var guard = false

    // Ensanchador: los graves del canal "side" no se ensanchan
    private val sideHigh = Biquad(BiquadCoefficients.highPass(sampleRate, WIDENER_BASS_PROTECT_HZ))

    // Crossfeed
    private val crossLowL = Biquad(BiquadCoefficients.lowPass(sampleRate, CROSSFEED_CUTOFF_HZ))
    private val crossLowR = Biquad(BiquadCoefficients.lowPass(sampleRate, CROSSFEED_CUTOFF_HZ))
    private val crossDelay = (CROSSFEED_DELAY_S * sampleRate).toInt().coerceIn(1, CROSS_SIZE - 1)
    private val crossBufferL = DoubleArray(CROSS_SIZE)
    private val crossBufferR = DoubleArray(CROSS_SIZE)
    private var crossPos = 0

    // Graves, exciter, compresor y reverberación
    private val bassFx = BassHarmonics(sampleRate)
    private val exciterL = HarmonicExciter(sampleRate)
    private val exciterR = HarmonicExciter(sampleRate)
    private val compressor = MultibandCompressor(sampleRate)
    private val reverb = FdnReverb(sampleRate)
    private var room = ReverbRoom.MEDIUM
    private var reverbDirty = false

    // Calidez: el tono se inclina hacia graves o agudos con un cruce suave a 800 Hz
    private val toneLowL = Biquad(BiquadCoefficients.lowPass(sampleRate, TONE_CROSSOVER_HZ))
    private val toneLowR = Biquad(BiquadCoefficients.lowPass(sampleRate, TONE_CROSSOVER_HZ))

    // Eco ping-pong: dos líneas de retardo que se pasan el sonido de un lado a otro
    private val echoSize = Integer.highestOneBit(sampleRate.coerceAtLeast(8000)) * 2
    private val echoMask = echoSize - 1
    private val echoBufferL = DoubleArray(echoSize)
    private val echoBufferR = DoubleArray(echoSize)
    private var echoPos = 0
    private var echoDelay = 0.3 * sampleRate
    private var echoDelayTarget = 0.3 * sampleRate
    private var echoFeedback = 0.4
    private var echoDirty = false

    // Coro: dos líneas con lectura modulada y en oposición de fase
    private val chorusBufferL = DoubleArray(CHORUS_SIZE)
    private val chorusBufferR = DoubleArray(CHORUS_SIZE)
    private var chorusPos = 0
    private var chorusPhase = 0.0
    private val chorusBase = CHORUS_BASE_S * sampleRate
    private val chorusDepth = CHORUS_DEPTH_S * sampleRate
    private val chorusStep = CHORUS_RATE_HZ / sampleRate

    // Retardo de la señal principal (alinea con el exciter)
    private val alignL = DoubleArray(ALIGN_SIZE)
    private val alignR = DoubleArray(ALIGN_SIZE)
    private var alignPos = 0

    init {
        reverb.configure(room)
    }

    /**
     * Fija los valores deseados para este bloque de [frames] muestras. Devuelve true si no hay nada que procesar
     * (todo desactivado y ya en reposo): entonces basta [passThrough].
     */
    fun prepare(s: AudioEffectsSettings, frames: Int): Boolean {
        tWidth = if (s.widenerEnabled) s.widenerWidth.coerceIn(0f, 2f).toDouble() else 1.0
        tCross = if (s.crossfeedEnabled) s.crossfeedAmount.coerceIn(0f, 1f).toDouble() else 0.0
        tBass = if (s.bassEnabled) s.bassAmount.coerceIn(0f, 1f).toDouble() else 0.0
        tExciter = if (s.exciterEnabled) s.exciterAmount.coerceIn(0f, 1f).toDouble() else 0.0
        tComp = if (s.compressorEnabled) 1.0 else 0.0
        tReverb = if (s.reverbEnabled) s.reverbMix.coerceIn(0f, 1f).toDouble() else 0.0
        val balance = if (s.balanceEnabled) s.balance.coerceIn(-1f, 1f).toDouble() else 0.0
        tBalL = if (balance > 0.0) 1.0 - balance else 1.0
        tBalR = if (balance < 0.0) 1.0 + balance else 1.0
        tMono = if (s.monoEnabled) 1.0 else 0.0
        tEcho = if (s.echoEnabled) s.echoMix.coerceIn(0f, 1f).toDouble() else 0.0
        tChorus = if (s.chorusEnabled) s.chorusAmount.coerceIn(0f, 1f).toDouble() else 0.0
        tTone = if (s.toneEnabled) s.tone.coerceIn(-1f, 1f).toDouble() else 0.0
        echoFeedback = s.echoFeedback.coerceIn(0f, 0.7f).toDouble()
        echoDelayTarget = (s.echoTimeMs.coerceIn(AudioEffectsSettings.ECHO_MIN_MS, AudioEffectsSettings.ECHO_MAX_MS) / 1000.0 * sampleRate)
            .coerceIn(16.0, echoSize - 8.0)
        // Si el eco no está sonando, el tiempo se fija de golpe; si ya suena, cambia poco a poco para no producir saltos.
        if (echoMix == 0.0) echoDelay = echoDelayTarget

        if (s.reverbRoom != room) {
            room = s.reverbRoom
            reverb.configure(room)
        }
        compressor.setStrength(s.compressorStrength.toDouble())

        val idle = tWidth == 1.0 && tCross == 0.0 && tBass == 0.0 && tExciter == 0.0 && tComp == 0.0 &&
            tReverb == 0.0 && tBalL == 1.0 && tBalR == 1.0 && tMono == 0.0 &&
            tEcho == 0.0 && tChorus == 0.0 && tTone == 0.0 &&
            width == 1.0 && cross == 0.0 && bass == 0.0 && exciter == 0.0 && comp == 0.0 &&
            reverbMix == 0.0 && balL == 1.0 && balR == 1.0 && mono == 0.0 &&
            echoMix == 0.0 && chorusMix == 0.0 && tone == 0.0
        if (idle) return true

        val inv = 1.0 / max(frames, 1)
        dWidth = (tWidth - width) * inv
        dCross = (tCross - cross) * inv
        dBass = (tBass - bass) * inv
        dExciter = (tExciter - exciter) * inv
        dComp = (tComp - comp) * inv
        dReverb = (tReverb - reverbMix) * inv
        dBalL = (tBalL - balL) * inv
        dBalR = (tBalR - balR) * inv
        dMono = (tMono - mono) * inv
        dEcho = (tEcho - echoMix) * inv
        dChorus = (tChorus - chorusMix) * inv
        dTone = (tTone - tone) * inv
        // El recorte suave solo hace falta si algún efecto puede subir el nivel de los picos.
        guard = tWidth != 1.0 || width != 1.0 || tCross > 0.0 || cross > 0.0 || tBass > 0.0 || bass > 0.0 ||
            tExciter > 0.0 || exciter > 0.0 || tComp > 0.0 || comp > 0.0 || tReverb > 0.0 || reverbMix > 0.0 ||
            tEcho > 0.0 || echoMix > 0.0 || tChorus > 0.0 || chorusMix > 0.0 || tTone != 0.0 || tone != 0.0
        return false
    }

    /** Sin efectos: solo el retardo de alineación. El resultado queda en [outL] y [outR]. */
    fun passThrough(l: Double, r: Double) {
        alignL[alignPos] = l
        alignR[alignPos] = r
        val readPos = (alignPos - HALF_BAND_DELAY_SAMPLES) and ALIGN_MASK
        outL = alignL[readPos]
        outR = alignR[readPos]
        alignPos = (alignPos + 1) and ALIGN_MASK
    }

    /** Procesa una muestra estéreo. El resultado queda en [outL] y [outR]. */
    fun process(inputL: Double, inputR: Double) {
        var l = inputL
        var r = inputR
        width += dWidth
        cross += dCross
        bass += dBass
        exciter += dExciter
        comp += dComp
        reverbMix += dReverb
        balL += dBalL
        balR += dBalR
        mono += dMono
        echoMix += dEcho
        chorusMix += dChorus
        tone += dTone

        // 1. Ensanchador estéreo (mid/side). Por debajo de ~200 Hz el "side" no se toca: el grave sigue centrado.
        if (width != 1.0) {
            val mid = (l + r) * 0.5
            val side = (l - r) * 0.5
            val newSide = side + (width - 1.0) * sideHigh.process(side)
            l = mid + newSide
            r = mid - newSide
        }

        // 2. Crossfeed: parte de cada canal (graves suavizados y con ~0,25 ms de retraso) pasa al otro.
        //    Con un sonido central (mono) la salida es idéntica a la entrada: voces y bajo no cambian.
        if (cross > 0.0) {
            val feed = cross * CROSSFEED_MAX_FEED
            val lowL = crossLowL.process(l)
            val lowR = crossLowR.process(r)
            val readPos = (crossPos - crossDelay + CROSS_SIZE) and (CROSS_SIZE - 1)
            val fromL = crossBufferL[readPos]
            val fromR = crossBufferR[readPos]
            crossBufferL[crossPos] = lowL
            crossBufferR[crossPos] = lowR
            crossPos = (crossPos + 1) and (CROSS_SIZE - 1)
            val newL = l + feed * (fromR - fromL)
            val newR = r + feed * (fromL - fromR)
            l = newL
            r = newR
        }

        // 3. Graves psicoacústicos: se añaden solo los armónicos; el grave original no sube de nivel.
        if (bass > 0.0) {
            val harmonics = bassFx.process((l + r) * 0.5) * bass * BASS_GAIN
            l += harmonics
            r += harmonics
        }

        // 4. Exciter. La señal principal se retrasa lo que tarda el sobremuestreo; los armónicos se suman encima.
        alignL[alignPos] = l
        alignR[alignPos] = r
        val readAlign = (alignPos - HALF_BAND_DELAY_SAMPLES) and ALIGN_MASK
        var mainL = alignL[readAlign]
        var mainR = alignR[readAlign]
        alignPos = (alignPos + 1) and ALIGN_MASK
        if (exciter > 0.0) {
            mainL += exciterL.process(l) * exciter * EXCITER_GAIN
            mainR += exciterR.process(r) * exciter * EXCITER_GAIN
        }
        l = mainL
        r = mainR

        // 5. Compresor multibanda (con mezcla húmeda/seca para conectarlo y desconectarlo sin saltos)
        if (comp > 0.0) {
            compressor.process(l, r)
            l += (compressor.outL - l) * comp
            r += (compressor.outR - r) * comp
        }

        // 5b. Calidez: inclina el tono (positivo = más graves y menos agudos, negativo = al revés).
        if (tone != 0.0) {
            val k = tone * TONE_MAX_TILT
            val lowL = toneLowL.process(l)
            val lowR = toneLowR.process(r)
            l += k * (2.0 * lowL - l)
            r += k * (2.0 * lowR - r)
        }

        // 5c. Coro: mezcla con una copia cuyo retardo varía despacio (L y R en oposición de fase).
        if (chorusMix > 0.0) {
            chorusBufferL[chorusPos] = l
            chorusBufferR[chorusPos] = r
            val lfo = sin(2.0 * PI * chorusPhase)
            chorusPhase += chorusStep
            if (chorusPhase >= 1.0) chorusPhase -= 1.0
            val wetL = readChorus(chorusBufferL, chorusBase + chorusDepth * lfo)
            val wetR = readChorus(chorusBufferR, chorusBase - chorusDepth * lfo)
            chorusPos = (chorusPos + 1) and (CHORUS_SIZE - 1)
            l += (wetL - l) * chorusMix * CHORUS_MAX_WET
            r += (wetR - r) * chorusMix * CHORUS_MAX_WET
        }

        // 5d. Eco ping-pong: el sonido rebota de un lado al otro cada [echoDelay] muestras.
        if (echoMix > 0.0) {
            echoDelay += (echoDelayTarget - echoDelay) * ECHO_DELAY_SMOOTH
            val dl = readEcho(echoBufferL, echoDelay)
            val dr = readEcho(echoBufferR, echoDelay)
            echoBufferL[echoPos] = (l + r) * 0.5 + echoFeedback * dr
            echoBufferR[echoPos] = echoFeedback * dl
            echoPos = (echoPos + 1) and echoMask
            echoDirty = true
            l += echoMix * ECHO_GAIN * dl
            r += echoMix * ECHO_GAIN * dr
        }

        // 6. Reverberación
        if (reverbMix > 0.0) {
            reverb.process((l + r) * 0.5)
            reverbDirty = true
            val dry = 1.0 - REVERB_DRY_DROP * reverbMix
            l = l * dry + reverb.wetL * reverbMix
            r = r * dry + reverb.wetR * reverbMix
        }

        // 7. Mono y balance
        if (mono > 0.0) {
            val mid = (l + r) * 0.5
            l += (mid - l) * mono
            r += (mid - r) * mono
        }
        l *= balL
        r *= balR

        if (guard) {
            l = softClip(l)
            r = softClip(r)
        }
        outL = l
        outR = r
    }

    /** Al terminar un bloque procesado: los valores deseados pasan a ser los actuales. */
    fun finishBlock() {
        width = tWidth
        cross = tCross
        bass = tBass
        exciter = tExciter
        comp = tComp
        reverbMix = tReverb
        balL = tBalL
        balR = tBalR
        mono = tMono
        echoMix = tEcho
        chorusMix = tChorus
        tone = tTone
        // Al apagar la reverberación se vacía la cola, para que no suene un resto viejo al volver a activarla.
        if (tEcho == 0.0 && echoDirty) {
            echoBufferL.fill(0.0)
            echoBufferR.fill(0.0)
            echoDirty = false
        }
        if (tReverb == 0.0 && reverbDirty) {
            reverb.clear()
            reverbDirty = false
        }
    }

    /** Vacía todos los estados (al saltar en la pista, por ejemplo). Los valores de los controles no cambian. */
    fun reset() {
        sideHigh.reset()
        crossLowL.reset()
        crossLowR.reset()
        crossBufferL.fill(0.0)
        crossBufferR.fill(0.0)
        crossPos = 0
        bassFx.reset()
        exciterL.reset()
        exciterR.reset()
        compressor.reset()
        reverb.clear()
        reverbDirty = false
        toneLowL.reset()
        toneLowR.reset()
        echoBufferL.fill(0.0)
        echoBufferR.fill(0.0)
        echoPos = 0
        echoDirty = false
        chorusBufferL.fill(0.0)
        chorusBufferR.fill(0.0)
        chorusPos = 0
        chorusPhase = 0.0
        alignL.fill(0.0)
        alignR.fill(0.0)
        alignPos = 0
    }

    /** Lee [buffer] con [delay] muestras de retardo (puede tener decimales) del eco. */
    private fun readEcho(buffer: DoubleArray, delay: Double): Double {
        val position = echoPos - delay
        val i0 = floor(position)
        val fraction = position - i0
        val k0 = i0.toInt() and echoMask
        val k1 = (k0 + 1) and echoMask
        return buffer[k0] * (1.0 - fraction) + buffer[k1] * fraction
    }

    private fun readChorus(buffer: DoubleArray, delay: Double): Double {
        val position = chorusPos - delay
        val i0 = floor(position)
        val fraction = position - i0
        val k0 = i0.toInt() and (CHORUS_SIZE - 1)
        val k1 = (k0 + 1) and (CHORUS_SIZE - 1)
        return buffer[k0] * (1.0 - fraction) + buffer[k1] * fraction
    }

    /** Pasa tal cual hasta 0,95 y de ahí se acerca a 1,0 sin llegar, con la misma pendiente (sin esquina). */
    private fun softClip(x: Double): Double {
        val a = abs(x)
        if (a <= CLIP_KNEE) return x
        val over = a - CLIP_KNEE
        val y = CLIP_KNEE + (1.0 - CLIP_KNEE) * over / ((1.0 - CLIP_KNEE) + over)
        return if (x < 0.0) -y else y
    }

    private companion object {
        const val WIDENER_BASS_PROTECT_HZ = 200.0
        const val CROSSFEED_CUTOFF_HZ = 700.0
        const val CROSSFEED_DELAY_S = 0.00025
        const val CROSSFEED_MAX_FEED = 0.5
        const val CROSS_SIZE = 64
        const val BASS_GAIN = 2.2
        const val EXCITER_GAIN = 1.2
        const val REVERB_DRY_DROP = 0.25
        const val CLIP_KNEE = 0.95
        const val TONE_CROSSOVER_HZ = 800.0
        const val TONE_MAX_TILT = 0.6
        const val ECHO_GAIN = 0.8
        const val ECHO_DELAY_SMOOTH = 0.0004
        const val CHORUS_SIZE = 8192
        const val CHORUS_BASE_S = 0.014
        const val CHORUS_DEPTH_S = 0.004
        const val CHORUS_RATE_HZ = 0.35
        const val CHORUS_MAX_WET = 0.6
        const val ALIGN_SIZE = 32
        const val ALIGN_MASK = ALIGN_SIZE - 1
    }
}

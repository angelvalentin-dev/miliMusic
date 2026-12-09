package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Tipos de sonido de ambiente. */
enum class AmbientKind {
    WHITE, PINK, BROWN, RAIN, OCEAN,

    /** Tienda: murmullo suave de gente, pasos lejanos y la caja que pita de vez en cuando. */
    SHOP,

    /** Cafetería: murmullo de conversaciones y tazas que suenan de vez en cuando. */
    CAFE,
}

/** Estado compartido entre los ajustes y el procesador de audio (se lee desde el hilo de audio). */
object AudioExtrasState {
    @Volatile var karaokeEnabled: Boolean = false
    /** 0 a 100: cuánto se reduce la voz del centro. */
    @Volatile var karaokeStrength: Int = 80
    @Volatile var ambientEnabled: Boolean = false
    @Volatile var ambientKind: AmbientKind = AmbientKind.RAIN
    /** 0 a 100. */
    @Volatile var ambientVolume: Int = 30
}

/**
 * miliMusic - Modo karaoke. La voz casi siempre está igual en los dos canales (el "centro"): al restar ese centro
 * queda la música de los lados. Los graves se conservan para que el bombo y el bajo no desaparezcan.
 */
class KaraokeDsp(sampleRate: Int) {
    private val lowPassK = (1.0 - exp(-2.0 * PI * BASS_KEEP_HZ / sampleRate)).toFloat()
    private var bass = 0f

    /** Devuelve (izquierda, derecha) ya procesadas; [strength] va de 0 a 1. */
    fun process(left: Float, right: Float, strength: Float, out: FloatArray) {
        val mid = (left + right) * 0.5f
        val side = (left - right) * 0.5f
        bass += (mid - bass) * lowPassK
        val s = strength.coerceIn(0f, 1f)
        // Del centro solo pasa lo que no se quita, más los graves que se conservan.
        val keptMid = (1f - s) * mid + s * bass
        out[0] = keptMid + side
        out[1] = keptMid - side
    }

    fun reset() {
        bass = 0f
    }

    companion object {
        const val BASS_KEEP_HZ = 140.0
    }
}

/** Generador de ruido de ambiente: una muestra por llamada, con semilla fija para poder probarlo. */
class AmbientNoise(private val sampleRate: Int, seed: Long = 12345L) {
    private var state = seed xor 0x5DEECE66DL
    private var b0 = 0f; private var b1 = 0f; private var b2 = 0f; private var b3 = 0f; private var b4 = 0f; private var b5 = 0f; private var b6 = 0f
    private var brown = 0f
    private var rainHp = 0f
    private var lfoPhase = 0.0
    private var dropEnv = 0f

    // Tienda y cafetería: murmullo con sílabas que suben y bajan, y sonidos sueltos (tazas, caja).
    private var murmurLow = 0f
    private var murmurSlow = 0f
    private var murmurTarget = 0.5f
    private var murmurEnv = 0.5f
    private var murmurCount = 0
    private var chimeFrequency = 0.0
    private var chimePhase = 0.0
    private var chimeEnv = 0f
    private var chimeSecond = 0
    private val chimeDecay = exp(-1.0 / (0.09 * sampleRate)).toFloat()

    private fun white(): Float {
        state = state * 6364136223846793005L + 1442695040888963407L
        return ((state ushr 40).toInt() / 8388608f) - 1f
    }

    fun next(kind: AmbientKind): Float = when (kind) {
        AmbientKind.WHITE -> white() * 0.5f
        AmbientKind.PINK -> pink()
        AmbientKind.BROWN -> brownNoise()
        AmbientKind.RAIN -> rain()
        AmbientKind.OCEAN -> ocean()
        AmbientKind.SHOP -> shop()
        AmbientKind.CAFE -> cafe()
    }

    private fun random01(): Float = (white() + 1f) * 0.5f

    /** Murmullo de voces: ruido rosa entre 250 Hz y 2,5 kHz con un volumen que cambia cada pocas décimas de segundo. */
    private fun murmur(): Float {
        if (murmurCount <= 0) {
            murmurTarget = 0.3f + 0.7f * random01()
            murmurCount = (sampleRate * (0.12f + 0.35f * random01())).toInt()
        }
        murmurCount--
        murmurEnv += (murmurTarget - murmurEnv) * 0.0006f
        val p = pink()
        murmurLow += (p - murmurLow) * 0.25f
        murmurSlow += (murmurLow - murmurSlow) * 0.02f
        return (murmurLow - murmurSlow) * murmurEnv * 2.4f
    }

    /** Un sonido corto y brillante que se apaga solo: [chance] es la probabilidad por muestra de que empiece uno. */
    private fun chime(chance: Float, baseHz: Double, spreadHz: Double, secondNote: Boolean): Float {
        if (chimeEnv < 0.002f && random01() < chance) {
            chimeEnv = 0.6f
            chimeFrequency = baseHz + spreadHz * random01()
            chimeSecond = if (secondNote) (sampleRate * 0.12).toInt() else 0
        }
        if (chimeEnv <= 0f) return 0f
        chimePhase += 2.0 * PI * chimeFrequency / sampleRate
        if (chimePhase > 2.0 * PI) chimePhase -= 2.0 * PI
        if (chimeSecond > 0) {
            chimeSecond--
            if (chimeSecond == 0) chimeFrequency *= 1.5
        }
        val out = sin(chimePhase).toFloat() * chimeEnv
        chimeEnv *= chimeDecay
        return out
    }

    /** Cafetería: conversaciones más cercanas y tazas que chocan cada pocos segundos. */
    private fun cafe(): Float {
        val clink = chime(1f / (2.5f * sampleRate), 2600.0, 1400.0, false)
        return (murmur() * 0.9f + clink * 0.16f).coerceIn(-1f, 1f)
    }

    /** Tienda: murmullo más bajo y lejano, con el pitido de la caja y un timbre de dos notas. */
    private fun shop(): Float {
        val beep = chime(1f / (9f * sampleRate), 1300.0, 500.0, true)
        return (murmur() * 0.55f + beep * 0.14f).coerceIn(-1f, 1f)
    }

    private fun pink(): Float {
        val w = white()
        b0 = 0.99886f * b0 + w * 0.0555179f
        b1 = 0.99332f * b1 + w * 0.0750759f
        b2 = 0.96900f * b2 + w * 0.1538520f
        b3 = 0.86650f * b3 + w * 0.3104856f
        b4 = 0.55000f * b4 + w * 0.5329522f
        b5 = -0.7616f * b5 - w * 0.0168980f
        val out = b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362f
        b6 = w * 0.115926f
        return (out * 0.11f).coerceIn(-1f, 1f)
    }

    private fun brownNoise(): Float {
        brown = (brown + white() * 0.02f) / 1.02f
        return (brown * 3.5f).coerceIn(-1f, 1f)
    }

    /** Lluvia: ruido sin graves, con golpecitos de gotas que suben y bajan rápido. */
    private fun rain(): Float {
        val w = white()
        rainHp += (w - rainHp) * 0.12f
        val hiss = w - rainHp
        if (dropEnv < 0.02f && (white() + 1f) * 0.5f > 0.9996f) dropEnv = 0.6f
        dropEnv *= 0.995f
        return (hiss * 0.35f + hiss * dropEnv).coerceIn(-1f, 1f)
    }

    /** Olas: ruido marrón cuyo volumen sube y baja muy despacio (una ola cada unos 9 segundos). */
    private fun ocean(): Float {
        lfoPhase += 2.0 * PI * 0.11 / sampleRate
        if (lfoPhase > 2.0 * PI) lfoPhase -= 2.0 * PI
        val swell = 0.35f + 0.65f * ((sin(lfoPhase).toFloat() + 1f) * 0.5f)
        return (brownNoise() * swell).coerceIn(-1f, 1f)
    }
}

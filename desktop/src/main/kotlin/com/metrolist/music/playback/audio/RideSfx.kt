package com.metrolist.music.playback.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Sonidos propios de los juegos mecánicos del 8D (la parte "mecánica" del juego, no música): el aire que se escapa como
 * una pelota que se desinfla cuando el juego frena, el golpe de aire cuando acelera, el golpe grave en los extremos, el
 * zumbido del motor que sigue a la velocidad y el trinquete de la cadena al subir. Se sintetizan aquí, muestra a muestra.
 *
 * Este sonido es parte del juego: va dentro del motor 8D (no es un aviso que baje el volumen de la música) y siempre
 * se queda en el centro; el motor le aplica la reverberación de la sala del juego.
 */
internal enum class RideSfxKind { DEFLATE, WHOOSH, THUMP, CREAK, CLANK, TWANG, ZAP, BELL }

/**
 * Cuánto de cada sonido lleva un juego (0 = nada). [motorHz] es el tono grave del motor a velocidad media y [ratchet] los
 * clics de la cadena que sube (por segundo, a la velocidad de subida más alta).
 */
internal class RideSfxProfile(
    val deflate: Double = 0.0,
    val whoosh: Double = 0.0,
    val thump: Double = 0.0,
    val motor: Double = 0.0,
    val motorHz: Double = 70.0,
    val ratchet: Double = 0.0,
    /** Crujido de madera, cadenas y estructura que se carga. */
    val creak: Double = 0.0,
    /** Golpe metálico de seguro, barra de seguridad o engranaje. */
    val clank: Double = 0.0,
    /** Tirón elástico (cuerda de bungee). */
    val twang: Double = 0.0,
    /** Chispazo eléctrico de la varilla de los autos chocones. */
    val zap: Double = 0.0,
    /** Campana de aviso. */
    val bell: Double = 0.0,
    /** Retumbo continuo de las ruedas sobre la vía o del tambor. */
    val rumble: Double = 0.0,
    /** Rugido y chasquidos del fuego (aro de fuego). */
    val flame: Double = 0.0,
)

internal object RideSfxProfiles {
    fun forPath(path: Spatial8DPath): RideSfxProfile = when (path) {
        // Tagadá: la plataforma suelta aire como una pelota que se desinfla en cada frenazo y el piso gira con un zumbido.
        Spatial8DPath.TAGADA -> RideSfxProfile(deflate = 1.0, whoosh = 0.35, thump = 0.3, motor = 0.35, motorHz = 90.0, clank = 0.2, rumble = 0.15)
        // Aro de fuego: rugido de llamas, chasquidos y el viento del giro rápido.
        Spatial8DPath.FIRE_RING -> RideSfxProfile(deflate = 0.3, whoosh = 1.0, motor = 0.2, motorHz = 110.0, flame = 1.0)
        // Montaña rusa: cadena que sube con clics, ruedas sobre el riel, viento en la bajada y frenos de aire.
        Spatial8DPath.COASTER -> RideSfxProfile(deflate = 0.6, whoosh = 0.7, thump = 0.4, ratchet = 9.0, rumble = 1.0, clank = 0.5)
        // Barco pirata: crujido de la estructura, viento al columpiarse y un golpe seco en los extremos.
        Spatial8DPath.PIRATE_SHIP -> RideSfxProfile(deflate = 0.3, whoosh = 0.9, thump = 0.4, motor = 0.15, motorHz = 55.0, creak = 1.0, bell = 0.25)
        Spatial8DPath.ROTOR -> RideSfxProfile(deflate = 0.5, whoosh = 0.5, motor = 0.7, motorHz = 65.0, rumble = 0.6, clank = 0.3)
        Spatial8DPath.GYRO -> RideSfxProfile(deflate = 0.4, whoosh = 0.8, motor = 0.4, motorHz = 100.0, creak = 0.3, clank = 0.3)
        // Sillas voladoras: cadenas que crujen y campana.
        Spatial8DPath.SWING_CHAIRS -> RideSfxProfile(deflate = 0.3, whoosh = 0.8, motor = 0.45, motorHz = 60.0, creak = 0.5, bell = 0.4)
        Spatial8DPath.TEACUPS -> RideSfxProfile(deflate = 0.2, whoosh = 0.4, motor = 0.6, motorHz = 75.0, bell = 0.3)
        Spatial8DPath.ENTERPRISE -> RideSfxProfile(deflate = 0.9, whoosh = 0.6, thump = 0.3, motor = 0.4, motorHz = 80.0, clank = 0.4, rumble = 0.4)
        Spatial8DPath.FRISBEE -> RideSfxProfile(deflate = 0.5, whoosh = 0.8, thump = 0.5, motor = 0.2, motorHz = 50.0, creak = 0.6)
        // Astronauta (centrífuga): giro profundo con fugas de aire.
        Spatial8DPath.ASTRONAUT -> RideSfxProfile(deflate = 1.0, whoosh = 0.3, motor = 0.1, motorHz = 120.0, rumble = 0.5)
        Spatial8DPath.TOP_SPIN -> RideSfxProfile(deflate = 0.7, whoosh = 0.7, thump = 0.5, motor = 0.3, motorHz = 70.0, clank = 0.5)
        // Torre de caída: sube con trinquete, seguros metálicos, soltado con siseo de aire y golpe del tope.
        Spatial8DPath.DROP_TOWER -> RideSfxProfile(deflate = 1.0, whoosh = 0.8, thump = 0.9, ratchet = 7.0, clank = 0.8)
        // Autos chocones: chispazos de la varilla, golpes entre autos y motorcitos eléctricos.
        Spatial8DPath.BUMPER_CARS -> RideSfxProfile(deflate = 0.1, whoosh = 0.3, thump = 1.0, motor = 0.5, motorHz = 150.0, zap = 1.0, bell = 0.2)
        Spatial8DPath.FERRIS_WHEEL -> RideSfxProfile(deflate = 0.4, whoosh = 0.2, thump = 0.3, motor = 0.45, motorHz = 45.0, creak = 0.6, clank = 0.5, bell = 0.5)
        // Carrusel: giro de la plataforma, crujido de la estructura y campanita (sin órgano: la música ya la pone la canción).
        Spatial8DPath.CAROUSEL -> RideSfxProfile(deflate = 0.1, whoosh = 0.1, motor = 0.6, motorHz = 85.0, creak = 0.5, bell = 0.5, clank = 0.2, rumble = 0.2)
        Spatial8DPath.HIMALAYA -> RideSfxProfile(deflate = 0.3, whoosh = 0.8, thump = 0.3, motor = 0.5, motorHz = 70.0, rumble = 0.7)
        Spatial8DPath.ZIPPER -> RideSfxProfile(deflate = 0.6, whoosh = 0.9, thump = 0.1, motor = 0.3, motorHz = 95.0, clank = 0.6, rumble = 0.3)
        Spatial8DPath.MAD_MOUSE -> RideSfxProfile(deflate = 0.2, whoosh = 0.7, thump = 0.7, clank = 0.4, rumble = 0.9)
        // Bungee: el tirón elástico de la cuerda, el viento y el aire.
        Spatial8DPath.BUNGEE -> RideSfxProfile(deflate = 0.8, whoosh = 0.9, thump = 0.6, motor = 0.2, motorHz = 60.0, twang = 1.0)
        Spatial8DPath.OCTOPUS -> RideSfxProfile(deflate = 0.9, whoosh = 0.4, motor = 0.5, motorHz = 65.0, clank = 0.3)
        Spatial8DPath.BOOSTER -> RideSfxProfile(deflate = 0.7, whoosh = 1.0, thump = 0.5, motor = 0.4, motorHz = 75.0, clank = 0.6)
        Spatial8DPath.BREAKDANCE -> RideSfxProfile(deflate = 0.6, whoosh = 0.5, thump = 0.6, motor = 0.5, motorHz = 90.0, clank = 0.3)
        Spatial8DPath.CORKSCREW -> RideSfxProfile(deflate = 0.4, whoosh = 0.9, thump = 0.3, ratchet = 6.0, clank = 0.3, rumble = 0.9)
        Spatial8DPath.SCRAMBLER -> RideSfxProfile(deflate = 0.4, whoosh = 0.6, thump = 0.4, motor = 0.55, motorHz = 80.0, clank = 0.4)
        Spatial8DPath.MERIDIANS -> RideSfxProfile(deflate = 0.5, whoosh = 1.0, thump = 0.7, motor = 0.25, motorHz = 55.0, twang = 0.3, bell = 0.4)
        else -> RideSfxProfile()
    }
}

internal class RideSfxSynth(private val sampleRate: Int, seed: Long) {
    private class Voice {
        var active = false
        var kind = RideSfxKind.DEFLATE
        var age = 0
        var length = 1
        var amp = 0.0
        var low = 0.0
        var band = 0.0
        var flutter = 0.0
        var tone = 0.0
        var tone2 = 0.0
        var tone3 = 0.0
    }

    private val voices = Array(MAX_VOICES) { Voice() }
    private var rng = seed or 1L
    private var motorPhase = 0.0
    private var motorHz = 70.0
    private var motorLevel = 0.0
    private var motorHzTarget = 70.0
    private var motorLevelTarget = 0.0
    private var tickRate = 0.0
    private var tickLevel = 0.0
    private var tickPhase = 0.0
    private var tickAge = Int.MAX_VALUE
    private var rumbleLevel = 0.0
    private var rumbleTarget = 0.0
    private var flameLevel = 0.0
    private var flameTarget = 0.0
    private var rumbleLow = 0.0
    private var rumbleLow2 = 0.0
    private var flameLow = 0.0
    private var flamePop = 0.0
    private var rumblePhase = 0.0
    private val motorSmooth = 1.0 - exp(-1.0 / (0.25 * sampleRate))
    private val twoPiOverRate = 2.0 * PI / sampleRate

    /** True mientras algún sonido suelto sigue sonando o el motor o el trinquete están en marcha. */
    val isBusy: Boolean get() = motorLevel > 1e-3 || rumbleLevel > 1e-3 || flameLevel > 1e-3 || tickRate > 0.0 || voices.any { it.active }

    fun reset() {
        for (v in voices) v.active = false
        motorLevel = 0.0
        motorLevelTarget = 0.0
        tickRate = 0.0
        tickAge = Int.MAX_VALUE
        rumbleLevel = 0.0; rumbleTarget = 0.0
        flameLevel = 0.0; flameTarget = 0.0
    }

    private fun noise(): Double {
        var x = rng
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        rng = x
        return (x ushr 11).toDouble() / (1L shl 53).toDouble() * 2.0 - 1.0
    }

    /** Número al azar de 0 a 1 propio del sintetizador (no toca los generadores del recorrido). */
    fun random01() = 0.5 * (noise() + 1.0)

    /** Dispara un sonido suelto. [intensity] (0 a 1,5) manda en volumen y duración. */
    fun trigger(kind: RideSfxKind, intensity: Double) {
        val level = intensity.coerceIn(0.0, 1.3)
        if (level <= 0.01) return
        val voice = voices.firstOrNull { !it.active } ?: voices.maxByOrNull { it.age }!!
        voice.active = true
        voice.kind = kind
        voice.age = 0
        voice.low = 0.0
        voice.band = 0.0
        voice.flutter = random01() * 2.0 * PI
        voice.tone3 = random01() * 6.0
        voice.tone = 0.0
        val seconds = when (kind) {
            RideSfxKind.DEFLATE -> (0.55 + 0.7 * level) * (0.85 + 0.3 * random01())
            RideSfxKind.WHOOSH -> (0.5 + 0.4 * level) * (0.85 + 0.3 * random01())
            RideSfxKind.THUMP -> 0.35
            RideSfxKind.CREAK -> (0.5 + 0.5 * level) * (0.8 + 0.4 * random01())
            RideSfxKind.CLANK -> 0.45
            RideSfxKind.TWANG -> 0.9 + 0.3 * level
            RideSfxKind.ZAP -> 0.18 + 0.16 * random01()
            RideSfxKind.BELL -> 1.1 + 0.3 * level
        }
        voice.tone2 = if (kind == RideSfxKind.BELL) 660.0 + 440.0 * random01() else 0.0
        voice.length = (seconds * sampleRate).toInt().coerceAtLeast(1)
        voice.amp = level * when (kind) {
            RideSfxKind.DEFLATE -> DEFLATE_GAIN
            RideSfxKind.WHOOSH -> WHOOSH_GAIN
            RideSfxKind.THUMP -> THUMP_GAIN
            RideSfxKind.CREAK -> CREAK_GAIN
            RideSfxKind.CLANK -> CLANK_GAIN
            RideSfxKind.TWANG -> TWANG_GAIN
            RideSfxKind.ZAP -> ZAP_GAIN
            RideSfxKind.BELL -> BELL_GAIN
        }
    }

    /** Zumbido continuo del motor: [hz] es el tono y [level] (0 a 1) lo fuerte que suena. */
    fun setMotor(hz: Double, level: Double) {
        motorHzTarget = hz.coerceIn(20.0, 400.0)
        motorLevelTarget = level.coerceIn(0.0, 1.5)
    }

    /** Capas continuas: [rumble] retumbo de ruedas o tambor (más agudo cuanto más fuerte) y [flame] rugido y chasquidos de fuego (0 a 1,5). */
    fun setLayers(rumble: Double, flame: Double) {
        rumbleTarget = rumble.coerceIn(0.0, 1.5)
        flameTarget = flame.coerceIn(0.0, 1.5)
    }

    /** Clics de la cadena que sube: [perSecond] clics por segundo (0 = apagado) con [level] de volumen. */
    fun setRatchet(perSecond: Double, level: Double) {
        tickRate = perSecond.coerceIn(0.0, 25.0)
        tickLevel = level.coerceIn(0.0, 1.5)
    }

    /** Siguiente muestra del sonido del juego (mono). */
    fun next(): Double {
        var sum = 0.0
        for (v in voices) {
            if (!v.active) continue
            if (v.age >= v.length) {
                v.active = false
                continue
            }
            sum += voiceSample(v)
            v.age++
        }
        // Motor: tono grave con armónicos y un poco de aire, siguiendo la velocidad con suavidad.
        motorLevel += (motorLevelTarget - motorLevel) * motorSmooth
        motorHz += (motorHzTarget - motorHz) * motorSmooth
        if (motorLevel > 1e-4) {
            motorPhase += twoPiOverRate * motorHz
            if (motorPhase > 2.0 * PI) motorPhase -= 2.0 * PI
            var m = 0.0
            for (k in 1..5) m += sin(k * motorPhase + 0.4 * k) / k.toDouble().pow(1.3)
            sum += (m * 0.4 + noise() * 0.03) * motorLevel * MOTOR_GAIN
        }
        // Retumbo: ruido grave con un pulso lento (juntas del riel) que se aclara al subir el nivel.
        rumbleLevel += (rumbleTarget - rumbleLevel) * motorSmooth
        if (rumbleLevel > 1e-4) {
            val cut = 0.01 + 0.05 * rumbleLevel.coerceAtMost(1.2)
            val n = noise()
            rumbleLow += cut * (n - rumbleLow)
            rumbleLow2 += cut * (rumbleLow - rumbleLow2)
            rumblePhase += twoPiOverRate * (9.0 + 14.0 * rumbleLevel)
            if (rumblePhase > 2.0 * PI) rumblePhase -= 2.0 * PI
            val joint = 0.75 + 0.25 * sin(rumblePhase).pow(2.0)
            sum += (rumbleLow2 * 3.2 + (rumbleLow - rumbleLow2) * 1.6) * joint * rumbleLevel * RUMBLE_GAIN
        }
        // Fuego: rugido grave y chasquidos al azar.
        flameLevel += (flameTarget - flameLevel) * motorSmooth
        if (flameLevel > 1e-4) {
            flameLow += 0.04 * (noise() - flameLow)
            if (random01() < 0.0009 + 0.002 * flameLevel) flamePop = 0.6 + 0.4 * random01()
            flamePop *= 0.985
            val crackle = noise() * flamePop
            sum += (flameLow * 3.0 * (0.7 + 0.3 * sin(rumblePhase * 0.3 + flameLow * 4.0)) + crackle * 0.5) * flameLevel * FLAME_GAIN
        }
        // Trinquete: un clic seco cada vez que el contador de fase da la vuelta.
        if (tickRate > 0.0) {
            tickPhase += tickRate / sampleRate
            if (tickPhase >= 1.0) {
                tickPhase -= 1.0
                tickAge = 0
            }
        }
        if (tickAge < (0.04 * sampleRate).toInt()) {
            val t = tickAge / sampleRate.toDouble()
            sum += (sin(2.0 * PI * 1400.0 * t) * exp(-t / 0.004) * 0.45 + noise() * exp(-t / 0.0012) * 0.55) * tickLevel * TICK_GAIN
            tickAge++
        }
        return sum
    }

    private fun voiceSample(v: Voice): Double {
        val t = v.age / v.length.toDouble()
        val seconds = v.age / sampleRate.toDouble()
        return when (v.kind) {
            RideSfxKind.DEFLATE -> {
                // Aire que se escapa: ruido cuya banda baja de 5 kHz a 1,2 kHz, con el aleteo del cuello de la pelota que
                // se hace más lento y un silbido de goma que baja de tono.
                val env = min(1.0, v.age / (0.008 * sampleRate)) * (1.0 - t).pow(1.6)
                val fc = 5200.0 * (1200.0 / 5200.0).pow(t.pow(0.7))
                v.flutter += twoPiOverRate * (55.0 - 41.0 * t)
                val flutter = 0.62 + 0.38 * sin(v.flutter)
                val band = bandPass(v, noise(), fc, 0.45)
                v.tone += twoPiOverRate * (1100.0 - 800.0 * t + 40.0 * sin(v.flutter * 0.5))
                val whistle = sin(v.tone) * 0.09 * (1.0 - t).pow(2.0)
                val pop = noise() * 0.5 * exp(-seconds / 0.004)
                ((band * 1.8 * flutter + whistle + pop) * env) * v.amp
            }
            RideSfxKind.WHOOSH -> {
                // Golpe de aire: ruido ancho cuya banda sube y vuelve a bajar, como algo que pasa rápido.
                val env = sin(PI * t).pow(2.0)
                val fc = 300.0 + 3300.0 * sin(PI * t)
                bandPass(v, noise(), fc, 0.9) * 1.4 * env * v.amp
            }
            RideSfxKind.THUMP -> {
                // Golpe grave y seco (tope, freno, choque).
                val f = 40.0 + 40.0 * exp(-seconds / 0.03)
                v.tone += twoPiOverRate * f
                val body = sin(v.tone) * exp(-seconds / 0.07)
                val click = noise() * exp(-seconds / 0.003) * 0.4
                (body * 0.9 + click) * v.amp
            }
            RideSfxKind.CREAK -> {
                // Madera o metal que se carga: pulsos de pegar-y-soltar (stick-slip) con un tono que sube y baja.
                val env = sin(PI * t).pow(0.8)
                v.flutter += twoPiOverRate * (28.0 + 22.0 * sin(PI * 2.0 * t * 1.7 + v.tone3))
                val pulse = (0.5 + 0.5 * sin(v.flutter)).pow(3.0)
                v.tone += twoPiOverRate * (170.0 + 140.0 * sin(PI * t * 1.3 + v.tone3 * 0.4))
                val saw = ((v.tone / PI) % 2.0) - 1.0
                val tonal = bandPass(v, saw * 0.7 + noise() * 0.5, 700.0 + 500.0 * sin(PI * t), 0.35)
                tonal * pulse * 1.4 * env * v.amp
            }
            RideSfxKind.CLANK -> {
                // Golpe metálico: parciales no armónicos que se apagan rápido más un clic de contacto.
                var m = 0.0
                for (k in CLANK_PARTIALS.indices) {
                    m += sin(2.0 * PI * CLANK_PARTIALS[k] * (1.0 + 0.04 * v.tone3) * seconds) * exp(-seconds / (0.05 - 0.007 * k)) / (1.0 + 0.5 * k)
                }
                (m * 0.7 + noise() * exp(-seconds / 0.002) * 0.5) * v.amp
            }
            RideSfxKind.TWANG -> {
                // Cuerda elástica: tono que cae al soltarse el estiramiento, con armónicos que se apagan antes.
                val decay = exp(-seconds / 0.35)
                v.tone += twoPiOverRate * (110.0 + 220.0 * exp(-seconds / 0.12))
                val body = sin(v.tone) + 0.5 * sin(2.0 * v.tone) * exp(-seconds / 0.15) + 0.25 * sin(3.0 * v.tone) * exp(-seconds / 0.08)
                (body * decay * 0.6 + noise() * exp(-seconds / 0.004) * 0.3) * v.amp
            }
            RideSfxKind.ZAP -> {
                // Chispazo: ráfagas de ruido agudo con el zumbido de 100 Hz de la corriente.
                val env = (1.0 - t).pow(1.2)
                val gate = if (noise() > 0.55 - 0.5 * (1.0 - t)) 1.0 else 0.25
                val hum = sin(2.0 * PI * 100.0 * seconds) * 0.2
                val hiss = bandPass(v, noise(), 3200.0 + 1500.0 * noise(), 0.6)
                ((hiss * gate * 1.1 + hum) * env) * v.amp
            }
            RideSfxKind.BELL -> {
                // Campana: modulación de frecuencia (portadora y moduladora no armónicas) que decae despacio.
                val f = v.tone2
                v.tone += twoPiOverRate * f
                val mod = sin(v.tone * 3.5) * 2.2 * exp(-seconds / 0.2)
                val a = sin(v.tone + mod) * exp(-seconds / 0.45)
                val b = sin(v.tone * 2.4) * 0.25 * exp(-seconds / 0.25)
                (a + b) * min(1.0, v.age / (0.002 * sampleRate)) * v.amp
            }
        }
    }

    /** Filtro de variables de estado (Chamberlin) usado como pasa-banda de frecuencia cambiante. */
    private fun bandPass(v: Voice, x: Double, cutoffHz: Double, damping: Double): Double {
        val f = 2.0 * sin(PI * min(cutoffHz, 9000.0) / sampleRate)
        val high = x - v.low - damping * v.band
        v.band += f * high
        v.low += f * v.band
        return v.band
    }

    companion object {
        const val MAX_VOICES = 6
        const val DEFLATE_GAIN = 0.28
        const val WHOOSH_GAIN = 0.5
        const val THUMP_GAIN = 0.6
        const val MOTOR_GAIN = 0.28
        const val TICK_GAIN = 0.35
        const val CREAK_GAIN = 0.45
        const val CLANK_GAIN = 0.5
        const val TWANG_GAIN = 0.55
        const val ZAP_GAIN = 0.4
        const val BELL_GAIN = 0.3
        const val RUMBLE_GAIN = 0.5
        const val FLAME_GAIN = 0.28
        val CLANK_PARTIALS = doubleArrayOf(530.0, 1130.0, 1820.0, 2740.0, 3900.0)

    }
}

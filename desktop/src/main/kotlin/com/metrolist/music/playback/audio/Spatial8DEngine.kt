package com.metrolist.music.playback.audio

import com.metrolist.music.playback.audio.resonance.ResonanceRenderer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/*
 * Motor de audio 8D / 16D / 24D / 32D basado en Resonance Audio de Google (Apache License 2.0). No depende de Android:
 * recibe una trama estéreo y devuelve (en [outL] y [outR]) el sonido colocado en puntos de una esfera alrededor de la
 * cabeza que se mueven solos.
 *
 * Cada fuente (una por banda de frecuencia y, con "dos fuentes", una por canal) se coloca con el sistema real de
 * Resonance Audio ([ResonanceRenderer]): atenuación por distancia, codificación ambisónica de hasta 3.er orden,
 * reflexiones tempranas y reverberación de una sala con materiales, y decodificación binaural con las HRIR de la base
 * de datos SADIE. Aquí solo se genera el recorrido de cada fuente (círculo, esfera, ocho...), la división en bandas
 * con cruces Linkwitz-Riley de 4.º orden (suma plana), el Doppler opcional y los graves centrados.
 *
 * Para que no sature: la salida pasa por un control de nivel lento que impide que el efecto suene más fuerte que el
 * audio original (la espacialización y la reverberación suman energía) y por un limitador de picos con anticipación
 * ([StereoPeakLimiter]) en lugar del recorte suave que deformaba la onda.
 *
 * La salida llega con [latencyFrames] muestras de retardo (un bloque del motor más el limitador); el procesador
 * compensa la señal sin efecto. Todo el cálculo de la capa de recorridos es en doble precisión.
 */
internal class Spatial8DEngine(
    private val sampleRate: Int,
    chaosSeed: Long = System.nanoTime() xor (System.currentTimeMillis() shl 20),
) {
    private val renderer = ResonanceRenderer(sampleRate, MAX_SOURCES * MAX_BANDS)
    private val splitters = Array(MAX_SOURCES) { BandSplitter(sampleRate) }
    private val bandBuffer = DoubleArray(MAX_BANDS)
    private val bassLow = Array(MAX_SOURCES) { LinkwitzRiley4(BiquadCoefficients.lowPass(sampleRate, BASS_SPLIT_HZ)) }
    private val bassHigh = Array(MAX_SOURCES) { LinkwitzRiley4(BiquadCoefficients.highPass(sampleRate, BASS_SPLIT_HZ)) }
    private val voices = Array(MAX_SOURCES * MAX_BANDS) { DopplerDelay(sampleRate) }

    // Retardo de los graves centrados para que lleguen alineados con la salida del motor.
    private val bassDelayL = FloatArray(renderer.latencyFrames)
    private val bassDelayR = FloatArray(renderer.latencyFrames)
    private var bassIndex = 0

    private var settings = Spatial8DSettings()
    private var activeBands = 0
    private var activeSources = 0
    private var levelGain = 1.0

    // Fases (0 a 1) de cada movimiento y de cada capa (banda).
    private val turnPhase = DoubleArray(MAX_BANDS)
    private val elevationPhase = DoubleArray(MAX_BANDS) { LAYER_PHASE_OFFSET[it] }
    private val distancePhase = DoubleArray(MAX_BANDS) { LAYER_PHASE_OFFSET[it] }
    private val wanderPhase = DoubleArray(3)

    // Deriva natural: cuatro fases lentas por capa, con velocidades que no se repiten entre sí (en vueltas por segundo).
    private val driftPhase = Array(MAX_BANDS) { layer -> DoubleArray(4) { (it * 0.31 + layer * 0.17) % 1.0 } }

    // Absorción del aire: un pasa-bajos de un polo por fuente y banda; el coeficiente sigue a la distancia.
    private val airState = DoubleArray(MAX_SOURCES * MAX_BANDS)
    private val airCoefficient = DoubleArray(MAX_SOURCES * MAX_BANDS) { 1.0 }

    // Objetos de la sala: lo que tapan de cada fuente (volumen suavizado) y sombra de la cabeza del perfil elegido.
    private val occlusionTarget = DoubleArray(MAX_SOURCES * MAX_BANDS) { 1.0 }
    private val occlusionGain = DoubleArray(MAX_SOURCES * MAX_BANDS) { 1.0 }
    private val occlusionSmoothing = 1.0 - exp(-1.0 / (0.05 * sampleRate))
    private var shadowActive = false
    private var shadowCoefL = 1.0
    private var shadowCoefR = 1.0
    private var shadowL = 0.0
    private var shadowR = 0.0

    private var blockCounter = 0

    // Inercia de cada capa: dos filtros de un polo en cascada sobre el vector de posición y la última dirección válida.
    private val momentumStage1 = Array(MAX_BANDS) { DoubleArray(3) }
    private val momentumStage2 = Array(MAX_BANDS) { DoubleArray(3) }
    private val momentumLast = Array(MAX_BANDS) { DoubleArray(3) }
    private val momentumReady = BooleanArray(MAX_BANDS)

    // Tamaño de cabeza: retardo extra de un oído respecto del otro, según qué tan a un lado queda el sonido.
    private val headDelayL = DopplerDelay(sampleRate)
    private val headDelayR = DopplerDelay(sampleRate)

    // [0..2] vector unitario (derecha, delante, arriba); [3] escala de distancia; [4] fuerza; [5] escala de apertura estéreo.
    private val position = DoubleArray(6)
    private val customPoint = DoubleArray(4)
    private val randomA = DoubleArray(3)
    private val randomB = DoubleArray(3)
    private val turnCycles = LongArray(MAX_BANDS)

    // Recorrido impredecible: cada capa es un caminante independiente sobre la esfera (posición y dirección de avance) que
    // cambia al azar de velocidad, de curva y de distancia. La semilla cambia en cada ejecución, así que nunca se repite.
    private val chaosWalkers = Array(MAX_BANDS) { ChaosWalker() }
    private var chaosRng = chaosSeed or 1L

    // Volteo 3D de todos los recorridos (ajuste "Volteo 360").
    private val tumbleStates = Array(MAX_BANDS) { TumbleState() }
    private val rideStates = Array(MAX_BANDS) { RideState() }

    // Ritmo de cada capa: arranque lento, subida, pico, frenado y a veces casi parada (ver [advanceTempo]).
    private val tempoStates = Array(MAX_BANDS) { TempoState() }
    private var tumbleBlend = 0.0
    private var baseDistance = MIN_DISTANCE
    private var customTrack: Spatial8DCustomTrack? = null
    private var customTrackSteps: List<Spatial8DStep>? = null
    private var customTrackLoop = Spatial8DCustomLoop.LOOP

    // Control de nivel (que el efecto no suene más fuerte que el original) y limitador de picos.
    private val guard = OutputGuard(sampleRate)

    // Sonidos del juego (aire que se escapa, golpes, motor): se mezclan en el centro, con su reverberación y sin bajar la música.
    private val rideSfxSynth = RideSfxSynth(sampleRate, 0x5DEECE66DL)
    private val rideSfxReverb = FdnReverb(sampleRate)
    private var rideSfxRoom: Spatial8DRoom? = null
    private var rideSfxDecay = 1f
    private var sfxGain = 0.0
    private var sfxWet = 0.0
    private var sfxActive = false
    private var sfxProfile = RideSfxProfile()
    private val sfxPrev = DoubleArray(3)
    private val sfxVel = DoubleArray(3)
    private var sfxHavePrev = false
    private var sfxSpeedFast = 0.0
    private var sfxSpeedSlow = 0.0
    private var sfxCooldown = 0.0
    private var sfxTurnCooldown = 0.0
    private var sfxExtremeCooldown = 0.0
    private var sfxVz = 0.0
    private var sfxAmbientTimer = 2.0

    // Escuchar juntos (invitado): posición suavizada del juego del anfitrión.
    private val remoteSmooth = DoubleArray(MAX_BANDS * 4)
    private val remoteSmoothReady = BooleanArray(MAX_BANDS)
    private var wasRemoteRide = false
    private var sfxRemote = false

    // Detector de golpes de graves para el recorrido BEAT.
    private val beatLowCoefficient = 1.0 - exp(-2.0 * PI * BEAT_LOW_HZ / sampleRate)
    private val beatAttack = 1.0 - exp(-1.0 / (0.003 * sampleRate))
    private val beatRelease = 1.0 - exp(-1.0 / (0.12 * sampleRate))
    private val beatSlow = 1.0 - exp(-1.0 / (1.2 * sampleRate))
    private val beatPulseDecay = exp(-CONTROL_FRAMES / (0.22 * sampleRate))
    private var beatLow = 0.0
    private var beatFast = 0.0
    private var beatAverage = 0.0
    private var beatPulse = 0.0

    var outL = 0.0
        private set
    var outR = 0.0
        private set

    /** Ganancia que aplica ahora el limitador de picos (1 = sin reducción). Sirve para pruebas y diagnóstico. */
    internal val limiterGain: Double get() = guard.limiterGain

    /** Intensidad (0 a 1) del último golpe de graves detectado en el recorrido BEAT. Sirve para pruebas. */
    internal val beatLevel: Double get() = beatPulse

    /** Ganancia del control de nivel (1 = sin reducción). Sirve para pruebas y diagnóstico. */
    internal val levelControlGain: Double get() = guard.levelControlGain

    /** Muestras de retardo entre la entrada y la salida. */
    val latencyFrames: Int get() = renderer.latencyFrames + guard.delayFrames

    fun setSettings(value: Spatial8DSettings) {
        if (value === settings) return
        val previous = settings
        settings = value
        if (previous.path != value.path || previous.progressiveStart != value.progressiveStart) {
            // Un juego nuevo siempre arranca de cero: despacio, y con su propio ritmo.
            for (ride in rideStates) ride.ready = false
            for (tempo in tempoStates) tempo.ready = false
        }
        levelGain = 10.0.pow(value.levelDb / 20.0)
        val bands = value.mode.bands
        val sources = if (value.stereoSources) 2 else 1
        if (bands != activeBands || sources != activeSources) {
            activeBands = bands
            activeSources = sources
            for (source in 0 until MAX_SOURCES) {
                splitters[source].configure(bands)
                for (band in 0 until MAX_BANDS) {
                    val index = source * MAX_BANDS + band
                    voices[index].reset()
                    if (source < sources && band < bands) Unit else renderer.deactivateSource(index)
                }
            }
            blockCounter = 0
        }
        if (customTrackSteps !== value.customSteps || customTrackLoop != value.customLoop || customTrack == null) {
            customTrackSteps = value.customSteps
            customTrackLoop = value.customLoop
            customTrack = Spatial8DCustomTrack(value.customSteps, value.customLoop)
        }
        val room = if (value.reverbEnabled) value.toRoom() else null
        // Los objetos de la sala cambian lo que rebota (paredes) y lo que se absorbe (sofás).
        val reflectionScale = RoomObjects.reflectionScale(value.roomObjects)
        val reverbScale = RoomObjects.reverbScale(value.roomObjects)
        val preDelayMs = if (room != null) (value.reverbPreDelay * room.suggestedPreDelayMs()).toFloat() else 0f
        renderer.configure(
            newOrder = value.ambisonicOrder,
            speakers = value.speakerMode,
            newRoom = room,
            reflectionsGain = value.reflectionsAmount * reflectionScale,
            reverbGain = value.reverbMix * REVERB_MIX_SCALE * reverbScale,
            reverbTimeScale = value.reverbDecay,
            brightness = value.reverbBrightness,
            preDelayMs = preDelayMs,
        )
        if (previous.ambisonicOrder != value.ambisonicOrder) blockCounter = 0
    }

    fun reset() {
        renderer.reset()
        for (voice in voices) voice.reset()
        for (splitter in splitters) splitter.reset()
        for (filter in bassLow) filter.reset()
        for (filter in bassHigh) filter.reset()
        bassDelayL.fill(0f)
        bassDelayR.fill(0f)
        bassIndex = 0
        blockCounter = 0
        airState.fill(0.0)
        occlusionGain.fill(1.0)
        occlusionTarget.fill(1.0)
        shadowL = 0.0
        shadowR = 0.0
        guard.reset()
        rideSfxSynth.reset()
        rideSfxReverb.clear()
        sfxHavePrev = false
        sfxSpeedFast = 0.0
        sfxSpeedSlow = 0.0
        momentumReady.fill(false)
        for (walker in chaosWalkers) walker.ready = false
        for (state in tumbleStates) state.ready = false
        for (ride in rideStates) ride.ready = false
        for (tempo in tempoStates) tempo.ready = false
        tumbleBlend = 0.0
        headDelayL.reset()
        headDelayR.reset()
        beatLow = 0.0
        beatFast = 0.0
        beatAverage = 0.0
        beatPulse = 0.0
    }

    /** Procesa una trama estéreo de entrada (valores de -1 a 1 aproximadamente). */
    fun process(inL: Double, inR: Double) {
        val s = settings
        if (blockCounter == 0) {
            updateBlock(s)
            blockCounter = CONTROL_FRAMES
        }
        blockCounter--

        val bands = s.mode.bands
        val sources = if (s.stereoSources) 2 else 1
        val mono = 0.5 * (inL + inR)
        val keep = s.bassKeep.toDouble()
        if (s.path == Spatial8DPath.BEAT) {
            beatLow += beatLowCoefficient * (mono - beatLow)
            val energy = beatLow * beatLow
            beatFast += (energy - beatFast) * (if (energy > beatFast) beatAttack else beatRelease)
            beatAverage += (energy - beatAverage) * beatSlow
        }

        var bassL = 0.0
        var bassR = 0.0
        for (source in 0 until sources) {
            var x = if (sources == 2) (if (source == 0) inL else inR) else mono
            if (keep > 0.0) {
                // Los graves que se quedan en el centro no pasan por el motor espacial.
                val low = bassLow[source].process(x)
                val high = bassHigh[source].process(x)
                x = high + low * (1.0 - keep)
                val bass = low * keep
                if (sources == 2) {
                    if (source == 0) bassL += bass else bassR += bass
                } else {
                    bassL += bass
                    bassR += bass
                }
            }
            splitters[source].process(x, bands, bandBuffer)
            for (band in 0 until bands) {
                val index = source * MAX_BANDS + band
                var band0 = bandBuffer[band]
                val coefficient = airCoefficient[index]
                if (coefficient < 1.0) {
                    airState[index] += coefficient * (band0 - airState[index])
                    band0 = airState[index]
                } else {
                    airState[index] = band0
                }
                // Objetos de la sala: el volumen de lo que tapan sube y baja despacio para que no haya chasquidos.
                val occluded = occlusionGain[index] + (occlusionTarget[index] - occlusionGain[index]) * occlusionSmoothing
                occlusionGain[index] = occluded
                band0 *= occluded
                renderer.setInput(index, voices[index].process(band0).toFloat())
            }
        }
        renderer.advance()

        val delayedL = bassDelayL[bassIndex]
        val delayedR = bassDelayR[bassIndex]
        bassDelayL[bassIndex] = bassL.toFloat()
        bassDelayR[bassIndex] = bassR.toFloat()
        bassIndex = (bassIndex + 1) % bassDelayL.size

        // Tamaño de cabeza: con 1 los dos retardos valen cero y la señal pasa tal cual.
        var rawL = headDelayL.process((renderer.outL + delayedL).toDouble())
        var rawR = headDelayR.process((renderer.outR + delayedR).toDouble())
        // Sombra de la cabeza (perfil de cabeza): el oído del lado contrario pierde agudos.
        if (shadowActive) {
            shadowL += shadowCoefL * (rawL - shadowL)
            shadowR += shadowCoefR * (rawR - shadowR)
            rawL = shadowL
            rawR = shadowR
        } else {
            shadowL = rawL
            shadowR = rawR
        }

        // Protección de salida: el efecto no suena más fuerte que el original y los picos se controlan sin recortar la onda.
        guard.process(inL, inR, rawL, rawR, levelGain)
        outL = guard.outL
        outR = guard.outR
        if (sfxActive || rideSfxSynth.isBusy) mixRideSfx()
    }

    /**
     * Mezcla el sonido propio del juego después del control de nivel: siempre en el centro (igual en los dos oídos), con la
     * reverberación de la sala del juego, y sin tocar la música (no la baja ni la comprime).
     */
    private fun mixRideSfx() {
        val dry = rideSfxSynth.next() * sfxGain
        rideSfxReverb.process(dry)
        val wet = sfxWet
        var l = outL + dry + rideSfxReverb.wetL * wet
        var r = outR + dry + rideSfxReverb.wetR * wet
        // Solo se comprime de forma suave si la suma se acerca al techo del limitador (no cambia la música en niveles normales).
        l = softCeiling(l)
        r = softCeiling(r)
        outL = l
        outR = r
    }

    private fun softCeiling(x: Double): Double {
        val a = abs(x)
        val knee = StereoPeakLimiter.DEFAULT_CEILING - SFX_KNEE
        if (a <= knee) return x
        return Math.signum(x) * (knee + SFX_KNEE * tanh((a - knee) / SFX_KNEE))
    }

    /** Pone en marcha o apaga los sonidos del juego y ajusta la sala y el volumen según los ajustes y el juego en curso. */
    private fun configureRideSfx(s: Spatial8DSettings) {
        val enabled = s.rideSfx && s.path.isRide && s.rideSfxLevel > 0f
        if (!enabled) {
            if (sfxActive) {
                sfxActive = false
                rideSfxSynth.setMotor(70.0, 0.0)
                rideSfxSynth.setRatchet(0.0, 0.0)
                rideSfxSynth.setLayers(0.0, 0.0)
            }
            sfxHavePrev = false
            return
        }
        if (!sfxActive) {
            sfxActive = true
            sfxHavePrev = false
            sfxSpeedFast = 0.0
            sfxSpeedSlow = 0.0
        }
        sfxProfile = RideSfxProfiles.forPath(s.path)
        // Volumen: relativo a la música por el ajuste de la persona; la reverberación sigue la mezcla de sala del juego.
        sfxGain = s.rideSfxLevel.toDouble() * SFX_BASE_GAIN
        val roomWanted = s.reverbRoom
        if (roomWanted != rideSfxRoom || s.reverbDecay != rideSfxDecay) {
            rideSfxRoom = roomWanted
            rideSfxDecay = s.reverbDecay
            rideSfxReverb.configure(sfxReverbRoom(roomWanted), s.reverbDecay.toDouble().coerceIn(0.5, 2.0))
        }
        // Interruptor propio: con él apagado los sonidos del juego van secos; encendido llevan la sala del juego.
        sfxWet = if (s.rideSfxReverb) (SFX_WET_MIN + s.reverbMix.toDouble() * SFX_WET_SCALE).coerceIn(SFX_WET_MIN, 1.2) else 0.0
    }

    /** Observa el movimiento de la capa 0 del juego y dispara los sonidos: frenazos, arrancones, cambios de sentido, topes. */
    private fun driveRideSfx(blockSeconds: Double, angularSpeed: Double) {
        if (!sfxActive) return
        val r = rideStates[0]
        if (!r.ready) return
        val profile = sfxProfile
        val x = r.x
        val y = r.y
        val z = r.z
        if (!sfxHavePrev) {
            sfxPrev[0] = x; sfxPrev[1] = y; sfxPrev[2] = z
            sfxVel[0] = 0.0; sfxVel[1] = 0.0; sfxVel[2] = 0.0
            sfxHavePrev = true
            return
        }
        val dx = x - sfxPrev[0]
        val dy = y - sfxPrev[1]
        val dz = z - sfxPrev[2]
        sfxPrev[0] = x; sfxPrev[1] = y; sfxPrev[2] = z
        val step = sqrt(dx * dx + dy * dy + dz * dz)
        // Velocidad angular de la fuente en radianes por segundo (los saltos de reinicio no cuentan).
        val speed = if (step > 0.5) sfxSpeedSlow else step / blockSeconds
        val reference = max(angularSpeed, 0.2)
        sfxSpeedFast += (speed - sfxSpeedFast) * (1.0 - exp(-blockSeconds / 0.15))
        sfxSpeedSlow += (speed - sfxSpeedSlow) * (1.0 - exp(-blockSeconds / 1.4))
        sfxCooldown = max(0.0, sfxCooldown - blockSeconds)
        sfxTurnCooldown = max(0.0, sfxTurnCooldown - blockSeconds)
        sfxExtremeCooldown = max(0.0, sfxExtremeCooldown - blockSeconds)

        // Frenazo: la velocidad cae rápido respecto a la de hace un momento -> el aire se escapa como de una pelota.
        val drop = if (sfxSpeedSlow > 0.15 * reference) (sfxSpeedSlow - sfxSpeedFast) / sfxSpeedSlow else 0.0
        if (drop > 0.3 && sfxCooldown <= 0.0) {
            val intensity = (drop * 1.6).coerceIn(0.3, 1.3)
            rideSfxSynth.trigger(RideSfxKind.DEFLATE, intensity * profile.deflate)
            rideSfxSynth.trigger(RideSfxKind.CLANK, 0.6 * profile.clank)
            sfxCooldown = 1.2
        }
        // Arrancón: la velocidad sube rápido -> golpe de aire.
        val rise = if (sfxSpeedSlow > 0.05 * reference) (sfxSpeedFast - sfxSpeedSlow) / max(sfxSpeedSlow, 0.05 * reference) else 0.0
        if (rise > 0.35 && sfxCooldown <= 0.0) {
            rideSfxSynth.trigger(RideSfxKind.WHOOSH, (rise * 0.8).coerceIn(0.3, 1.3) * profile.whoosh)
            rideSfxSynth.trigger(RideSfxKind.BELL, 0.8 * profile.bell)
            rideSfxSynth.trigger(RideSfxKind.CLANK, 0.7 * profile.clank)
            sfxCooldown = 1.0
        }
        // Cambio de sentido: el movimiento da la vuelta (el bamboleo, el volteo del tagadá...).
        val oldSpeed = sqrt(sfxVel[0] * sfxVel[0] + sfxVel[1] * sfxVel[1] + sfxVel[2] * sfxVel[2])
        if (step > 1e-6 && step < 0.5 && oldSpeed > 1e-6) {
            val cosTurn = (dx * sfxVel[0] + dy * sfxVel[1] + dz * sfxVel[2]) / (step * oldSpeed)
            if (cosTurn < -0.2 && sfxTurnCooldown <= 0.0 && speed > 0.1 * reference) {
                rideSfxSynth.trigger(RideSfxKind.DEFLATE, 0.9 * profile.deflate)
                rideSfxSynth.trigger(RideSfxKind.THUMP, 0.8 * profile.thump)
                rideSfxSynth.trigger(RideSfxKind.CREAK, 0.9 * profile.creak)
                rideSfxSynth.trigger(RideSfxKind.ZAP, 0.9 * profile.zap)
                sfxTurnCooldown = 1.5
            }
        }
        if (step < 0.5) {
            val smooth = 0.5
            sfxVel[0] = sfxVel[0] * (1.0 - smooth) + dx * smooth
            sfxVel[1] = sfxVel[1] * (1.0 - smooth) + dy * smooth
            sfxVel[2] = sfxVel[2] * (1.0 - smooth) + dz * smooth
        }
        // Extremos de altura: golpe seco cuando la subida o la bajada se detiene arriba o abajo.
        val vz = dz / blockSeconds
        if (sfxExtremeCooldown <= 0.0 && abs(z) > 0.8 && sfxVz * vz < 0.0 && abs(sfxVz) > 0.05) {
            rideSfxSynth.trigger(RideSfxKind.THUMP, (0.5 + 0.5 * abs(z)) * profile.thump)
            rideSfxSynth.trigger(RideSfxKind.WHOOSH, 0.6 * profile.whoosh)
            rideSfxSynth.trigger(RideSfxKind.CLANK, 0.8 * profile.clank)
            if (z < 0.0) rideSfxSynth.trigger(RideSfxKind.TWANG, 1.0 * profile.twang)
            sfxExtremeCooldown = 1.0
        }
        sfxVz = vz

        // Motor y trinquete siguen a la velocidad.
        val ratio = (sfxSpeedSlow / (reference * 1.5)).coerceIn(0.0, 1.5)
        rideSfxSynth.setLayers(
            profile.rumble * (0.15 + 0.85 * ratio.coerceAtMost(1.0)),
            profile.flame * (0.35 + 0.65 * ratio.coerceAtMost(1.0)),
        )
        // Sonidos sueltos propios de cada juego (crujidos, golpes metálicos, chispas, campana, tirón elástico) a ratos al azar.
        sfxAmbientTimer -= blockSeconds
        // Con el audio del anfitrión los sonidos sueltos llegan de él (así los dos oyen los mismos): aquí no se sortean.
        if (sfxAmbientTimer <= 0.0 && sfxRemote) sfxAmbientTimer = 1.0
        if (sfxAmbientTimer <= 0.0) {
            sfxAmbientTimer = (1.0 + 2.6 * rideSfxSynth.random01()) / (0.4 + ratio.coerceIn(0.0, 1.5))
            if (ratio > 0.1) randomSfxEvent(profile, 0.5 + 0.5 * rideSfxSynth.random01())
        }
        if (profile.motor > 0.0) {
            rideSfxSynth.setMotor(profile.motorHz * (0.55 + 0.9 * ratio), profile.motor * ratio.coerceAtMost(1.0))
        } else {
            rideSfxSynth.setMotor(profile.motorHz, 0.0)
        }
        if (profile.ratchet > 0.0 && vz > 0.02 && z < 0.85) {
            rideSfxSynth.setRatchet(profile.ratchet * ratio.coerceAtMost(1.0), 0.8)
        } else {
            rideSfxSynth.setRatchet(0.0, 0.0)
        }
    }

    /** Elige al azar un sonido suelto de los que lleva el juego, con más probabilidad cuanto más peso tiene en su perfil. */
    private fun randomSfxEvent(profile: RideSfxProfile, intensity: Double) {
        val creak = profile.creak
        val clank = profile.clank
        val zap = profile.zap
        val bell = profile.bell
        val twang = profile.twang
        val total = creak + clank + zap + bell + twang
        if (total <= 0.0) return
        var pick = rideSfxSynth.random01() * total
        val kind: RideSfxKind
        val weight: Double
        if (pick < creak) { kind = RideSfxKind.CREAK; weight = creak } else {
            pick -= creak
            if (pick < clank) { kind = RideSfxKind.CLANK; weight = clank } else {
                pick -= clank
                if (pick < zap) { kind = RideSfxKind.ZAP; weight = zap } else {
                    pick -= zap
                    if (pick < bell) { kind = RideSfxKind.BELL; weight = bell } else { kind = RideSfxKind.TWANG; weight = twang }
                }
            }
        }
        val strength = intensity * (0.6 + 0.4 * weight)
        rideSfxSynth.trigger(kind, strength)
        RideSync.publishSfx(kind.ordinal, strength)
        // Los chispazos van en tandas cortas.
        if (kind == RideSfxKind.ZAP && rideSfxSynth.random01() < 0.5) {
            rideSfxSynth.trigger(RideSfxKind.ZAP, intensity * 0.7)
            RideSync.publishSfx(RideSfxKind.ZAP.ordinal, intensity * 0.7)
        }
    }

    private fun sfxReverbRoom(room: Spatial8DRoom): ReverbRoom = when (room) {
        Spatial8DRoom.STUDIO -> ReverbRoom.STUDIO
        Spatial8DRoom.SMALL -> ReverbRoom.SMALL
        Spatial8DRoom.MEDIUM, Spatial8DRoom.CUSTOM -> ReverbRoom.MEDIUM
        Spatial8DRoom.CONCERT, Spatial8DRoom.GLASS_HALL, Spatial8DRoom.HANGAR -> ReverbRoom.CONCERT
        Spatial8DRoom.CATHEDRAL, Spatial8DRoom.TUNNEL, Spatial8DRoom.CAVE, Spatial8DRoom.ARENA -> ReverbRoom.CATHEDRAL
        Spatial8DRoom.BATHROOM -> ReverbRoom.TILED
    }

    /**
     * Pone en cada capa del juego la posición que mandó el anfitrión (llega unas 15 veces por segundo): se suaviza entre
     * mensajes para que el movimiento sea continuo. Los sonidos del juego se guían por esta misma posición.
     */
    private fun applyRemoteRide(bands: Int, seconds: Double) {
        val a = 1.0 - exp(-seconds / REMOTE_RIDE_TAU)
        val layers = min(bands, RideSync.remoteLayers)
        for (layer in 0 until layers) {
            val base = layer * 4
            if (!remoteSmoothReady[layer]) {
                for (k in 0 until 4) remoteSmooth[base + k] = RideSync.remotePose[base + k]
                remoteSmoothReady[layer] = true
            } else {
                for (k in 0 until 4) remoteSmooth[base + k] += a * (RideSync.remotePose[base + k] - remoteSmooth[base + k])
            }
            var x = remoteSmooth[base]
            var y = remoteSmooth[base + 1]
            var z = remoteSmooth[base + 2]
            val length = sqrt(x * x + y * y + z * z)
            if (length > 1e-6) {
                x /= length; y /= length; z /= length
            }
            val r = rideStates[layer]
            r.x = x
            r.y = y
            r.z = z
            r.distance = remoteSmooth[base + 3].coerceIn(0.1, 8.0)
            r.ready = true
        }
    }

    /** Avanza las fases un bloque, calcula la nueva posición de cada capa y reparte los nuevos parámetros. */
    private fun updateBlock(s: Spatial8DSettings) {
        val custom = s.path == Spatial8DPath.CUSTOM
        val track = customTrack
        val cycleSeconds = if (custom && track != null) track.totalSeconds / s.customSpeed.toDouble() else s.secondsPerTurn.toDouble()
        val step = CONTROL_FRAMES / (cycleSeconds * sampleRate)
        val direction = if (s.clockwise) 1.0 else -1.0
        val bands = s.mode.bands
        val sources = if (s.stereoSources) 2 else 1

        // Con el recorrido BEAT, cada golpe de graves acelera el giro y acerca la fuente.
        if (s.path == Spatial8DPath.BEAT) {
            val average = sqrt(beatAverage)
            val ratio = if (average > BEAT_FLOOR) sqrt(beatFast) / average else 0.0
            val onset = ((ratio - BEAT_THRESHOLD) * BEAT_SENSITIVITY).coerceIn(0.0, 1.0)
            beatPulse = max(onset, beatPulse * beatPulseDecay)
        } else {
            beatPulse = 0.0
        }
        val turnBoost = 1.0 + BEAT_SPIN * beatPulse
        val blockSeconds = CONTROL_FRAMES.toDouble() / sampleRate
        val freeAdvanced = s.path.isFreeAdvanced

        for (layer in 0 until bands) {
            // Los recorridos avanzados también arrancan despacio, suben, bajan y casi se paran, cada uno a su manera.
            val tempoLevel = if (freeAdvanced && s.progressiveStart) {
                advanceTempo(tempoStates[layer], TempoProfile.FREE, blockSeconds)
                tempoStates[layer].level
            } else {
                1.0
            }
            // Las capas impares giran al revés y cada una a otra velocidad (en el efecto propio todas van en el mismo sentido).
            val sign = if (custom) direction else if (layer % 2 == 0) direction else -direction
            val speed = if (custom) 1.0 else LAYER_SPEED[layer]
            val before = turnPhase[layer]
            turnPhase[layer] = wrap(before + sign * step * speed * turnBoost * tempoLevel)
            if (sign > 0.0 && turnPhase[layer] < before) turnCycles[layer]++
            if (sign < 0.0 && turnPhase[layer] > before) turnCycles[layer]--
            elevationPhase[layer] = wrap(elevationPhase[layer] + s.elevationCycles * step * speed * tempoLevel)
            distancePhase[layer] = wrap(distancePhase[layer] + step * speed * DISTANCE_RATE)
        }
        for (i in wanderPhase.indices) wanderPhase[i] = wrap(wanderPhase[i] + step * WANDER_RATE[i])
        // Escuchar juntos (invitado): el juego sigue la posición que manda el anfitrión; si deja de llegar, vuelve el propio.
        val remoteRide = s.path.isRide && RideSync.isRemoteFresh()
        if (remoteRide) {
            applyRemoteRide(bands, CONTROL_FRAMES.toDouble() / sampleRate)
        } else if (wasRemoteRide) {
            for (layer in 0 until bands) rideStates[layer].ready = false
            remoteSmoothReady.fill(false)
        }
        wasRemoteRide = remoteRide
        sfxRemote = remoteRide
        if (remoteRide) {
            // Sonidos sueltos del anfitrión.
            while (true) {
                val value = RideSync.pollRemoteSfx() ?: break
                val kind = RideSfxKind.entries.getOrNull(RideSync.kindOf(value)) ?: continue
                rideSfxSynth.trigger(kind, RideSync.intensityOf(value))
            }
        }
        if (!remoteRide && s.path.isImmersive) {
            val seconds = CONTROL_FRAMES.toDouble() / sampleRate
            val angularSpeed = 2.0 * PI / s.secondsPerTurn.toDouble()
            for (layer in 0 until bands) {
                val tempo = tempoStates[layer]
                val level = if (s.progressiveStart) {
                    advanceTempo(tempo, TempoProfile.forPath(s.path), seconds)
                    tempo.level
                } else {
                    1.0
                }
                if (s.path == Spatial8DPath.UNPREDICTABLE) {
                    advanceChaos(chaosWalkers[layer], seconds * level, angularSpeed)
                } else {
                    advanceRide(rideStates[layer], s.path, seconds, angularSpeed, level)
                }
            }
        }
        // Anfitrión: deja la posición de cada capa del juego para que Escuchar juntos la envíe a los invitados.
        if (RideSync.hosting && s.path.isRide && !remoteRide) {
            for (layer in 0 until bands) {
                val r = rideStates[layer]
                val base = layer * 4
                RideSync.outPose[base] = r.x
                RideSync.outPose[base + 1] = r.y
                RideSync.outPose[base + 2] = r.z
                RideSync.outPose[base + 3] = r.distance
            }
            RideSync.publishPose(bands)
        } else if (RideSync.outLayers != 0) {
            RideSync.publishPose(0)
        }
        configureRideSfx(s)
        if (sfxActive) driveRideSfx(blockSeconds, 2.0 * PI / s.secondsPerTurn.toDouble())
        // La deriva natural va por tiempo real (no depende de la velocidad de la vuelta).
        val driftStep = CONTROL_FRAMES.toDouble() / sampleRate
        val drift = s.naturalDrift.toDouble()
        if (drift > 0.0) {
            for (layer in 0 until bands) {
                val phases = driftPhase[layer]
                for (i in phases.indices) phases[i] = wrap(phases[i] + driftStep * DRIFT_RATE_HZ[i])
            }
        }

        baseDistance = MIN_DISTANCE + (MAX_DISTANCE - MIN_DISTANCE) * s.distance.toDouble()
        val offset = Math.toRadians(s.azimuthOffsetDegrees.toDouble())
        val halfSpread = Math.toRadians(s.stereoSpreadDegrees.toDouble()) * 0.5
        var lateralSum = 0.0
        var lateralCount = 0
        if (s.momentum <= 0f) momentumReady.fill(false)
        // Volteo 3D: el factor de mezcla sube o baja despacio para que activarlo o apagarlo no dé saltos.
        val tumbleSeconds = CONTROL_FRAMES.toDouble() / sampleRate
        val tumbleSpeed = 2.0 * PI / s.secondsPerTurn.toDouble()
        val tumbleAmount = if (freeAdvanced) max(s.tumble, FREE_TUMBLE) else s.tumble
        val wantTumble = if (tumbleAmount > 0f && !s.path.isImmersive && !motionActive) 1.0 else 0.0
        tumbleBlend += (wantTumble - tumbleBlend) * (1.0 - exp(-tumbleSeconds / 0.5))
        if (wantTumble == 0.0 && tumbleBlend < 1e-3) tumbleBlend = 0.0
        val tumbleActive = tumbleBlend > 0.0
        for (layer in 0 until bands) {
            computePosition(s, layer, position)
            if (tumbleActive) applyTumble(layer, tumbleAmount.toDouble(), tumbleSpeed, tumbleSeconds, tumbleBlend)
            if (s.momentum > 0f && !motionActive) applyMomentum(layer, s.momentum.toDouble())
            val swing = if (custom) 0.0 else sin(2.0 * PI * distancePhase[layer])
            var driftDistance = 1.0
            var driftYaw = 0.0
            var driftPitch = 0.0
            if (drift > 0.0) {
                val p = driftPhase[layer]
                driftYaw = drift * DRIFT_YAW * (0.6 * sin(2.0 * PI * p[0]) + 0.4 * sin(2.0 * PI * p[1]))
                driftPitch = drift * DRIFT_PITCH * (0.6 * sin(2.0 * PI * p[2]) + 0.4 * sin(2.0 * PI * p[0] * 2.0 + 1.0))
                driftDistance = 1.0 + drift * DRIFT_DISTANCE * sin(2.0 * PI * p[3])
            }
            val distance = (baseDistance * position[3] * driftDistance * 4.0.pow(s.distanceSwing * swing)).coerceIn(0.25, 8.0)
            val strength = (s.intensity.toDouble() * position[4]).coerceIn(0.0, 1.0)
            val spread = halfSpread * position[5]
            val base0 = position[0]
            val base1 = position[1]
            val up = position[2].coerceIn(-1.0, 1.0)
            val elevation = (asin(up) + driftPitch).coerceIn(-0.5 * PI, 0.5 * PI)
            for (source in 0 until sources) {
                // Con dos fuentes, el canal izquierdo queda a la izquierda del recorrido y el derecho a la derecha.
                val yaw = offset + driftYaw + if (sources == 2) (if (source == 0) -spread else spread) else 0.0
                val c = cos(yaw)
                val sn = sin(yaw)
                val right = base0 * c + base1 * sn
                val front = base1 * c - base0 * sn
                lateralSum += right
                lateralCount++
                // Resonance mide el azimut positivo hacia la izquierda.
                val azimuth = atan2(-right, front)
                val index = source * MAX_BANDS + layer
                // Absorción del aire: por encima de 1 m los agudos se apagan cada vez más con la distancia.
                val air = s.airAbsorption.toDouble()
                val airOnly = if (air <= 0.0) {
                    1.0
                } else {
                    val cutoff = AIR_MAX_HZ / (1.0 + air * AIR_SLOPE * max(distance - 1.0, 0.0))
                    1.0 - exp(-2.0 * PI * cutoff.coerceIn(AIR_MIN_HZ, AIR_MAX_HZ) / sampleRate)
                }
                // Objetos de la sala (paredes, sofás, puertas): si quedan entre tú y la fuente, la tapan.
                var occludedCoefficient = airOnly
                var occludedGain = 1.0
                if (s.roomObjects.isNotEmpty()) {
                    val effect = RoomObjects.effect(s.roomObjects, Math.toDegrees(atan2(right, front)), distance)
                    occludedGain = effect.gain
                    if (effect.cutoffHz < AIR_MAX_HZ) {
                        val objectCoefficient = 1.0 - exp(-2.0 * PI * effect.cutoffHz.coerceAtLeast(OCCLUSION_MIN_HZ) / sampleRate)
                        if (objectCoefficient < occludedCoefficient) occludedCoefficient = objectCoefficient
                    }
                }
                occlusionTarget[index] = occludedGain
                airCoefficient[index] = occludedCoefficient
                voices[index].setTarget(s.dopplerAmount.toDouble() * distance / SPEED_OF_SOUND * sampleRate, CONTROL_FRAMES)
                renderer.setSource(
                    i = index,
                    azimuth = azimuth,
                    elevation = elevation,
                    distance = distance,
                    spreadDegrees = s.sourceSpreadDegrees.toDouble(),
                    strength = strength,
                    rolloff = s.rolloff,
                    nearFieldAmount = s.nearFieldAmount.toDouble(),
                    rampFrames = CONTROL_FRAMES,
                    reverbDistanceBias = s.roomDistanceReverb.toDouble(),
                )
            }
        }

        // Tamaño de cabeza: más grande separa más los oídos (retrasa el oído del lado contrario) y más pequeño los junta.
        val lateral = if (lateralCount > 0) lateralSum / lateralCount else 0.0
        val effectiveHead = s.headSize.toDouble() * s.headProfile.sizeScale
        val extraDelay = (effectiveHead - 1.0) * MAX_ITD_SECONDS * sampleRate * lateral
        headDelayL.setTarget(max(0.0, extraDelay), CONTROL_FRAMES)
        headDelayR.setTarget(max(0.0, -extraDelay), CONTROL_FRAMES)
        // Sombra de la cabeza: con el sonido a la derecha (lateral > 0) el oído izquierdo es el lejano, y al revés.
        val shadowAmount = s.headProfile.shadow.toDouble()
        shadowActive = shadowAmount > 0.0
        if (shadowActive) {
            val farLeft = max(0.0, lateral)
            val farRight = max(0.0, -lateral)
            shadowCoefL = 1.0 - exp(-2.0 * PI * (SHADOW_MAX_HZ / (1.0 + shadowAmount * SHADOW_SLOPE * farLeft)) / sampleRate)
            shadowCoefR = 1.0 - exp(-2.0 * PI * (SHADOW_MAX_HZ / (1.0 + shadowAmount * SHADOW_SLOPE * farRight)) / sampleRate)
        }
    }

    /**
     * Inercia: hace que el vector de posición de la capa (en [position]) siga al recorrido con retraso, como un objeto
     * con masa. Son dos filtros de un polo en cascada (sin rebote) y después se vuelve a normalizar. Si el vector pasa
     * muy cerca de cero (saltos entre puntos opuestos) se mantiene la última dirección válida para que no dé latigazos.
     */
    private fun applyMomentum(layer: Int, amount: Double) {
        val tau = amount * MOMENTUM_MAX_SECONDS
        val a = if (tau < 1e-4) 1.0 else 1.0 - exp(-(CONTROL_FRAMES.toDouble() / sampleRate) / tau)
        val first = momentumStage1[layer]
        val second = momentumStage2[layer]
        val last = momentumLast[layer]
        if (!momentumReady[layer]) {
            for (k in 0 until 3) {
                first[k] = position[k]
                second[k] = position[k]
                last[k] = position[k]
            }
            momentumReady[layer] = true
            return
        }
        for (k in 0 until 3) {
            first[k] += a * (position[k] - first[k])
            second[k] += a * (first[k] - second[k])
        }
        val length = sqrt(second[0] * second[0] + second[1] * second[1] + second[2] * second[2])
        if (length >= 0.2) {
            for (k in 0 until 3) {
                last[k] = second[k] / length
                position[k] = last[k]
            }
        } else {
            for (k in 0 until 3) position[k] = last[k]
        }
    }

    /** Posición de la capa como vector unitario: [0] derecha, [1] delante, [2] arriba (antes de la dirección inicial). */
    /**
     * miliMusic: "Movimiento de audio" con el motor 8D. Cuando está activo, la posición del sonido no sigue un
     * recorrido: la marca el teléfono. [motionPan] -1 izquierda / 1 derecha y [motionDepth] -1 atrás / 1 adelante.
     */
    @Volatile
    var motionActive: Boolean = false

    @Volatile
    var motionPan: Float = 0f

    @Volatile
    var motionDepth: Float = 0f

    private fun computeMotionPosition(out: DoubleArray) {
        val pan = motionPan.toDouble().coerceIn(-1.0, 1.0)
        val depth = motionDepth.toDouble().coerceIn(-1.0, 1.0)
        // Ángulo desde el frente: de lado a lado hasta 90°; hacia atrás el sonido gira hasta los 180°.
        var theta = pan * 0.5 * PI
        if (depth < 0.0) {
            val side = if (theta < 0.0) -1.0 else 1.0
            theta = side * (abs(theta) + (-depth) * (PI - abs(theta)))
        }
        out[0] = sin(theta)
        out[1] = cos(theta)
        out[2] = 0.0
        // Adelante se siente un poco más cerca; atrás, un poco más lejos.
        out[3] = 1.0 - 0.25 * max(depth, 0.0) + 0.25 * max(-depth, 0.0)
        out[4] = 1.0
        out[5] = 1.0
    }

    private fun computePosition(s: Spatial8DSettings, layer: Int, out: DoubleArray) {
        if (motionActive) {
            computeMotionPosition(out)
            return
        }
        out[3] = 1.0
        out[4] = 1.0
        out[5] = 1.0
        var turn = 2.0 * PI * turnPhase[layer]
        // Acelera y frena sin cambiar de sentido: la derivada nunca baja de 0,2.
        turn += 0.8 * s.speedVariation * sin(turn)
        val height = Math.toRadians(s.heightDegrees.toDouble())
        val range = Math.toRadians(s.rangeDegrees.toDouble())
        val elevationAngle = 2.0 * PI * elevationPhase[layer]
        var azimuth = turn
        var elevation = height
        when (s.path) {
            Spatial8DPath.CIRCLE -> Unit
            Spatial8DPath.SPHERE -> elevation = height + range * sin(elevationAngle)
            Spatial8DPath.WAVE -> elevation = height + range * sin(3.0 * turn)
            Spatial8DPath.PAN -> azimuth = Math.toRadians(s.panWidthDegrees.toDouble()) * sin(turn)
            Spatial8DPath.FIGURE_EIGHT -> {
                azimuth = Math.toRadians(s.panWidthDegrees.toDouble()) * sin(turn)
                elevation = height + range * 0.5 * sin(2.0 * turn)
            }
            Spatial8DPath.STATIC -> azimuth = 0.0
            Spatial8DPath.TORNADO -> {
                // Gira al doble de velocidad; arriba el remolino se estrecha (más cerca) y abajo se abre.
                val e = sin(elevationAngle)
                azimuth = 2.0 * turn
                elevation = height + range * e
                out[3] = 1.0 - 0.55 * (0.5 + 0.5 * e)
            }
            Spatial8DPath.FLYBY -> {
                // Elipse con el oyente cerca de uno de sus lados: pasa rozando por delante y se aleja por detrás.
                val px = sin(turn)
                val py = FLYBY_DEPTH * cos(turn) + FLYBY_CENTER
                val radius = sqrt(px * px + py * py).coerceAtLeast(FLYBY_MIN_RADIUS)
                val lift = Math.toRadians(s.heightDegrees.toDouble()).coerceIn(-0.5 * PI, 0.5 * PI)
                out[0] = px / radius * cos(lift)
                out[1] = py / radius * cos(lift)
                out[2] = sin(lift)
                out[3] = radius / FLYBY_REFERENCE
                return
            }
            Spatial8DPath.KNOT -> {
                // Nudo de trébol: pasa por todas las direcciones sin repetir enseguida el mismo camino.
                val x = sin(turn) + 2.0 * sin(2.0 * turn)
                val y = cos(turn) - 2.0 * cos(2.0 * turn)
                val z = -sin(3.0 * turn) * (0.5 + 2.5 * s.rangeDegrees / 90.0)
                val radius = sqrt(x * x + y * y + z * z).coerceAtLeast(0.05)
                out[0] = x / radius
                out[1] = y / radius
                out[2] = z / radius
                out[3] = radius / KNOT_REFERENCE
                return
            }
            Spatial8DPath.PENDULUM -> {
                // Arco que va de un lado al otro; con inclinación 0 pasa por delante y con 90 por encima de la cabeza.
                val swing = Math.toRadians(s.panWidthDegrees.toDouble()) * sin(turn)
                val tilt = Math.toRadians(s.tiltDegrees.toDouble())
                val across = cos(swing)
                out[0] = sin(swing)
                out[1] = across * cos(tilt)
                out[2] = across * sin(tilt)
                return
            }
            Spatial8DPath.BOUNCE -> {
                // Tres botes por vuelta: parábolas que empiezan y terminan cerca del suelo.
                val progress = BOUNCES_PER_TURN * turn / (2.0 * PI)
                val fraction = progress - floor(progress)
                val arc = 4.0 * fraction * (1.0 - fraction)
                azimuth = turn
                elevation = height - 0.3 * range + 1.3 * range * arc
                out[3] = 1.0 - 0.3 * arc
            }
            Spatial8DPath.RANDOM -> {
                val progress = HOPS_PER_TURN * turn / (2.0 * PI)
                val whole = floor(progress)
                val fraction = progress - whole
                val index = turnCycles[layer] * HOPS_PER_TURN + whole.toLong()
                randomPoint(index, layer, height, range, randomA)
                randomPoint(index + 1L, layer, height, range, randomB)
                val travel = ((fraction - RANDOM_HOLD) / (1.0 - RANDOM_HOLD)).coerceIn(0.0, 1.0)
                val u = travel * travel * travel * (travel * (travel * 6.0 - 15.0) + 10.0)
                var delta = randomB[0] - randomA[0]
                while (delta > PI) delta -= 2.0 * PI
                while (delta < -PI) delta += 2.0 * PI
                azimuth = randomA[0] + delta * u
                elevation = randomA[1] + (randomB[1] - randomA[1]) * u
                out[3] = randomA[2] + (randomB[2] - randomA[2]) * u
            }
            Spatial8DPath.BREATH -> {
                // Se abre y se cierra: con dos fuentes los canales se separan y se juntan; siempre respira en distancia.
                val breath = 0.5 + 0.5 * sin(turn)
                azimuth = 0.0
                out[3] = 0.55 + 0.9 * breath
                out[5] = 0.1 + 2.4 * breath
            }
            Spatial8DPath.BEAT -> {
                azimuth = turn
                elevation = height + 0.5 * range * sin(elevationAngle)
                out[3] = 1.0 - BEAT_PULL * beatPulse
            }
            Spatial8DPath.SWAY -> {
                // Mecedora: vaivén suave de lado a lado con un cabeceo pequeño en altura y distancia.
                azimuth = Math.toRadians(s.panWidthDegrees.toDouble()) * sin(turn)
                elevation = height + 0.12 * range * sin(2.0 * turn)
                out[3] = 1.0 + 0.1 * sin(2.0 * turn)
            }
            Spatial8DPath.OCEAN -> {
                // Olas: barrido lateral mientras el sonido llega (más cerca) y se retira (más lejos) como el agua.
                azimuth = Math.toRadians(s.panWidthDegrees.toDouble()) * sin(turn)
                elevation = height + 0.2 * range * sin(3.0 * turn + 1.0)
                out[3] = 1.0 + 0.4 * cos(turn)
            }
            Spatial8DPath.SOFT_ORBIT -> {
                // Órbita suave: casi un círculo, con dos subidas y bajadas pequeñas por vuelta y distancia casi constante.
                azimuth = turn
                elevation = height + 0.35 * range * sin(2.0 * turn)
                out[3] = 1.0 + 0.12 * cos(3.0 * turn)
            }
            Spatial8DPath.HELIX -> {
                // Espiral de resorte: da vueltas y sube y baja a ritmo constante (onda triangular, no senoidal).
                val triangle = 4.0 * abs(elevationPhase[layer] - 0.5) - 1.0
                azimuth = turn
                elevation = height + range * triangle
            }
            Spatial8DPath.LISSAJOUS -> {
                // Figura 3D con tres frecuencias (3, 2 y 5) que cruza todas las direcciones sin repetirse pronto.
                val x = sin(3.0 * turn)
                val y = cos(2.0 * turn)
                val z = sin(5.0 * turn + 0.7) * (0.25 + 0.75 * s.rangeDegrees / 90.0)
                val radius = sqrt(x * x + y * y + z * z).coerceAtLeast(0.05)
                out[0] = x / radius
                out[1] = y / radius
                out[2] = z / radius
                out[3] = radius / LISSAJOUS_REFERENCE
                return
            }
            Spatial8DPath.COMET -> {
                // Órbita de Kepler con el oyente en un foco: la anomalía media avanza a ritmo constante y la posición sale
                // de resolver la ecuación de Kepler (Newton). Pasa muy rápido y muy cerca por el punto más próximo y se
                // aleja despacio por el más lejano, como una órbita real.
                val e = COMET_ECCENTRICITY
                var anomaly = turn
                repeat(6) { anomaly -= (anomaly - e * sin(anomaly) - turn) / (1.0 - e * cos(anomaly)) }
                val orbitFront = cos(anomaly) - e
                val orbitRight = sqrt(1.0 - e * e) * sin(anomaly)
                val radius = (1.0 - e * cos(anomaly)).coerceAtLeast(0.05)
                val lift = Math.toRadians(s.heightDegrees.toDouble()).coerceIn(-0.5 * PI, 0.5 * PI)
                out[0] = orbitRight / radius * cos(lift)
                out[1] = orbitFront / radius * cos(lift)
                out[2] = sin(lift)
                out[3] = radius / COMET_REFERENCE
                return
            }
            Spatial8DPath.CUSTOM -> {
                val track = customTrack
                if (track == null) {
                    azimuth = 0.0
                } else {
                    // Con varias bandas, cada una va desfasada para que no sigan todas el mismo punto a la vez.
                    val layerOffset = if (s.mode.bands > 1) LAYER_PHASE_OFFSET[layer] else 0.0
                    track.evaluate(turnPhase[layer] + layerOffset, customPoint)
                    azimuth = Math.toRadians(customPoint[0])
                    elevation = Math.toRadians(customPoint[1])
                    out[3] = (MIN_DISTANCE + (MAX_DISTANCE - MIN_DISTANCE) * customPoint[2]) / baseDistance
                    out[4] = customPoint[3]
                }
            }
            Spatial8DPath.TAGADA, Spatial8DPath.FIRE_RING, Spatial8DPath.COASTER,
            Spatial8DPath.PIRATE_SHIP, Spatial8DPath.ROTOR, Spatial8DPath.GYRO,
            Spatial8DPath.SWING_CHAIRS, Spatial8DPath.TEACUPS, Spatial8DPath.ENTERPRISE,
            Spatial8DPath.FRISBEE, Spatial8DPath.ASTRONAUT, Spatial8DPath.TOP_SPIN,
            Spatial8DPath.DROP_TOWER, Spatial8DPath.BUMPER_CARS, Spatial8DPath.FERRIS_WHEEL,
            Spatial8DPath.CAROUSEL, Spatial8DPath.HIMALAYA, Spatial8DPath.ZIPPER, Spatial8DPath.MAD_MOUSE,
            Spatial8DPath.BUNGEE, Spatial8DPath.OCTOPUS, Spatial8DPath.BOOSTER, Spatial8DPath.BREAKDANCE,
            Spatial8DPath.CORKSCREW, Spatial8DPath.SCRAMBLER, Spatial8DPath.MERIDIANS,
            -> {
                val ride = rideStates[layer]
                if (!ride.ready) startRide(ride)
                out[0] = ride.x
                out[1] = ride.y
                out[2] = ride.z
                out[3] = ride.distance
                return
            }
            Spatial8DPath.UNPREDICTABLE -> {
                val walker = chaosWalkers[layer]
                if (!walker.ready) startChaos(walker)
                out[0] = walker.ox
                out[1] = walker.oy
                out[2] = walker.oz
                out[3] = walker.distance
                return
            }
            Spatial8DPath.SOUND_FIELD -> {
                // Escena envolvente fija: las bandas se reparten por la esfera con el ángulo áureo (nunca dos juntas) y
                // suben de altura de la más grave a la más aguda. La deriva natural y el desfase de la persona la mueven.
                val count = activeBands.coerceAtLeast(1)
                val fraction = if (count > 1) layer.toDouble() / (count - 1) else 0.5
                val golden = Math.toRadians(137.5) * layer
                azimuth = golden
                elevation = height + range * 0.9 * (2.0 * fraction - 1.0)
                out[3] = 1.05 - 0.25 * fraction
            }
            Spatial8DPath.PLANETARY -> {
                // Cada banda gira en su anillo: los graves abajo y lentos, los agudos arriba y más cerca; cada anillo en
                // sentido contrario al anterior. La velocidad de cada uno es fija, así que el giro nunca da saltos.
                val count = activeBands.coerceAtLeast(1)
                val fraction = if (count > 1) layer.toDouble() / (count - 1) else 0.5
                val ratio = (if (layer % 2 == 0) 1.0 else -1.0) * (1.0 - 0.12 * layer).coerceAtLeast(0.3)
                azimuth = turn * ratio
                elevation = height + range * 0.9 * (2.0 * fraction - 1.0)
                out[3] = 1.1 - 0.3 * fraction
            }
            Spatial8DPath.WANDER -> {
                azimuth = turn + 0.9 * sin(2.0 * PI * wanderPhase[0])
                elevation = height + range * (0.6 * sin(2.0 * PI * wanderPhase[1]) + 0.4 * sin(2.0 * PI * wanderPhase[2]))
            }
            Spatial8DPath.VERTICAL -> {
                // Vuelta completa por encima de la cabeza en un plano que rota despacio.
                val tilt = elevationAngle
                val ring = cos(turn)
                out[0] = sin(tilt) * ring
                out[1] = cos(tilt) * ring
                out[2] = sin(turn)
                return
            }
            Spatial8DPath.TILTED -> {
                // Círculo en un plano que contiene el eje de los oídos y está inclinado hacia arriba por delante.
                val tilt = Math.toRadians(s.tiltDegrees.toDouble())
                val ring = cos(turn)
                out[0] = sin(turn)
                out[1] = ring * cos(tilt)
                out[2] = ring * sin(tilt)
                return
            }
        }
        elevation = elevation.coerceIn(-0.5 * PI, 0.5 * PI)
        val flat = cos(elevation)
        out[0] = sin(azimuth) * flat
        out[1] = cos(azimuth) * flat
        out[2] = sin(elevation)
    }

    /** Posición actual (derecha, delante, arriba) de la capa en el recorrido impredecible. Sirve para pruebas. */
    internal fun chaosPosition(layer: Int, out: DoubleArray) {
        val w = chaosWalkers[layer]
        out[0] = w.px
        out[1] = w.py
        out[2] = w.pz
    }

    /** Deja la capa lista para un juego mecánico: caminante de apoyo y fases al azar. */
    private fun startRide(r: RideState) {
        startChaos(r.carrier)
        r.phase = chaosRange(0.0, 2.0 * PI)
        r.spin = 1.0
        r.spinTarget = 1.0
        r.spinTimer = 0.0
        r.theta = chaosRange(-0.5, 0.5)
        r.thetaDot = 0.0
        r.kickTimer = 0.0
        r.yaw = chaosRange(0.0, 2.0 * PI)
        r.yawRate = 0.0
        r.yawTarget = 0.0
        r.yawTimer = 0.0
        r.angleA = chaosRange(0.0, 2.0 * PI)
        r.angleB = chaosRange(0.0, 2.0 * PI)
        r.angleC = chaosRange(0.0, 2.0 * PI)
        r.rateA = 0.0; r.rateB = 0.0; r.rateC = 0.0
        r.targetA = 0.0; r.targetB = 0.0; r.targetC = 0.0
        r.gyroTimer = 0.0
        r.tilt = 0.0; r.tiltTarget = 0.0
        r.bodyReady = false
        r.stage = 0
        r.aux1 = 0.0; r.aux2 = 0.0; r.aux3 = 0.0
        r.aux4 = if (chaosNext() < 0.5) -1.0 else 1.0
        r.x = 0.0; r.y = 1.0; r.z = 0.0
        r.distance = 1.0
        r.ready = true
    }

    /**
     * Avanza [seconds] un juego mecánico. Todos usan el mismo plan: algo (un eje, un plano, un péndulo, tres giros) cambia
     * al azar de velocidad y de dirección con temporizadores aleatorios, y la posición del sonido sale de ahí. [angularSpeed]
     * (radianes por segundo) es la velocidad base que elige la persona.
     */
    private fun advanceRide(r: RideState, path: Spatial8DPath, realSeconds: Double, angularSpeed: Double, level: Double = 1.0) {
        if (!r.ready) startRide(r)
        // El ritmo ([level]) dilata el tiempo del juego entero: con 0,1 todo (giros, empujones, temporizadores) va diez
        // veces más despacio y con 1,5 un 50 % más deprisa, siempre con la misma física.
        val seconds = realSeconds * level
        val carrier = r.carrier
        val ease = 1.0 - exp(-seconds / 0.5)
        when (path) {
            Spatial8DPath.TAGADA -> {
                // Plataforma que gira muy rápido con el eje inclinado y cambiante, con frenazos y cambios de sentido.
                advanceChaos(carrier, seconds, angularSpeed * 0.3)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val sign = if (chaosNext() < 0.2) -Math.signum(r.spinTarget) else Math.signum(r.spinTarget)
                    r.spinTarget = (if (sign == 0.0) 1.0 else sign) * chaosRange(0.4, 2.4)
                    r.spinTimer = chaosRange(1.0, 4.0)
                }
                r.spin += (r.spinTarget - r.spin) * ease
                r.phase = (r.phase + angularSpeed * 1.5 * r.spin * seconds) % (2.0 * PI)
                ring(r, carrier, r.phase)
                r.distance = carrier.distance
            }
            Spatial8DPath.FIRE_RING -> {
                // Aro de fuego: velocidad extrema casi constante; solo el eje del aro deriva despacio.
                advanceChaos(carrier, seconds, angularSpeed * 0.05)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val sign = if (chaosNext() < 0.05) -Math.signum(r.spinTarget) else Math.signum(r.spinTarget)
                    r.spinTarget = (if (sign == 0.0) 1.0 else sign) * chaosRange(0.9, 1.25)
                    r.spinTimer = chaosRange(1.0, 3.0)
                }
                r.spin += (r.spinTarget - r.spin) * ease
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                ring(r, carrier, r.phase)
                r.distance = 1.0
            }
            Spatial8DPath.COASTER -> {
                // Vueltas en un plano vertical: arriba va lento y abajo rapidísimo; el plano gira al azar alrededor de la cabeza.
                advanceChaos(carrier, seconds, 0.0)
                r.yawTimer -= seconds
                if (r.yawTimer <= 0.0) {
                    r.yawTarget = chaosRange(-0.7, 0.7)
                    r.yawTimer = chaosRange(2.0, 6.0)
                }
                r.yawRate += (r.yawTarget - r.yawRate) * (1.0 - exp(-seconds / 1.0))
                r.yaw = (r.yaw + r.yawRate * seconds) % (2.0 * PI)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val sign = if (chaosNext() < 0.1) -Math.signum(r.spinTarget) else Math.signum(r.spinTarget)
                    r.spinTarget = (if (sign == 0.0) 1.0 else sign) * chaosRange(0.5, 1.6)
                    r.spinTimer = chaosRange(1.5, 4.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 0.6))
                val gravity = (1.0 - 0.65 * sin(r.phase)).coerceAtLeast(0.2)
                r.phase = (r.phase + angularSpeed * r.spin * gravity * seconds) % (2.0 * PI)
                val ux = -sin(r.yaw)
                val uy = cos(r.yaw)
                r.x = ux * cos(r.phase)
                r.y = uy * cos(r.phase)
                r.z = sin(r.phase)
                r.distance = carrier.distance
            }
            Spatial8DPath.PIRATE_SHIP -> {
                // Péndulo con física real y empujones al azar: a veces se mece poco y a veces da la vuelta por arriba.
                advanceChaos(carrier, seconds, angularSpeed * 0.12)
                stepPendulum(r, angularSpeed * 1.6, seconds, PIRATE_MAX_ENERGY)
                val cp = cos(r.theta)
                val sp = sin(r.theta)
                r.x = carrier.px * cp + carrier.tx * sp
                r.y = carrier.py * cp + carrier.ty * sp
                r.z = carrier.pz * cp + carrier.tz * sp
                r.distance = carrier.distance
            }
            Spatial8DPath.ROTOR -> {
                // Centrífuga: acelera hasta pegarte a la pared, cruza o frena y a veces invierte el sentido.
                advanceChaos(carrier, seconds, angularSpeed * 0.1)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val roll = chaosNext()
                    val sign = if (r.spinTarget < 0.0) -1.0 else 1.0
                    r.spinTarget = when {
                        roll < 0.35 -> sign * chaosRange(2.5, 4.5)
                        roll < 0.75 -> sign * chaosRange(0.8, 1.6)
                        roll < 0.90 -> sign * chaosRange(0.1, 0.4)
                        else -> -sign * chaosRange(0.8, 2.0)
                    }
                    r.spinTimer = chaosRange(2.0, 6.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 0.9))
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                val elevation = 0.45 * carrier.pz
                val flat = cos(elevation)
                r.x = sin(r.phase) * flat
                r.y = cos(r.phase) * flat
                r.z = sin(elevation)
                r.distance = 1.0
            }
            Spatial8DPath.GYRO -> {
                // Giroscopio de tres ejes: tres giros a la vez, cada uno con su velocidad que cambia al azar.
                advanceChaos(carrier, seconds, 0.0)
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    r.targetA = (if (chaosNext() < 0.5) -1.0 else 1.0) * chaosRange(0.3, 1.8) * angularSpeed
                    r.targetB = (if (chaosNext() < 0.5) -1.0 else 1.0) * chaosRange(0.3, 1.8) * angularSpeed
                    r.targetC = (if (chaosNext() < 0.5) -1.0 else 1.0) * chaosRange(0.3, 1.8) * angularSpeed
                    r.gyroTimer = chaosRange(1.5, 5.0)
                }
                val k = 1.0 - exp(-seconds / 0.6)
                r.rateA += (r.targetA - r.rateA) * k
                r.rateB += (r.targetB - r.rateB) * k
                r.rateC += (r.targetC - r.rateC) * k
                r.angleA = (r.angleA + r.rateA * seconds) % (2.0 * PI)
                r.angleB = (r.angleB + r.rateB * seconds) % (2.0 * PI)
                r.angleC = (r.angleC + r.rateC * seconds) % (2.0 * PI)
                // Vector inicial que no está sobre ningún eje, para que los tres giros cuenten.
                var vx = 0.55
                var vy = 0.62
                var vz = 0.56
                // Giro alrededor de X.
                var c = cos(r.angleB)
                var sn = sin(r.angleB)
                var ty = vy * c - vz * sn
                var tz = vy * sn + vz * c
                vy = ty; vz = tz
                // Giro alrededor de Z.
                c = cos(r.angleA)
                sn = sin(r.angleA)
                var tx = vx * c - vy * sn
                ty = vx * sn + vy * c
                vx = tx; vy = ty
                // Giro alrededor de Y.
                c = cos(r.angleC)
                sn = sin(r.angleC)
                tx = vx * c + vz * sn
                tz = -vx * sn + vz * c
                vx = tx; vz = tz
                r.x = vx
                r.y = vy
                r.z = vz
                r.distance = carrier.distance
            }
            Spatial8DPath.SWING_CHAIRS -> {
                // Sillas voladoras: el giro sube y baja por fases y la silla se abre hacia afuera según la física.
                advanceChaos(carrier, seconds, 0.0)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    r.spinTarget = if (chaosNext() < 0.2) chaosRange(0.0, 0.2) else chaosRange(0.5, 1.5)
                    r.spinTimer = chaosRange(4.0, 10.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 2.0))
                val omega = angularSpeed * 1.2 * r.spin * level
                r.phase = (r.phase + omega * seconds) % (2.0 * PI)
                // Ángulo de apertura: tan(θ) = ω²·R / g con R = 4 m + 3,5 m·sen(θ) (la cadena también se abre).
                var lean = 0.0
                repeat(4) { lean = atan2(omega * omega * (4.0 + 3.5 * sin(lean)), GRAVITY) }
                lean = (lean + 0.04 * carrier.pz).coerceIn(0.0, 1.35)
                // Rotación del ojo del pasajero: el mundo gira al revés que él y la silla se inclina hacia afuera.
                val sx = sin(r.phase)
                val sy = cos(r.phase)
                r.x = sx * cos(lean)
                r.y = sy
                r.z = sx * sin(lean)
                r.distance = carrier.distance
            }
            Spatial8DPath.TEACUPS -> {
                // Tres giros encadenados (plataforma grande, plataforma pequeña y taza); la torre de música está en el centro.
                advanceChaos(carrier, seconds, 0.0)
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    r.targetA = angularSpeed * 0.35 * chaosRange(0.6, 1.2)
                    r.targetB = -angularSpeed * 0.9 * chaosRange(0.5, 1.3)
                    r.targetC = (if (chaosNext() < 0.5) -1.0 else 1.0) * angularSpeed * 1.3 * chaosRange(0.2, 1.4)
                    r.gyroTimer = chaosRange(3.0, 8.0)
                }
                val k = 1.0 - exp(-seconds / 2.0)
                r.rateA += (r.targetA - r.rateA) * k
                r.rateB += (r.targetB - r.rateB) * k
                r.rateC += (r.targetC - r.rateC) * (1.0 - exp(-seconds / 1.0))
                r.angleA = (r.angleA + r.rateA * seconds) % (2.0 * PI)
                r.angleB = (r.angleB + r.rateB * seconds) % (2.0 * PI)
                r.angleC = (r.angleC + r.rateC * seconds) % (2.0 * PI)
                // Posición de la taza: 6 m + 2,5 m + 1,2 m; la torre está en el origen y 4 m más arriba.
                val px = 6.0 * cos(r.angleA) + 2.5 * cos(r.angleB) + 1.2 * cos(r.angleC)
                val py = 6.0 * sin(r.angleA) + 2.5 * sin(r.angleB) + 1.2 * sin(r.angleC)
                val dx = -px
                val dy = -py
                val c = cos(r.angleC)
                val sn = sin(r.angleC)
                // El pasajero mira hacia donde apunta la taza: se gira el vector hacia la torre al revés.
                val bx = dx * c + dy * sn
                val by = -dx * sn + dy * c
                val length = sqrt(bx * bx + by * by + TEACUP_TOWER_HEIGHT * TEACUP_TOWER_HEIGHT)
                r.x = bx / length
                r.y = by / length
                r.z = TEACUP_TOWER_HEIGHT / length
                r.distance = (length / 7.0).coerceIn(0.35, 1.6)
            }
            Spatial8DPath.ENTERPRISE -> {
                // Aro que gira rápido mientras su eje se levanta despacio (como los pistones hidráulicos) de plano a vertical.
                advanceChaos(carrier, seconds, 0.0)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    r.spinTarget = chaosRange(0.85, 1.2)
                    r.spinTimer = chaosRange(2.0, 6.0)
                }
                r.spin += (r.spinTarget - r.spin) * ease
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                r.kickTimer -= seconds
                if (r.kickTimer <= 0.0) {
                    val roll = chaosNext()
                    r.tiltTarget = when {
                        roll < 0.25 -> 0.0
                        roll < 0.5 -> 0.5 * PI
                        else -> chaosRange(0.0, 0.5 * PI)
                    }
                    r.kickTimer = chaosRange(5.0, 15.0)
                    r.yawTarget = chaosRange(-0.08, 0.08)
                }
                // El eje sube como máximo 0,12 rad/s.
                val maxStep = 0.12 * seconds
                r.tilt += (r.tiltTarget - r.tilt).coerceIn(-maxStep, maxStep)
                r.yawRate += (r.yawTarget - r.yawRate) * (1.0 - exp(-seconds / 3.0))
                r.yaw = (r.yaw + r.yawRate * seconds) % (2.0 * PI)
                val ax = sin(r.tilt) * cos(r.yaw)
                val ay = sin(r.tilt) * sin(r.yaw)
                val az = cos(r.tilt)
                rotateAbout(0.0, 1.0, 0.0, ax, ay, az, -r.phase)
                r.x = rotated[0]
                r.y = rotated[1]
                r.z = rotated[2]
                r.distance = 1.0
            }
            Spatial8DPath.FRISBEE -> {
                // Péndulo grande con energía limitada y la góndola girando sobre sí misma.
                advanceChaos(carrier, seconds, 0.0)
                stepPendulum(r, angularSpeed * 1.2, seconds, FRISBEE_MAX_ENERGY)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val sign = if (chaosNext() < 0.15) -Math.signum(r.spinTarget) else Math.signum(r.spinTarget)
                    r.spinTarget = (if (sign == 0.0) 1.0 else sign) * chaosRange(0.6, 1.8)
                    r.spinTimer = chaosRange(3.0, 8.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 1.5))
                r.phase = (r.phase + angularSpeed * 1.4 * r.spin * seconds) % (2.0 * PI)
                r.yawRate += (0.0 - r.yawRate) * (1.0 - exp(-seconds / 4.0))
                r.yaw = (r.yaw + (r.yawRate + 0.04 * carrier.pz) * seconds) % (2.0 * PI)
                // Mundo (delante) girado según el rumbo del péndulo, luego el balanceo y por último el giro de la góndola.
                rotateAbout(sin(r.yaw), cos(r.yaw), 0.0, 1.0, 0.0, 0.0, -r.theta)
                val vx = rotated[0]
                val vy = rotated[1]
                val vz = rotated[2]
                rotateAbout(vx, vy, vz, 0.0, 0.0, 1.0, -r.phase)
                r.x = rotated[0]
                r.y = rotated[1]
                r.z = rotated[2]
                r.distance = carrier.distance
            }
            Spatial8DPath.ASTRONAUT -> {
                // Cuerpo rígido libre en gravedad cero: ecuaciones de Euler más impulsos de propulsores al azar.
                advanceChaos(carrier, seconds, 0.0)
                if (!r.bodyReady) {
                    r.wx = angularSpeed * chaosRange(0.4, 0.9)
                    r.wy = angularSpeed * chaosRange(-0.3, 0.3)
                    r.wz = angularSpeed * chaosRange(-0.3, 0.3)
                    r.q0 = 1.0; r.q1 = 0.0; r.q2 = 0.0; r.q3 = 0.0
                    r.bodyReady = true
                }
                r.kickTimer -= seconds
                if (r.kickTimer <= 0.0) {
                    val scale = angularSpeed * chaosRange(0.15, 0.6)
                    r.wx += (chaosNext() * 2.0 - 1.0) * scale
                    r.wy += (chaosNext() * 2.0 - 1.0) * scale
                    r.wz += (chaosNext() * 2.0 - 1.0) * scale
                    r.kickTimer = chaosRange(4.0, 12.0)
                }
                // Momentos de inercia de un cuerpo alargado (tres distintos: aparece el volteo del eje intermedio).
                val i1 = 1.0
                val i2 = 1.7
                val i3 = 2.6
                r.wx += (i2 - i3) / i1 * r.wy * r.wz * seconds
                r.wy += (i3 - i1) / i2 * r.wz * r.wx * seconds
                r.wz += (i1 - i2) / i3 * r.wx * r.wy * seconds
                val limit = angularSpeed * 2.2
                val spinRate = sqrt(r.wx * r.wx + r.wy * r.wy + r.wz * r.wz)
                if (spinRate > limit && spinRate > 0.0) {
                    val f = limit / spinRate
                    r.wx *= f; r.wy *= f; r.wz *= f
                }
                // Orientación: q' = ½ q ⊗ (0, ω) (ω en el cuerpo).
                val h = 0.5 * seconds
                val n0 = r.q0 + h * (-r.q1 * r.wx - r.q2 * r.wy - r.q3 * r.wz)
                val n1 = r.q1 + h * (r.q0 * r.wx + r.q2 * r.wz - r.q3 * r.wy)
                val n2 = r.q2 + h * (r.q0 * r.wy + r.q3 * r.wx - r.q1 * r.wz)
                val n3 = r.q3 + h * (r.q0 * r.wz + r.q1 * r.wy - r.q2 * r.wx)
                val nl = sqrt(n0 * n0 + n1 * n1 + n2 * n2 + n3 * n3)
                if (nl > 1e-9) {
                    r.q0 = n0 / nl; r.q1 = n1 / nl; r.q2 = n2 / nl; r.q3 = n3 / nl
                }
                // Dirección del mundo (delante) vista desde el cuerpo: se gira con el conjugado de q.
                val vx = 0.0
                val vy = 1.0
                val vz = 0.0
                val cx = -r.q1
                val cy = -r.q2
                val cz = -r.q3
                val tx = 2.0 * (cy * vz - cz * vy)
                val ty = 2.0 * (cz * vx - cx * vz)
                val tz = 2.0 * (cx * vy - cy * vx)
                r.x = vx + r.q0 * tx + (cy * tz - cz * ty)
                r.y = vy + r.q0 * ty + (cz * tx - cx * tz)
                r.z = vz + r.q0 * tz + (cx * ty - cy * tx)
                r.distance = carrier.distance
            }
            Spatial8DPath.TOP_SPIN -> {
                // Brazo que se mece como péndulo mientras el asiento da vueltas completas por su cuenta (mismo eje).
                advanceChaos(carrier, seconds, 0.0)
                stepPendulum(r, angularSpeed * 1.5, seconds, TOP_SPIN_MAX_ENERGY)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val sign = if (chaosNext() < 0.3) -Math.signum(r.spinTarget) else Math.signum(r.spinTarget)
                    r.spinTarget = (if (sign == 0.0) 1.0 else sign) * (if (chaosNext() < 0.25) chaosRange(0.0, 0.2) else chaosRange(0.6, 2.2))
                    r.spinTimer = chaosRange(2.0, 6.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 0.8))
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                r.yawRate += (0.0 - r.yawRate) * (1.0 - exp(-seconds / 4.0))
                r.yaw = (r.yaw + (r.yawRate + 0.05 * carrier.pz) * seconds) % (2.0 * PI)
                rotateAbout(sin(r.yaw), cos(r.yaw), 0.0, cos(r.yaw), -sin(r.yaw), 0.0, -(r.theta + r.phase))
                r.x = rotated[0]
                r.y = rotated[1]
                r.z = rotated[2]
                r.distance = carrier.distance
            }
            Spatial8DPath.DROP_TOWER -> {
                // Torre de caída: aux1 = altura (rad), aux2 = velocidad vertical; etapas: 0 cargando, 1 subiendo, 2 arriba,
                // 3 caída libre, 4 freno con rebote (muelle amortiguado). La cabina gira muy despacio sobre sí misma.
                if (!r.bodyReady) {
                    r.aux1 = TOWER_LOW; r.aux2 = 0.0; r.aux3 = TOWER_HIGH; r.aux4 = TOWER_LOW
                    r.stage = 0
                    r.spinTimer = chaosRange(1.0, 2.5)
                    r.bodyReady = true
                }
                r.yawTimer -= seconds
                if (r.yawTimer <= 0.0) {
                    r.yawTarget = chaosRange(-0.6, 0.6) * angularSpeed * 0.4
                    r.yawTimer = chaosRange(2.0, 6.0)
                }
                r.yawRate += (r.yawTarget - r.yawRate) * (1.0 - exp(-seconds / 1.5))
                r.yaw = (r.yaw + r.yawRate * seconds) % (2.0 * PI)
                when (r.stage) {
                    0 -> {
                        r.aux2 = 0.0
                        r.spinTimer -= seconds
                        if (r.spinTimer <= 0.0) {
                            r.aux3 = chaosRange(0.4, TOWER_HIGH)
                            r.stage = 1
                        }
                    }
                    1 -> {
                        val remaining = r.aux3 - r.aux1
                        val target = angularSpeed * 0.45 * (0.15 + 0.85 * min(1.0, remaining / 0.35))
                        r.aux2 += (target - r.aux2) * (1.0 - exp(-seconds / 0.6))
                        r.aux1 += r.aux2 * seconds
                        if (remaining <= 0.01) {
                            r.aux1 = r.aux3
                            r.aux2 = 0.0
                            r.phase = 0.0
                            r.spinTimer = chaosRange(0.8, 5.0)
                            r.stage = 2
                        }
                    }
                    2 -> {
                        // Suspenso: la cabina se mece un poco antes de soltarse.
                        r.phase += 3.0 * seconds
                        r.aux1 = r.aux3 + 0.02 * sin(r.phase)
                        r.spinTimer -= seconds
                        if (r.spinTimer <= 0.0) {
                            r.aux4 = if (chaosNext() < 0.3) chaosRange(TOWER_LOW + 0.2, TOWER_LOW + 1.1) else TOWER_LOW
                            r.aux2 = 0.0
                            r.stage = 3
                        }
                    }
                    3 -> {
                        r.aux2 -= TOWER_FALL_ACCEL * seconds
                        r.aux1 += r.aux2 * seconds
                        if (r.aux1 <= r.aux4 + 0.3) {
                            r.spinTimer = chaosRange(2.0, 3.5)
                            r.stage = 4
                        }
                    }
                    else -> {
                        r.aux2 += (-TOWER_SPRING * (r.aux1 - r.aux4) - TOWER_DAMPING * r.aux2) * seconds
                        r.aux1 += r.aux2 * seconds
                        r.spinTimer -= seconds
                        if (r.spinTimer <= 0.0) {
                            r.aux2 = 0.0
                            if (chaosNext() < 0.25) {
                                r.aux3 = chaosRange(r.aux1 + 0.5, TOWER_HIGH)
                                r.stage = 1
                            } else {
                                r.spinTimer = chaosRange(1.0, 3.0)
                                r.stage = 0
                            }
                        }
                    }
                }
                r.aux1 = r.aux1.coerceIn(-1.25, 1.45)
                val flat = cos(r.aux1)
                r.x = sin(r.yaw) * flat
                r.y = cos(r.yaw) * flat
                r.z = sin(r.aux1)
                r.distance = 1.0
            }
            Spatial8DPath.BUMPER_CARS -> {
                // Autos chocones: rectas y, en choques al azar, giro brusco, arranque y sacudida que se apaga.
                if (!carrier.ready) startChaos(carrier)
                if (!r.bodyReady) {
                    r.aux1 = 0.0; r.aux2 = 1.0; r.aux3 = 0.0
                    r.spinTimer = chaosRange(0.5, 2.5)
                    r.bodyReady = true
                }
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    r.aux3 = (if (chaosNext() < 0.5) -1.0 else 1.0) * chaosRange(0.5, 2.7)
                    r.aux1 = chaosRange(0.05, 0.14)
                    r.aux2 = chaosRange(2.2, 3.4)
                    r.spinTimer = chaosRange(0.6, 3.5)
                }
                val turnNow = r.aux3 * (1.0 - exp(-seconds / 0.12))
                r.aux3 -= turnNow
                deflect(carrier, turnNow)
                r.aux2 += (1.0 - r.aux2) * (1.0 - exp(-seconds / 1.4))
                r.phase = (r.phase + 38.0 * seconds) % (2.0 * PI)
                if (!sphereStep(carrier, angularSpeed * 0.8 * r.aux2 * seconds, 0.0)) carrier.ready = false
                val shake = r.aux1
                r.aux1 *= exp(-seconds / 0.35)
                val sx = carrier.py * carrier.tz - carrier.pz * carrier.ty
                val sy = carrier.pz * carrier.tx - carrier.px * carrier.tz
                val sz = carrier.px * carrier.ty - carrier.py * carrier.tx
                val a = shake * sin(r.phase)
                val b = shake * 0.6 * cos(r.phase * 1.3)
                r.x = carrier.px + a * sx + b * carrier.tx
                r.y = carrier.py + a * sy + b * carrier.ty
                r.z = carrier.pz + a * sz + b * carrier.tz
                r.distance = 1.0
            }
            Spatial8DPath.FERRIS_WHEEL -> {
                // Rueda de la fortuna: vuelta vertical lenta con paradas para subir pasajeros; la cabina se balancea.
                r.yawTimer -= seconds
                if (r.yawTimer <= 0.0) {
                    r.yawTarget = chaosRange(-0.12, 0.12)
                    r.yawTimer = chaosRange(4.0, 12.0)
                }
                r.yawRate += (r.yawTarget - r.yawRate) * (1.0 - exp(-seconds / 3.0))
                r.yaw = (r.yaw + r.yawRate * seconds) % (2.0 * PI)
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    if (chaosNext() < 0.4) {
                        r.spinTarget = 0.0
                        r.spinTimer = chaosRange(2.0, 6.0)
                    } else {
                        if (chaosNext() < 0.12) r.aux4 = -r.aux4
                        r.spinTarget = r.aux4 * chaosRange(0.5, 1.2)
                        r.spinTimer = chaosRange(4.0, 12.0)
                    }
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 1.2))
                val speedNow = angularSpeed * 0.6 * r.spin
                val accel = if (seconds > 1e-9) (speedNow - r.aux2) / seconds else 0.0
                r.aux2 = speedNow
                r.aux3 += (-9.0 * r.aux1 - 0.7 * r.aux3 - 0.35 * accel) * seconds
                r.aux1 = (r.aux1 + r.aux3 * seconds).coerceIn(-0.5, 0.5)
                r.phase = (r.phase + speedNow * seconds) % (2.0 * PI)
                val angle = r.phase + r.aux1
                r.x = -sin(r.yaw) * cos(angle)
                r.y = cos(r.yaw) * cos(angle)
                r.z = sin(angle)
                r.distance = 1.0
            }
            Spatial8DPath.CAROUSEL -> {
                // Carrusel: giro continuo con caballos que suben y bajan; a veces frena casi hasta parar y cambia de sentido.
                if (!r.bodyReady) {
                    r.aux2 = floor(chaosRange(3.0, 7.0))
                    r.aux3 = chaosRange(0.0, 2.0 * PI)
                    r.tilt = 0.5; r.tiltTarget = 0.5
                    r.bodyReady = true
                }
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    if (chaosNext() < 0.12) {
                        r.spinTarget = 0.0
                        r.spinTimer = chaosRange(1.5, 3.5)
                        if (chaosNext() < 0.4) r.aux4 = -r.aux4
                    } else {
                        r.spinTarget = r.aux4 * chaosRange(0.6, 1.4)
                        r.spinTimer = chaosRange(3.0, 9.0)
                    }
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 1.0))
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                r.kickTimer -= seconds
                if (r.kickTimer <= 0.0) {
                    r.tiltTarget = chaosRange(0.35, 1.25)
                    r.kickTimer = chaosRange(3.0, 8.0)
                }
                r.tilt += (r.tiltTarget - r.tilt) * (1.0 - exp(-seconds / 1.5))
                val elevation = r.tilt * sin(r.aux2 * r.phase + r.aux3)
                val flat = cos(elevation)
                r.x = sin(r.phase) * flat
                r.y = cos(r.phase) * flat
                r.z = sin(elevation)
                r.distance = 1.0
            }
            Spatial8DPath.HIMALAYA -> {
                // Pista con lomas: en las bajadas va rápido, en las subidas frena y a veces gira al revés.
                if (!r.bodyReady) {
                    r.aux2 = floor(chaosRange(3.0, 6.0))
                    r.aux3 = chaosRange(0.0, 2.0 * PI)
                    r.tilt = 0.35; r.tiltTarget = 0.35
                    r.bodyReady = true
                }
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    if (chaosNext() < 0.2) {
                        r.spinTarget = 0.0
                        r.spinTimer = chaosRange(1.0, 2.5)
                        r.aux4 = -r.aux4
                    } else {
                        r.spinTarget = r.aux4 * chaosRange(0.8, 1.3)
                        r.spinTimer = chaosRange(4.0, 12.0)
                    }
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 0.9))
                r.kickTimer -= seconds
                if (r.kickTimer <= 0.0) {
                    r.tiltTarget = chaosRange(0.2, 0.55)
                    r.kickTimer = chaosRange(4.0, 10.0)
                }
                r.tilt += (r.tiltTarget - r.tilt) * (1.0 - exp(-seconds / 2.0))
                val hill = sin(r.aux2 * r.phase + r.aux3)
                val energy = (1.0 - 0.9 * hill).coerceIn(0.35, 1.9)
                r.phase = (r.phase + angularSpeed * r.spin * energy * seconds) % (2.0 * PI)
                val elevation = r.tilt * hill
                val flat = cos(elevation)
                r.x = sin(r.phase) * flat
                r.y = cos(r.phase) * flat
                r.z = sin(elevation)
                r.distance = 1.0 - 0.12 * hill
            }
            Spatial8DPath.ZIPPER -> {
                // Cápsula en un brazo ovalado: da la vuelta a la pista y, de pronto, voltereta sobre su propio eje.
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    r.spinTarget = r.aux4 * chaosRange(0.7, 1.3)
                    r.spinTimer = chaosRange(3.0, 8.0)
                    if (chaosNext() < 0.1) r.aux4 = -r.aux4
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 1.0))
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    r.targetA = if (chaosNext() < 0.45) 0.0 else (if (chaosNext() < 0.5) -1.0 else 1.0) * angularSpeed * chaosRange(1.2, 3.5)
                    r.gyroTimer = chaosRange(1.5, 5.0)
                }
                r.rateA += (r.targetA - r.rateA) * (1.0 - exp(-seconds / 0.5))
                r.angleA = (r.angleA + r.rateA * seconds) % (2.0 * PI)
                rotateAbout(sin(r.phase), cos(r.phase), 0.0, cos(r.phase), -sin(r.phase), 0.0, r.angleA)
                r.x = rotated[0]
                r.y = rotated[1]
                r.z = rotated[2]
                r.distance = 1.0 + 0.35 * cos(2.0 * r.phase)
            }
            Spatial8DPath.MAD_MOUSE -> {
                // Ratón loco: rectas rápidas y giros cerrados casi en zigzag; baja deprisa y sube frenando.
                if (!carrier.ready) startChaos(carrier)
                if (!r.bodyReady) {
                    r.aux1 = 1.0; r.aux2 = 1.0; r.aux3 = 0.0
                    r.spinTimer = chaosRange(0.4, 1.4)
                    r.bodyReady = true
                }
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val sign = if (chaosNext() < 0.6) -r.aux1 else r.aux1
                    r.aux1 = sign
                    r.aux3 = sign * chaosRange(0.9, 2.6)
                    r.aux2 = chaosRange(1.4, 2.4)
                    r.spinTimer = chaosRange(0.4, 2.2)
                }
                val turnNow = r.aux3 * (1.0 - exp(-seconds / 0.1))
                r.aux3 -= turnNow
                deflect(carrier, turnNow)
                r.aux2 += (1.0 - r.aux2) * (1.0 - exp(-seconds / 1.0))
                val gravity = (1.0 - 0.7 * carrier.pz).coerceIn(0.4, 1.8)
                if (!sphereStep(carrier, angularSpeed * 1.1 * r.aux2 * gravity * seconds, 0.0)) carrier.ready = false
                r.x = carrier.px
                r.y = carrier.py
                r.z = carrier.pz
                r.distance = 1.0
            }
            Spatial8DPath.BUNGEE -> {
                // Catapulta: un resorte tira hacia abajo, suelta y lanza hacia arriba; rebota y recibe tirones al azar.
                // Etapas: 0 tirando hacia abajo, 1 oscilando. aux1 = altura (rad), aux2 = velocidad.
                if (!r.bodyReady) {
                    r.aux1 = BUNGEE_LOW; r.aux2 = 0.0
                    r.stage = 0
                    r.spinTimer = chaosRange(1.5, 3.5)
                    r.bodyReady = true
                }
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    r.targetA = r.aux4 * angularSpeed * chaosRange(0.25, 1.1)
                    if (chaosNext() < 0.15) r.aux4 = -r.aux4
                    r.gyroTimer = chaosRange(3.0, 8.0)
                }
                r.rateA += (r.targetA - r.rateA) * (1.0 - exp(-seconds / 1.2))
                r.phase = (r.phase + r.rateA * seconds) % (2.0 * PI)
                val natural = angularSpeed * 0.9
                if (r.stage == 0) {
                    r.aux1 += (BUNGEE_LOW - r.aux1) * (1.0 - exp(-seconds / 0.7))
                    r.aux2 = 0.0
                    r.spinTimer -= seconds
                    if (r.spinTimer <= 0.0) {
                        r.stage = 1
                        r.kickTimer = chaosRange(2.0, 6.0)
                    }
                } else {
                    r.aux2 += (-natural * natural * (r.aux1 - BUNGEE_REST) - 0.22 * natural * r.aux2) * seconds
                    r.kickTimer -= seconds
                    if (r.kickTimer <= 0.0) {
                        val along = if (r.aux2 != 0.0) Math.signum(r.aux2) else 1.0
                        r.aux2 += (if (chaosNext() < 0.65) along else -along) * natural * chaosRange(0.3, 1.2)
                        r.kickTimer = chaosRange(2.0, 6.0)
                    }
                    r.aux1 += r.aux2 * seconds
                    if (r.aux1 > 1.35) { r.aux1 = 1.35; r.aux2 = -abs(r.aux2) * 0.5 }
                    if (r.aux1 < -1.35) { r.aux1 = -1.35; r.aux2 = abs(r.aux2) * 0.5 }
                    val amplitude = sqrt((r.aux2 / natural.coerceAtLeast(1e-6)).let { it * it } + (r.aux1 - BUNGEE_REST).let { it * it })
                    if (amplitude < 0.3) {
                        // Casi quieto: lo vuelven a tirar hacia abajo y lo sueltan otra vez.
                        r.stage = 0
                        r.spinTimer = chaosRange(1.0, 3.0)
                    }
                }
                val flat = cos(r.aux1)
                r.x = sin(r.phase) * flat
                r.y = cos(r.phase) * flat
                r.z = sin(r.aux1)
                r.distance = 1.0
            }
            Spatial8DPath.OCTOPUS -> {
                // Pulpo: los brazos giran, suben y bajan, y la cabina gira sobre sí misma en la punta de su brazo.
                if (!r.bodyReady) {
                    r.tilt = 0.45; r.tiltTarget = 0.45
                    r.bodyReady = true
                }
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    r.targetA = r.aux4 * angularSpeed * chaosRange(0.5, 1.1)
                    r.targetB = angularSpeed * chaosRange(0.5, 1.6)
                    r.targetC = (if (chaosNext() < 0.5) -1.0 else 1.0) * angularSpeed * chaosRange(0.8, 2.2)
                    r.tiltTarget = chaosRange(0.3, 0.75)
                    if (chaosNext() < 0.12) r.aux4 = -r.aux4
                    r.gyroTimer = chaosRange(3.0, 8.0)
                }
                val k = 1.0 - exp(-seconds / 1.2)
                r.rateA += (r.targetA - r.rateA) * k
                r.rateB += (r.targetB - r.rateB) * k
                r.rateC += (r.targetC - r.rateC) * k
                r.tilt += (r.tiltTarget - r.tilt) * (1.0 - exp(-seconds / 2.0))
                r.angleA = (r.angleA + r.rateA * seconds) % (2.0 * PI)
                r.angleB = (r.angleB + r.rateB * seconds) % (2.0 * PI)
                r.angleC = (r.angleC + r.rateC * seconds) % (2.0 * PI)
                val azimuth = r.angleA + 0.5 * sin(r.angleC)
                val elevation = r.tilt * sin(r.angleB)
                val flat = cos(elevation)
                r.x = sin(azimuth) * flat
                r.y = cos(azimuth) * flat
                r.z = sin(elevation)
                r.distance = 1.0 - 0.18 * cos(r.angleB)
            }
            Spatial8DPath.BOOSTER -> {
                // Booster: el brazo da vueltas completas (a veces se frena casi del todo) y tu asiento voltea por su cuenta.
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    val roll = chaosNext()
                    val sign = if (r.spinTarget < 0.0) -1.0 else 1.0
                    r.spinTarget = when {
                        roll < 0.15 -> (if (chaosNext() < 0.3) -sign else sign) * chaosRange(0.0, 0.2)
                        roll < 0.5 -> sign * chaosRange(1.4, 2.4)
                        else -> sign * chaosRange(0.6, 1.3)
                    }
                    r.spinTimer = chaosRange(2.0, 6.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 0.9))
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    r.targetA = if (chaosNext() < 0.25) 0.0 else (if (chaosNext() < 0.5) -1.0 else 1.0) * angularSpeed * chaosRange(0.5, 2.5)
                    r.yawTarget = chaosRange(-0.15, 0.15)
                    r.gyroTimer = chaosRange(2.0, 6.0)
                }
                r.rateA += (r.targetA - r.rateA) * (1.0 - exp(-seconds / 0.7))
                r.angleA = (r.angleA + r.rateA * seconds) % (2.0 * PI)
                r.yawRate += (r.yawTarget - r.yawRate) * (1.0 - exp(-seconds / 3.0))
                r.yaw = (r.yaw + r.yawRate * seconds) % (2.0 * PI)
                // A = eje horizontal del brazo, B = horizontal perpendicular; el vector parte entre los dos.
                val ax = cos(r.yaw)
                val ay = sin(r.yaw)
                val bx = -sin(r.yaw)
                val by = cos(r.yaw)
                rotateAbout(0.8 * bx + 0.6 * ax, 0.8 * by + 0.6 * ay, 0.0, ax, ay, 0.0, -r.phase)
                val vx = rotated[0]
                val vy = rotated[1]
                val vz = rotated[2]
                rotateAbout(bx, by, 0.0, ax, ay, 0.0, -r.phase)
                val b1x = rotated[0]
                val b1y = rotated[1]
                val b1z = rotated[2]
                rotateAbout(vx, vy, vz, b1x, b1y, b1z, -r.angleA)
                r.x = rotated[0]
                r.y = rotated[1]
                r.z = rotated[2]
                r.distance = 1.0
            }
            Spatial8DPath.BREAKDANCE -> {
                // Plataforma inclinada que bota: el aro gira, su inclinación cambia sola y el eje de la inclinación da vueltas.
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    r.spinTarget = r.aux4 * chaosRange(0.7, 1.6)
                    if (chaosNext() < 0.15) r.aux4 = -r.aux4
                    r.spinTimer = chaosRange(2.0, 6.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 0.8))
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                r.kickTimer -= seconds
                if (r.kickTimer <= 0.0) {
                    r.tiltTarget = chaosRange(0.25, 1.25)
                    r.targetB = (if (chaosNext() < 0.5) -1.0 else 1.0) * angularSpeed * chaosRange(0.1, 0.5)
                    r.targetC = angularSpeed * chaosRange(1.5, 3.0)
                    r.kickTimer = chaosRange(3.0, 9.0)
                }
                r.tilt += (r.tiltTarget - r.tilt) * (1.0 - exp(-seconds / 1.5))
                r.rateB += (r.targetB - r.rateB) * (1.0 - exp(-seconds / 1.5))
                r.rateC += (r.targetC - r.rateC) * (1.0 - exp(-seconds / 1.5))
                r.angleB = (r.angleB + r.rateB * seconds) % (2.0 * PI)
                r.angleC = (r.angleC + r.rateC * seconds) % (2.0 * PI)
                val tilt = r.tilt + 0.22 * sin(r.angleC)
                rotateAbout(sin(r.phase), cos(r.phase), 0.0, cos(r.angleB), sin(r.angleB), 0.0, tilt)
                r.x = rotated[0]
                r.y = rotated[1]
                r.z = rotated[2]
                r.distance = 1.0
            }
            Spatial8DPath.CORKSCREW -> {
                // Tirabuzón: vuelta horizontal con rosca (tonel) que pasa por arriba y por abajo, con rectas de descanso.
                r.spinTimer -= seconds
                if (r.spinTimer <= 0.0) {
                    r.spinTarget = chaosRange(0.5, 1.2)
                    r.spinTimer = chaosRange(3.0, 8.0)
                }
                r.spin += (r.spinTarget - r.spin) * (1.0 - exp(-seconds / 1.0))
                r.phase = (r.phase + angularSpeed * r.spin * seconds) % (2.0 * PI)
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    if (chaosNext() < 0.2) r.aux4 = -r.aux4
                    r.targetA = if (chaosNext() < 0.35) 0.0 else r.aux4 * angularSpeed * chaosRange(2.0, 5.0)
                    r.gyroTimer = chaosRange(2.0, 6.0)
                }
                r.rateA += (r.targetA - r.rateA) * (1.0 - exp(-seconds / 0.8))
                r.angleA = (r.angleA + r.rateA * seconds) % (2.0 * PI)
                val flat = cos(r.angleA)
                r.x = sin(r.phase) * flat
                r.y = cos(r.phase) * flat
                r.z = sin(r.angleA)
                r.distance = 1.0
            }
            Spatial8DPath.SCRAMBLER -> {
                // Tres brazos encadenados como las tazas, pero cada uno puede invertir el sentido por su cuenta.
                if (!r.bodyReady) {
                    r.aux1 = 1.0; r.aux2 = -1.0; r.aux3 = 1.0
                    r.bodyReady = true
                }
                r.gyroTimer -= seconds
                if (r.gyroTimer <= 0.0) {
                    if (chaosNext() < 0.3) r.aux1 = -r.aux1
                    if (chaosNext() < 0.3) r.aux2 = -r.aux2
                    if (chaosNext() < 0.3) r.aux3 = -r.aux3
                    r.targetA = r.aux1 * angularSpeed * 0.4 * chaosRange(0.6, 1.2)
                    r.targetB = r.aux2 * angularSpeed * 1.1 * chaosRange(0.5, 1.3)
                    r.targetC = r.aux3 * angularSpeed * 1.5 * chaosRange(0.2, 1.4)
                    r.gyroTimer = chaosRange(4.0, 9.0)
                }
                val k = 1.0 - exp(-seconds / 1.6)
                r.rateA += (r.targetA - r.rateA) * k
                r.rateB += (r.targetB - r.rateB) * k
                r.rateC += (r.targetC - r.rateC) * k
                r.angleA = (r.angleA + r.rateA * seconds) % (2.0 * PI)
                r.angleB = (r.angleB + r.rateB * seconds) % (2.0 * PI)
                r.angleC = (r.angleC + r.rateC * seconds) % (2.0 * PI)
                val px = 5.0 * cos(r.angleA) + 3.0 * cos(r.angleB) + 1.5 * cos(r.angleC)
                val py = 5.0 * sin(r.angleA) + 3.0 * sin(r.angleB) + 1.5 * sin(r.angleC)
                val c = cos(r.angleC)
                val sn = sin(r.angleC)
                val bx = px * c + py * sn
                val by = -px * sn + py * c
                val length = sqrt(bx * bx + by * by + SCRAMBLER_TOWER_HEIGHT * SCRAMBLER_TOWER_HEIGHT)
                r.x = -bx / length
                r.y = -by / length
                r.z = SCRAMBLER_TOWER_HEIGHT / length
                r.distance = (length / 6.0).coerceIn(0.4, 1.7)
            }
            Spatial8DPath.MERIDIANS -> {
                // Meridianos: arcos de piso a cielo. El sonido sube por un lado (por ejemplo delante a la derecha) hasta
                // justo encima de la cabeza y, al llegar, a veces sigue por encima y baja por el lado contrario, a veces
                // da la vuelta por donde subió. En el piso se detiene un momento y elige otro rumbo para la siguiente
                // subida (otro cuadrante). Algunos arcos se quedan a medias y regresan.
                if (!r.bodyReady) {
                    r.yaw = chaosRange(0.0, 2.0 * PI)
                    r.angleA = chaosRange(MERIDIAN_FLOOR, 0.0)
                    r.aux1 = 1.0
                    r.aux2 = 0.0
                    r.aux3 = 2.0
                    r.bodyReady = true
                }
                if (r.aux2 > 0.0) {
                    // Parada breve en el piso o en el cielo.
                    r.aux2 -= seconds
                    r.spin += (0.0 - r.spin) * ease
                } else {
                    r.spinTimer -= seconds
                    if (r.spinTimer <= 0.0) {
                        r.spinTarget = chaosRange(0.45, 1.7)
                        r.spinTimer = chaosRange(1.5, 5.0)
                    }
                    r.spin += (r.spinTarget - r.spin) * ease
                }
                // La subida y la bajada se frenan cerca de los extremos como un péndulo (más lento arriba y abajo).
                val span = (PI * 0.5 - MERIDIAN_FLOOR)
                val progress = ((r.angleA - MERIDIAN_FLOOR) / span).coerceIn(0.0, 1.0)
                val shape = 0.35 + 0.65 * sin(PI * progress)
                r.angleA += r.aux1 * angularSpeed * 0.9 * r.spin * shape * seconds
                r.kickTimer -= seconds
                if (r.kickTimer <= 0.0) {
                    // De vez en cuando el arco se queda a medias y regresa.
                    if (chaosNext() < 0.25 && r.angleA > MERIDIAN_FLOOR + 0.4 && r.angleA < PI * 0.5 - 0.4) r.aux1 = -r.aux1
                    r.kickTimer = chaosRange(2.0, 7.0)
                }
                if (r.angleA >= PI * 0.5) {
                    r.angleA = PI * 0.5
                    if (chaosNext() < 0.5) {
                        // Sigue por encima de la cabeza y baja por el lado contrario (con un giro lateral al azar).
                        r.yaw += PI + chaosRange(-0.7, 0.7)
                    } else {
                        r.yaw += chaosRange(-0.5, 0.5)
                    }
                    r.aux1 = -1.0
                    r.aux2 = if (chaosNext() < 0.35) chaosRange(0.2, 1.2) else 0.0
                } else if (r.angleA <= MERIDIAN_FLOOR) {
                    r.angleA = MERIDIAN_FLOOR
                    // En el piso elige un cuadrante nuevo para la siguiente subida.
                    r.yaw += (if (chaosNext() < 0.5) 1.0 else -1.0) * chaosRange(0.9, 3.4)
                    r.aux1 = 1.0
                    r.aux2 = if (chaosNext() < 0.6) chaosRange(0.3, 1.6) else 0.0
                }
                r.yaw %= 2.0 * PI
                val flat = cos(r.angleA)
                r.x = sin(r.yaw) * flat
                r.y = cos(r.yaw) * flat
                r.z = sin(r.angleA)
                r.distance = 1.0 - 0.15 * sin(r.angleA).coerceAtLeast(0.0)
            }
            else -> Unit
        }
        // Protección: si algún valor deja de ser válido, el juego se reinicia solo y el sonido sigue.
        val length = sqrt(r.x * r.x + r.y * r.y + r.z * r.z)
        if (!(length > 1e-9) || !length.isFinite()) {
            r.ready = false
            r.x = 0.0; r.y = 1.0; r.z = 0.0
        } else {
            r.x /= length
            r.y /= length
            r.z /= length
        }
    }

    private val rotated = DoubleArray(3)

    /**
     * Un paso de [delta] radianes del caminante sobre su círculo máximo y después un giro de su dirección de [turn]
     * radianes (como [advanceChaos], pero sin cambios al azar). Devuelve false si algún valor dejó de ser válido.
     */
    private fun sphereStep(w: ChaosWalker, delta: Double, turn: Double): Boolean {
        val c = cos(delta)
        val sn = sin(delta)
        val npx = w.px * c + w.tx * sn
        val npy = w.py * c + w.ty * sn
        val npz = w.pz * c + w.tz * sn
        var ntx = w.tx * c - w.px * sn
        var nty = w.ty * c - w.py * sn
        var ntz = w.tz * c - w.pz * sn
        if (turn != 0.0) {
            val ct = cos(turn)
            val st = sin(turn)
            val cx = npy * ntz - npz * nty
            val cy = npz * ntx - npx * ntz
            val cz = npx * nty - npy * ntx
            ntx = ntx * ct + cx * st
            nty = nty * ct + cy * st
            ntz = ntz * ct + cz * st
        }
        val pl = sqrt(npx * npx + npy * npy + npz * npz)
        if (!(pl > 1e-9) || !ntx.isFinite() || !nty.isFinite() || !ntz.isFinite()) return false
        w.px = npx / pl
        w.py = npy / pl
        w.pz = npz / pl
        val dot = ntx * w.px + nty * w.py + ntz * w.pz
        ntx -= dot * w.px
        nty -= dot * w.py
        ntz -= dot * w.pz
        val tl = sqrt(ntx * ntx + nty * nty + ntz * ntz)
        if (!(tl > 1e-9)) return false
        w.tx = ntx / tl
        w.ty = nty / tl
        w.tz = ntz / tl
        return true
    }

    /** Gira de golpe la dirección de avance del caminante [angle] radianes alrededor de su posición (un choque o un giro cerrado). */
    private fun deflect(w: ChaosWalker, angle: Double) {
        if (angle == 0.0) return
        val c = cos(angle)
        val sn = sin(angle)
        val cx = w.py * w.tz - w.pz * w.ty
        val cy = w.pz * w.tx - w.px * w.tz
        val cz = w.px * w.ty - w.py * w.tx
        val ntx = w.tx * c + cx * sn
        val nty = w.ty * c + cy * sn
        val ntz = w.tz * c + cz * sn
        val l = sqrt(ntx * ntx + nty * nty + ntz * ntz)
        if (l > 1e-9) {
            w.tx = ntx / l
            w.ty = nty / l
            w.tz = ntz / l
        }
    }

    /**
     * Ritmo de un juego: un factor de velocidad ([TempoState.level]) que cambia por etapas con duraciones y niveles al azar.
     * Etapas: 0 calentamiento (arranca muy despacio y sube un poco), 1 subida hasta el pico de esta vez, 2 pico (con
     * pequeñas subidas y bajadas), 3 frenado, 4 casi parado, 5 ráfaga (un pico breve y fuerte). Después de frenar puede
     * quedarse casi quieto o volver a subir con otro pico. Nunca repite el mismo guion.
     */
    private fun advanceTempo(t: TempoState, p: TempoProfile, seconds: Double) {
        if (!t.ready) {
            t.ready = true
            t.stage = 0
            t.level = chaosRange(p.startMin, p.startMax)
            t.target = chaosRange(p.warmTargetMin, p.warmTargetMax)
            t.timer = chaosRange(p.warmMin, p.warmMax)
            t.tau = t.timer * 0.4
            t.peak = chaosRange(p.peakMin, p.peakMax)
            t.holds = 0
        }
        t.timer -= seconds
        if (t.timer <= 0.0) {
            when (t.stage) {
                0 -> {
                    t.stage = 1
                    t.peak = chaosRange(p.peakMin, p.peakMax)
                    t.target = t.peak
                    t.timer = chaosRange(p.buildMin, p.buildMax)
                    t.tau = t.timer * 0.4
                }
                1 -> {
                    t.stage = 2
                    t.holds = 1 + (chaosNext() * 3.0).toInt()
                    t.target = t.peak * chaosRange(0.85, 1.1)
                    t.timer = chaosRange(p.holdMin, p.holdMax)
                    t.tau = 1.2
                }
                2 -> {
                    t.holds--
                    if (t.holds > 0) {
                        t.target = t.peak * chaosRange(0.75, 1.15)
                        t.timer = chaosRange(p.holdMin, p.holdMax)
                    } else if (chaosNext() < p.surgeChance) {
                        t.stage = 5
                        t.target = (t.peak * chaosRange(1.25, 1.6)).coerceAtMost(MAX_TEMPO)
                        t.timer = chaosRange(0.8, 2.2)
                        t.tau = 0.5
                    } else {
                        t.stage = 3
                        t.target = chaosRange(p.lowMin, p.lowMax)
                        t.timer = chaosRange(p.easeMin, p.easeMax)
                        t.tau = t.timer * 0.4
                    }
                }
                5 -> {
                    t.stage = 3
                    t.target = chaosRange(p.lowMin, p.lowMax)
                    t.timer = chaosRange(p.easeMin, p.easeMax)
                    t.tau = t.timer * 0.4
                }
                3 -> {
                    if (chaosNext() < p.restChance) {
                        t.stage = 4
                        t.target = chaosRange(0.05, 0.12)
                        t.timer = chaosRange(2.0, 5.0)
                        t.tau = 1.2
                    } else {
                        t.stage = 1
                        t.peak = chaosRange(p.peakMin, p.peakMax)
                        t.target = t.peak
                        t.timer = chaosRange(p.buildMin, p.buildMax)
                        t.tau = t.timer * 0.4
                    }
                }
                else -> {
                    t.stage = 1
                    t.peak = chaosRange(p.peakMin, p.peakMax)
                    t.target = t.peak
                    t.timer = chaosRange(p.buildMin, p.buildMax)
                    t.tau = t.timer * 0.4
                }
            }
        }
        t.level += (t.target - t.level) * (1.0 - exp(-seconds / t.tau.coerceAtLeast(0.2)))
        t.level = t.level.coerceIn(MIN_TEMPO, MAX_TEMPO)
    }

    /** Estado del ritmo de una capa (ver [advanceTempo]). */
    private class TempoState {
        var ready = false
        var level = 0.1
        var target = 0.1
        var tau = 2.0
        var timer = 0.0
        var stage = 0
        var peak = 1.0
        var holds = 0
    }

    /**
     * Guion de ritmo de un tipo de juego: dónde empieza, cuánto dura cada etapa y qué tan alto y bajo llega
     * (todo al azar dentro de estos rangos, en segundos y en múltiplos de la velocidad elegida).
     */
    private class TempoProfile(
        val startMin: Double, val startMax: Double,
        val warmTargetMin: Double, val warmTargetMax: Double,
        val warmMin: Double, val warmMax: Double,
        val peakMin: Double, val peakMax: Double,
        val buildMin: Double, val buildMax: Double,
        val holdMin: Double, val holdMax: Double,
        val lowMin: Double, val lowMax: Double,
        val easeMin: Double, val easeMax: Double,
        val restChance: Double, val surgeChance: Double,
    ) {
        companion object {
            /** Aro de fuego, tagadá, rotor...: arranque muy lento, subida larga y pico alto, luego frenado profundo. */
            val GRADUAL = TempoProfile(
                0.05, 0.12, 0.2, 0.4, 8.0, 16.0,
                0.9, 1.4, 10.0, 22.0,
                4.0, 12.0, 0.1, 0.4, 8.0, 18.0,
                0.35, 0.2,
            )

            /** Montaña rusa, barco pirata, caída...: sube enseguida pero a ráfagas y con más frenadas. */
            val SURGING = TempoProfile(
                0.08, 0.2, 0.3, 0.55, 5.0, 10.0,
                0.9, 1.6, 6.0, 14.0,
                2.0, 7.0, 0.15, 0.5, 5.0, 12.0,
                0.3, 0.45,
            )

            /** Impredecible y recorridos avanzados: de lento a rápido y de vuelta, sin guion fijo. */
            val FREE = TempoProfile(
                0.15, 0.4, 0.4, 0.7, 4.0, 9.0,
                0.8, 1.5, 6.0, 16.0,
                3.0, 9.0, 0.2, 0.55, 6.0, 14.0,
                0.15, 0.3,
            )

            fun forPath(path: Spatial8DPath): TempoProfile = when (path) {
                Spatial8DPath.UNPREDICTABLE -> FREE
                Spatial8DPath.COASTER, Spatial8DPath.PIRATE_SHIP, Spatial8DPath.FRISBEE, Spatial8DPath.TOP_SPIN,
                Spatial8DPath.ASTRONAUT, Spatial8DPath.GYRO, Spatial8DPath.DROP_TOWER, Spatial8DPath.BUMPER_CARS,
                Spatial8DPath.MAD_MOUSE, Spatial8DPath.BUNGEE, Spatial8DPath.CORKSCREW, Spatial8DPath.BOOSTER,
                Spatial8DPath.MERIDIANS,
                -> SURGING
                else -> GRADUAL
            }
        }
    }

    /** Gira el vector (vx, vy, vz) un ángulo [angle] alrededor del eje unitario (ax, ay, az) (fórmula de Rodrigues); resultado en [rotated]. */
    private fun rotateAbout(vx: Double, vy: Double, vz: Double, ax: Double, ay: Double, az: Double, angle: Double) {
        val c = cos(angle)
        val sn = sin(angle)
        val dot = ax * vx + ay * vy + az * vz
        rotated[0] = vx * c + (ay * vz - az * vy) * sn + ax * dot * (1.0 - c)
        rotated[1] = vy * c + (az * vx - ax * vz) * sn + ay * dot * (1.0 - c)
        rotated[2] = vz * c + (ax * vy - ay * vx) * sn + az * dot * (1.0 - c)
    }

    /**
     * Un paso de un péndulo con física real (θ'' = -ω0² sen θ - amortiguación) que recibe empujones al azar, casi siempre
     * a favor del movimiento. Si un empujón le diera más energía que [maxEnergy] (en unidades de m·g·l; 2 es llegar justo
     * arriba) se invierte, así que el brazo nunca pasa del alcance real de ese juego.
     */
    private fun stepPendulum(r: RideState, natural: Double, seconds: Double, maxEnergy: Double) {
        r.kickTimer -= seconds
        if (r.kickTimer <= 0.0) {
            val along = if (r.thetaDot != 0.0) Math.signum(r.thetaDot) else (if (chaosNext() < 0.5) -1.0 else 1.0)
            var sign = if (chaosNext() < 0.7) along else -along
            val size = chaosRange(0.4, 1.4) * natural
            var next = r.thetaDot + sign * size
            if (pendulumEnergy(r.theta, next, natural) > maxEnergy) {
                sign = -sign
                next = r.thetaDot + sign * size
            }
            if (pendulumEnergy(r.theta, next, natural) <= maxEnergy) r.thetaDot = next
            r.kickTimer = chaosRange(1.5, 5.0)
        }
        r.thetaDot += (-natural * natural * sin(r.theta) - 0.08 * natural * r.thetaDot) * seconds
        r.thetaDot = r.thetaDot.coerceIn(-4.5 * natural, 4.5 * natural)
        r.theta += r.thetaDot * seconds
        if (r.theta > PI) r.theta -= 2.0 * PI
        if (r.theta < -PI) r.theta += 2.0 * PI
    }

    private fun pendulumEnergy(theta: Double, thetaDot: Double, natural: Double): Double {
        val speed = thetaDot / natural
        return 0.5 * speed * speed + (1.0 - cos(theta))
    }

    /** Punto de un aro alrededor del eje del caminante de apoyo: la dirección tangente y la que sale de girarla 90 grados. */
    private fun ring(r: RideState, w: ChaosWalker, phase: Double) {
        val c = cos(phase)
        val sn = sin(phase)
        val qx = w.py * w.tz - w.pz * w.ty
        val qy = w.pz * w.tx - w.px * w.tz
        val qz = w.px * w.ty - w.py * w.tx
        r.x = w.tx * c + qx * sn
        r.y = w.ty * c + qy * sn
        r.z = w.tz * c + qz * sn
    }

    /** Estado de un juego mecánico (una capa): fases, velocidades con sus objetivos y el resultado. */
    private class RideState {
        var ready = false
        val carrier = ChaosWalker()
        var phase = 0.0
        var spin = 1.0; var spinTarget = 1.0; var spinTimer = 0.0
        var theta = 0.0; var thetaDot = 0.0; var kickTimer = 0.0
        var yaw = 0.0; var yawRate = 0.0; var yawTarget = 0.0; var yawTimer = 0.0
        var angleA = 0.0; var angleB = 0.0; var angleC = 0.0
        var rateA = 0.0; var rateB = 0.0; var rateC = 0.0
        var targetA = 0.0; var targetB = 0.0; var targetC = 0.0
        var gyroTimer = 0.0
        var tilt = 0.0; var tiltTarget = 0.0
        var bodyReady = false
        var stage = 0
        var aux1 = 0.0; var aux2 = 0.0; var aux3 = 0.0; var aux4 = 1.0
        var wx = 0.0; var wy = 0.0; var wz = 0.0
        var q0 = 1.0; var q1 = 0.0; var q2 = 0.0; var q3 = 0.0
        var x = 0.0; var y = 1.0; var z = 0.0
        var distance = 1.0
    }

    /** Factor de velocidad actual (ritmo) de la capa: 1 = la velocidad elegida. Sirve para pruebas y diagnóstico. */
    internal fun tempoLevel(layer: Int): Double = tempoStates[layer].level

    /** Posición actual (derecha, delante, arriba) de la capa en un juego mecánico. Sirve para pruebas. */
    internal fun ridePosition(layer: Int, out: DoubleArray) {
        val r = rideStates[layer]
        out[0] = r.x
        out[1] = r.y
        out[2] = r.z
    }

    /** Siguiente número aleatorio de 0 a 1 del recorrido impredecible (xorshift64*, sin reservar memoria). */
    private fun chaosNext(): Double {
        var x = chaosRng
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        chaosRng = x
        return ((x * 2685821657736338717L) ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    private fun chaosRange(low: Double, high: Double) = low + (high - low) * chaosNext()

    /** Coloca al caminante en un punto y una dirección de avance al azar de toda la esfera. */
    private fun startChaos(w: ChaosWalker) {
        // Punto uniforme sobre la esfera: altura uniforme entre -1 y 1 y azimut uniforme.
        val z = chaosRange(-0.999, 0.999)
        val a = chaosRange(0.0, 2.0 * PI)
        val r = sqrt(1.0 - z * z)
        w.px = r * cos(a)
        w.py = r * sin(a)
        w.pz = z
        // Dirección de avance: un vector tangente cualquiera.
        val b = chaosRange(0.0, 2.0 * PI)
        val ul = sqrt(w.px * w.px + w.py * w.py)
        val e1x = -w.py / ul
        val e1y = w.px / ul
        val e2x = -w.pz * e1y
        val e2y = w.pz * e1x
        val e2z = w.px * e1y - w.py * e1x
        w.tx = cos(b) * e1x + sin(b) * e2x
        w.ty = cos(b) * e1y + sin(b) * e2y
        w.tz = sin(b) * e2z
        w.speed = 1.0
        w.speedTarget = 1.0
        w.speedTimer = 0.0
        w.curve = 0.0
        w.curveTarget = 0.0
        w.curveTimer = 0.0
        w.goal = -1
        w.goalTimer = 0.0
        w.distance = 1.0
        w.distanceTarget = 1.0
        w.distanceTimer = 0.0
        w.wobblePhase = chaosRange(0.0, 2.0 * PI)
        w.wobbleRate = chaosRange(0.3, 2.0)
        w.wobbleAmp = 0.0
        w.wobbleTarget = 0.0
        w.wobbleTimer = 0.0
        w.heat.fill(0.0)
        w.ox = w.px
        w.oy = w.py
        w.oz = w.pz
        w.ready = true
    }

    /**
     * Avanza [seconds] al caminante por la esfera. La velocidad, la curva, la distancia y un pequeño giro propio buscan
     * objetivos al azar que se renuevan en momentos al azar: rectas largas, curvas cerradas hacia un lado u otro,
     * arranques bruscos, latigazos, frenazos casi hasta flotar, pasadas muy cerca de la cabeza y cambios de sentido.
     * Además lleva la cuenta de qué zonas de la esfera ha visitado y a ratos se dirige hacia las menos visitadas, de modo
     * que con el tiempo cubre todos los lados por igual sin que se pueda saber cuándo ni por dónde. Todo se suaviza para
     * no producir chasquidos. [angularSpeed] (radianes por segundo) es la velocidad media que elige la persona.
     */
    private fun advanceChaos(w: ChaosWalker, seconds: Double, angularSpeed: Double) {
        if (!w.ready) startChaos(w)
        w.speedTimer -= seconds
        if (w.speedTimer <= 0.0) {
            val roll = chaosNext()
            when {
                roll < 0.06 -> { w.speedTarget = chaosRange(4.0, 5.5); w.speedTimer = chaosRange(0.5, 1.0) }
                roll < 0.18 -> { w.speedTarget = chaosRange(0.05, 0.25); w.speedTimer = chaosRange(0.4, 1.4) }
                roll < 0.38 -> { w.speedTarget = chaosRange(2.0, 3.3); w.speedTimer = chaosRange(0.3, 1.1) }
                else -> { w.speedTarget = chaosRange(0.5, 1.7); w.speedTimer = chaosRange(0.8, 3.2) }
            }
        }
        w.curveTimer -= seconds
        if (w.curveTimer <= 0.0) {
            val roll = chaosNext()
            when {
                roll < 0.06 -> { w.tx = -w.tx; w.ty = -w.ty; w.tz = -w.tz }
                roll < 0.45 -> {
                    // Se dirige hacia una de las zonas menos visitadas.
                    var best = 0
                    var bestHeat = Double.MAX_VALUE
                    val pick = chaosNext()
                    for (i in 0 until CHAOS_CELLS) {
                        val heat = w.heat[i] + chaosRange(0.0, 0.35 + pick)
                        if (heat < bestHeat) { bestHeat = heat; best = i }
                    }
                    w.goal = best
                    w.goalTimer = chaosRange(1.5, 4.0)
                }
                roll < 0.60 -> w.curveTarget = chaosRange(-0.15, 0.15)
                else -> w.curveTarget = (if (chaosNext() < 0.5) -1.0 else 1.0) * chaosRange(0.5, 4.0)
            }
            w.curveTimer = chaosRange(0.5, 4.5)
        }
        if (w.goal >= 0) {
            w.goalTimer -= seconds
            val g = CHAOS_CENTERS[w.goal]
            val along = w.px * g[0] + w.py * g[1] + w.pz * g[2]
            if (w.goalTimer <= 0.0 || along > 0.94) {
                w.goal = -1
            } else {
                // Dirección hacia la zona, en el plano tangente, y ángulo que falta para apuntar a ella.
                val gx = g[0] - along * w.px
                val gy = g[1] - along * w.py
                val gz = g[2] - along * w.pz
                val ahead = w.tx * gx + w.ty * gy + w.tz * gz
                val side = (w.py * w.tz - w.pz * w.ty) * gx + (w.pz * w.tx - w.px * w.tz) * gy + (w.px * w.ty - w.py * w.tx) * gz
                w.curveTarget = (atan2(side, ahead) * 1.6).coerceIn(-4.0, 4.0)
            }
        }
        w.distanceTimer -= seconds
        if (w.distanceTimer <= 0.0) {
            val roll = chaosNext()
            w.distanceTarget = when {
                roll < 0.15 -> chaosRange(0.35, 0.55)
                roll < 0.30 -> chaosRange(1.5, 2.1)
                else -> chaosRange(0.7, 1.4)
            }
            w.distanceTimer = chaosRange(1.0, 5.0)
        }
        w.wobbleTimer -= seconds
        if (w.wobbleTimer <= 0.0) {
            w.wobbleTarget = if (chaosNext() < 0.35) 0.0 else chaosRange(0.05, 0.3)
            w.wobbleRate = chaosRange(0.3, 2.2) * (if (chaosNext() < 0.5) -1.0 else 1.0)
            w.wobbleTimer = chaosRange(1.0, 5.0)
        }
        w.speed += (w.speedTarget - w.speed) * (1.0 - exp(-seconds / 0.25))
        w.curve += (w.curveTarget - w.curve) * (1.0 - exp(-seconds / 0.35))
        w.distance += (w.distanceTarget - w.distance) * (1.0 - exp(-seconds / 0.7))
        w.wobbleAmp += (w.wobbleTarget - w.wobbleAmp) * (1.0 - exp(-seconds / 0.8))
        w.wobblePhase = (w.wobblePhase + 2.0 * PI * w.wobbleRate * seconds) % (2.0 * PI)

        // Un paso sobre el círculo máximo que marca la dirección de avance y después un giro de esa dirección (la curva).
        val delta = angularSpeed * w.speed * seconds
        val c = cos(delta)
        val sn = sin(delta)
        val npx = w.px * c + w.tx * sn
        val npy = w.py * c + w.ty * sn
        val npz = w.pz * c + w.tz * sn
        var ntx = w.tx * c - w.px * sn
        var nty = w.ty * c - w.py * sn
        var ntz = w.tz * c - w.pz * sn
        val turn = w.curve * delta
        val ct = cos(turn)
        val st = sin(turn)
        val cx = npy * ntz - npz * nty
        val cy = npz * ntx - npx * ntz
        val cz = npx * nty - npy * ntx
        ntx = ntx * ct + cx * st
        nty = nty * ct + cy * st
        ntz = ntz * ct + cz * st
        // Se vuelve a normalizar para que no se acumule error numérico en horas de reproducción.
        val pl = sqrt(npx * npx + npy * npy + npz * npz)
        if (!(pl > 1e-9) || !ntx.isFinite() || !nty.isFinite() || !ntz.isFinite()) {
            w.ready = false
            return
        }
        w.px = npx / pl
        w.py = npy / pl
        w.pz = npz / pl
        val dot = ntx * w.px + nty * w.py + ntz * w.pz
        ntx -= dot * w.px
        nty -= dot * w.py
        ntz -= dot * w.pz
        val tl = sqrt(ntx * ntx + nty * nty + ntz * ntz)
        if (!(tl > 1e-9)) {
            w.ready = false
            return
        }
        w.tx = ntx / tl
        w.ty = nty / tl
        w.tz = ntz / tl

        // Mapa de zonas visitadas: enfría poco a poco y calienta la zona más cercana a la posición actual.
        val cool = exp(-seconds / CHAOS_HEAT_SECONDS)
        var nearest = 0
        var nearestDot = -2.0
        for (i in 0 until CHAOS_CELLS) {
            w.heat[i] *= cool
            val g = CHAOS_CENTERS[i]
            val d = w.px * g[0] + w.py * g[1] + w.pz * g[2]
            if (d > nearestDot) { nearestDot = d; nearest = i }
        }
        w.heat[nearest] += seconds

        // Posición que se entrega: el punto del recorrido más un pequeño giro propio a su alrededor.
        val sideX = w.py * w.tz - w.pz * w.ty
        val sideY = w.pz * w.tx - w.px * w.tz
        val sideZ = w.px * w.ty - w.py * w.tx
        val wc = cos(w.wobblePhase) * w.wobbleAmp
        val ws = sin(w.wobblePhase) * w.wobbleAmp
        val ox = w.px + wc * w.tx + ws * sideX
        val oy = w.py + wc * w.ty + ws * sideY
        val oz = w.pz + wc * w.tz + ws * sideZ
        val ol = sqrt(ox * ox + oy * oy + oz * oz)
        w.ox = ox / ol
        w.oy = oy / ol
        w.oz = oz / ol
    }

    /** Estado de un caminante del recorrido impredecible: posición y dirección de avance (vectores unitarios) y sus objetivos. */
    private class ChaosWalker {
        var ready = false
        var px = 0.0; var py = 1.0; var pz = 0.0
        var tx = 1.0; var ty = 0.0; var tz = 0.0
        var ox = 0.0; var oy = 1.0; var oz = 0.0
        var speed = 1.0; var speedTarget = 1.0; var speedTimer = 0.0
        var curve = 0.0; var curveTarget = 0.0; var curveTimer = 0.0
        var goal = -1; var goalTimer = 0.0
        var distance = 1.0; var distanceTarget = 1.0; var distanceTimer = 0.0
        var wobblePhase = 0.0; var wobbleRate = 1.0; var wobbleAmp = 0.0; var wobbleTarget = 0.0; var wobbleTimer = 0.0
        val heat = DoubleArray(CHAOS_CELLS)
    }

    /**
     * Giro 3D de todo el recorrido (ajuste "Volteo 360"): una rotación que cambia al azar de eje y velocidad hace que
     * cualquier recorrido (círculo, esfera, péndulo...) pase poco a poco por todos los lados de la cabeza. Cada capa
     * lleva la suya. [blend] pasa suavemente de 0 (sin volteo) a 1 al activar o apagar el ajuste.
     */
    private fun applyTumble(layer: Int, amount: Double, angularSpeed: Double, seconds: Double, blend: Double) {
        val state = tumbleStates[layer]
        if (!state.ready) {
            for (j in 0 until 3) for (k in 0 until 3) state.axes[j][k] = if (j == k) 1.0 else 0.0
            state.ready = true
        }
        state.timer -= seconds
        if (state.timer <= 0.0) {
            // Eje y velocidad nuevos al azar (eje uniforme sobre la esfera).
            val z = chaosRange(-1.0, 1.0)
            val a = chaosRange(0.0, 2.0 * PI)
            val r = sqrt(1.0 - z * z)
            val rate = angularSpeed * amount * chaosRange(0.25, 1.1)
            state.targetX = r * cos(a) * rate
            state.targetY = r * sin(a) * rate
            state.targetZ = z * rate
            state.timer = chaosRange(1.5, 5.0)
        }
        val k = 1.0 - exp(-seconds / 0.9)
        state.wx += (state.targetX - state.wx) * k
        state.wy += (state.targetY - state.wy) * k
        state.wz += (state.targetZ - state.wz) * k
        val speed = sqrt(state.wx * state.wx + state.wy * state.wy + state.wz * state.wz)
        if (speed > 1e-9) {
            val angle = speed * seconds
            val ax = state.wx / speed
            val ay = state.wy / speed
            val az = state.wz / speed
            val c = cos(angle)
            val sn = sin(angle)
            for (j in 0 until 3) {
                val v = state.axes[j]
                val dotAxis = ax * v[0] + ay * v[1] + az * v[2]
                val cx = ay * v[2] - az * v[1]
                val cy = az * v[0] - ax * v[2]
                val cz = ax * v[1] - ay * v[0]
                v[0] = v[0] * c + cx * sn + ax * dotAxis * (1.0 - c)
                v[1] = v[1] * c + cy * sn + ay * dotAxis * (1.0 - c)
                v[2] = v[2] * c + cz * sn + az * dotAxis * (1.0 - c)
            }
            // Gram-Schmidt: mantiene la rotación pura (sin deformar) durante horas.
            val e0 = state.axes[0]
            val e1 = state.axes[1]
            val e2 = state.axes[2]
            normalize3(e0)
            val d01 = e0[0] * e1[0] + e0[1] * e1[1] + e0[2] * e1[2]
            for (m in 0 until 3) e1[m] -= d01 * e0[m]
            normalize3(e1)
            e2[0] = e0[1] * e1[2] - e0[2] * e1[1]
            e2[1] = e0[2] * e1[0] - e0[0] * e1[2]
            e2[2] = e0[0] * e1[1] - e0[1] * e1[0]
        }
        val e0 = state.axes[0]
        val e1 = state.axes[1]
        val e2 = state.axes[2]
        val x = position[0]
        val y = position[1]
        val z = position[2]
        val rx = x * e0[0] + y * e1[0] + z * e2[0]
        val ry = x * e0[1] + y * e1[1] + z * e2[1]
        val rz = x * e0[2] + y * e1[2] + z * e2[2]
        var mx = x + (rx - x) * blend
        var my = y + (ry - y) * blend
        var mz = z + (rz - z) * blend
        val length = sqrt(mx * mx + my * my + mz * mz)
        if (length < 0.2) {
            mx = rx
            my = ry
            mz = rz
        } else {
            mx /= length
            my /= length
            mz /= length
        }
        position[0] = mx
        position[1] = my
        position[2] = mz
    }

    private fun normalize3(v: DoubleArray) {
        val length = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        if (length > 1e-12) {
            v[0] /= length
            v[1] /= length
            v[2] /= length
        } else {
            v[0] = 1.0
            v[1] = 0.0
            v[2] = 0.0
        }
    }

    /** Estado del volteo 3D de una capa: la rotación (tres ejes) y la velocidad angular con su objetivo. */
    private class TumbleState {
        var ready = false
        val axes = Array(3) { DoubleArray(3) }
        var wx = 0.0; var wy = 0.0; var wz = 0.0
        var targetX = 0.0; var targetY = 0.0; var targetZ = 0.0
        var timer = 0.0
    }

    /** Punto al azar número [index] de la capa: [0] azimut, [1] altura (radianes), [2] escala de distancia. */
    private fun randomPoint(index: Long, layer: Int, heightRadians: Double, rangeRadians: Double, out: DoubleArray) {
        val seed = index * 3L + layer * 7919L
        out[0] = (random01(seed) * 2.0 - 1.0) * PI
        out[1] = heightRadians + rangeRadians * (random01(seed + 100003L) * 2.0 - 1.0)
        out[2] = 0.6 + 0.8 * random01(seed + 200003L)
    }

    /** Divide una señal en 1 a 4 bandas con cruces Linkwitz-Riley de 4.º orden; la suma de las bandas es plana. */
    private class BandSplitter(private val sampleRate: Int) {
        private var bands = 1
        private var lows: Array<LinkwitzRiley4> = emptyArray()
        private var highs: Array<LinkwitzRiley4> = emptyArray()

        // Pasa-todo (suma de pasa-bajos y pasa-altos del mismo cruce) para igualar la fase de las bandas bajas.
        private var apLows: Array<Array<LinkwitzRiley4>> = emptyArray()
        private var apHighs: Array<Array<LinkwitzRiley4>> = emptyArray()

        fun configure(count: Int) {
            bands = count.coerceIn(1, MAX_BANDS)
            val cross = CROSSOVERS[bands - 1]
            lows = Array(cross.size) { LinkwitzRiley4(BiquadCoefficients.lowPass(sampleRate, cross[it])) }
            highs = Array(cross.size) { LinkwitzRiley4(BiquadCoefficients.highPass(sampleRate, cross[it])) }
            apLows = Array(cross.size) { _ -> Array(cross.size) { j -> LinkwitzRiley4(BiquadCoefficients.lowPass(sampleRate, cross[j])) } }
            apHighs = Array(cross.size) { _ -> Array(cross.size) { j -> LinkwitzRiley4(BiquadCoefficients.highPass(sampleRate, cross[j])) } }
        }

        fun reset() {
            for (f in lows) f.reset()
            for (f in highs) f.reset()
            for (row in apLows) for (f in row) f.reset()
            for (row in apHighs) for (f in row) f.reset()
        }

        /** Escribe en [out] las [count] bandas de [x], de graves a agudos. */
        fun process(x: Double, count: Int, out: DoubleArray) {
            if (count != bands || lows.size != count - 1) configure(count)
            var rest = x
            for (k in 0 until count - 1) {
                var low = lows[k].process(rest)
                val high = highs[k].process(rest)
                for (j in k + 1 until count - 1) low = apLows[k][j].process(low) + apHighs[k][j].process(low)
                out[k] = low
                rest = high
            }
            out[count - 1] = rest
        }
    }

    /** Retardo variable de cada fuente: da el efecto Doppler cuando cambia la distancia (con Doppler 0 no retarda). */
    private class DopplerDelay(sampleRate: Int) {
        private val size: Int
        private val mask: Int
        private val maxDelay: Double
        private val buffer: DoubleArray
        private var writeIndex = 0
        private var current = 0.0
        private var delta = 0.0
        private var target = 0.0

        init {
            var n = 1024
            while (n < sampleRate * 0.06) n = n shl 1
            size = n
            mask = n - 1
            maxDelay = (n - 4).toDouble()
            buffer = DoubleArray(n)
        }

        fun reset() {
            buffer.fill(0.0)
            writeIndex = 0
            current = 0.0
            delta = 0.0
            target = 0.0
        }

        fun setTarget(delaySamples: Double, frames: Int) {
            target = delaySamples.coerceIn(0.0, maxDelay)
            delta = (target - current) / frames
        }

        fun process(x: Double): Double {
            buffer[writeIndex] = x
            current += delta
            val d = if (current < 0.0) 0.0 else if (current > maxDelay) maxDelay else current
            val whole = d.toInt()
            val fraction = d - whole
            val newer = buffer[(writeIndex - whole) and mask]
            val older = buffer[(writeIndex - whole - 1) and mask]
            writeIndex = (writeIndex + 1) and mask
            return newer + (older - newer) * fraction
        }
    }

    private companion object {
        const val MAX_SOURCES = 2

        // Juegos mecánicos.
        const val GRAVITY = 9.81
        const val TEACUP_TOWER_HEIGHT = 4.0
        const val PIRATE_MAX_ENERGY = 10.0
        const val FRISBEE_MAX_ENERGY = 1.9
        const val TOP_SPIN_MAX_ENERGY = 3.2

        // Recorrido impredecible: zonas de la esfera (puntos repartidos por igual) para llevar la cuenta de las visitadas.
        const val CHAOS_CELLS = 40
        const val CHAOS_HEAT_SECONDS = 25.0
        val CHAOS_CENTERS: Array<DoubleArray> = Array(CHAOS_CELLS) { i ->
            val z = 1.0 - 2.0 * (i + 0.5) / CHAOS_CELLS
            val r = sqrt(1.0 - z * z)
            val a = i * 2.399963229728653 // ángulo áureo
            doubleArrayOf(r * cos(a), r * sin(a), z)
        }
        const val MAX_BANDS = 8

        /** Suavizado (segundos) de la posición del juego que manda el anfitrión. */
        const val REMOTE_RIDE_TAU = 0.05
        const val CONTROL_FRAMES = 32
        const val SPEED_OF_SOUND = 343.0
        const val REVERB_MIX_SCALE = 4f

        // Cruces de las bandas según cuántas haya (de 1 a 4).
        val CROSSOVERS = arrayOf(
            doubleArrayOf(),
            doubleArrayOf(1000.0),
            doubleArrayOf(400.0, 2500.0),
            doubleArrayOf(250.0, 1000.0, 4000.0),
            doubleArrayOf(200.0, 600.0, 1800.0, 5000.0),
            doubleArrayOf(160.0, 450.0, 1100.0, 2600.0, 6000.0),
            doubleArrayOf(140.0, 350.0, 800.0, 1700.0, 3500.0, 7000.0),
            doubleArrayOf(120.0, 300.0, 650.0, 1300.0, 2500.0, 4500.0, 8000.0),
        )
        val LAYER_SPEED = doubleArrayOf(1.0, 0.75, 1.25, 0.6, 0.9, 1.15, 0.68, 1.4)
        val LAYER_PHASE_OFFSET = doubleArrayOf(0.0, 0.5, 0.25, 0.75, 0.125, 0.625, 0.375, 0.875)
        const val BASS_SPLIT_HZ = 140.0
        const val DISTANCE_RATE = 0.618

        // Deriva natural: velocidades (vueltas por segundo) y alcance máximo (radianes y proporción de distancia).
        val DRIFT_RATE_HZ = doubleArrayOf(0.071, 0.113, 0.047, 0.089)
        const val DRIFT_YAW = 0.21
        const val DRIFT_PITCH = 0.12
        const val DRIFT_DISTANCE = 0.12

        // Absorción del aire: frecuencia de corte a 1 m (sin efecto) y pendiente con la distancia.
        const val AIR_MAX_HZ = 20000.0
        const val AIR_MIN_HZ = 1500.0
        const val OCCLUSION_MIN_HZ = 300.0
        const val SHADOW_MAX_HZ = 16000.0
        const val SHADOW_SLOPE = 6.0
        const val AIR_SLOPE = 0.5
        val WANDER_RATE = doubleArrayOf(0.37, 0.23, 0.11)

        const val MIN_DISTANCE = 0.3
        const val MAX_DISTANCE = 5.0

        // Ritmo de los juegos: límites del factor de velocidad y cuánto se inclina un recorrido avanzado por sí solo.
        const val MIN_TEMPO = 0.04
        const val MAX_TEMPO = 2.2
        const val FREE_TUMBLE = 0.6f

        // Juegos de feria.
        const val TOWER_LOW = -0.9
        const val TOWER_HIGH = 1.3
        const val TOWER_FALL_ACCEL = 3.2
        const val TOWER_SPRING = 26.0
        const val TOWER_DAMPING = 6.0
        const val BUNGEE_LOW = -1.15
        const val BUNGEE_REST = 0.15
        const val SCRAMBLER_TOWER_HEIGHT = 3.5

        // Sonidos del juego: volumen base, techo suave y mezcla de reverberación.
        const val SFX_BASE_GAIN = 0.9
        const val SFX_KNEE = 0.1
        const val SFX_WET_MIN = 0.35
        const val SFX_WET_SCALE = 1.4

        /** Elevación más baja (rad, unos 63° bajo el horizonte) que alcanzan los arcos de piso a cielo del recorrido MERIDIANS. */
        const val MERIDIAN_FLOOR = -1.1

        // Recorridos avanzados.
        const val FLYBY_DEPTH = 0.55
        const val FLYBY_CENTER = -0.35
        const val FLYBY_REFERENCE = 0.7
        const val FLYBY_MIN_RADIUS = 0.28
        const val KNOT_REFERENCE = 2.0
        const val LISSAJOUS_REFERENCE = 1.2
        const val COMET_ECCENTRICITY = 0.7
        const val COMET_REFERENCE = 0.9

        // Inercia: constante de tiempo máxima (con inercia 1) y alcance de la cabeza en segundos de diferencia entre oídos.
        const val MOMENTUM_MAX_SECONDS = 0.35
        const val MAX_ITD_SECONDS = 0.00066
        const val BOUNCES_PER_TURN = 3.0
        const val HOPS_PER_TURN = 6
        const val RANDOM_HOLD = 0.3

        // Detector de ritmo.
        const val BEAT_LOW_HZ = 150.0
        const val BEAT_FLOOR = 1e-4
        const val BEAT_THRESHOLD = 1.15
        const val BEAT_SENSITIVITY = 2.0
        const val BEAT_SPIN = 2.5
        const val BEAT_PULL = 0.55

        /** Número pseudoaleatorio de 0 a 1 que depende solo de [seed] (SplitMix64), para recorridos repetibles. */
        fun random01(seed: Long): Double {
            var z = seed + 0x9E3779B97F4A7C15uL.toLong()
            z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
            z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
            z = z xor (z ushr 31)
            return (z ushr 11).toDouble() / (1L shl 53).toDouble()
        }

        fun wrap(phase: Double): Double {
            var p = phase - kotlin.math.floor(phase)
            if (p >= 1.0) p = 0.0
            return p
        }
    }
}

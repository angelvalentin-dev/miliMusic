package com.metrolist.music.playback.audio

import com.metrolist.music.playback.audio.resonance.ResonanceMaterial
import com.metrolist.music.playback.audio.resonance.ResonanceRolloff
import com.metrolist.music.playback.audio.resonance.ResonanceRoom

/**
 * Tipo de efecto según el número de bandas de frecuencia que se mueven por su cuenta.
 * - [D8]: una sola fuente recorre la esfera.
 * - [D16]: graves y agudos recorren la esfera en sentidos opuestos.
 * - [D24]: graves, medios y agudos, con sentidos alternados.
 * - [D32]: cuatro bandas, con sentidos alternados y velocidades distintas.
 * - [D48]: seis bandas, cada una con su sentido, velocidad y fase.
 * - [D64]: ocho bandas independientes que envuelven toda la cabeza (el más envolvente y el que más procesa).
 */
enum class Spatial8DMode(val bands: Int) { D8(1), D16(2), D24(3), D32(4), D48(6), D64(8) }

/**
 * Recorrido de la fuente de sonido alrededor de la cabeza.
 * - [CIRCLE]: círculo horizontal a una altura fija.
 * - [SPHERE]: espiral por toda la esfera (da vueltas y sube y baja hasta el rango elegido).
 * - [VERTICAL]: vuelta por encima y por debajo de la cabeza (delante, arriba, detrás, abajo); el plano del giro
 *   rota despacio alrededor de la cabeza según la velocidad de altura.
 * - [WAVE]: círculo ondulado que sube y baja tres veces por vuelta.
 * - [WANDER]: recorrido errático pero suave, siempre alrededor de la cabeza.
 * - [PAN]: vaivén de izquierda a derecha pasando por delante (la amplitud se regula).
 * - [FIGURE_EIGHT]: ocho (∞) por delante: vaivén lateral combinado con subida y bajada.
 * - [TILTED]: círculo en un plano inclinado (la inclinación se regula).
 * - [STATIC]: la fuente no se mueve; queda en la dirección y la altura elegidas (altavoz virtual).
 *
 * Efectos avanzados:
 * - [TORNADO]: gira muy rápido mientras sube y baja y se acerca y se aleja como un remolino.
 * - [FLYBY]: elipse que pasa rozando la cabeza por delante y se aleja por detrás (como un coche que pasa).
 * - [KNOT]: nudo tridimensional (trébol) que cruza arriba, abajo, delante y detrás sin repetirse pronto.
 * - [PENDULUM]: péndulo de oreja a oreja por encima de la cabeza (la inclinación y la amplitud se regulan).
 * - [BOUNCE]: pelota que bota alrededor de la cabeza.
 * - [RANDOM]: saltos suaves entre puntos al azar de la esfera, con pausas.
 * - [BREATH]: el sonido se abre y se cierra como una respiración (con dos fuentes se separan los canales).
 * - [BEAT]: reacciona al ritmo: con cada golpe de graves se acerca y acelera el giro.
 * - [CUSTOM]: efecto propio hecho con pasos (ver [Spatial8DStep]).
 *
 * Modos relajantes y realistas:
 * - [SWAY]: mecedora; vaivén lento de un lado a otro con un leve cabeceo (la amplitud se regula).
 * - [OCEAN]: olas; barrido lateral mientras el sonido se acerca y se aleja como el agua (la amplitud se regula).
 * - [SOFT_ORBIT]: órbita suave alrededor de la cabeza con subidas y bajadas pequeñas y distancia casi constante.
 *
 * Efectos de movimiento físico:
 * - [HELIX]: espiral de resorte; da vueltas y sube y baja a ritmo constante (no senoidal) por toda la altura.
 * - [LISSAJOUS]: figura 3D de tres frecuencias que no se repite pronto y cruza todas las direcciones.
 * - [COMET]: órbita elíptica real (leyes de Kepler): pasa rapidísimo y muy cerca de la cabeza y se aleja despacio.
 *
 * Más juegos mecánicos con física real (se calcula la mecánica del juego y de ahí sale hacia dónde queda el sonido):
 * - [SWING_CHAIRS]: sillas voladoras; el giro acelera y las sillas se abren hacia afuera según la física (tan θ = ω²r/g).
 * - [TEACUPS]: tazas giratorias; plataforma grande, plataforma pequeña y taza que gira con su propia rueda (epiciclos),
 *   con la torre de música en el centro: el sonido se acerca, se aleja y sube y baja según dónde cae la taza.
 * - [ENTERPRISE]: aro que gira rápido mientras su eje se levanta despacio de plano a vertical y vuelve.
 * - [FRISBEE]: gran péndulo que se mece con energía limitada mientras la góndola gira sobre sí misma.
 * - [ASTRONAUT]: cuerpo rígido flotando en gravedad cero (ecuaciones de Euler); gira, cabecea y a veces se voltea solo
 *   (efecto del eje intermedio) y recibe impulsos de propulsores al azar.
 * - [TOP_SPIN]: brazo que sube y baja como péndulo mientras el asiento da vueltas completas por su cuenta.
 *
 * Juegos mecánicos (todos con movimiento al azar que no se puede anticipar; el oyente está en el centro):
 * - [TAGADA]: plataforma que gira muy rápido mientras su eje se inclina y cambia de dirección sin aviso, con frenazos y
 *   cambios de sentido.
 * - [FIRE_RING]: aro de fuego; vueltas a velocidad extrema (una por segundo) en un aro cuyo eje deriva despacio.
 * - [COASTER]: montaña rusa; vueltas en plano vertical (sube lento, cae rapidísimo) y el plano gira hacia donde sea.
 * - [PIRATE_SHIP]: barco pirata; péndulo con física real que recibe empujones al azar: a veces apenas se mece y a veces
 *   da la vuelta completa por arriba.
 * - [ROTOR]: centrífuga; giro horizontal que acelera hasta pegarte a la pared, frena y a veces invierte el sentido.
 * - [GYRO]: giroscopio de tres ejes; tres giros a la vez, cada uno con su velocidad que cambia al azar.
 *
 * Más juegos de feria (todos con arranque lento, pico y frenado, y cambios al azar):
 * - [DROP_TOWER]: torre de caída; sube despacio, se queda arriba un tiempo al azar y cae en caída libre con rebote.
 * - [BUMPER_CARS]: autos chocones; avanza en línea recta y en choques al azar cambia de rumbo de golpe y se sacude.
 * - [FERRIS_WHEEL]: rueda de la fortuna; vuelta vertical lenta con paradas para subir pasajeros y balanceo de la cabina.
 * - [CAROUSEL]: carrusel; giro continuo con caballos que suben y bajan, frenadas y a veces cambio de sentido.
 * - [HIMALAYA]: pista con lomas; acelera en las bajadas, frena en las subidas y a veces gira al revés.
 * - [ZIPPER]: cápsula en un brazo ovalado que da volteretas al azar.
 * - [MAD_MOUSE]: ratón loco; rectas rápidas con giros cerrados e imposibles de anticipar.
 * - [BUNGEE]: catapulta; resorte que lanza hacia arriba y rebota, con tirones nuevos al azar.
 * - [OCTOPUS]: pulpo; brazos que giran y suben y bajan mientras la cabina gira en la punta.
 * - [BOOSTER]: brazo que da vueltas completas mientras tu asiento da volteretas por su cuenta.
 * - [BREAKDANCE]: plataforma inclinada que bota y cuyo eje da vueltas.
 * - [CORKSCREW]: tirabuzón; vueltas en rosca que pasan por arriba y por abajo con rectas de descanso.
 * - [SCRAMBLER]: tres brazos encadenados que a veces invierten el sentido.
 * - [MERIDIANS]: arcos de piso a cielo; el sonido sube por un lado desde el piso hasta justo encima de la cabeza, baja
 *   al piso y sube por otro lado (por ejemplo, delante a la derecha y luego atrás a la izquierda), con paradas y arcos
 *   a medias al azar.
 *
 * Modo impredecible:
 * - [UNPREDICTABLE]: 360° completos (delante, detrás, arriba, abajo y todos los lados) con un movimiento que nadie puede
 *   anticipar: cambia al azar de velocidad, de dirección y de curva, con arranques, frenazos y rectas, y nunca repite el
 *   mismo recorrido. Lo único que se regula es la velocidad.
 */
enum class Spatial8DPath {
    CIRCLE, SPHERE, VERTICAL, WAVE, WANDER, PAN, FIGURE_EIGHT, TILTED, STATIC,
    TORNADO, FLYBY, KNOT, PENDULUM, BOUNCE, RANDOM, BREATH, BEAT, SWAY, OCEAN, SOFT_ORBIT,
    HELIX, LISSAJOUS, COMET, CUSTOM, UNPREDICTABLE,
    TAGADA, FIRE_RING, COASTER, PIRATE_SHIP, ROTOR, GYRO,
    SWING_CHAIRS, TEACUPS, ENTERPRISE, FRISBEE, ASTRONAUT, TOP_SPIN,
    DROP_TOWER, BUMPER_CARS, FERRIS_WHEEL, CAROUSEL, HIMALAYA, ZIPPER, MAD_MOUSE,
    BUNGEE, OCTOPUS, BOOSTER, BREAKDANCE, CORKSCREW, SCRAMBLER, MERIDIANS,

    /** Campo sonoro 3D: cada banda de frecuencia tiene su lugar fijo en la esfera (delante, atrás, arriba, abajo). */
    SOUND_FIELD,

    /** Sistema planetario: cada banda gira en su propio anillo, a otra altura y velocidad, y en sentido contrario al vecino. */
    PLANETARY,
}

/** Recorridos que ya cubren toda la esfera por su cuenta (modo impredecible y juegos mecánicos). */
val Spatial8DPath.isImmersive: Boolean
    get() = this == Spatial8DPath.UNPREDICTABLE || isRide

/** Juegos mecánicos: el oyente está en el centro y es el juego el que gira, voltea y cambia al azar. */
val Spatial8DPath.isRide: Boolean
    get() = when (this) {
        Spatial8DPath.TAGADA, Spatial8DPath.FIRE_RING, Spatial8DPath.COASTER,
        Spatial8DPath.PIRATE_SHIP, Spatial8DPath.ROTOR, Spatial8DPath.GYRO,
        Spatial8DPath.SWING_CHAIRS, Spatial8DPath.TEACUPS, Spatial8DPath.ENTERPRISE,
        Spatial8DPath.FRISBEE, Spatial8DPath.ASTRONAUT, Spatial8DPath.TOP_SPIN,
        Spatial8DPath.DROP_TOWER, Spatial8DPath.BUMPER_CARS, Spatial8DPath.FERRIS_WHEEL,
        Spatial8DPath.CAROUSEL, Spatial8DPath.HIMALAYA, Spatial8DPath.ZIPPER, Spatial8DPath.MAD_MOUSE,
        Spatial8DPath.BUNGEE, Spatial8DPath.OCTOPUS, Spatial8DPath.BOOSTER, Spatial8DPath.BREAKDANCE,
        Spatial8DPath.CORKSCREW, Spatial8DPath.SCRAMBLER, Spatial8DPath.MERIDIANS,
        -> true
        else -> false
    }

/**
 * Recorridos avanzados que no son juegos pero también son impredecibles: su velocidad sube y baja por etapas (arranque
 * lento, pico, frenado) y su plano gira en 3D por su cuenta, así que nunca repiten el mismo camino.
 */
val Spatial8DPath.isFreeAdvanced: Boolean
    get() = when (this) {
        Spatial8DPath.FLYBY, Spatial8DPath.KNOT, Spatial8DPath.COMET, Spatial8DPath.LISSAJOUS, Spatial8DPath.BEAT -> true
        else -> false
    }

/**
 * Recorridos antiguos que ya no se ofrecen. Los dos más simples (círculo plano y vaivén de izquierda a derecha) se
 * cambian siempre al leer un ajuste guardado; el resto se cambia con [legacyReplacement] al cargar los ajustes en la app.
 */
internal fun Spatial8DPath.modernized(): Spatial8DPath =
    if (this == Spatial8DPath.CIRCLE || this == Spatial8DPath.PAN) Spatial8DPath.UNPREDICTABLE else this

/**
 * Reemplazo moderno de cada recorrido antiguo: los suaves y relajantes pasan al modo impredecible (con una velocidad
 * lenta sigue siendo relajante) y los que tenían un movimiento reconocible pasan al juego mecánico que más se le parece.
 */
fun Spatial8DPath.legacyReplacement(): Spatial8DPath = when (this) {
    Spatial8DPath.CIRCLE, Spatial8DPath.PAN, Spatial8DPath.SWAY, Spatial8DPath.OCEAN, Spatial8DPath.SOFT_ORBIT,
    Spatial8DPath.WAVE, Spatial8DPath.WANDER, Spatial8DPath.FIGURE_EIGHT, Spatial8DPath.BREATH,
    Spatial8DPath.SPHERE, Spatial8DPath.RANDOM,
    -> Spatial8DPath.UNPREDICTABLE
    Spatial8DPath.VERTICAL -> Spatial8DPath.COASTER
    Spatial8DPath.TILTED -> Spatial8DPath.TOP_SPIN
    Spatial8DPath.PENDULUM -> Spatial8DPath.PIRATE_SHIP
    Spatial8DPath.BOUNCE -> Spatial8DPath.SWING_CHAIRS
    Spatial8DPath.HELIX -> Spatial8DPath.ENTERPRISE
    Spatial8DPath.TORNADO -> Spatial8DPath.TAGADA
    else -> this
}

/** Los mismos ajustes con el recorrido antiguo cambiado por su reemplazo moderno. */
fun Spatial8DSettings.withModernPath(): Spatial8DSettings = copy(path = path.legacyReplacement())

/**
 * Sala del motor Resonance (caja de zapatos con materiales reales). De cada sala salen las reflexiones tempranas y los
 * tiempos de reverberación por banda (fórmula de Eyring). [CUSTOM] usa las medidas y materiales de los ajustes.
 * Tiempos medios aproximados: estudio 0,2 s, pequeña 0,5 s, mediana 1,2 s, concierto 2,6 s, catedral 5,5 s.
 * Salas con carácter propio: baño (azulejo, brillante y corto), sala de cristal, túnel (largo, con eco alargado), cueva,
 * hangar de metal y arena enorme.
 */
enum class Spatial8DRoom(
    val width: Float,
    val height: Float,
    val depth: Float,
    val walls: ResonanceMaterial,
    val floor: ResonanceMaterial,
    val ceiling: ResonanceMaterial,
) {
    STUDIO(4f, 2.8f, 5f, ResonanceMaterial.SHEETROCK, ResonanceMaterial.CURTAIN_HEAVY, ResonanceMaterial.ACOUSTIC_CEILING_TILES),
    SMALL(3.5f, 2.6f, 4.5f, ResonanceMaterial.SHEETROCK, ResonanceMaterial.CURTAIN_HEAVY, ResonanceMaterial.PLASTER_SMOOTH),
    MEDIUM(6f, 3f, 8f, ResonanceMaterial.PLYWOOD_PANEL, ResonanceMaterial.PLYWOOD_PANEL, ResonanceMaterial.SHEETROCK),
    CONCERT(20f, 9f, 30f, ResonanceMaterial.SHEETROCK, ResonanceMaterial.PARQUET_ON_CONCRETE, ResonanceMaterial.CONCRETE_BLOCK_COARSE),
    CATHEDRAL(30f, 18f, 50f, ResonanceMaterial.MARBLE, ResonanceMaterial.CONCRETE_BLOCK_COARSE, ResonanceMaterial.PLASTER_ROUGH),
    BATHROOM(2.5f, 2.4f, 3f, ResonanceMaterial.POLISHED_CONCRETE_OR_TILE, ResonanceMaterial.POLISHED_CONCRETE_OR_TILE, ResonanceMaterial.PLASTER_SMOOTH),
    GLASS_HALL(12f, 6f, 16f, ResonanceMaterial.GLASS_THICK, ResonanceMaterial.MARBLE, ResonanceMaterial.GLASS_THIN),
    TUNNEL(3f, 3.5f, 40f, ResonanceMaterial.CONCRETE_BLOCK_PAINTED, ResonanceMaterial.CONCRETE_BLOCK_PAINTED, ResonanceMaterial.CONCRETE_BLOCK_PAINTED),
    CAVE(14f, 8f, 25f, ResonanceMaterial.CONCRETE_BLOCK_COARSE, ResonanceMaterial.CONCRETE_BLOCK_COARSE, ResonanceMaterial.CONCRETE_BLOCK_COARSE),
    HANGAR(40f, 15f, 60f, ResonanceMaterial.METAL, ResonanceMaterial.CONCRETE_BLOCK_PAINTED, ResonanceMaterial.METAL),
    ARENA(55f, 22f, 60f, ResonanceMaterial.CONCRETE_BLOCK_PAINTED, ResonanceMaterial.PARQUET_ON_CONCRETE, ResonanceMaterial.CONCRETE_BLOCK_COARSE),
    CUSTOM(6f, 3f, 8f, ResonanceMaterial.PLYWOOD_PANEL, ResonanceMaterial.PLYWOOD_PANEL, ResonanceMaterial.SHEETROCK),
}

/** Ajustes rápidos: cambian varios controles de una vez. No tocan el nivel de salida. */
enum class Spatial8DPreset {
    NATURAL,
    INTENSE,
    SOFT,
    CONCERT,
    IMMERSIVE,
    VIRTUAL_SPEAKERS,
    TORNADO,
    FLYBY,
    KNOT,
    RHYTHM,
    PENDULUM,
    CALM_WAVES,
    LULLABY,
    MEDITATION,
    SLEEP,
    FOREST,
    LIVE_STAGE,
    HOME_THEATER,
    WALK_AROUND,
    SLOW_PENDULUM,
    HALO,
    COMET_RUN,
    HELIX_RISE,
    EPIC_360,
    TOTAL_64,
    DEEP_REST,
    CLOUD_DRIFT,
    NIGHT_SKY,
    SOFT_RAIN,
    ;

    /** Aplica el ajuste rápido; si usaba un recorrido antiguo, lo cambia por su reemplazo moderno. */
    fun applyTo(current: Spatial8DSettings): Spatial8DSettings = applyRaw(current).withModernPath()

    private fun applyRaw(current: Spatial8DSettings): Spatial8DSettings {
        // Los controles del motor 360 vuelven a su valor neutro; solo los presets nuevos los usan.
        val base = current.copy(momentum = 0f, headSize = 1f, roomDistanceReverb = 0f, tumble = 0f)
        return when (this) {
            NATURAL -> base.copy(
                naturalDrift = 0.15f, airAbsorption = 0.2f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.SOFT_ORBIT, secondsPerTurn = 10f, clockwise = true,
                heightDegrees = 0f, azimuthOffsetDegrees = 0f, speedVariation = 0f,
                distance = 0.15f, distanceSwing = 0.1f, dopplerAmount = 0f,
                stereoSources = false, bassKeep = 0.3f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.SMALL, reverbMix = 0.25f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            INTENSE -> base.copy(
                mode = Spatial8DMode.D16, path = Spatial8DPath.SPHERE, secondsPerTurn = 6f, clockwise = true,
                rangeDegrees = 70f, elevationCycles = 0.3f, speedVariation = 0.3f,
                distance = 0.1f, distanceSwing = 0.4f, dopplerAmount = 0.2f,
                stereoSources = false, bassKeep = 0f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.5f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.25f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            SOFT -> base.copy(
                mode = Spatial8DMode.D8, path = Spatial8DPath.SOFT_ORBIT, secondsPerTurn = 24f, clockwise = true,
                heightDegrees = 0f, azimuthOffsetDegrees = 0f, speedVariation = 0f,
                distance = 0.2f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 50f, bassKeep = 0.6f, intensity = 0.7f, sourceSpreadDegrees = 40f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.3f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            CONCERT -> base.copy(
                naturalDrift = 0.1f, airAbsorption = 0.4f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.SOFT_ORBIT, panWidthDegrees = 40f, secondsPerTurn = 40f,
                azimuthOffsetDegrees = 0f, heightDegrees = 5f, speedVariation = 0.5f,
                distance = 0.4f, distanceSwing = 0.05f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 70f, bassKeep = 0.4f, intensity = 1f, sourceSpreadDegrees = 20f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.3f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            IMMERSIVE -> base.copy(
                mode = Spatial8DMode.D24, path = Spatial8DPath.SPHERE, secondsPerTurn = 9f, clockwise = true,
                rangeDegrees = 60f, elevationCycles = 0.25f, speedVariation = 0.2f,
                distance = 0.2f, distanceSwing = 0.25f, dopplerAmount = 0.1f,
                stereoSources = true, stereoSpreadDegrees = 40f, bassKeep = 0.2f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.3f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.25f, reverbDecay = 1.1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            VIRTUAL_SPEAKERS -> base.copy(
                mode = Spatial8DMode.D8, path = Spatial8DPath.STATIC, azimuthOffsetDegrees = 0f, heightDegrees = 0f,
                speedVariation = 0f, distance = 0.2f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 60f, bassKeep = 0f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.SMALL, reverbMix = 0.2f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            TORNADO -> base.copy(
                mode = Spatial8DMode.D16, path = Spatial8DPath.TORNADO, secondsPerTurn = 7f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 75f, elevationCycles = 0.2f, speedVariation = 0.2f,
                distance = 0.25f, distanceSwing = 0f, dopplerAmount = 0.15f,
                stereoSources = false, bassKeep = 0.25f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.2f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.2f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            FLYBY -> base.copy(
                mode = Spatial8DMode.D8, path = Spatial8DPath.FLYBY, secondsPerTurn = 9f, clockwise = true,
                heightDegrees = 0f, azimuthOffsetDegrees = 0f, speedVariation = 0.15f,
                distance = 0.35f, distanceSwing = 0f, dopplerAmount = 0.3f,
                stereoSources = false, bassKeep = 0.3f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.4f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.2f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            KNOT -> base.copy(
                mode = Spatial8DMode.D24, path = Spatial8DPath.KNOT, secondsPerTurn = 14f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 70f, speedVariation = 0f,
                distance = 0.3f, distanceSwing = 0f, dopplerAmount = 0.1f,
                stereoSources = true, stereoSpreadDegrees = 30f, bassKeep = 0.25f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.2f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.22f, reverbDecay = 1.1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            RHYTHM -> base.copy(
                mode = Spatial8DMode.D8, path = Spatial8DPath.BEAT, secondsPerTurn = 12f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 40f, speedVariation = 0f,
                distance = 0.3f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = false, bassKeep = 0.5f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.3f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.SMALL, reverbMix = 0.2f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            PENDULUM -> base.copy(
                mode = Spatial8DMode.D8, path = Spatial8DPath.PENDULUM, secondsPerTurn = 6f, clockwise = true,
                panWidthDegrees = 85f, tiltDegrees = 25f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.2f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = false, bassKeep = 0.3f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.SMALL, reverbMix = 0.22f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            CALM_WAVES -> base.copy(
                naturalDrift = 0.2f, airAbsorption = 0.3f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.OCEAN, secondsPerTurn = 32f, clockwise = true,
                heightDegrees = 5f, rangeDegrees = 20f, panWidthDegrees = 55f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.25f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 40f, bassKeep = 0.6f, intensity = 0.8f, sourceSpreadDegrees = 30f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.3f, reverbDecay = 1.2f,
                reflectionsAmount = 1f, reverbBrightness = -0.1f,
            )
            LULLABY -> base.copy(
                naturalDrift = 0.15f, airAbsorption = 0.2f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.SWAY, secondsPerTurn = 22f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 15f, panWidthDegrees = 25f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.2f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 40f, bassKeep = 0.7f, intensity = 0.6f, sourceSpreadDegrees = 40f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.SMALL, reverbMix = 0.3f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = -0.2f,
            )
            MEDITATION -> base.copy(
                naturalDrift = 0.2f, airAbsorption = 0.2f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.BREATH, secondsPerTurn = 16f, clockwise = true,
                speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.2f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 60f, bassKeep = 0.7f, intensity = 0.7f, sourceSpreadDegrees = 60f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.3f, reverbDecay = 1.3f,
                reflectionsAmount = 1f, reverbBrightness = -0.2f,
            )
            SLEEP -> base.copy(
                naturalDrift = 0.3f, airAbsorption = 0.4f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.SOFT_ORBIT, secondsPerTurn = 60f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 15f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.3f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 50f, bassKeep = 0.8f, intensity = 0.5f, sourceSpreadDegrees = 60f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.SMALL, reverbMix = 0.3f, reverbDecay = 1.2f,
                reflectionsAmount = 1f, reverbBrightness = -0.3f,
            )
            FOREST -> base.copy(
                naturalDrift = 0.5f, airAbsorption = 0.5f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.WANDER, secondsPerTurn = 40f, clockwise = true,
                heightDegrees = 10f, rangeDegrees = 25f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.35f, distanceSwing = 0.2f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 70f, bassKeep = 0.5f, intensity = 0.8f, sourceSpreadDegrees = 30f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.35f, reverbDecay = 0.9f,
                reflectionsAmount = 0.8f, reverbBrightness = 0.2f,
            )
            LIVE_STAGE -> base.copy(
                naturalDrift = 0.1f, airAbsorption = 0.5f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.STATIC, azimuthOffsetDegrees = 0f, heightDegrees = 5f,
                speedVariation = 0f, distance = 0.35f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 75f, bassKeep = 0.3f, intensity = 1f, sourceSpreadDegrees = 15f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.3f, reverbDecay = 1f,
                reflectionsAmount = 1.2f, reverbBrightness = 0f,
            )
            HOME_THEATER -> base.copy(
                mode = Spatial8DMode.D8, path = Spatial8DPath.STATIC, azimuthOffsetDegrees = 0f, heightDegrees = 0f,
                speedVariation = 0f, distance = 0.25f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 100f, bassKeep = 0.4f, intensity = 1f, sourceSpreadDegrees = 10f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.25f, reverbDecay = 0.9f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            WALK_AROUND -> base.copy(
                naturalDrift = 0.3f, airAbsorption = 0.4f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.SOFT_ORBIT, secondsPerTurn = 16f, clockwise = true,
                heightDegrees = 0f, azimuthOffsetDegrees = 0f, speedVariation = 0.3f,
                distance = 0.2f, distanceSwing = 0.3f, dopplerAmount = 0.1f,
                stereoSources = false, bassKeep = 0.3f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.3f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.25f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            SLOW_PENDULUM -> base.copy(
                mode = Spatial8DMode.D8, path = Spatial8DPath.PENDULUM, secondsPerTurn = 14f, clockwise = true,
                panWidthDegrees = 50f, tiltDegrees = 10f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.25f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 30f, bassKeep = 0.5f, intensity = 0.8f, sourceSpreadDegrees = 20f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.28f, reverbDecay = 1.1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            HALO -> base.copy(
                naturalDrift = 0.15f, airAbsorption = 0.2f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.SOFT_ORBIT, secondsPerTurn = 18f, clockwise = true,
                heightDegrees = 50f, azimuthOffsetDegrees = 0f, speedVariation = 0f,
                distance = 0.2f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 40f, bassKeep = 0.5f, intensity = 0.9f, sourceSpreadDegrees = 20f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.25f, reverbDecay = 1.1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            COMET_RUN -> base.copy(
                naturalDrift = 0.05f, airAbsorption = 0.35f, momentum = 0.15f, roomDistanceReverb = 0.7f,
                mode = Spatial8DMode.D16, path = Spatial8DPath.COMET, secondsPerTurn = 10f, clockwise = true,
                heightDegrees = 8f, azimuthOffsetDegrees = 0f, speedVariation = 0f,
                distance = 0.3f, distanceSwing = 0f, dopplerAmount = 0.45f,
                stereoSources = false, bassKeep = 0.3f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.5f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.22f, reverbDecay = 1.1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            HELIX_RISE -> base.copy(
                naturalDrift = 0.15f, airAbsorption = 0.25f, momentum = 0.25f, roomDistanceReverb = 0.5f,
                mode = Spatial8DMode.D24, path = Spatial8DPath.HELIX, secondsPerTurn = 12f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 70f, elevationCycles = 0.2f, azimuthOffsetDegrees = 0f, speedVariation = 0f,
                distance = 0.25f, distanceSwing = 0.1f, dopplerAmount = 0.1f,
                stereoSources = false, bassKeep = 0.25f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.2f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.25f, reverbDecay = 1.1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            EPIC_360 -> base.copy(
                naturalDrift = 0.3f, airAbsorption = 0.4f, momentum = 0.35f, headSize = 1.1f, roomDistanceReverb = 0.8f,
                mode = Spatial8DMode.D48, path = Spatial8DPath.LISSAJOUS, secondsPerTurn = 20f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 75f, azimuthOffsetDegrees = 0f, speedVariation = 0.1f,
                distance = 0.3f, distanceSwing = 0.15f, dopplerAmount = 0.12f,
                stereoSources = true, stereoSpreadDegrees = 40f, bassKeep = 0.3f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.3f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.28f, reverbDecay = 1.2f,
                reflectionsAmount = 1.2f, reverbBrightness = 0f,
            )
            TOTAL_64 -> base.copy(
                naturalDrift = 0.2f, airAbsorption = 0.3f, momentum = 0.2f, roomDistanceReverb = 0.6f,
                mode = Spatial8DMode.D64, path = Spatial8DPath.SPHERE, secondsPerTurn = 14f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 80f, elevationCycles = 0.25f, azimuthOffsetDegrees = 0f, speedVariation = 0.15f,
                distance = 0.25f, distanceSwing = 0.2f, dopplerAmount = 0.1f,
                stereoSources = false, bassKeep = 0.25f, intensity = 1f, sourceSpreadDegrees = 0f,
                ambisonicOrder = 3, nearFieldAmount = 0.25f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.25f, reverbDecay = 1.1f,
                reflectionsAmount = 1f, reverbBrightness = 0f,
            )
            DEEP_REST -> base.copy(
                naturalDrift = 0.3f, airAbsorption = 0.5f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.SOFT_ORBIT, secondsPerTurn = 90f, clockwise = true,
                heightDegrees = 0f, rangeDegrees = 10f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.4f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 60f, bassKeep = 0.85f, intensity = 0.4f, sourceSpreadDegrees = 80f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.3f, reverbDecay = 1.3f,
                reflectionsAmount = 0.8f, reverbBrightness = -0.4f,
            )
            CLOUD_DRIFT -> base.copy(
                naturalDrift = 0.4f, airAbsorption = 0.35f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.WANDER, secondsPerTurn = 70f, clockwise = true,
                heightDegrees = 20f, rangeDegrees = 30f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.45f, distanceSwing = 0.15f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 60f, bassKeep = 0.7f, intensity = 0.6f, sourceSpreadDegrees = 70f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CONCERT, reverbMix = 0.3f, reverbDecay = 1.2f,
                reflectionsAmount = 0.8f, reverbBrightness = -0.2f,
            )
            NIGHT_SKY -> base.copy(
                naturalDrift = 0.25f, airAbsorption = 0.4f,
                mode = Spatial8DMode.D16, path = Spatial8DPath.SOFT_ORBIT, secondsPerTurn = 80f, clockwise = true,
                heightDegrees = 35f, rangeDegrees = 20f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.5f, distanceSwing = 0f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 90f, bassKeep = 0.75f, intensity = 0.5f, sourceSpreadDegrees = 90f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.CATHEDRAL, reverbMix = 0.3f, reverbDecay = 1.1f,
                reflectionsAmount = 0.8f, reverbBrightness = -0.3f,
            )
            SOFT_RAIN -> base.copy(
                naturalDrift = 0.5f, airAbsorption = 0.3f,
                mode = Spatial8DMode.D8, path = Spatial8DPath.WANDER, secondsPerTurn = 50f, clockwise = true,
                heightDegrees = 25f, rangeDegrees = 35f, speedVariation = 0f, azimuthOffsetDegrees = 0f,
                distance = 0.3f, distanceSwing = 0.1f, dopplerAmount = 0f,
                stereoSources = true, stereoSpreadDegrees = 80f, bassKeep = 0.6f, intensity = 0.6f, sourceSpreadDegrees = 120f,
                ambisonicOrder = 3, nearFieldAmount = 0f,
                reverbEnabled = true, reverbRoom = Spatial8DRoom.MEDIUM, reverbMix = 0.3f, reverbDecay = 1f,
                reflectionsAmount = 1f, reverbBrightness = 0.1f,
            )
        }.coerced()
    }
}

/** Ajustes del motor 8D. Son generales; solo el interruptor de activación es por dispositivo de salida. */
data class Spatial8DSettings(
    val mode: Spatial8DMode = Spatial8DMode.D8,
    val path: Spatial8DPath = Spatial8DPath.SPHERE,
    /** Segundos por vuelta completa (2 a 120; los valores largos dan los modos más relajantes). */
    val secondsPerTurn: Float = DEFAULT_SECONDS_PER_TURN,
    val clockwise: Boolean = true,
    /** Altura central del recorrido en grados: -90 abajo, 0 a la altura de los oídos, 90 encima de la cabeza. */
    val heightDegrees: Float = 0f,
    /** Cuánto sube y baja el recorrido, en grados (0 a 90). */
    val rangeDegrees: Float = 60f,
    /** Subidas y bajadas completas por cada vuelta (0 a 1). */
    val elevationCycles: Float = 0.25f,
    /** Distancia media de 0 (0,3 m) a 1 (5 m). */
    val distance: Float = 0.15f,
    /** Cuánto se acerca y se aleja mientras gira (0 a 1). */
    val distanceSwing: Float = 0.2f,
    /** Fuerza espacial (0 a 1): 0 = sonido sin dirección en el centro, 1 = dirección completa del ambisónico. */
    val intensity: Float = DEFAULT_INTENSITY,
    val reverbEnabled: Boolean = true,
    val reverbRoom: Spatial8DRoom = Spatial8DRoom.MEDIUM,
    /** Cantidad de reverberación de cola (0 a 1; 0,25 es la ganancia estándar de Resonance). */
    val reverbMix: Float = 0.25f,
    /** Multiplicador de la duración de la cola de la sala (0,5 a 2). */
    val reverbDecay: Float = 1f,
    /** Nivel de salida en decibelios (-12 a 6). */
    val levelDb: Float = 0f,
    /** Si es verdadero, el canal izquierdo y el derecho son dos fuentes separadas; si no, se mezclan en mono. */
    val stereoSources: Boolean = false,
    /** Ángulo entre las dos fuentes cuando [stereoSources] está activo (0 a 180 grados). */
    val stereoSpreadDegrees: Float = 60f,
    /** Dirección inicial o central del recorrido en grados: 0 al frente, positivo a la derecha, ±180 atrás. */
    val azimuthOffsetDegrees: Float = 0f,
    /** Amplitud (hacia cada lado) del vaivén y del ocho, en grados (10 a 180). */
    val panWidthDegrees: Float = 90f,
    /** Inclinación de la órbita inclinada en grados (0 a 90). */
    val tiltDegrees: Float = 45f,
    /** Cuánto acelera y frena la fuente durante cada vuelta (0 = velocidad constante, 1 = mucho). */
    val speedVariation: Float = 0f,
    /** Cuánto cambia el tono al acercarse y alejarse (0 = nada, 1 = como en la realidad). */
    val dopplerAmount: Float = 0f,
    /** Parte de los graves (por debajo de unos 140 Hz) que se queda en el centro sin moverse (0 a 1). */
    val bassKeep: Float = 0f,
    // --- Motor Resonance Audio ---
    /** Orden ambisónico (1 a 3). El 3.º da la mejor localización. */
    val ambisonicOrder: Int = 3,
    /** Tamaño de la fuente en grados (0 = punto, hasta 360 = envolvente). */
    val sourceSpreadDegrees: Float = 0f,
    /** Efecto de campo cercano para fuentes a menos de 1 m (0 a 1). */
    val nearFieldAmount: Float = 0f,
    /** Cómo baja el volumen con la distancia. */
    val rolloff: ResonanceRolloff = ResonanceRolloff.LOGARITHMIC,
    /** Salida para altavoces: decodificación estéreo mid/side en lugar de binaural. */
    val speakerMode: Boolean = false,
    /** Cantidad de reflexiones tempranas de la sala (0 a 2). */
    val reflectionsAmount: Float = 1f,
    /** Brillo de la reverberación (-1 apagada en agudos, 1 brillante). */
    val reverbBrightness: Float = 0f,
    // --- Realismo ---
    /**
     * Deriva natural (0 a 1): pequeños movimientos lentos y siempre distintos de la dirección, la altura y la distancia,
     * como los de una fuente real o una cabeza que no está perfectamente quieta. 0 = recorrido exacto.
     */
    val naturalDrift: Float = 0f,
    /**
     * Arranque progresivo: los juegos (y el modo impredecible) empiezan despacio, suben poco a poco hasta un pico al azar,
     * bajan, a veces casi se paran y vuelven a subir. Con false todos van siempre a la velocidad elegida.
     */
    val progressiveStart: Boolean = true,
    /**
     * Sonidos del juego (aire que se escapa como una pelota que se desinfla, golpes de aire y de tope, motor, trinquete).
     * Van dentro del motor, siempre en el centro, con la reverberación de la sala del juego, y no bajan la música.
     */
    val rideSfx: Boolean = true,
    /** Volumen de los sonidos del juego (0 a 1) respecto a la música. */
    val rideSfxLevel: Float = 0.6f,
    /** Si los sonidos del juego llevan la reverberación de la sala (apagado: suenan secos, aunque la sala siga en la música). */
    val rideSfxReverb: Boolean = true,
    /** Al elegir un juego suena la entrada: tarjeta, pago validado, puerta que se abre y bienvenida. */
    val rideEntrySound: Boolean = true,
    /** Absorción del aire (0 a 1): los agudos se apagan con la distancia, como en la realidad. 0 = sin efecto. */
    val airAbsorption: Float = 0f,
    /**
     * Inercia (0 a 1): la fuente tarda en seguir el recorrido, como un objeto con masa. Suaviza arranques y giros bruscos
     * y da curvas más naturales. 0 = sigue el recorrido exacto (sin inercia).
     */
    val momentum: Float = 0f,
    /**
     * Tamaño de la cabeza (0,7 a 1,4): escala la diferencia de tiempo entre los oídos. 1 = el de la base de datos HRIR;
     * menos = cabeza más pequeña, más = más grande (más separación). Se nota más con un solo movimiento (8D).
     */
    val headSize: Float = 1f,
    /**
     * Sala viva (0 a 1): cuánto cambia la reverberación con la distancia de la fuente. Lejos suena más sala y cerca más
     * directo, como en una sala real. 0 = igual que antes.
     */
    val roomDistanceReverb: Float = 0f,
    /**
     * Volteo 360 (0 a 1): gira todo el recorrido en 3D con una rotación que cambia al azar de eje y velocidad, así que
     * cualquier recorrido pasa poco a poco por todos los lados de la cabeza (delante, detrás, arriba, abajo). Cuanto más,
     * más rápido voltea. 0 = el recorrido se queda donde está. No se usa con [Spatial8DPath.UNPREDICTABLE], que ya cubre
     * toda la esfera.
     */
    val tumble: Float = 0f,
    val customWidth: Float = 6f,
    val customHeight: Float = 3f,
    val customDepth: Float = 8f,
    val customWalls: ResonanceMaterial = ResonanceMaterial.PLYWOOD_PANEL,
    val customFloor: ResonanceMaterial = ResonanceMaterial.PLYWOOD_PANEL,
    val customCeiling: ResonanceMaterial = ResonanceMaterial.SHEETROCK,
    // --- Efecto propio (recorrido CUSTOM) ---
    /** Pasos del efecto propio. */
    val customSteps: List<Spatial8DStep> = Spatial8DCustomCodec.defaultSteps(),
    val customLoop: Spatial8DCustomLoop = Spatial8DCustomLoop.LOOP,
    /** Velocidad del efecto propio: 1 = los tiempos de los pasos, 2 = el doble de rápido. */
    val customSpeed: Float = 1f,
    // --- Sala con objetos, pre-retardo y perfil de cabeza ---
    /**
     * Pre-retardo de la reverberación (0 a 2): 1 = el que corresponde al tamaño de la sala (una catedral tarda más en
     * devolver el eco que un baño y se siente más grande); 0 = sin pre-retardo; 2 = el doble.
     */
    val reverbPreDelay: Float = 1f,
    /** Objetos colocados en la sala (paredes parciales, sofás, puertas abiertas). */
    val roomObjects: List<RoomObject> = emptyList(),
    /** Perfil de cabeza elegido con la prueba de audio. */
    val headProfile: HeadProfile = HeadProfile.STANDARD,
) {
    /** Sala física que usa el motor según la elegida (o la personalizada). */
    fun toRoom(): ResonanceRoom =
        if (reverbRoom == Spatial8DRoom.CUSTOM) {
            ResonanceRoom(customWidth, customHeight, customDepth, customWalls, customFloor, customCeiling)
        } else {
            ResonanceRoom(reverbRoom.width, reverbRoom.height, reverbRoom.depth, reverbRoom.walls, reverbRoom.floor, reverbRoom.ceiling)
        }

    /** Devuelve los mismos ajustes con cada valor dentro de su rango válido. */
    fun coerced(): Spatial8DSettings =
        copy(
            secondsPerTurn = secondsPerTurn.finiteOr(DEFAULT_SECONDS_PER_TURN).coerceIn(MIN_SECONDS_PER_TURN, MAX_SECONDS_PER_TURN),
            heightDegrees = heightDegrees.finiteOr(0f).coerceIn(-90f, 90f),
            rangeDegrees = rangeDegrees.finiteOr(60f).coerceIn(0f, 90f),
            elevationCycles = elevationCycles.finiteOr(0.25f).coerceIn(0f, 1f),
            distance = distance.finiteOr(0.15f).coerceIn(0f, 1f),
            distanceSwing = distanceSwing.finiteOr(0.2f).coerceIn(0f, 1f),
            intensity = intensity.finiteOr(DEFAULT_INTENSITY).coerceIn(0f, 1f),
            reverbMix = reverbMix.finiteOr(0.25f).coerceIn(0f, 1f),
            reverbDecay = reverbDecay.finiteOr(1f).coerceIn(0.5f, 2f),
            levelDb = levelDb.finiteOr(0f).coerceIn(-12f, 6f),
            stereoSpreadDegrees = stereoSpreadDegrees.finiteOr(60f).coerceIn(0f, 180f),
            azimuthOffsetDegrees = azimuthOffsetDegrees.finiteOr(0f).coerceIn(-180f, 180f),
            panWidthDegrees = panWidthDegrees.finiteOr(90f).coerceIn(10f, 180f),
            tiltDegrees = tiltDegrees.finiteOr(45f).coerceIn(0f, 90f),
            speedVariation = speedVariation.finiteOr(0f).coerceIn(0f, 1f),
            dopplerAmount = dopplerAmount.finiteOr(0f).coerceIn(0f, 1f),
            bassKeep = bassKeep.finiteOr(0f).coerceIn(0f, 1f),
            ambisonicOrder = ambisonicOrder.coerceIn(1, 3),
            sourceSpreadDegrees = sourceSpreadDegrees.finiteOr(0f).coerceIn(0f, 360f),
            nearFieldAmount = nearFieldAmount.finiteOr(0f).coerceIn(0f, 1f),
            reflectionsAmount = reflectionsAmount.finiteOr(1f).coerceIn(0f, 2f),
            reverbBrightness = reverbBrightness.finiteOr(0f).coerceIn(-1f, 1f),
            naturalDrift = naturalDrift.finiteOr(0f).coerceIn(0f, 1f),
            rideSfxLevel = rideSfxLevel.finiteOr(0.6f).coerceIn(0f, 1f),
            airAbsorption = airAbsorption.finiteOr(0f).coerceIn(0f, 1f),
            momentum = momentum.finiteOr(0f).coerceIn(0f, 1f),
            headSize = headSize.finiteOr(1f).coerceIn(MIN_HEAD_SIZE, MAX_HEAD_SIZE),
            roomDistanceReverb = roomDistanceReverb.finiteOr(0f).coerceIn(0f, 1f),
            tumble = tumble.finiteOr(0f).coerceIn(0f, 1f),
            customWidth = customWidth.finiteOr(6f).coerceIn(MIN_ROOM_SIZE, MAX_ROOM_SIZE),
            customHeight = customHeight.finiteOr(3f).coerceIn(MIN_ROOM_SIZE, MAX_ROOM_SIZE),
            customDepth = customDepth.finiteOr(8f).coerceIn(MIN_ROOM_SIZE, MAX_ROOM_SIZE),
            customSteps = customSteps.take(Spatial8DCustomCodec.MAX_STEPS).map { it.coerced() }.ifEmpty { Spatial8DCustomCodec.defaultSteps() },
            customSpeed = customSpeed.finiteOr(1f).coerceIn(Spatial8DCustomCodec.MIN_SPEED, Spatial8DCustomCodec.MAX_SPEED),
            reverbPreDelay = reverbPreDelay.finiteOr(1f).coerceIn(0f, 2f),
            roomObjects = roomObjects.take(RoomObjects.MAX_OBJECTS).map { it.coerced() },
        )

    /** Texto compacto "clave=valor;..." para guardarlo en una sola preferencia. */
    fun toStorage(): String =
        listOf(
            "mode=${mode.name}",
            "path=${path.name}",
            "speed=$secondsPerTurn",
            "cw=$clockwise",
            "height=$heightDegrees",
            "range=$rangeDegrees",
            "elev=$elevationCycles",
            "dist=$distance",
            "swing=$distanceSwing",
            "intensity=$intensity",
            "reverb=$reverbEnabled",
            "room=${reverbRoom.name}",
            "mix=$reverbMix",
            "decay=$reverbDecay",
            "level=$levelDb",
            "stereo=$stereoSources",
            "spread=$stereoSpreadDegrees",
            "az=$azimuthOffsetDegrees",
            "width=$panWidthDegrees",
            "tilt=$tiltDegrees",
            "var=$speedVariation",
            "doppler=$dopplerAmount",
            "bass=$bassKeep",
            "order=$ambisonicOrder",
            "srcspread=$sourceSpreadDegrees",
            "near=$nearFieldAmount",
            "rolloff=${rolloff.name}",
            "speakers=$speakerMode",
            "refl=$reflectionsAmount",
            "bright=$reverbBrightness",
            "drift=$naturalDrift",
            "warm=$progressiveStart",
            "sfx=$rideSfx",
            "sfxlevel=$rideSfxLevel",
            "sfxrev=$rideSfxReverb",
            "entry=$rideEntrySound",
            "air=$airAbsorption",
            "momentum=$momentum",
            "head=$headSize",
            "roomdist=$roomDistanceReverb",
            "tumble=$tumble",
            "rw=$customWidth",
            "rh=$customHeight",
            "rd=$customDepth",
            "mwalls=${customWalls.name}",
            "mfloor=${customFloor.name}",
            "mceil=${customCeiling.name}",
            "csteps=${Spatial8DCustomCodec.encodeSteps(customSteps)}",
            "cloop=${customLoop.name}",
            "cspeed=$customSpeed",
            "predelay=$reverbPreDelay",
            "objs=${RoomObjects.encode(roomObjects)}",
            "headprofile=${headProfile.id}",
        ).joinToString(";")

    companion object {
        const val MIN_SECONDS_PER_TURN = 0.5f
        const val MAX_SECONDS_PER_TURN = 120f
        const val DEFAULT_SECONDS_PER_TURN = 8f
        const val DEFAULT_INTENSITY = 1f
        const val MIN_ROOM_SIZE = 1.5f
        const val MAX_ROOM_SIZE = 60f
        const val MIN_HEAD_SIZE = 0.7f
        const val MAX_HEAD_SIZE = 1.4f

        /** Lee el texto de [toStorage]; lo que falte o esté mal escrito toma el valor por defecto. */
        fun fromStorage(text: String?, base: Spatial8DSettings = Spatial8DSettings()): Spatial8DSettings {
            if (text.isNullOrBlank()) return base
            val map = text.split(';').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
            }.toMap()
            fun float(key: String, default: Float) = map[key]?.toFloatOrNull() ?: default
            fun bool(key: String, default: Boolean) = map[key]?.toBooleanStrictOrNull() ?: default
            fun material(key: String, default: ResonanceMaterial) =
                map[key]?.let { v -> ResonanceMaterial.entries.firstOrNull { it.name == v } } ?: default
            return Spatial8DSettings(
                mode = map["mode"]?.let { v -> Spatial8DMode.entries.firstOrNull { it.name == v } } ?: base.mode,
                path = (map["path"]?.let { v -> Spatial8DPath.entries.firstOrNull { it.name == v } } ?: base.path).modernized(),
                secondsPerTurn = float("speed", base.secondsPerTurn),
                clockwise = bool("cw", base.clockwise),
                heightDegrees = float("height", base.heightDegrees),
                rangeDegrees = float("range", base.rangeDegrees),
                elevationCycles = float("elev", base.elevationCycles),
                distance = float("dist", base.distance),
                distanceSwing = float("swing", base.distanceSwing),
                intensity = float("intensity", base.intensity),
                reverbEnabled = bool("reverb", base.reverbEnabled),
                reverbRoom = map["room"]?.let { v -> Spatial8DRoom.entries.firstOrNull { it.name == v } } ?: base.reverbRoom,
                reverbMix = float("mix", base.reverbMix),
                reverbDecay = float("decay", base.reverbDecay),
                levelDb = float("level", base.levelDb),
                stereoSources = bool("stereo", base.stereoSources),
                stereoSpreadDegrees = float("spread", base.stereoSpreadDegrees),
                azimuthOffsetDegrees = float("az", base.azimuthOffsetDegrees),
                panWidthDegrees = float("width", base.panWidthDegrees),
                tiltDegrees = float("tilt", base.tiltDegrees),
                speedVariation = float("var", base.speedVariation),
                dopplerAmount = float("doppler", base.dopplerAmount),
                bassKeep = float("bass", base.bassKeep),
                ambisonicOrder = map["order"]?.toIntOrNull() ?: base.ambisonicOrder,
                sourceSpreadDegrees = float("srcspread", base.sourceSpreadDegrees),
                nearFieldAmount = float("near", base.nearFieldAmount),
                rolloff = map["rolloff"]?.let { v -> ResonanceRolloff.entries.firstOrNull { it.name == v } } ?: base.rolloff,
                speakerMode = bool("speakers", base.speakerMode),
                reflectionsAmount = float("refl", base.reflectionsAmount),
                reverbBrightness = float("bright", base.reverbBrightness),
                naturalDrift = float("drift", base.naturalDrift),
                progressiveStart = bool("warm", base.progressiveStart),
                rideSfx = bool("sfx", base.rideSfx),
                rideSfxLevel = float("sfxlevel", base.rideSfxLevel),
                rideSfxReverb = bool("sfxrev", base.rideSfxReverb),
                rideEntrySound = bool("entry", base.rideEntrySound),
                airAbsorption = float("air", base.airAbsorption),
                momentum = float("momentum", base.momentum),
                headSize = float("head", base.headSize),
                roomDistanceReverb = float("roomdist", base.roomDistanceReverb),
                tumble = float("tumble", base.tumble),
                customWidth = float("rw", base.customWidth),
                customHeight = float("rh", base.customHeight),
                customDepth = float("rd", base.customDepth),
                customWalls = material("mwalls", base.customWalls),
                customFloor = material("mfloor", base.customFloor),
                customCeiling = material("mceil", base.customCeiling),
                customSteps = Spatial8DCustomCodec.decodeSteps(map["csteps"], base.customSteps),
                customLoop = map["cloop"]?.let { v -> Spatial8DCustomLoop.entries.firstOrNull { it.name == v } } ?: base.customLoop,
                customSpeed = float("cspeed", base.customSpeed),
                reverbPreDelay = float("predelay", base.reverbPreDelay),
                roomObjects = if (map.containsKey("objs")) RoomObjects.decode(map["objs"]) else base.roomObjects,
                headProfile = if (map.containsKey("headprofile")) HeadProfile.fromId(map["headprofile"]) else base.headProfile,
            ).coerced()
        }
    }
}

private fun Float.finiteOr(default: Float): Float = if (isNaN() || isInfinite()) default else this

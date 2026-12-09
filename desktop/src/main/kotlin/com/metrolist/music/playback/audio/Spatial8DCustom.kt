package com.metrolist.music.playback.audio

import kotlin.math.abs

/** Cómo viaja el sonido desde un paso hasta el siguiente. */
enum class Spatial8DTravel {
    /** Sale y llega despacio (curva suave). */
    SMOOTH,

    /** Velocidad constante. */
    LINEAR,

    /** Salta casi al instante al siguiente punto. */
    JUMP,
}

/** Qué pasa al llegar al último paso del efecto propio. */
enum class Spatial8DCustomLoop {
    /** Vuelve al primer paso y repite. */
    LOOP,

    /** Recorre los pasos de ida y vuelta. */
    PING_PONG,
}

/**
 * Puntos de partida para elegir un paso sin mover deslizadores. [CENTER] es "dentro de la cabeza": sin dirección.
 * Los ángulos son: azimut de -180 a 180 (0 al frente, positivo a la derecha) y altura de -90 (abajo) a 90 (arriba).
 */
enum class Spatial8DSpot(val azimuth: Float, val elevation: Float, val distance: Float, val strength: Float) {
    CENTER(0f, 0f, 0.02f, 0f),
    FRONT(0f, 0f, 0.15f, 1f),
    BACK(180f, 0f, 0.15f, 1f),
    LEFT(-90f, 0f, 0.15f, 1f),
    RIGHT(90f, 0f, 0.15f, 1f),
    UP(0f, 90f, 0.15f, 1f),
    DOWN(0f, -90f, 0.15f, 1f),
    FRONT_LEFT(-45f, 0f, 0.15f, 1f),
    FRONT_RIGHT(45f, 0f, 0.15f, 1f),
    BACK_LEFT(-135f, 0f, 0.15f, 1f),
    BACK_RIGHT(135f, 0f, 0.15f, 1f),
    UP_FRONT(0f, 45f, 0.15f, 1f),
    UP_BACK(180f, 45f, 0.15f, 1f),
    UP_LEFT(-90f, 45f, 0.15f, 1f),
    UP_RIGHT(90f, 45f, 0.15f, 1f),
    DOWN_FRONT(0f, -45f, 0.15f, 1f),
    DOWN_BACK(180f, -45f, 0.15f, 1f),
    FAR_LEFT(-90f, 0f, 0.8f, 1f),
    FAR_RIGHT(90f, 0f, 0.8f, 1f),
    ;

    fun toStep(base: Spatial8DStep = Spatial8DStep()): Spatial8DStep =
        base.copy(azimuth = azimuth, elevation = elevation, distance = distance, strength = strength)

    /** Verdadero si el paso está exactamente en este punto. */
    fun matches(step: Spatial8DStep): Boolean =
        abs(step.azimuth - azimuth) < 0.5f && abs(step.elevation - elevation) < 0.5f &&
            abs(step.distance - distance) < 0.005f && abs(step.strength - strength) < 0.005f
}

/** Un paso del efecto propio: un punto del espacio, cuánto se queda en él y cuánto tarda en ir al siguiente. */
data class Spatial8DStep(
    /** De -180 a 180: 0 al frente, positivo a la derecha, ±180 detrás. */
    val azimuth: Float = 0f,
    /** De -90 (abajo) a 90 (arriba). */
    val elevation: Float = 0f,
    /** De 0 (0,3 m) a 1 (5 m). */
    val distance: Float = 0.15f,
    /** De 0 (dentro de la cabeza, sin dirección) a 1 (dirección completa). */
    val strength: Float = 1f,
    /** Segundos que se queda quieto en este punto. */
    val holdSeconds: Float = 0.3f,
    /** Segundos que tarda en llegar al paso siguiente. */
    val travelSeconds: Float = 1.2f,
    val travel: Spatial8DTravel = Spatial8DTravel.SMOOTH,
) {
    fun coerced(): Spatial8DStep =
        Spatial8DStep(
            azimuth = azimuth.finiteOr(0f).coerceIn(-180f, 180f),
            elevation = elevation.finiteOr(0f).coerceIn(-90f, 90f),
            distance = distance.finiteOr(0.15f).coerceIn(0f, 1f),
            strength = strength.finiteOr(1f).coerceIn(0f, 1f),
            holdSeconds = holdSeconds.finiteOr(0.3f).coerceIn(0f, MAX_STEP_SECONDS),
            travelSeconds = travelSeconds.finiteOr(1.2f).coerceIn(MIN_TRAVEL_SECONDS, MAX_STEP_SECONDS),
            travel = travel,
        )

    fun toStorage(): String = "$azimuth,$elevation,$distance,$strength,$holdSeconds,$travelSeconds,${travel.name}"

    companion object {
        const val MAX_STEP_SECONDS = 30f
        const val MIN_TRAVEL_SECONDS = 0.05f

        /** Tiempo real del viaje: el salto dura una fracción de segundo sin importar el valor elegido. */
        const val JUMP_SECONDS = 0.03

        fun fromStorage(text: String): Spatial8DStep? {
            val parts = text.split(',')
            if (parts.size < 7) return null
            val numbers = parts.take(6).map { it.trim().toFloatOrNull() ?: return null }
            val travel = Spatial8DTravel.entries.firstOrNull { it.name == parts[6].trim() } ?: Spatial8DTravel.SMOOTH
            return Spatial8DStep(numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5], travel).coerced()
        }
    }
}

/** Efecto propio completo: lista de pasos y modo de repetición. */
object Spatial8DCustomCodec {
    const val MAX_STEPS = 16
    const val MIN_SPEED = 0.25f
    const val MAX_SPEED = 4f

    fun encodeSteps(steps: List<Spatial8DStep>): String = steps.joinToString("/") { it.toStorage() }

    /** Lee los pasos; si el texto está vacío o dañado devuelve [fallback]. */
    fun decodeSteps(text: String?, fallback: List<Spatial8DStep>): List<Spatial8DStep> {
        if (text.isNullOrBlank()) return fallback
        val steps = text.split('/').mapNotNull { Spatial8DStep.fromStorage(it) }.take(MAX_STEPS)
        return steps.ifEmpty { fallback }
    }

    /** Efecto de ejemplo con el que empieza el editor: izquierda, arriba, derecha y abajo. */
    fun defaultSteps(): List<Spatial8DStep> =
        listOf(Spatial8DSpot.LEFT, Spatial8DSpot.UP, Spatial8DSpot.RIGHT, Spatial8DSpot.DOWN).map { it.toStep() }

    /** Plantillas para empezar sin partir de cero. */
    fun template(template: Spatial8DTemplate): List<Spatial8DStep> {
        fun spot(spot: Spatial8DSpot, hold: Float, travel: Float, mode: Spatial8DTravel = Spatial8DTravel.SMOOTH) =
            spot.toStep(Spatial8DStep(holdSeconds = hold, travelSeconds = travel, travel = mode))
        return when (template) {
            Spatial8DTemplate.CROSS -> defaultSteps()
            Spatial8DTemplate.SIDES -> listOf(
                spot(Spatial8DSpot.LEFT, 0.5f, 1.5f),
                spot(Spatial8DSpot.RIGHT, 0.5f, 1.5f),
            )
            Spatial8DTemplate.HEARTBEAT -> listOf(
                spot(Spatial8DSpot.CENTER, 0.4f, 0.25f),
                spot(Spatial8DSpot.FRONT, 0.1f, 0.25f),
                spot(Spatial8DSpot.CENTER, 0.3f, 0.25f),
                spot(Spatial8DSpot.FAR_LEFT, 0.1f, 0.8f),
            )
            Spatial8DTemplate.CORNERS -> listOf(
                spot(Spatial8DSpot.UP_LEFT, 0.6f, 0.2f, Spatial8DTravel.JUMP),
                spot(Spatial8DSpot.UP_RIGHT, 0.6f, 0.2f, Spatial8DTravel.JUMP),
                spot(Spatial8DSpot.DOWN_BACK, 0.6f, 0.2f, Spatial8DTravel.JUMP),
                spot(Spatial8DSpot.BACK_LEFT, 0.6f, 0.2f, Spatial8DTravel.JUMP),
            )
            Spatial8DTemplate.SWOOP -> listOf(
                spot(Spatial8DSpot.FAR_LEFT, 0f, 1.6f),
                spot(Spatial8DSpot.FRONT, 0f, 0.8f),
                spot(Spatial8DSpot.FAR_RIGHT, 0f, 1.6f),
                spot(Spatial8DSpot.BACK, 0f, 2.4f),
            )
        }
    }
}

/** Efecto propio guardado con nombre. */
data class Spatial8DSavedEffect(
    val name: String,
    val steps: List<Spatial8DStep>,
    val loop: Spatial8DCustomLoop,
    val speed: Float,
)

/** Guarda y lee la lista de efectos propios con nombre: una línea por efecto, "nombre|repetición|velocidad|pasos". */
object Spatial8DLibraryCodec {
    const val MAX_SAVED = 30
    const val MAX_NAME = 40

    /** Quita los caracteres que romperían el formato y recorta el nombre. */
    fun cleanName(raw: String): String =
        raw.replace('|', ' ').replace(Regex("\\s+"), " ").trim().take(MAX_NAME).trim()

    fun encode(list: List<Spatial8DSavedEffect>): String =
        list.joinToString("\n") {
            "${cleanName(it.name)}|${it.loop.name}|${it.speed}|${Spatial8DCustomCodec.encodeSteps(it.steps)}"
        }

    fun decode(text: String?): List<Spatial8DSavedEffect> {
        if (text.isNullOrBlank()) return emptyList()
        return text.lines().mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size < 4) return@mapNotNull null
            val name = cleanName(parts[0])
            if (name.isEmpty()) return@mapNotNull null
            val steps = Spatial8DCustomCodec.decodeSteps(parts[3], emptyList())
            if (steps.isEmpty()) return@mapNotNull null
            Spatial8DSavedEffect(
                name = name,
                steps = steps,
                loop = Spatial8DCustomLoop.entries.firstOrNull { it.name == parts[1] } ?: Spatial8DCustomLoop.LOOP,
                speed = (parts[2].toFloatOrNull() ?: 1f).coerceIn(Spatial8DCustomCodec.MIN_SPEED, Spatial8DCustomCodec.MAX_SPEED),
            )
        }.take(MAX_SAVED)
    }
}

/** Datos del efecto propio para mostrar en pantalla. */
object Spatial8DCustomTrackInfo {
    /** Duración en segundos de un ciclo completo del efecto propio, a velocidad normal. */
    fun cycleSeconds(settings: Spatial8DSettings): Double =
        Spatial8DCustomTrack(settings.customSteps, settings.customLoop).totalSeconds
}

/** Plantillas del editor de efectos propios. */
enum class Spatial8DTemplate { CROSS, SIDES, HEARTBEAT, CORNERS, SWOOP }

/**
 * Recorrido calculado a partir de los pasos. Se construye una vez (al cambiar los ajustes) y [evaluate] se llama
 * en cada bloque de control sin crear objetos.
 */
internal class Spatial8DCustomTrack(steps: List<Spatial8DStep>, loop: Spatial8DCustomLoop) {
    private val count: Int
    private val nodeStep: Array<Spatial8DStep>
    private val nodeNext: IntArray
    private val nodeStart: DoubleArray
    private val nodeHold: DoubleArray
    private val nodeTravel: DoubleArray
    private val nodeMode: Array<Spatial8DTravel>

    /** Duración de un ciclo completo, en segundos (a velocidad 1). */
    val totalSeconds: Double

    init {
        val safe = steps.map { it.coerced() }.ifEmpty { Spatial8DCustomCodec.defaultSteps() }.take(Spatial8DCustomCodec.MAX_STEPS)
        val n = safe.size
        val order = if (loop == Spatial8DCustomLoop.PING_PONG && n > 2) (0 until n) + (n - 2 downTo 1) else (0 until n).toList()
        count = order.size
        nodeStep = Array(count) { safe[order[it]] }
        nodeNext = IntArray(count) { (it + 1) % count }
        nodeStart = DoubleArray(count)
        nodeHold = DoubleArray(count)
        nodeTravel = DoubleArray(count)
        nodeMode = Array(count) { Spatial8DTravel.SMOOTH }
        var cursor = 0.0
        for (k in 0 until count) {
            val from = order[k]
            val to = order[nodeNext[k]]
            // En el regreso del vaivén se usa el tiempo y el estilo del paso de menor número, para que ida y vuelta duren igual.
            val timing = if (to < from) safe[to] else safe[from]
            nodeStart[k] = cursor
            nodeHold[k] = safe[from].holdSeconds.toDouble()
            nodeMode[k] = timing.travel
            nodeTravel[k] = if (count == 1) 0.0 else if (timing.travel == Spatial8DTravel.JUMP) Spatial8DStep.JUMP_SECONDS else timing.travelSeconds.toDouble()
            cursor += nodeHold[k] + nodeTravel[k]
        }
        totalSeconds = if (cursor < 0.1) 0.1 else cursor
    }

    /**
     * Calcula el punto del recorrido en la fase [phase] (0 a 1 de un ciclo).
     * Escribe en [out]: [0] azimut en grados, [1] altura en grados, [2] distancia (0 a 1), [3] fuerza (0 a 1).
     */
    fun evaluate(phase: Double, out: DoubleArray) {
        val time = (phase - Math.floor(phase)) * totalSeconds
        var k = count - 1
        for (i in 0 until count) {
            val end = if (i + 1 < count) nodeStart[i + 1] else totalSeconds
            if (time < end) {
                k = i
                break
            }
        }
        val a = nodeStep[k]
        val travelStart = nodeStart[k] + nodeHold[k]
        if (count == 1 || time < travelStart || nodeTravel[k] <= 0.0) {
            out[0] = a.azimuth.toDouble()
            out[1] = a.elevation.toDouble()
            out[2] = a.distance.toDouble()
            out[3] = a.strength.toDouble()
            return
        }
        val b = nodeStep[nodeNext[k]]
        val raw = ((time - travelStart) / nodeTravel[k]).coerceIn(0.0, 1.0)
        val u = when (nodeMode[k]) {
            Spatial8DTravel.LINEAR -> raw
            Spatial8DTravel.JUMP -> raw
            Spatial8DTravel.SMOOTH -> raw * raw * raw * (raw * (raw * 6.0 - 15.0) + 10.0)
        }
        var delta = ((b.azimuth - a.azimuth + 540.0) % 360.0) - 180.0
        // Los puntos opuestos (izquierda y derecha, por ejemplo) se cruzan pasando por delante.
        if (abs(delta) > 179.99) delta = if (a.azimuth < b.azimuth) 180.0 else -180.0
        var azimuth = a.azimuth + delta * u
        if (azimuth > 180.0) azimuth -= 360.0
        if (azimuth < -180.0) azimuth += 360.0
        out[0] = azimuth
        out[1] = a.elevation + (b.elevation - a.elevation) * u
        out[2] = a.distance + (b.distance - a.distance) * u
        out[3] = a.strength + (b.strength - a.strength) * u
    }
}

private fun Float.finiteOr(default: Float): Float = if (isNaN() || isInfinite()) default else this

package com.metrolist.music.playback.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * miliMusic - Simulador de sala con objetos. Cada objeto se coloca a un ángulo (0 = al frente, 90 = a la derecha,
 * -90 = a la izquierda, 180 = detrás) y a una distancia del oyente. Si el objeto queda entre el oyente y una fuente de
 * sonido, el sonido se tapa (baja el volumen y se apagan los agudos); según el objeto, también rebota o se absorbe
 * parte de la reverberación de la sala.
 */
enum class RoomObjectType(
    val id: String,
    val label: String,
    /** Cuánto baja el volumen de lo que tapa del todo, en dB (negativo). */
    val gainDb: Float,
    /** Frecuencia a la que quedan los agudos de lo que tapa del todo. */
    val cutoffHz: Float,
    /** Cuánto suma a las reflexiones de la sala (una pared rebota el sonido). */
    val bounce: Float,
    /** Cuánto resta a la reverberación (un sofá la absorbe). */
    val absorb: Float,
    val defaultWidthDegrees: Float,
    val defaultDistanceMeters: Float,
) {
    WALL("pared", "Pared parcial", -14f, 900f, 0.10f, 0f, 70f, 2.0f),
    SOFA("sofa", "Sofá", -4f, 3500f, 0f, 0.10f, 60f, 1.5f),

    /** Pared con una puerta abierta en el centro: el sonido pasa por la puerta y se tapa a los lados. */
    DOOR("puerta", "Puerta abierta", -14f, 900f, 0.06f, 0f, 120f, 2.5f),
    ;

    companion object {
        fun fromId(id: String?): RoomObjectType? = entries.firstOrNull { it.id == id }
    }
}

/** Un objeto colocado en la sala. */
data class RoomObject(
    val type: RoomObjectType,
    val azimuthDegrees: Float,
    val distanceMeters: Float,
    val widthDegrees: Float,
) {
    fun coerced(): RoomObject =
        copy(
            azimuthDegrees = azimuthDegrees.finite(0f).coerceIn(-180f, 180f),
            distanceMeters = distanceMeters.finite(type.defaultDistanceMeters).coerceIn(RoomObjects.MIN_DISTANCE, RoomObjects.MAX_DISTANCE),
            widthDegrees = widthDegrees.finite(type.defaultWidthDegrees).coerceIn(RoomObjects.MIN_WIDTH, RoomObjects.MAX_WIDTH),
        )

    /** Descripción hablada para el lector de pantalla. */
    fun describe(): String =
        "${type.label}, ${RoomObjects.directionName(azimuthDegrees)}, a ${RoomObjects.meters(distanceMeters)}, ${widthDegrees.toInt()} grados de ancho"

    private fun Float.finite(default: Float): Float = if (isNaN() || isInfinite()) default else this
}

/** Lo que le pasa al sonido de una fuente por los objetos que tiene delante. */
data class RoomObjectEffect(val gain: Double, val cutoffHz: Double)

object RoomObjects {
    const val MAX_OBJECTS = 6
    const val MIN_DISTANCE = 0.5f
    const val MAX_DISTANCE = 6f
    const val MIN_WIDTH = 20f
    const val MAX_WIDTH = 180f

    /** Sin objetos, o fuera de su sombra, el sonido pasa limpio. */
    val NONE = RoomObjectEffect(1.0, FULL_BAND_HZ)

    /** Margen en grados donde el sonido rodea el borde del objeto (difracción). */
    private const val EDGE_DEGREES = 12.0
    private const val DOOR_EDGE_DEGREES = 6.0
    private const val DEPTH_MARGIN_METERS = 0.5
    private const val FULL_BAND_HZ = 20000.0

    /**
     * Efecto de todos los objetos sobre una fuente que está a [azimuthDegrees] (0 = al frente, positivo a la derecha) y
     * [distanceMeters] del oyente. Solo tapan los objetos que están más cerca que la fuente.
     */
    fun effect(objects: List<RoomObject>, azimuthDegrees: Double, distanceMeters: Double): RoomObjectEffect {
        if (objects.isEmpty()) return NONE
        var gain = 1.0
        var cutoff = FULL_BAND_HZ
        for (o in objects) {
            val depth = ((distanceMeters - o.distanceMeters) / DEPTH_MARGIN_METERS).coerceIn(0.0, 1.0)
            if (depth <= 0.0) continue
            val diff = angleDifference(azimuthDegrees, o.azimuthDegrees.toDouble())
            val half = o.widthDegrees * 0.5
            var cover = ((half + EDGE_DEGREES - diff) / EDGE_DEGREES).coerceIn(0.0, 1.0)
            if (o.type == RoomObjectType.DOOR) {
                val openHalf = half * DOOR_OPENING
                val open = ((openHalf + DOOR_EDGE_DEGREES - diff) / DOOR_EDGE_DEGREES).coerceIn(0.0, 1.0)
                cover *= 1.0 - open
            }
            val amount = cover * depth
            if (amount <= 0.0) continue
            val fullGain = Math.pow(10.0, o.type.gainDb / 20.0)
            gain *= 1.0 - amount * (1.0 - fullGain)
            val target = o.type.cutoffHz.toDouble()
            val partial = exp(ln(FULL_BAND_HZ) + amount * (ln(target) - ln(FULL_BAND_HZ)))
            if (partial < cutoff) cutoff = partial
        }
        return RoomObjectEffect(gain, cutoff)
    }

    /** Factor para las reflexiones tempranas de la sala: las paredes rebotan más sonido. */
    fun reflectionScale(objects: List<RoomObject>): Float {
        var sum = 0f
        for (o in objects) sum += o.type.bounce
        return (1f + sum).coerceIn(0.5f, 1.8f)
    }

    /** Factor para la reverberación de la sala: los sofás la absorben. */
    fun reverbScale(objects: List<RoomObject>): Float {
        var sum = 0f
        for (o in objects) sum += o.type.absorb
        return (1f - sum).coerceIn(0.5f, 1f)
    }

    private const val DOOR_OPENING = 0.3

    private fun angleDifference(a: Double, b: Double): Double {
        var d = abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }

    /** Guarda los objetos como "tipo:ángulo:distancia:ancho,tipo:...". */
    fun encode(objects: List<RoomObject>): String =
        objects.take(MAX_OBJECTS).joinToString(",") {
            "${it.type.id}:${it.azimuthDegrees}:${it.distanceMeters}:${it.widthDegrees}"
        }

    /** Lee lo que dejó [encode]; lo que esté mal escrito se ignora. */
    fun decode(text: String?): List<RoomObject> {
        if (text.isNullOrBlank()) return emptyList()
        return text.split(',').mapNotNull { part ->
            val f = part.split(':')
            if (f.size != 4) return@mapNotNull null
            val type = RoomObjectType.fromId(f[0].trim()) ?: return@mapNotNull null
            val az = f[1].trim().toFloatOrNull() ?: return@mapNotNull null
            val dist = f[2].trim().toFloatOrNull() ?: return@mapNotNull null
            val width = f[3].trim().toFloatOrNull() ?: return@mapNotNull null
            RoomObject(type, az, dist, width).coerced()
        }.take(MAX_OBJECTS)
    }

    /** Nombre de la dirección para el lector de pantalla. */
    fun directionName(azimuthDegrees: Float): String {
        val a = azimuthDegrees.toInt()
        return when {
            abs(a) <= 10 -> "al frente"
            abs(a) >= 170 -> "detrás"
            a in 11..79 -> "adelante a la derecha"
            a in 80..100 -> "a la derecha"
            a in 101..169 -> "atrás a la derecha"
            a in -79..-11 -> "adelante a la izquierda"
            a in -100..-80 -> "a la izquierda"
            else -> "atrás a la izquierda"
        }
    }

    fun meters(value: Float): String {
        val tenths = Math.round(value * 10f)
        val whole = tenths / 10
        val rest = tenths % 10
        return if (rest == 0) "$whole metros" else "$whole,$rest metros"
    }
}

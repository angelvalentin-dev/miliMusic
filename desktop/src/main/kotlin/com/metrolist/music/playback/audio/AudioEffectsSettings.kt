package com.metrolist.music.playback.audio

import org.json.JSONObject

/** Tamaño de la sala del efecto de reverberación. */
enum class ReverbRoom { SMALL, MEDIUM, CONCERT, STUDIO, CATHEDRAL, TILED }

/**
 * Ajustes de los efectos de audio para UN dispositivo de salida. Cada efecto tiene su interruptor
 * y sus valores; un dispositivo que nunca se ha configurado empieza con todo desactivado.
 */
data class AudioEffectsSettings(
    // Ensanchador estéreo (mid/side): 0 = mono, 1 = normal, 2 = el doble de ancho.
    val widenerEnabled: Boolean = false,
    val widenerWidth: Float = 1.5f,
    // Crossfeed: cuánto se mezcla de cada canal en el otro (0 a 1).
    val crossfeedEnabled: Boolean = false,
    val crossfeedAmount: Float = 0.5f,
    // Refuerzo de graves psicoacústico (armónicos de los graves).
    val bassEnabled: Boolean = false,
    val bassAmount: Float = 0.5f,
    // Exciter de armónicos (brillo y presencia).
    val exciterEnabled: Boolean = false,
    val exciterAmount: Float = 0.4f,
    // Compresor dinámico: intensidad de 0 (suave) a 1 (fuerte).
    val compressorEnabled: Boolean = false,
    val compressorStrength: Float = 0.5f,
    // Reverberación.
    val reverbEnabled: Boolean = false,
    val reverbRoom: ReverbRoom = ReverbRoom.MEDIUM,
    val reverbMix: Float = 0.3f,
    // Balance izquierda/derecha (-1 todo izquierda, 1 todo derecha) y mono.
    val balanceEnabled: Boolean = false,
    val balance: Float = 0f,
    val monoEnabled: Boolean = false,
    // Eco estéreo de ida y vuelta (ping-pong): tiempo entre ecos, repeticiones y cantidad.
    val echoEnabled: Boolean = false,
    val echoTimeMs: Float = 320f,
    val echoFeedback: Float = 0.4f,
    val echoMix: Float = 0.35f,
    // Coro: duplica el sonido con una variación lenta que lo hace más ancho y vivo.
    val chorusEnabled: Boolean = false,
    val chorusAmount: Float = 0.5f,
    // Calidez: de -1 (más brillante) a 1 (más cálido y suave).
    val toneEnabled: Boolean = false,
    val tone: Float = 0.3f,
) {
    /** Verdadero si hay al menos un efecto activado. */
    val anyEnabled: Boolean
        get() = widenerEnabled || crossfeedEnabled || bassEnabled || exciterEnabled ||
            compressorEnabled || reverbEnabled || balanceEnabled || monoEnabled || echoEnabled || chorusEnabled || toneEnabled

    fun toJson(): JSONObject = JSONObject().apply {
        put("widenerEnabled", widenerEnabled)
        put("widenerWidth", widenerWidth.toDouble())
        put("crossfeedEnabled", crossfeedEnabled)
        put("crossfeedAmount", crossfeedAmount.toDouble())
        put("bassEnabled", bassEnabled)
        put("bassAmount", bassAmount.toDouble())
        put("exciterEnabled", exciterEnabled)
        put("exciterAmount", exciterAmount.toDouble())
        put("compressorEnabled", compressorEnabled)
        put("compressorStrength", compressorStrength.toDouble())
        put("reverbEnabled", reverbEnabled)
        put("reverbRoom", reverbRoom.name)
        put("reverbMix", reverbMix.toDouble())
        put("balanceEnabled", balanceEnabled)
        put("balance", balance.toDouble())
        put("monoEnabled", monoEnabled)
        put("echoEnabled", echoEnabled)
        put("echoTimeMs", echoTimeMs.toDouble())
        put("echoFeedback", echoFeedback.toDouble())
        put("echoMix", echoMix.toDouble())
        put("chorusEnabled", chorusEnabled)
        put("chorusAmount", chorusAmount.toDouble())
        put("toneEnabled", toneEnabled)
        put("tone", tone.toDouble())
    }

    companion object {
        const val ECHO_MIN_MS = 60f
        const val ECHO_MAX_MS = 800f

        fun fromJson(o: JSONObject): AudioEffectsSettings {
            val d = AudioEffectsSettings()
            return AudioEffectsSettings(
                widenerEnabled = o.optBoolean("widenerEnabled", d.widenerEnabled),
                widenerWidth = o.optDouble("widenerWidth", d.widenerWidth.toDouble()).toFloat().coerceIn(0f, 2f),
                crossfeedEnabled = o.optBoolean("crossfeedEnabled", d.crossfeedEnabled),
                crossfeedAmount = o.optDouble("crossfeedAmount", d.crossfeedAmount.toDouble()).toFloat().coerceIn(0f, 1f),
                bassEnabled = o.optBoolean("bassEnabled", d.bassEnabled),
                bassAmount = o.optDouble("bassAmount", d.bassAmount.toDouble()).toFloat().coerceIn(0f, 1f),
                exciterEnabled = o.optBoolean("exciterEnabled", d.exciterEnabled),
                exciterAmount = o.optDouble("exciterAmount", d.exciterAmount.toDouble()).toFloat().coerceIn(0f, 1f),
                compressorEnabled = o.optBoolean("compressorEnabled", d.compressorEnabled),
                compressorStrength = o.optDouble("compressorStrength", d.compressorStrength.toDouble()).toFloat().coerceIn(0f, 1f),
                reverbEnabled = o.optBoolean("reverbEnabled", d.reverbEnabled),
                reverbRoom = runCatching { ReverbRoom.valueOf(o.optString("reverbRoom", d.reverbRoom.name)) }
                    .getOrDefault(d.reverbRoom),
                reverbMix = o.optDouble("reverbMix", d.reverbMix.toDouble()).toFloat().coerceIn(0f, 1f),
                balanceEnabled = o.optBoolean("balanceEnabled", d.balanceEnabled),
                balance = o.optDouble("balance", d.balance.toDouble()).toFloat().coerceIn(-1f, 1f),
                monoEnabled = o.optBoolean("monoEnabled", d.monoEnabled),
                echoEnabled = o.optBoolean("echoEnabled", d.echoEnabled),
                echoTimeMs = o.optDouble("echoTimeMs", d.echoTimeMs.toDouble()).toFloat().coerceIn(ECHO_MIN_MS, ECHO_MAX_MS),
                echoFeedback = o.optDouble("echoFeedback", d.echoFeedback.toDouble()).toFloat().coerceIn(0f, 0.7f),
                echoMix = o.optDouble("echoMix", d.echoMix.toDouble()).toFloat().coerceIn(0f, 1f),
                chorusEnabled = o.optBoolean("chorusEnabled", d.chorusEnabled),
                chorusAmount = o.optDouble("chorusAmount", d.chorusAmount.toDouble()).toFloat().coerceIn(0f, 1f),
                toneEnabled = o.optBoolean("toneEnabled", d.toneEnabled),
                tone = o.optDouble("tone", d.tone.toDouble()).toFloat().coerceIn(-1f, 1f),
            )
        }

        /** Todos los dispositivos: { "<destino>": {ajustes}, ... }. */
        fun mapFromJson(text: String?): Map<String, AudioEffectsSettings> {
            if (text.isNullOrBlank()) return emptyMap()
            return try {
                val root = JSONObject(text)
                buildMap {
                    root.keys().forEach { key ->
                        root.optJSONObject(key)?.let { put(key, fromJson(it)) }
                    }
                }
            } catch (_: Exception) {
                emptyMap()
            }
        }

        fun mapToJson(map: Map<String, AudioEffectsSettings>): String =
            JSONObject().also { root -> map.forEach { (target, s) -> root.put(target, s.toJson()) } }.toString()
    }
}

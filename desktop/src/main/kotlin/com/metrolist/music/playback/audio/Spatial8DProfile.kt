package com.metrolist.music.playback.audio

/** Perfil de audio 8D importado: el nombre y los ajustes ya validados. */
data class Spatial8DProfile(val name: String, val settings: Spatial8DSettings)

/**
 * Importar y exportar perfiles de audio 8D como texto, para compartirlos por mensaje, correo o archivo.
 *
 * Formato (tres líneas):
 * ```
 * miliMusic-8D-perfil-v1
 * nombre=Mi perfil
 * datos=mode=D8;path=OCEAN;...   (el mismo texto compacto que usa [Spatial8DSettings.toStorage])
 * ```
 * Incluye el recorrido, la velocidad, la sala, el efecto propio con sus pasos y todos los ajustes del motor. Al
 * importar, el nivel de salida y la salida para altavoces se quedan como los tiene quien importa (dependen de su
 * dispositivo). Lo que falte o esté mal escrito toma el valor por defecto y todo se limita a rangos válidos.
 */
object Spatial8DProfileCodec {
    const val HEADER = "miliMusic-8D-perfil-v1"
    const val DEFAULT_NAME = "Mi perfil 8D"
    const val MAX_NAME = 40
    const val MAX_CHARS = 100_000

    fun cleanName(raw: String): String =
        raw.replace(Regex("[\\r\\n;|]"), " ").replace(Regex("\\s+"), " ").trim().take(MAX_NAME).trim()

    fun export(name: String, settings: Spatial8DSettings): String {
        val clean = cleanName(name).ifEmpty { DEFAULT_NAME }
        return "$HEADER\nnombre=$clean\ndatos=${settings.coerced().toStorage()}\n"
    }

    /** Lee un perfil; devuelve null si el texto no es un perfil 8D. También acepta solo la línea de datos. */
    fun parse(text: String): Spatial8DProfile? {
        if (text.isBlank() || text.length > MAX_CHARS) return null
        val lines = text.lines().map { it.trim() }
        val headerAt = lines.indexOfFirst { it.equals(HEADER, ignoreCase = true) }
        val name: String
        val data: String
        if (headerAt >= 0) {
            val rest = lines.drop(headerAt + 1)
            name = rest.firstOrNull { it.startsWith("nombre=") }?.removePrefix("nombre=").orEmpty()
            data = rest.firstOrNull { it.startsWith("datos=") }?.removePrefix("datos=").orEmpty()
        } else {
            name = ""
            data = lines.firstOrNull { it.contains("path=") && it.contains("mode=") }.orEmpty()
        }
        if (data.isBlank() || !(data.contains("path=") || data.contains("mode="))) return null
        val settings = Spatial8DSettings.fromStorage(data, Spatial8DSettings())
        return Spatial8DProfile(cleanName(name).ifEmpty { DEFAULT_NAME }, settings)
    }

    /** Ajustes que quedan al aplicar [profile] sobre los [current] de quien importa. */
    fun applyTo(current: Spatial8DSettings, profile: Spatial8DProfile): Spatial8DSettings =
        profile.settings.copy(levelDb = current.levelDb, speakerMode = current.speakerMode, headProfile = current.headProfile).coerced()
}

package com.metrolist.music.playback.audio

/**
 * miliMusic - Escenas de ambiente: un ajuste del audio 8D y un sonido de fondo que van juntos (por ejemplo, el 8D suave
 * con lluvia). Cada escena se aplica de una vez y el volumen del ambiente se puede cambiar después.
 */
data class AmbientScene(
    val id: String,
    val title: String,
    val description: String,
    /** Ajuste rápido del 8D que se aplica con la escena (null = deja el 8D como está). */
    val preset: Spatial8DPreset?,
    val kind: AmbientKind,
    /** Volumen del ambiente, de 0 a 100. */
    val volume: Int,
)

object AmbientScenes {
    val all: List<AmbientScene> = listOf(
        AmbientScene(
            "lluvia", "Lluvia en casa",
            "El 8D suave moviéndose despacio y lluvia de fondo.",
            Spatial8DPreset.SOFT_RAIN, AmbientKind.RAIN, 35,
        ),
        AmbientScene(
            "tienda", "Tienda",
            "La música como en un local, con murmullo lejano, pasos y la caja registradora.",
            Spatial8DPreset.NATURAL, AmbientKind.SHOP, 30,
        ),
        AmbientScene(
            "cafeteria", "Cafetería",
            "Música cerca de ti con conversaciones y tazas de fondo.",
            Spatial8DPreset.SOFT, AmbientKind.CAFE, 30,
        ),
        AmbientScene(
            "bosque", "Bosque con lluvia",
            "Sonido amplio y natural con lluvia al fondo.",
            Spatial8DPreset.FOREST, AmbientKind.RAIN, 25,
        ),
        AmbientScene(
            "olas", "Olas en calma",
            "Vaivén suave del 8D con el mar de fondo.",
            Spatial8DPreset.CALM_WAVES, AmbientKind.OCEAN, 30,
        ),
        AmbientScene(
            "noche", "Noche tranquila",
            "Meditación con un fondo de ruido marrón para dormir.",
            Spatial8DPreset.NIGHT_SKY, AmbientKind.BROWN, 25,
        ),
    )

    /** Pasos de volumen que se ofrecen en la pantalla. */
    val volumeSteps: List<Int> = listOf(5, 10, 15, 20, 25, 30, 40, 50, 60, 70, 80, 100)

    fun byId(id: String?): AmbientScene? = all.firstOrNull { it.id == id }
}

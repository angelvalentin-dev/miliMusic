package com.metrolist.music.playback.audio

/**
 * Bocina y sala que trae de fábrica cada juego mecánico del 8D. Cada juego "decide" su sonido: un parque, un túnel, un
 * hangar o una arena con la bocina que mejor le queda. Si la persona cambia la bocina, la sala o apaga alguno en un juego,
 * el cambio vale SOLO para ese juego ([RideOverride]); los demás siguen con lo suyo.
 */
data class RideSound(
    val speaker: SpeakerProfile,
    val room: Spatial8DRoom,
    val reverbMix: Float,
    val reverbDecay: Float = 1f,
)

/** Lo que la persona cambió en un juego. Un campo nulo = se queda lo de fábrica de ese juego. */
data class RideOverride(
    val speaker: SpeakerProfile? = null,
    val room: Spatial8DRoom? = null,
    val speakerOn: Boolean? = null,
    val reverbOn: Boolean? = null,
) {
    val isEmpty: Boolean get() = speaker == null && room == null && speakerOn == null && reverbOn == null
}

/** Lo que suena de verdad en un juego: lo de fábrica con los cambios de la persona encima. */
data class ResolvedRideSound(
    val speaker: SpeakerProfile,
    val speakerOn: Boolean,
    val room: Spatial8DRoom,
    val reverbOn: Boolean,
    val reverbMix: Float,
    val reverbDecay: Float,
)

object RideProfiles {
    private fun sound(speaker: SpeakerProfile, room: Spatial8DRoom, mix: Float = 0.22f, decay: Float = 1f) =
        RideSound(speaker, room, mix, decay)

    /** Sonido de fábrica de un juego; null si [path] no es un juego. */
    fun defaultFor(path: Spatial8DPath): RideSound? = when (path) {
        Spatial8DPath.TAGADA -> sound(SpeakerProfile.JBL_PARTYBOX_310, Spatial8DRoom.HANGAR, 0.2f, 0.9f)
        Spatial8DPath.FIRE_RING -> sound(SpeakerProfile.JBL_BOOMBOX_4, Spatial8DRoom.ARENA, 0.2f, 0.9f)
        Spatial8DPath.COASTER -> sound(SpeakerProfile.JBL_XTREME_4, Spatial8DRoom.TUNNEL, 0.25f)
        Spatial8DPath.PIRATE_SHIP -> sound(SpeakerProfile.MARSHALL_WOBURN_3, Spatial8DRoom.CAVE, 0.25f)
        Spatial8DPath.ROTOR -> sound(SpeakerProfile.JBL_BOOMBOX_3, Spatial8DRoom.HANGAR, 0.2f, 0.9f)
        Spatial8DPath.GYRO -> sound(SpeakerProfile.SONY_ULT_FIELD_7, Spatial8DRoom.GLASS_HALL)
        Spatial8DPath.SWING_CHAIRS -> sound(SpeakerProfile.JBL_FLIP_7, Spatial8DRoom.CONCERT, 0.2f)
        Spatial8DPath.TEACUPS -> sound(SpeakerProfile.BOSE_SOUNDLINK_FLEX, Spatial8DRoom.SMALL, 0.25f)
        Spatial8DPath.ENTERPRISE -> sound(SpeakerProfile.JBL_PARTYBOX_310, Spatial8DRoom.ARENA, 0.2f, 0.9f)
        Spatial8DPath.FRISBEE -> sound(SpeakerProfile.JBL_XTREME_4, Spatial8DRoom.ARENA, 0.2f, 0.9f)
        Spatial8DPath.ASTRONAUT -> sound(SpeakerProfile.HARMAN_KARDON_AURA_STUDIO_4, Spatial8DRoom.CATHEDRAL, 0.2f, 0.8f)
        Spatial8DPath.TOP_SPIN -> sound(SpeakerProfile.JBL_BOOMBOX_4, Spatial8DRoom.HANGAR, 0.2f, 0.9f)
        Spatial8DPath.DROP_TOWER -> sound(SpeakerProfile.JBL_CHARGE_6, Spatial8DRoom.TUNNEL, 0.25f)
        Spatial8DPath.BUMPER_CARS -> sound(SpeakerProfile.JBL_GO_4, Spatial8DRoom.HANGAR, 0.22f, 0.9f)
        Spatial8DPath.FERRIS_WHEEL -> sound(SpeakerProfile.SONOS_MOVE_2, Spatial8DRoom.CONCERT, 0.2f)
        Spatial8DPath.CAROUSEL -> sound(SpeakerProfile.MARSHALL_EMBERTON_3, Spatial8DRoom.GLASS_HALL, 0.22f)
        Spatial8DPath.HIMALAYA -> sound(SpeakerProfile.ULTIMATE_EARS_HYPERBOOM, Spatial8DRoom.HANGAR, 0.2f, 0.9f)
        Spatial8DPath.ZIPPER -> sound(SpeakerProfile.JBL_FLIP_7, Spatial8DRoom.TUNNEL, 0.25f)
        Spatial8DPath.MAD_MOUSE -> sound(SpeakerProfile.BOSE_SOUNDLINK_MAX, Spatial8DRoom.CAVE, 0.25f)
        Spatial8DPath.BUNGEE -> sound(SpeakerProfile.JBL_CHARGE_6, Spatial8DRoom.CONCERT, 0.2f)
        Spatial8DPath.OCTOPUS -> sound(SpeakerProfile.HARMAN_KARDON_ONYX_STUDIO_9, Spatial8DRoom.MEDIUM, 0.25f)
        Spatial8DPath.BOOSTER -> sound(SpeakerProfile.JBL_PARTYBOX_310, Spatial8DRoom.ARENA, 0.2f, 0.9f)
        Spatial8DPath.BREAKDANCE -> sound(SpeakerProfile.JBL_AUTHENTICS_500, Spatial8DRoom.HANGAR, 0.2f, 0.9f)
        Spatial8DPath.CORKSCREW -> sound(SpeakerProfile.BANG_OLUFSEN_BEOSOUND_A5, Spatial8DRoom.TUNNEL, 0.25f)
        Spatial8DPath.SCRAMBLER -> sound(SpeakerProfile.MARSHALL_EMBERTON_3, Spatial8DRoom.MEDIUM, 0.25f)
        Spatial8DPath.MERIDIANS -> sound(SpeakerProfile.HARMAN_KARDON_ONYX_STUDIO_9, Spatial8DRoom.CATHEDRAL, 0.2f, 0.8f)
        else -> null
    }

    /** Lo que suena en [path]: lo de fábrica y, encima, lo que la persona cambió en ese juego. Null si no es un juego. */
    fun resolve(path: Spatial8DPath, override: RideOverride?): ResolvedRideSound? {
        val base = defaultFor(path) ?: return null
        return ResolvedRideSound(
            speaker = override?.speaker ?: base.speaker,
            speakerOn = override?.speakerOn ?: true,
            room = override?.room ?: base.room,
            reverbOn = override?.reverbOn ?: true,
            reverbMix = base.reverbMix,
            reverbDecay = base.reverbDecay,
        )
    }

    /** Pone en [settings] la sala del juego (los demás ajustes del 8D no se tocan). */
    fun applyRoom(settings: Spatial8DSettings, sound: ResolvedRideSound): Spatial8DSettings =
        settings.copy(
            reverbEnabled = sound.reverbOn,
            reverbRoom = sound.room,
            reverbMix = sound.reverbMix,
            reverbDecay = sound.reverbDecay,
        )
}

/** Cambios de la persona por juego, guardables en un texto: "JUEGO=bocina|sala|bocinaOn|salaOn;..." (vacío = sin cambio). */
object RideOverridesCodec {
    const val MAX_LENGTH = 20_000

    fun encode(map: Map<Spatial8DPath, RideOverride>): String =
        map.entries
            .filter { it.key.isRide && !it.value.isEmpty }
            .joinToString(";") { (path, o) ->
                "${path.name}=${o.speaker?.name.orEmpty()}|${o.room?.name.orEmpty()}|${o.speakerOn?.toString().orEmpty()}|${o.reverbOn?.toString().orEmpty()}"
            }

    fun decode(text: String?): Map<Spatial8DPath, RideOverride> {
        if (text.isNullOrBlank() || text.length > MAX_LENGTH) return emptyMap()
        val out = LinkedHashMap<Spatial8DPath, RideOverride>()
        for (entry in text.split(';')) {
            val key = entry.substringBefore('=', "")
            val parts = entry.substringAfter('=', "").split('|')
            val path = Spatial8DPath.entries.firstOrNull { it.name == key } ?: continue
            if (!path.isRide || parts.size < 4) continue
            val override = RideOverride(
                speaker = SpeakerProfile.entries.firstOrNull { it.name == parts[0] },
                room = Spatial8DRoom.entries.firstOrNull { it.name == parts[1] },
                speakerOn = parts[2].toBooleanStrictOrNull(),
                reverbOn = parts[3].toBooleanStrictOrNull(),
            )
            if (!override.isEmpty) out[path] = override
        }
        return out
    }
}

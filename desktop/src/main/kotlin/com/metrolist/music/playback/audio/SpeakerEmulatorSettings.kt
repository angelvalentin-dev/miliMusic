package com.metrolist.music.playback.audio

/** Tipos de sección de filtro que usa el emulador de bocinas. */
internal enum class SpeakerFilterType { HIGH_PASS, LOW_PASS, PEAK, LOW_SHELF, HIGH_SHELF }

/** Una sección de filtro de la respuesta de una bocina. [gainDb] solo cuenta para PEAK y las repisas. */
internal class SpeakerSection(val type: SpeakerFilterType, val frequencyHz: Double, val q: Double = 0.7071, val gainDb: Double = 0.0)

/**
 * Bocinas reales que se pueden emular. De cada modelo se toma la respuesta en frecuencia que publica el fabricante
 * (hasta dónde llegan los graves), el tamaño y la disposición de sus altavoces (cuántos hay y si son estéreo) y el
 * carácter típico de la marca: refuerzo de graves por el radiador pasivo o el puerto, medios algo hundidos y presencia
 * en las voces. Son aproximaciones hechas a partir de esas especificaciones, no mediciones del aparato real.
 * [CUSTOM] se construye con el control de tamaño.
 *
 * Datos publicados que se usaron (respuesta a -6 dB): Harman Kardon Onyx Studio 9 (50 Hz, woofer de 120 mm y tres
 * tweeters de 20 mm), Aura Studio 4 (45 Hz, subwoofer de 130 mm y seis altavoces de 40 mm) y Marshall Woburn III (35 Hz).
 * Bose, Sonos, Bang & Olufsen, Ultimate Ears y JBL Authentics no publican una curva completa o no se verificó aquí:
 * esos perfiles se estiman por tamaño, disposición de altavoces y el carácter conocido de la marca.
 *
 * Datos de partida: JBL Go 4 (90 Hz a 20 kHz), Flip 7 (60 Hz), Charge 6 (56 Hz a -6 dB), Xtreme 4 (44 Hz), Boombox 3
 * (40 Hz), Boombox 4 (37 Hz), PartyBox 310 (45 Hz a -6 dB), Marshall Emberton III (65 Hz) y Sony ULT Field 7.
 */
enum class SpeakerProfile(internal val widthFactor: Double) {
    JBL_GO_4(0.15),
    JBL_FLIP_7(0.30),
    JBL_CHARGE_6(0.35),
    MARSHALL_EMBERTON_3(0.70),
    JBL_XTREME_4(0.70),
    SONY_ULT_FIELD_7(0.85),
    JBL_BOOMBOX_3(0.90),
    JBL_BOOMBOX_4(1.00),
    JBL_PARTYBOX_310(1.00),
    HARMAN_KARDON_ONYX_STUDIO_9(0.95),
    HARMAN_KARDON_AURA_STUDIO_4(1.10),
    MARSHALL_WOBURN_3(1.05),
    BOSE_SOUNDLINK_FLEX(0.30),
    BOSE_SOUNDLINK_MAX(0.85),
    SONOS_MOVE_2(0.85),
    BANG_OLUFSEN_BEOSOUND_A5(0.90),
    ULTIMATE_EARS_HYPERBOOM(1.00),
    JBL_AUTHENTICS_500(1.10),
    CUSTOM(0.70),
    ;

    /** Secciones de filtro del perfil. Para [CUSTOM] depende de [size] (0 muy pequeña, 1 muy grande). */
    internal fun sections(size: Float = 0.5f): List<SpeakerSection> {
        val hp = SpeakerFilterType.HIGH_PASS
        val lp = SpeakerFilterType.LOW_PASS
        val pk = SpeakerFilterType.PEAK
        val ls = SpeakerFilterType.LOW_SHELF
        val hs = SpeakerFilterType.HIGH_SHELF
        return when (this) {
            JBL_GO_4 -> listOf(
                SpeakerSection(hp, 90.0), SpeakerSection(hp, 90.0),
                SpeakerSection(pk, 150.0, 1.0, 2.0), SpeakerSection(pk, 500.0, 1.0, -1.0),
                SpeakerSection(pk, 3000.0, 1.0, 2.0), SpeakerSection(lp, 16000.0),
            )
            JBL_FLIP_7 -> listOf(
                SpeakerSection(hp, 60.0), SpeakerSection(hp, 60.0),
                SpeakerSection(pk, 100.0, 0.9, 3.5), SpeakerSection(pk, 500.0, 1.0, -1.5),
                SpeakerSection(pk, 3000.0, 1.0, 1.5), SpeakerSection(lp, 18000.0),
            )
            JBL_CHARGE_6 -> listOf(
                SpeakerSection(hp, 56.0), SpeakerSection(hp, 56.0),
                SpeakerSection(pk, 95.0, 0.9, 4.0), SpeakerSection(pk, 500.0, 1.0, -1.5),
                SpeakerSection(pk, 3200.0, 1.0, 1.5), SpeakerSection(hs, 10000.0, 0.7, 1.0),
            )
            MARSHALL_EMBERTON_3 -> listOf(
                SpeakerSection(hp, 65.0), SpeakerSection(hp, 65.0),
                SpeakerSection(pk, 110.0, 1.0, 3.0), SpeakerSection(pk, 1000.0, 1.0, -1.0),
                SpeakerSection(pk, 4000.0, 1.0, 1.5), SpeakerSection(lp, 18000.0),
            )
            JBL_XTREME_4 -> listOf(
                SpeakerSection(hp, 44.0), SpeakerSection(hp, 44.0),
                SpeakerSection(pk, 75.0, 0.8, 4.5), SpeakerSection(pk, 500.0, 1.0, -1.5),
                SpeakerSection(pk, 3500.0, 1.0, 1.5), SpeakerSection(hs, 10000.0, 0.7, 1.5),
            )
            SONY_ULT_FIELD_7 -> listOf(
                SpeakerSection(hp, 40.0), SpeakerSection(hp, 40.0),
                SpeakerSection(ls, 90.0, 0.7, 6.0), SpeakerSection(pk, 600.0, 1.0, -1.5),
                SpeakerSection(hs, 8000.0, 0.7, 1.5),
            )
            JBL_BOOMBOX_3 -> listOf(
                SpeakerSection(hp, 40.0), SpeakerSection(hp, 40.0),
                SpeakerSection(pk, 65.0, 0.8, 4.0), SpeakerSection(pk, 600.0, 0.8, -2.0),
                SpeakerSection(pk, 3500.0, 1.0, 1.5), SpeakerSection(hs, 9000.0, 0.7, 2.0),
            )
            JBL_BOOMBOX_4 -> listOf(
                SpeakerSection(hp, 37.0), SpeakerSection(hp, 37.0),
                SpeakerSection(pk, 60.0, 0.8, 4.5), SpeakerSection(pk, 600.0, 0.8, -2.0),
                SpeakerSection(pk, 3500.0, 1.0, 1.5), SpeakerSection(hs, 9000.0, 0.7, 2.0),
            )
            JBL_PARTYBOX_310 -> listOf(
                SpeakerSection(hp, 45.0), SpeakerSection(hp, 45.0),
                SpeakerSection(pk, 70.0, 0.8, 5.0), SpeakerSection(pk, 700.0, 0.8, -2.5),
                SpeakerSection(hs, 6500.0, 0.7, 2.5),
            )
            HARMAN_KARDON_ONYX_STUDIO_9 -> listOf(
                SpeakerSection(hp, 50.0), SpeakerSection(hp, 50.0),
                SpeakerSection(pk, 85.0, 0.8, 3.5), SpeakerSection(pk, 650.0, 0.9, -1.0),
                SpeakerSection(pk, 3200.0, 1.0, 1.0), SpeakerSection(hs, 8000.0, 0.7, 1.5),
            )
            HARMAN_KARDON_AURA_STUDIO_4 -> listOf(
                SpeakerSection(hp, 45.0), SpeakerSection(hp, 45.0),
                SpeakerSection(pk, 70.0, 0.8, 4.5), SpeakerSection(pk, 600.0, 0.9, -1.5),
                SpeakerSection(pk, 2800.0, 1.0, 1.0), SpeakerSection(hs, 9000.0, 0.7, 1.5),
            )
            MARSHALL_WOBURN_3 -> listOf(
                SpeakerSection(hp, 35.0), SpeakerSection(hp, 35.0),
                SpeakerSection(ls, 80.0, 0.7, 3.0), SpeakerSection(pk, 500.0, 0.9, -1.0),
                SpeakerSection(pk, 2500.0, 1.0, 1.5), SpeakerSection(hs, 8000.0, 0.7, 1.0),
            )
            BOSE_SOUNDLINK_FLEX -> listOf(
                SpeakerSection(hp, 70.0), SpeakerSection(hp, 70.0),
                SpeakerSection(pk, 120.0, 0.9, 3.0), SpeakerSection(pk, 600.0, 1.0, -1.0),
                SpeakerSection(pk, 3500.0, 1.0, 1.0), SpeakerSection(lp, 17000.0),
            )
            BOSE_SOUNDLINK_MAX -> listOf(
                SpeakerSection(hp, 45.0), SpeakerSection(hp, 45.0),
                SpeakerSection(ls, 90.0, 0.7, 4.0), SpeakerSection(pk, 400.0, 0.8, -1.0),
                SpeakerSection(pk, 3000.0, 1.0, 1.0), SpeakerSection(hs, 9000.0, 0.7, 1.0),
            )
            SONOS_MOVE_2 -> listOf(
                SpeakerSection(hp, 50.0), SpeakerSection(hp, 50.0),
                SpeakerSection(pk, 100.0, 0.9, 3.0), SpeakerSection(pk, 700.0, 1.0, -1.0),
                SpeakerSection(pk, 4500.0, 1.0, 0.5), SpeakerSection(hs, 9000.0, 0.7, 0.5),
            )
            BANG_OLUFSEN_BEOSOUND_A5 -> listOf(
                SpeakerSection(hp, 45.0), SpeakerSection(hp, 45.0),
                SpeakerSection(pk, 80.0, 0.8, 3.0), SpeakerSection(pk, 1500.0, 0.7, -1.0),
                SpeakerSection(hs, 8000.0, 0.7, -1.0),
            )
            ULTIMATE_EARS_HYPERBOOM -> listOf(
                SpeakerSection(hp, 45.0), SpeakerSection(hp, 45.0),
                SpeakerSection(ls, 85.0, 0.7, 5.0), SpeakerSection(pk, 800.0, 0.8, -1.5),
                SpeakerSection(hs, 7000.0, 0.7, 2.0),
            )
            JBL_AUTHENTICS_500 -> listOf(
                SpeakerSection(hp, 40.0), SpeakerSection(hp, 40.0),
                SpeakerSection(ls, 80.0, 0.7, 2.5), SpeakerSection(pk, 700.0, 1.0, -1.0),
                SpeakerSection(pk, 3500.0, 1.0, 1.0), SpeakerSection(hs, 9000.0, 0.7, 1.5),
            )
            CUSTOM -> {
                val s = size.toDouble().coerceIn(0.0, 1.0)
                // El corte de graves baja de 260 Hz (muy pequeña) a 35 Hz (muy grande); los agudos abren de 10 a 20 kHz.
                val low = 260.0 * Math.pow(35.0 / 260.0, s)
                val high = 10000.0 * Math.pow(2.0, s)
                listOf(
                    SpeakerSection(hp, low, 0.85),
                    SpeakerSection(ls, 100.0, 0.7, 5.0 * s),
                    SpeakerSection(pk, 1800.0, 0.9, 4.0 * (1.0 - s)),
                    SpeakerSection(lp, high),
                )
            }
        }
    }

    /** Ancho estéreo (0 mono, 1 sin cambio, más de 1 amplía). Para [CUSTOM] depende de [size]. */
    internal fun width(size: Float = 0.5f): Double =
        if (this == CUSTOM) 0.15 + 1.1 * size.toDouble().coerceIn(0.0, 1.0) else widthFactor
}

/** Ajustes del emulador de bocinas. Son generales; solo el interruptor de activación es por dispositivo de salida. */
data class SpeakerEmulatorSettings(
    val profile: SpeakerProfile = SpeakerProfile.JBL_FLIP_7,
    /** Cuánto se nota la bocina emulada: 0 = audio original, 1 = bocina completa. */
    val amount: Float = 1f,
    /** Tamaño de la bocina personalizada: 0 muy pequeña, 1 muy grande (solo con [SpeakerProfile.CUSTOM]). */
    val size: Float = 0.5f,
    /** Refuerzo o recorte de graves sobre la bocina elegida, en decibelios. */
    val bassDb: Float = 0f,
    /** Refuerzo o recorte de agudos sobre la bocina elegida, en decibelios. */
    val trebleDb: Float = 0f,
    /** Ajuste del ancho estéreo: 0 = el de la bocina, positivo ensancha, negativo estrecha (de -1 a 1). */
    val widthAdjust: Float = 0f,
    /** Nivel de salida en decibelios (-12 a 6). */
    val levelDb: Float = 0f,
) {
    fun coerced(): SpeakerEmulatorSettings =
        copy(
            amount = amount.finiteOr(1f).coerceIn(0f, 1f),
            size = size.finiteOr(0.5f).coerceIn(0f, 1f),
            bassDb = bassDb.finiteOr(0f).coerceIn(-9f, 9f),
            trebleDb = trebleDb.finiteOr(0f).coerceIn(-9f, 9f),
            widthAdjust = widthAdjust.finiteOr(0f).coerceIn(-1f, 1f),
            levelDb = levelDb.finiteOr(0f).coerceIn(-12f, 6f),
        )

    /** Texto compacto "clave=valor;..." para guardarlo en una sola preferencia. */
    fun toStorage(): String =
        listOf(
            "profile=${profile.name}",
            "amount=$amount",
            "size=$size",
            "bass=$bassDb",
            "treble=$trebleDb",
            "width=$widthAdjust",
            "level=$levelDb",
        ).joinToString(";")

    companion object {
        /** Lee el texto de [toStorage]; lo que falte o esté mal escrito toma el valor por defecto. */
        fun fromStorage(text: String?, base: SpeakerEmulatorSettings = SpeakerEmulatorSettings()): SpeakerEmulatorSettings {
            if (text.isNullOrBlank()) return base
            val map = text.split(';').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
            }.toMap()
            fun float(key: String, default: Float) = map[key]?.toFloatOrNull() ?: default
            return SpeakerEmulatorSettings(
                profile = map["profile"]?.let { v -> SpeakerProfile.entries.firstOrNull { it.name == v } } ?: base.profile,
                amount = float("amount", base.amount),
                size = float("size", base.size),
                bassDb = float("bass", base.bassDb),
                trebleDb = float("treble", base.trebleDb),
                widthAdjust = float("width", base.widthAdjust),
                levelDb = float("level", base.levelDb),
            ).coerced()
        }
    }
}

private fun Float.finiteOr(default: Float): Float = if (isNaN() || isInfinite()) default else this

package com.metrolist.desktop.features

import com.metrolist.desktop.audio.WindowsDeviceProfileManager
import com.metrolist.desktop.windows.WindowsNativeBridge
import kotlinx.serialization.Serializable

@Serializable
data class DesktopPersonalRadioConfig(
    val enabled: Boolean = false,
    val speakEveryNSongs: Int = 3,
    val rate: Float = 1.0f,
    val volumePercent: Int = 95,
    val duckMusicVolume: Float = 0.28f,
    val includeTimeOfDay: Boolean = true,
    val includeDaySummary: Boolean = true,
)

// Radio personal, programas del locutor, radio de rankings y resumen hablado usando SAPI5 TTS en Windows.
object DesktopPersonalRadioEngine {
    fun buildTransitionScript(
        previousTitle: String?,
        nextTitle: String,
        nextArtist: String,
    ): String {
        val prevPart = if (!previousTitle.isNullOrBlank()) "Acabas de escuchar $previousTitle. " else ""
        val artistPart = if (nextArtist.isNotBlank()) " de $nextArtist" else ""
        return "${prevPart}A continuación suena $nextTitle$artistPart."
    }

    fun buildRankingCountdownScript(topTracks: List<Pair<String, String>>): String {
        if (topTracks.isEmpty()) return "Todavía no hay suficientes reproducciones para tu ranking."
        val sb = StringBuilder("Este es tu programa de rankings en miliMusic. ")
        topTracks.take(10).reversed().forEachIndexed { idx, (title, artist) ->
            val rank = topTracks.take(10).size - idx
            sb.append("En el puesto número $rank: $title de $artist. ")
        }
        return sb.toString().trim()
    }

    fun buildDaySummaryScript(songsPlayed: Int, minutesPlayed: Int, topArtist: String?): String {
        val artistText = if (!topArtist.isNullOrBlank()) " Tu artista más escuchado fue $topArtist." else ""
        return "Resumen de tu día musical: escuchaste $songsPlayed canciones durante $minutesPlayed minutos.$artistText"
    }

    fun speakIfAllowed(
        bridge: WindowsNativeBridge,
        deviceProfiles: WindowsDeviceProfileManager,
        config: DesktopPersonalRadioConfig,
        script: String,
    ): Boolean {
        if (!config.enabled || script.isBlank()) return false
        if (!deviceProfiles.isLocutorAllowedForCurrentOutput()) return false
        val activeBinding = deviceProfiles.resolveActiveBinding()
        val effectiveRate = activeBinding?.locutorRate ?: config.rate
        return bridge.speakTts(script, rate = effectiveRate, volumePercent = config.volumePercent)
    }
}

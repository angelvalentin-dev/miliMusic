package com.metrolist.desktop.features

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.util.UUID
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.PI
import kotlin.math.sin

// Controlador de repetición A-B y retroceso por frase.
class DesktopAbRepeat {
    var pointAMs: Long? = null
        private set
    var pointBMs: Long? = null
        private set

    fun setPointA(ms: Long) {
        pointAMs = ms.coerceAtLeast(0L)
        val b = pointBMs
        if (b != null && b <= pointAMs!!) pointBMs = null
    }

    fun setPointB(ms: Long) {
        val a = pointAMs ?: return
        if (ms > a + 500L) pointBMs = ms
    }

    fun clear() {
        pointAMs = null
        pointBMs = null
    }

    fun isActive(): Boolean = pointAMs != null && pointBMs != null

    fun shouldLoopBack(currentMs: Long): Boolean {
        val b = pointBMs ?: return false
        return pointAMs != null && currentMs >= b
    }
}

@Serializable
private data class HearingCareState(
    val dateIso: String = LocalDate.now().toString(),
    val totalSecondsToday: Long = 0L,
    val highVolumeSecondsToday: Long = 0L,
    val dailyLimitMinutes: Int = 120,
)

// Seguimiento de cuidado auditivo y síntesis de tonos puros para prueba de audición por frecuencias.
class DesktopHearingCareTracker(private val storageFile: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private var state = HearingCareState()

    init {
        if (storageFile.exists()) {
            runCatching { state = json.decodeFromString<HearingCareState>(storageFile.readText()) }
        }
        rollDayIfNeeded()
    }

    fun addListeningSeconds(seconds: Long, volumeFraction: Float) {
        rollDayIfNeeded()
        val addHigh = if (volumeFraction >= 0.75f) seconds else 0L
        state = state.copy(
            totalSecondsToday = state.totalSecondsToday + seconds.coerceAtLeast(0L),
            highVolumeSecondsToday = state.highVolumeSecondsToday + addHigh,
        )
        save()
    }

    fun dailyMinutes(): Int = (state.totalSecondsToday / 60L).toInt()
    fun highVolumeMinutes(): Int = (state.highVolumeSecondsToday / 60L).toInt()

    fun isWarningActive(): Boolean =
        highVolumeMinutes() >= 45 || dailyMinutes() >= state.dailyLimitMinutes

    fun setDailyLimitMinutes(minutes: Int) {
        state = state.copy(dailyLimitMinutes = minutes.coerceIn(15, 480))
        save()
    }

    private fun rollDayIfNeeded() {
        val today = LocalDate.now().toString()
        if (state.dateIso != today) {
            state = state.copy(dateIso = today, totalSecondsToday = 0L, highVolumeSecondsToday = 0L)
        }
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(state))
        }
    }

    companion object {
        val TEST_FREQUENCIES_HZ = listOf(250, 500, 1000, 2000, 4000, 8000, 12000)

        fun playHearingTestToneAsync(freqHz: Int, ear: String = "both", volume: Float = 0.25f) {
            Thread({
                runCatching {
                    val sr = 44100
                    val frames = sr / 2
                    val bytes = ByteArray(frames * 4)
                    val amp = volume.coerceIn(0.02f, 0.5f) * Short.MAX_VALUE
                    for (i in 0 until frames) {
                        val s = (sin(2.0 * PI * freqHz * i / sr) * amp).toInt().toShort()
                        val l = if (ear == "right") 0 else s.toInt()
                        val r = if (ear == "left") 0 else s.toInt()
                        bytes[i * 4] = (l and 0xFF).toByte()
                        bytes[i * 4 + 1] = ((l ushr 8) and 0xFF).toByte()
                        bytes[i * 4 + 2] = (r and 0xFF).toByte()
                        bytes[i * 4 + 3] = ((r ushr 8) and 0xFF).toByte()
                    }
                    val fmt = AudioFormat(sr.toFloat(), 16, 2, true, false)
                    val line = AudioSystem.getLine(DataLine.Info(SourceDataLine::class.java, fmt)) as SourceDataLine
                    line.open(fmt)
                    line.start()
                    line.write(bytes, 0, bytes.size)
                    line.drain()
                    line.stop()
                    line.close()
                }
            }, "miliMusic-hearing-tone").apply { isDaemon = true }.start()
        }
    }
}

@Serializable
data class SongBookmark(val id: String, val songId: String, val title: String, val positionMs: Long)

@Serializable
data class SavedQueueItem(val id: String, val name: String, val songIds: List<String>, val savedAtMs: Long)

@Serializable
data class MusicDiaryEntry(val id: String, val songId: String, val note: String, val createdAtMs: Long)

@Serializable
data class TimeCapsuleItem(val id: String, val title: String, val songIds: List<String>, val unlockAtEpochMs: Long)

@Serializable
data class DedicationItem(val id: String, val recipient: String, val songTitle: String, val message: String, val createdAtMs: Long)

@Serializable
data class PlaylistFolderItem(val id: String, val name: String, val playlistIds: List<String>)

@Serializable
data class ScheduledDownloadRule(val id: String, val playlistId: String, val hourOfDay: Int, val wifiOnly: Boolean = true, val enabled: Boolean = true)

@Serializable
data class DesktopProductivityState(
    val bookmarks: List<SongBookmark> = emptyList(),
    val savedQueues: List<SavedQueueItem> = emptyList(),
    val diaryEntries: List<MusicDiaryEntry> = emptyList(),
    val timeCapsules: List<TimeCapsuleItem> = emptyList(),
    val dedications: List<DedicationItem> = emptyList(),
    val playlistFolders: List<PlaylistFolderItem> = emptyList(),
    val scheduledDownloads: List<ScheduledDownloadRule> = emptyList(),
    val studyFocusMinutes: Int = 25,
    val studyBreakMinutes: Int = 5,
    val phraseRewindSeconds: Int = 8,
    val releaseAlertsEnabled: Boolean = true,
    val appSoundsEnabled: Boolean = false,
    val performanceLowRamMode: Boolean = false,
    val deskClock24h: Boolean = true,
    val miniFloatingWindowEnabled: Boolean = false,
)

// Almacén unificado para marcadores, colas guardadas, diario musical, cápsula del tiempo, dedicatorias, carpetas y estudio.
class DesktopProductivityStore(private val storageFile: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _state = MutableStateFlow(DesktopProductivityState())
    val state: StateFlow<DesktopProductivityState> = _state.asStateFlow()

    init {
        if (storageFile.exists()) {
            runCatching { _state.value = json.decodeFromString<DesktopProductivityState>(storageFile.readText()) }
        }
    }

    fun update(transform: (DesktopProductivityState) -> DesktopProductivityState) {
        _state.value = transform(_state.value)
        save()
    }

    fun addBookmark(songId: String, title: String, positionMs: Long) = update {
        it.copy(bookmarks = listOf(SongBookmark(UUID.randomUUID().toString(), songId, title, positionMs)) + it.bookmarks)
    }

    fun removeBookmark(id: String) = update { it.copy(bookmarks = it.bookmarks.filterNot { b -> b.id == id }) }

    fun saveQueue(name: String, songIds: List<String>) = update {
        it.copy(savedQueues = listOf(SavedQueueItem(UUID.randomUUID().toString(), name, songIds, System.currentTimeMillis())) + it.savedQueues)
    }

    fun addDiaryEntry(songId: String, note: String) = update {
        it.copy(diaryEntries = listOf(MusicDiaryEntry(UUID.randomUUID().toString(), songId, note, System.currentTimeMillis())) + it.diaryEntries)
    }

    fun addTimeCapsule(title: String, songIds: List<String>, unlockAtEpochMs: Long) = update {
        it.copy(timeCapsules = listOf(TimeCapsuleItem(UUID.randomUUID().toString(), title, songIds, unlockAtEpochMs)) + it.timeCapsules)
    }

    fun addDedication(recipient: String, songTitle: String, message: String) = update {
        it.copy(dedications = listOf(DedicationItem(UUID.randomUUID().toString(), recipient, songTitle, message, System.currentTimeMillis())) + it.dedications)
    }

    fun addPlaylistFolder(name: String, playlistIds: List<String>) = update {
        it.copy(playlistFolders = it.playlistFolders + PlaylistFolderItem(UUID.randomUUID().toString(), name, playlistIds))
    }

    fun addScheduledDownload(playlistId: String, hourOfDay: Int, wifiOnly: Boolean = true) = update {
        it.copy(scheduledDownloads = it.scheduledDownloads + ScheduledDownloadRule(UUID.randomUUID().toString(), playlistId, hourOfDay, wifiOnly))
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(_state.value))
        }
    }
}

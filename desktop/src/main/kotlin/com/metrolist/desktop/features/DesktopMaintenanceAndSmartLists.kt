package com.metrolist.desktop.features

import com.metrolist.desktop.db.DesktopSong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.Normalizer

data class DuplicateSongGroup(
    val key: String,
    val songs: List<DesktopSong>,
)

object DesktopDuplicateFinder {
    fun findDuplicates(songs: List<DesktopSong>): List<DuplicateSongGroup> {
        val grouped = songs.groupBy { song ->
            val t = normalize(song.title)
            val a = normalize(song.artists.joinToString(" ") { it.name })
            "$t::$a"
        }
        return grouped.entries
            .filter { it.value.size > 1 }
            .map { DuplicateSongGroup(it.key, it.value) }
    }

    private fun normalize(s: String): String {
        val d = Normalizer.normalize(s.lowercase().trim(), Normalizer.Form.NFD)
        return d.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "").replace(Regex("\\s+"), " ")
    }
}

@Serializable
data class RecycledItem(
    val itemType: String,
    val itemId: String,
    val label: String,
    val payloadJson: String,
    val deletedAtMs: Long = System.currentTimeMillis(),
)

// Papelera de reciclaje con restauración y purga automática de elementos vencidos.
class DesktopRecycleBin(private val storageFile: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _items = MutableStateFlow<List<RecycledItem>>(emptyList())
    val items: StateFlow<List<RecycledItem>> = _items.asStateFlow()

    init {
        if (storageFile.exists()) {
            runCatching { _items.value = json.decodeFromString<List<RecycledItem>>(storageFile.readText()) }
        }
    }

    fun moveToTrash(itemType: String, itemId: String, label: String, payloadJson: String) {
        val item = RecycledItem(itemType, itemId, label, payloadJson)
        _items.value = listOf(item) + _items.value.filterNot { it.itemId == itemId && it.itemType == itemType }
        save()
    }

    fun restore(itemId: String): RecycledItem? {
        val found = _items.value.firstOrNull { it.itemId == itemId } ?: return null
        _items.value = _items.value.filterNot { it.itemId == itemId }
        save()
        return found
    }

    fun purgeOlderThan(maxAgeDays: Int = 30) {
        val cutoff = System.currentTimeMillis() - maxAgeDays * 86_400_000L
        _items.value = _items.value.filter { it.deletedAtMs >= cutoff }
        save()
    }

    fun empty() {
        _items.value = emptyList()
        save()
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(_items.value))
        }
    }
}

@Serializable
data class SettingsHistoryEntry(
    val key: String,
    val oldValue: String,
    val newValue: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

class DesktopSettingsHistory(private val storageFile: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val _entries = MutableStateFlow<List<SettingsHistoryEntry>>(emptyList())
    val entries: StateFlow<List<SettingsHistoryEntry>> = _entries.asStateFlow()

    init {
        if (storageFile.exists()) {
            runCatching { _entries.value = json.decodeFromString<List<SettingsHistoryEntry>>(storageFile.readText()) }
        }
    }

    fun recordChange(key: String, oldValue: String, newValue: String) {
        if (oldValue == newValue) return
        _entries.value = (listOf(SettingsHistoryEntry(key, oldValue, newValue)) + _entries.value).take(200)
        save()
    }

    fun clear() {
        _entries.value = emptyList()
        save()
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(_entries.value))
        }
    }
}

// Aprendizaje de saltos tempranos para bajar prioridad de canciones omitidas con frecuencia.
class DesktopSkipLearning(private val storageFile: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val skipCounts = mutableMapOf<String, Int>()

    init {
        if (storageFile.exists()) {
            runCatching { skipCounts.putAll(json.decodeFromString<Map<String, Int>>(storageFile.readText())) }
        }
    }

    fun recordEarlySkip(songId: String) {
        skipCounts[songId] = (skipCounts[songId] ?: 0) + 1
        save()
    }

    fun shouldDeprioritize(songId: String, threshold: Int = 3): Boolean =
        (skipCounts[songId] ?: 0) >= threshold

    fun clear() {
        skipCounts.clear()
        save()
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(skipCounts.toMap()))
        }
    }
}

data class DesktopSmartList(
    val id: String,
    val title: String,
    val description: String,
    val songs: List<DesktopSong>,
)

object DesktopSmartListsEngine {
    fun buildSmartLists(songs: List<DesktopSong>): List<DesktopSmartList> {
        val mostPlayed = songs.sortedByDescending { it.totalPlayTime }.take(50)
        val favorites = songs.filter { it.liked }.sortedByDescending { it.totalPlayTime }
        val forgotten = songs.filter { it.totalPlayTime in 1L..60_000L }.take(50)
        val downloaded = songs.filter { it.isDownloaded }
        return listOf(
            DesktopSmartList("most_played", "Más escuchadas", "Ranking por tiempo total de reproducción.", mostPlayed),
            DesktopSmartList("favorites_mix", "Favoritas destacadas", "Tus canciones con Me gusta ordenadas por afinidad.", favorites),
            DesktopSmartList("forgotten_gems", "Joyas olvidadas", "Canciones en tu biblioteca casi sin escuchar.", forgotten),
            DesktopSmartList("offline_ready", "Listas sin conexión", "Canciones descargadas localmente.", downloaded),
        )
    }
}

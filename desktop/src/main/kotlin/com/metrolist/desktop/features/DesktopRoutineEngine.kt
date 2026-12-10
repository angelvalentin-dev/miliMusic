package com.metrolist.desktop.features

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalTime

@Serializable
sealed class DesktopRoutineCondition {
    @Serializable
    @SerialName("time_range")
    data class TimeRange(val startMinute: Int, val endMinute: Int) : DesktopRoutineCondition()

    @Serializable
    @SerialName("wifi")
    data class WifiSsid(val ssid: String) : DesktopRoutineCondition()

    @Serializable
    @SerialName("audio_device")
    data class AudioDeviceKey(val deviceKey: String) : DesktopRoutineCondition()

    @Serializable
    @SerialName("foreground_app")
    data class ForegroundApp(val processName: String) : DesktopRoutineCondition()

    @Serializable
    @SerialName("manual")
    data object ManualOnly : DesktopRoutineCondition()
}

@Serializable
sealed class DesktopRoutineAction {
    @Serializable
    @SerialName("set_eq")
    data class SetEqPreset(val presetName: String) : DesktopRoutineAction()

    @Serializable
    @SerialName("set_spatial8d")
    data class EnableSpatial8D(val enabled: Boolean) : DesktopRoutineAction()

    @Serializable
    @SerialName("set_night_mode")
    data class SetNightMode(val enabled: Boolean) : DesktopRoutineAction()

    @Serializable
    @SerialName("set_volume")
    data class SetVolume(val volume: Float) : DesktopRoutineAction()

    @Serializable
    @SerialName("play_playlist")
    data class PlayPlaylist(val playlistId: String) : DesktopRoutineAction()

    @Serializable
    @SerialName("switch_profile")
    data class SwitchProfile(val profileId: String) : DesktopRoutineAction()
}

@Serializable
data class DesktopRoutine(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val conditions: List<DesktopRoutineCondition> = emptyList(),
    val actions: List<DesktopRoutineAction> = emptyList(),
)

data class DesktopRoutineContext(
    val now: LocalTime = LocalTime.now(),
    val wifiSsid: String = "",
    val foregroundProcess: String = "",
    val connectedDeviceKeys: Set<String> = emptySet(),
    val manualTriggerId: String? = null,
)

@Serializable
data class DesktopRoutineHistoryEntry(
    val routineId: String,
    val routineName: String,
    val triggeredAtMs: Long,
)

// Motor de rutinas de escritorio para horario, Wi-Fi, salida de audio, app activa Win32 y disparo manual.
class DesktopRoutineEngine(
    private val storageFile: File,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val _routines = MutableStateFlow<List<DesktopRoutine>>(emptyList())
    val routines: StateFlow<List<DesktopRoutine>> = _routines.asStateFlow()

    private val _history = MutableStateFlow<List<DesktopRoutineHistoryEntry>>(emptyList())
    private val activeMatchedIds = mutableSetOf<String>()
    val history: StateFlow<List<DesktopRoutineHistoryEntry>> = _history.asStateFlow()

    init {
        load()
    }

    fun saveRoutine(routine: DesktopRoutine) {
        val updated = _routines.value.filterNot { it.id == routine.id } + routine
        _routines.value = updated
        save()
    }

    fun deleteRoutine(id: String) {
        _routines.value = _routines.value.filterNot { it.id == id }
        save()
    }

    fun setRoutineEnabled(id: String, enabled: Boolean) {
        _routines.value = _routines.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        save()
    }

    fun evaluate(context: DesktopRoutineContext): List<DesktopRoutine> {
        val nowMin = context.now.hour * 60 + context.now.minute
        return _routines.value.filter { routine ->
            if (!routine.enabled || routine.conditions.isEmpty()) return@filter false
            routine.conditions.all { cond -> matchesCondition(cond, routine.id, nowMin, context) }
        }
    }

    // Evalúa rutinas por flanco de subida para no repetir el mismo disparo mientras la condición sigue activa.
    fun evaluateEdgeTriggered(context: DesktopRoutineContext): List<DesktopRoutine> {
        val matched = evaluate(context)
        val nonManualMatchedIds = matched
            .filter { r -> r.conditions.none { it is DesktopRoutineCondition.ManualOnly } }
            .map { it.id }
            .toSet()
        val newlyTriggered = matched.filter { r ->
            r.id == context.manualTriggerId || r.id !in activeMatchedIds
        }
        activeMatchedIds.clear()
        activeMatchedIds.addAll(nonManualMatchedIds)
        return newlyTriggered
    }

    fun recordTrigger(routine: DesktopRoutine) {
        val entry = DesktopRoutineHistoryEntry(routine.id, routine.name, System.currentTimeMillis())
        _history.value = (listOf(entry) + _history.value).take(100)
    }

    private fun matchesCondition(
        cond: DesktopRoutineCondition,
        routineId: String,
        nowMin: Int,
        ctx: DesktopRoutineContext,
    ): Boolean = when (cond) {
        is DesktopRoutineCondition.TimeRange -> {
            if (cond.startMinute <= cond.endMinute) {
                nowMin in cond.startMinute..cond.endMinute
            } else {
                nowMin >= cond.startMinute || nowMin <= cond.endMinute
            }
        }
        is DesktopRoutineCondition.WifiSsid ->
            ctx.wifiSsid.equals(cond.ssid, ignoreCase = true)
        is DesktopRoutineCondition.AudioDeviceKey ->
            ctx.connectedDeviceKeys.any { it.equals(cond.deviceKey, ignoreCase = true) }
        is DesktopRoutineCondition.ForegroundApp ->
            ctx.foregroundProcess.equals(cond.processName, ignoreCase = true)
        is DesktopRoutineCondition.ManualOnly ->
            ctx.manualTriggerId == routineId
    }

    private fun load() {
        if (!storageFile.exists()) return
        runCatching {
            _routines.value = json.decodeFromString<List<DesktopRoutine>>(storageFile.readText())
        }
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(_routines.value))
        }
    }
}

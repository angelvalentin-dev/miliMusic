package com.metrolist.desktop.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

enum class DesktopOutputDeviceType {
    WIRED_OR_USB,
    BLUETOOTH,
    SPEAKER,
    OTHER,
}

@Serializable
data class DesktopOutputDevice(
    val key: String,
    val name: String,
    val type: DesktopOutputDeviceType,
    val isDefault: Boolean = false,
    val endpointId: String = "",
)

// Vinculación de un dispositivo de salida con su perfil de EQ, perfil de usuario y voz del locutor/asistente.
@Serializable
data class DesktopDeviceAudioBinding(
    val deviceKey: String,
    val deviceName: String,
    val eqProfileName: String? = null,
    val userProfileId: String? = null,
    val locutorEnabled: Boolean = true,
    val locutorVoice: String = "",
    val locutorRate: Float = 1.0f,
    val assistantVoiceEnabled: Boolean = true,
    val spatial8DEnabled: Boolean? = null,
)

@Serializable
private data class DeviceBindingsSnapshot(
    val manualEqProfile: String = "Flat",
    val bindings: List<DesktopDeviceAudioBinding> = emptyList(),
)

// Administra el registro de dispositivos de audio en perfiles y aplica la prioridad cable > Bluetooth > altavoz.
class WindowsDeviceProfileManager(
    private val storageFile: File,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val _bindings = MutableStateFlow<List<DesktopDeviceAudioBinding>>(emptyList())
    val bindings: StateFlow<List<DesktopDeviceAudioBinding>> = _bindings.asStateFlow()

    private val _connectedDevices = MutableStateFlow<List<DesktopOutputDevice>>(emptyList())
    val connectedDevices: StateFlow<List<DesktopOutputDevice>> = _connectedDevices.asStateFlow()

    private val _manualEqProfile = MutableStateFlow("Flat")
    val manualEqProfile: StateFlow<String> = _manualEqProfile.asStateFlow()

    init {
        load()
    }

    fun setManualEqProfile(profileName: String) {
        _manualEqProfile.value = profileName
        save()
    }

    fun updateConnectedDevices(devices: List<DesktopOutputDevice>) {
        _connectedDevices.value = devices
    }

    fun bindDevice(binding: DesktopDeviceAudioBinding) {
        val current = _bindings.value.filterNot { it.deviceKey == binding.deviceKey }
        _bindings.value = current + binding
        save()
    }

    fun unbindDevice(deviceKey: String) {
        _bindings.value = _bindings.value.filterNot { it.deviceKey == deviceKey }
        save()
    }

    fun bindingFor(deviceKey: String): DesktopDeviceAudioBinding? =
        _bindings.value.firstOrNull { it.deviceKey == deviceKey }

    // Prioridad: salida cable/USB con asignación -> Bluetooth concreto -> Bluetooth genérico -> altavoz -> manual.
    fun resolveActiveBinding(devices: List<DesktopOutputDevice> = _connectedDevices.value): DesktopDeviceAudioBinding? {
        val byKey = _bindings.value.associateBy { it.deviceKey }
        val wired = devices.firstOrNull { it.type == DesktopOutputDeviceType.WIRED_OR_USB && byKey.containsKey(it.key) }
        if (wired != null) return byKey[wired.key]

        val btSpecific = devices.firstOrNull { it.type == DesktopOutputDeviceType.BLUETOOTH && byKey.containsKey(it.key) }
        if (btSpecific != null) return byKey[btSpecific.key]

        if (devices.any { it.type == DesktopOutputDeviceType.BLUETOOTH } && byKey.containsKey(GENERIC_BLUETOOTH_KEY)) {
            return byKey[GENERIC_BLUETOOTH_KEY]
        }

        val speaker = devices.firstOrNull { it.type == DesktopOutputDeviceType.SPEAKER && byKey.containsKey(it.key) }
        if (speaker != null) return byKey[speaker.key]

        val defaultDev = devices.firstOrNull { it.isDefault && byKey.containsKey(it.key) }
        return defaultDev?.let { byKey[it.key] }
    }

    fun resolveActiveEqProfile(devices: List<DesktopOutputDevice> = _connectedDevices.value): String =
        resolveActiveBinding(devices)?.eqProfileName ?: _manualEqProfile.value

    fun isLocutorAllowedForCurrentOutput(devices: List<DesktopOutputDevice> = _connectedDevices.value): Boolean =
        resolveActiveBinding(devices)?.locutorEnabled ?: true

    private fun load() {
        if (!storageFile.exists()) return
        runCatching {
            val snap = json.decodeFromString<DeviceBindingsSnapshot>(storageFile.readText())
            _manualEqProfile.value = snap.manualEqProfile
            _bindings.value = snap.bindings
        }
    }

    private fun save() {
        runCatching {
            storageFile.parentFile?.mkdirs()
            val snap = DeviceBindingsSnapshot(
                manualEqProfile = _manualEqProfile.value,
                bindings = _bindings.value,
            )
            storageFile.writeText(json.encodeToString(snap))
        }
    }

    companion object {
        const val GENERIC_BLUETOOTH_KEY = "bt:*"
    }
}

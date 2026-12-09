package com.metrolist.desktop.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.AppPaths
import com.metrolist.desktop.audio.DesktopAudioDspConfig
import com.metrolist.desktop.audio.DesktopBinauralPreset
import com.metrolist.desktop.audio.DesktopDeviceAudioBinding
import com.metrolist.desktop.audio.DesktopEqPresets
import com.metrolist.desktop.features.DesktopAudioClipExporter
import com.metrolist.desktop.features.DesktopDuplicateFinder
import com.metrolist.desktop.features.DesktopHearingCareTracker
import com.metrolist.desktop.features.DesktopLinkedDevice
import com.metrolist.desktop.features.DesktopPersonalRadioEngine
import com.metrolist.desktop.features.DesktopQrGenerator
import com.metrolist.desktop.features.DesktopRoutine
import com.metrolist.desktop.features.DesktopRoutineAction
import com.metrolist.desktop.features.DesktopRoutineCondition
import com.metrolist.desktop.features.DesktopRoutineContext
import com.metrolist.desktop.features.DesktopSmartListsEngine
import com.metrolist.desktop.state.DesktopAppState
import com.metrolist.music.playback.audio.AmbientKind
import com.metrolist.music.playback.audio.AmbientScenes
import com.metrolist.music.playback.audio.HeadProfile
import com.metrolist.music.playback.audio.HeadProfileTest
import com.metrolist.music.playback.audio.Spatial8DMode
import com.metrolist.music.playback.audio.Spatial8DPreset
import com.metrolist.music.playback.audio.Spatial8DRoom
import com.metrolist.music.playback.audio.SpeakerProfile
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

@Composable
private fun ParityCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

@Composable
private fun ParitySwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// 1. Audio 3D (Resonance 8D-64D), Control Manual 3D, Emulador de bocinas, Efectos, Modo noche, Binaural y DJ Mix.
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Audio3DAndDspSettingsSection(appState: DesktopAppState) {
    val cfg by appState.dspConfig.collectAsState()
    val updateDsp: ((DesktopAudioDspConfig) -> DesktopAudioDspConfig) -> Unit = { fn ->
        appState.updateDspConfig(fn)
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ParityCard("Audio 3D / 8D / 16D / 24D / 32D (Resonance Audio)") {
            ParitySwitchRow(
                title = "Activar Audio 3D / 8D",
                subtitle = "Motor binaural Resonance Audio con ambisonics y sala acústica.",
                checked = cfg.spatial8DEnabled,
                onCheckedChange = { on -> updateDsp { it.copy(spatial8DEnabled = on) } },
            )
            ParitySwitchRow(
                title = "Comparar sin efectos (Bypass)",
                subtitle = if (cfg.compareBypass) "Sonando sin efectos DSP." else "Sonando con todos tus efectos activos.",
                checked = cfg.compareBypass,
                onCheckedChange = { on -> updateDsp { it.copy(compareBypass = on) } },
            )
            Text("Modo espacial", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Spatial8DMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cfg.spatial8D.mode == mode,
                        onClick = { updateDsp { it.copy(spatial8D = it.spatial8D.copy(mode = mode)) } },
                        label = { Text(mode.name) },
                    )
                }
            }
            Text("Preajustes rápidos 3D", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Spatial8DPreset.entries.take(8).forEach { preset ->
                    FilterChip(
                        selected = false,
                        onClick = { updateDsp { it.copy(spatial8DEnabled = true, spatial8D = preset.applyTo(it.spatial8D)) } },
                        label = { Text(preset.name.replace('_', ' ')) },
                    )
                }
            }
            Text("Velocidad de giro: ${"%.1f".format(cfg.spatial8D.secondsPerTurn)} s/vuelta", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = cfg.spatial8D.secondsPerTurn.coerceIn(2f, 30f),
                onValueChange = { v -> updateDsp { it.copy(spatial8D = it.spatial8D.copy(secondsPerTurn = v)) } },
                valueRange = 2f..30f,
            )
            Text("Sala acústica", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Spatial8DRoom.entries.forEach { room ->
                    FilterChip(
                        selected = cfg.spatial8D.reverbRoom == room,
                        onClick = { updateDsp { it.copy(spatial8D = it.spatial8D.copy(reverbRoom = room)) } },
                        label = { Text(room.name) },
                    )
                }
            }
            Text("Perfil de cabeza (con sonido guía)", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HeadProfile.entries.forEach { hp ->
                    FilterChip(
                        selected = cfg.spatial8D.headProfile == hp,
                        onClick = { updateDsp { it.copy(spatial8D = it.spatial8D.copy(headProfile = hp)) } },
                        label = { Text(hp.label) },
                    )
                }
            }
            OutlinedButton(onClick = { HeadProfileTest.playAsync(cfg.spatial8D.headProfile) }) {
                Text("Probar sonido guía (${cfg.spatial8D.headProfile.label})")
            }
        }

        ParityCard("Control manual de posición 3D (alternativa de escritorio)") {
            ParitySwitchRow(
                title = "Activar posicionamiento 3D manual",
                subtitle = "Mueve la fuente sonora a izquierda/derecha, altura y distancia sin sensor de inclinación.",
                checked = cfg.manual3D.enabled,
                onCheckedChange = { on -> updateDsp { it.copy(manual3D = it.manual3D.copy(enabled = on)) } },
            )
            Text("Azimut (Izquierda -90° a Derecha +90°): ${cfg.manual3D.azimuthDeg.roundToInt()}°", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = cfg.manual3D.azimuthDeg,
                onValueChange = { v -> updateDsp { it.copy(manual3D = it.manual3D.copy(azimuthDeg = v)) } },
                valueRange = -90f..90f,
            )
            Text("Distancia virtual: ${"%.2f".format(cfg.manual3D.distance)} m", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = cfg.manual3D.distance,
                onValueChange = { v -> updateDsp { it.copy(manual3D = it.manual3D.copy(distance = v)) } },
                valueRange = 0.5f..3.5f,
            )
        }

        ParityCard("Emulador de bocinas (18 modelos reales)") {
            ParitySwitchRow(
                title = "Activar emulador de bocinas",
                subtitle = "Aplica la curva acústica y respuesta en frecuencia del modelo elegido.",
                checked = cfg.speakerEmulatorEnabled,
                onCheckedChange = { on -> updateDsp { it.copy(speakerEmulatorEnabled = on) } },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SpeakerProfile.entries.forEach { sp ->
                    FilterChip(
                        selected = cfg.speakerEmulator.profile == sp,
                        onClick = { updateDsp { it.copy(speakerEmulatorEnabled = true, speakerEmulator = it.speakerEmulator.copy(profile = sp)) } },
                        label = { Text(sp.name.replace('_', ' ')) },
                    )
                }
            }
        }

        ParityCard("Efectos DSP, Modo noche, Karaoke, Escenas de ambiente y Binaural") {
            ParitySwitchRow("Refuerzo de graves", checked = cfg.audioEffects.bassEnabled) { on ->
                updateDsp { it.copy(audioEffects = it.audioEffects.copy(bassEnabled = on)) }
            }
            ParitySwitchRow("Ampliación estéreo (Widener)", checked = cfg.audioEffects.widenerEnabled) { on ->
                updateDsp { it.copy(audioEffects = it.audioEffects.copy(widenerEnabled = on)) }
            }
            ParitySwitchRow("Crossfeed para audífonos", checked = cfg.audioEffects.crossfeedEnabled) { on ->
                updateDsp { it.copy(audioEffects = it.audioEffects.copy(crossfeedEnabled = on)) }
            }
            ParitySwitchRow("Compresor dinámico", checked = cfg.audioEffects.compressorEnabled) { on ->
                updateDsp { it.copy(audioEffects = it.audioEffects.copy(compressorEnabled = on)) }
            }
            ParitySwitchRow("Reverberación", checked = cfg.audioEffects.reverbEnabled) { on ->
                updateDsp { it.copy(audioEffects = it.audioEffects.copy(reverbEnabled = on)) }
            }
            ParitySwitchRow("Modo noche (suaviza picos y graves)", checked = cfg.nightModeEnabled) { on ->
                updateDsp { it.copy(nightModeEnabled = on) }
            }
            ParitySwitchRow("Modo Karaoke (reduce voz central)", checked = cfg.karaokeEnabled) { on ->
                updateDsp { it.copy(karaokeEnabled = on) }
            }
            ParitySwitchRow("Tonos binaurales (${cfg.binaural.preset.label})", checked = cfg.binaural.enabled) { on ->
                updateDsp { it.copy(binaural = it.binaural.copy(enabled = on)) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DesktopBinauralPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = cfg.binaural.preset == preset,
                        onClick = { updateDsp { it.copy(binaural = it.binaural.copy(enabled = true, preset = preset)) } },
                        label = { Text(preset.name) },
                    )
                }
            }
            Text("Escenas de ambiente (8D + fondo)", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = cfg.ambientScene == null,
                    onClick = { updateDsp { it.copy(ambientScene = null) } },
                    label = { Text("Sin escena") },
                )
                AmbientScenes.all.forEach { sc ->
                    FilterChip(
                        selected = cfg.ambientScene?.id == sc.id,
                        onClick = { updateDsp { it.copy(ambientScene = sc, ambientSceneVolume = sc.volume / 100f) } },
                        label = { Text(sc.title) },
                    )
                }
            }
            Text("Ruido ambiental puro", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = cfg.ambientNoiseKind == null,
                    onClick = { updateDsp { it.copy(ambientNoiseKind = null) } },
                    label = { Text("Apagado") },
                )
                AmbientKind.entries.forEach { k ->
                    FilterChip(
                        selected = cfg.ambientNoiseKind == k,
                        onClick = { updateDsp { it.copy(ambientNoiseKind = k) } },
                        label = { Text(k.name) },
                    )
                }
            }
        }
    }
}

// 2. Perfiles independientes y Registro de dispositivos de audio en perfiles (WASAPI Core Audio).
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilesAndDevicesSettingsSection(appState: DesktopAppState) {
    val profiles by appState.profileManager.profiles.collectAsState()
    val activeProfile by appState.profileManager.activeProfile.collectAsState()
    val connectedDevices by appState.deviceProfileManager.connectedDevices.collectAsState()
    val bindings by appState.deviceProfileManager.bindings.collectAsState()

    var newProfileName by remember { mutableStateOf("") }
    var selectedEqForDevice by remember { mutableStateOf("Flat") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ParityCard("Perfiles independientes") {
            Text("Perfil activo: ${activeProfile.name}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newProfileName,
                    onValueChange = { newProfileName = it },
                    label = { Text("Nombre del nuevo perfil") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = {
                    val created = appState.profileManager.createProfile(newProfileName)
                    newProfileName = ""
                    appState.showStatus("Perfil '${created.name}' creado")
                }) { Text("Crear") }
            }
            profiles.forEach { profile ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        if (profile.id == activeProfile.id) "${profile.name} (Activo)" else profile.name,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (profile.id != activeProfile.id) {
                            OutlinedButton(onClick = {
                                if (appState.profileManager.switchProfile(profile.id)) {
                                    appState.showStatus("Cambiado al perfil ${profile.name}")
                                }
                            }) { Text("Activar") }
                        }
                        OutlinedButton(onClick = {
                            val out = File(AppPaths.defaultDownloadsDir, "${profile.name}.miliprofile")
                            if (appState.profileManager.exportProfile(profile.id, out)) {
                                appState.showStatus("Perfil exportado a ${out.name}")
                            }
                        }) { Text("Exportar") }
                        if (profiles.size > 1) {
                            OutlinedButton(onClick = {
                                appState.profileManager.deleteProfile(profile.id)
                                appState.showStatus("Perfil eliminado")
                            }) { Text("Eliminar") }
                        }
                    }
                }
            }
        }

        ParityCard("Registro de dispositivos de audio en perfiles (WASAPI)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    appState.refreshAudioDevices()
                    appState.showStatus("Dispositivos de salida actualizados")
                }) { Text("Detectar dispositivos Windows") }
            }
            Text("Preajuste de EQ a vincular:", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DesktopEqPresets.presets.keys.forEach { preset ->
                    FilterChip(
                        selected = selectedEqForDevice == preset,
                        onClick = { selectedEqForDevice = preset },
                        label = { Text(preset) },
                    )
                }
            }
            HorizontalDivider()
            if (connectedDevices.isEmpty()) {
                Text("No se detectaron salidas activas todavía. Pulsa Detectar dispositivos Windows.", style = MaterialTheme.typography.bodySmall)
            } else {
                connectedDevices.forEach { dev ->
                    val existing = bindings.firstOrNull { it.deviceKey == dev.key }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${dev.name} (${dev.type.name})", fontWeight = FontWeight.Medium)
                            Text(
                                if (existing != null) "Vinculado: EQ ${existing.eqProfileName ?: "Manual"} • Locutor: ${if (existing.locutorEnabled) "Sí" else "No"}"
                                else "Sin perfil asignado",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = {
                                appState.deviceProfileManager.bindDevice(
                                    DesktopDeviceAudioBinding(
                                        deviceKey = dev.key,
                                        deviceName = dev.name,
                                        eqProfileName = selectedEqForDevice,
                                        userProfileId = activeProfile.id,
                                        locutorEnabled = existing?.locutorEnabled ?: true,
                                    ),
                                )
                                appState.applyActiveDeviceProfile()
                                appState.showStatus("Dispositivo ${dev.name} registrado con EQ $selectedEqForDevice")
                            }) { Text("Registrar") }
                            if (existing != null) {
                                OutlinedButton(onClick = {
                                    appState.deviceProfileManager.unbindDevice(dev.key)
                                    appState.applyActiveDeviceProfile()
                                    appState.showStatus("Vínculo eliminado de ${dev.name}")
                                }) { Text("Quitar") }
                            }
                        }
                    }
                }
            }
        }
    }
}

// 3. Rutinas de escritorio (Horario, Wi-Fi, Dispositivo de audio, App activa Win32 y Manual).
@Composable
fun RoutinesSettingsSection(appState: DesktopAppState) {
    val routines by appState.routineEngine.routines.collectAsState()
    val history by appState.routineEngine.history.collectAsState()
    var name by remember { mutableStateOf("") }
    var processName by remember { mutableStateOf("") }
    var wifiName by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ParityCard("Rutinas automáticas de escritorio") {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Nombre de la rutina") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = processName, onValueChange = { processName = it }, label = { Text("App en primer plano Win32 (ej. Code.exe, opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = wifiName, onValueChange = { wifiName = it }, label = { Text("Red Wi-Fi SSID (opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val conds = buildList {
                        if (processName.isNotBlank()) add(DesktopRoutineCondition.ForegroundApp(processName.trim()))
                        if (wifiName.isNotBlank()) add(DesktopRoutineCondition.WifiSsid(wifiName.trim()))
                        if (isEmpty()) add(DesktopRoutineCondition.ManualOnly)
                    }
                    val r = DesktopRoutine(
                        id = "r_${UUID.randomUUID().toString().take(8)}",
                        name = name.trim().ifBlank { "Rutina ${routines.size + 1}" },
                        enabled = true,
                        conditions = conds,
                        actions = listOf(DesktopRoutineAction.EnableSpatial8D(true)),
                    )
                    appState.routineEngine.saveRoutine(r)
                    name = ""; processName = ""; wifiName = ""
                    appState.showStatus("Rutina '${r.name}' guardada")
                }) { Text("Guardar rutina") }
                OutlinedButton(onClick = {
                    val ctx = DesktopRoutineContext(
                        wifiSsid = appState.windowsBridge.currentWifiSsid(),
                        foregroundProcess = appState.windowsBridge.foregroundProcessName(),
                        connectedDeviceKeys = appState.deviceProfileManager.connectedDevices.value.map { it.key }.toSet(),
                    )
                    val hits = appState.routineEngine.evaluate(ctx)
                    hits.forEach { appState.routineEngine.recordTrigger(it) }
                    appState.showStatus("Evaluación completada: ${hits.size} rutina(s) activa(s)")
                }) { Text("Evaluar ahora") }
            }
            routines.forEach { r ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(r.name, modifier = Modifier.weight(1f))
                    Switch(checked = r.enabled, onCheckedChange = { appState.routineEngine.setRoutineEnabled(r.id, it) })
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { appState.routineEngine.deleteRoutine(r.id) }) { Text("Borrar") }
                }
            }
            if (history.isNotEmpty()) {
                Text("Últimas activaciones: ${history.take(5).joinToString { it.routineName }}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// 4. Radio personal SAPI5, Asistente Lua y Conciencia ambiental por micrófono.
@Composable
fun RadioAssistantAwarenessSettingsSection(appState: DesktopAppState) {
    val radioCfg by appState.personalRadioConfig.collectAsState()
    val micRunning by appState.micAwareness.isRunning.collectAsState()
    var assistantInput by remember { mutableStateOf("") }
    var lastReply by remember { mutableStateOf("") }
    var transparencyOn by remember { mutableStateOf(appState.micAwareness.transparencyEnabled) }
    var hazardOn by remember { mutableStateOf(appState.micAwareness.hazardAlertEnabled) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ParityCard("Radio personal, Programas del locutor y Resumen del día (SAPI5 TTS)") {
            ParitySwitchRow(
                title = "Activar locutor entre canciones",
                subtitle = "Habla con SAPI5 nativo de Windows respetando la configuración por dispositivo.",
                checked = radioCfg.enabled,
                onCheckedChange = { on -> appState.updatePersonalRadioConfig { it.copy(enabled = on) } },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val song = appState.playbackState.value.currentSong
                    val script = DesktopPersonalRadioEngine.buildTransitionScript(
                        previousTitle = null,
                        nextTitle = song?.title ?: "tu música favorita",
                        nextArtist = song?.artists?.joinToString(", ") { it.name }.orEmpty(),
                    )
                    appState.windowsBridge.speakTts(script, rate = radioCfg.rate, volumePercent = radioCfg.volumePercent)
                    appState.showStatus("Locutor: $script")
                }) { Text("Probar locutor") }
                OutlinedButton(onClick = {
                    val top = appState.database.librarySongs().sortedByDescending { it.totalPlayTime }.take(5)
                        .map { it.title to it.artists.joinToString(", ") { a -> a.name } }
                    val script = DesktopPersonalRadioEngine.buildRankingCountdownScript(top)
                    appState.windowsBridge.speakTts(script, rate = radioCfg.rate, volumePercent = radioCfg.volumePercent)
                    appState.showStatus("Reproduciendo programa de rankings")
                }) { Text("Radio de rankings") }
            }
        }

        ParityCard("Asistente musical (LuaJ + comandos en español • Atajo Ctrl+Shift+M)") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = assistantInput,
                    onValueChange = { assistantInput = it },
                    label = { Text("Escribe comando (ej. 'activar audio 8d' o 'lua: ...')") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = {
                    val res = appState.luaAssistant.interpretCommand(assistantInput)
                    lastReply = res.reply
                    assistantInput = ""
                }) { Text("Ejecutar") }
            }
            if (lastReply.isNotBlank()) {
                Text("Respuesta: $lastReply", style = MaterialTheme.typography.bodySmall)
            }
        }

        ParityCard("Conciencia ambiental por micrófono (Transparencia y Alerta de peligro)") {
            ParitySwitchRow(
                title = "Modo Transparencia",
                subtitle = "Pasa el sonido del micrófono a tus audífonos en tiempo real.",
                checked = transparencyOn,
                onCheckedChange = { on ->
                    transparencyOn = on
                    appState.micAwareness.transparencyEnabled = on
                    if (on || hazardOn) appState.micAwareness.startIfNeeded() else appState.micAwareness.stop()
                },
            )
            ParitySwitchRow(
                title = "Alerta de sonidos peligrosos (sirenas / alarmas)",
                subtitle = "Detecta picos sostenidos del micrófono y avisa en pantalla.",
                checked = hazardOn,
                onCheckedChange = { on ->
                    hazardOn = on
                    appState.micAwareness.hazardAlertEnabled = on
                    if (on || transparencyOn) appState.micAwareness.startIfNeeded() else appState.micAwareness.stop()
                },
            )
            Text("Estado del micrófono: ${if (micRunning) "Escuchando" else "Detenido"}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// 5. Control remoto HTTP con QR, Dispositivos vinculados y Sesión cercana LAN/mDNS.
@Composable
fun RemoteAndNearbySettingsSection(appState: DesktopAppState) {
    val linked by appState.linkedDevicesStore.devices.collectAsState()
    val nearby by appState.nearbyDiscovery.discovered.collectAsState()
    var serverPort by remember { mutableStateOf(appState.remoteControlServer.boundPort) }
    val pairingUri = remember(serverPort) {
        DesktopLinkedDevice("self", "miliMusic-Windows", "127.0.0.1", serverPort.coerceAtLeast(8080), appState.remoteControlServer.pin).toPairingUri()
    }
    val qrMatrix = remember(pairingUri) { DesktopQrGenerator.generateMatrix(pairingUri, size = 128) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ParityCard("Control remoto LAN y Código QR de vinculación") {
            Text("PIN de control remoto: ${appState.remoteControlServer.pin} • Puerto: ${if (serverPort > 0) serverPort else "Detenido"}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    serverPort = appState.remoteControlServer.start(port = 0, advertiseMdns = true)
                    appState.showStatus("Control remoto iniciado en puerto $serverPort")
                }) { Text("Iniciar servidor remoto") }
                OutlinedButton(onClick = {
                    appState.remoteControlServer.stop()
                    serverPort = 0
                    appState.showStatus("Control remoto detenido")
                }) { Text("Detener") }
            }
            Canvas(modifier = Modifier.size(140.dp)) {
                val cellW = size.width / qrMatrix.width
                val cellH = size.height / qrMatrix.height
                drawRect(Color.White)
                for (y in 0 until qrMatrix.height) {
                    for (x in 0 until qrMatrix.width) {
                        if (qrMatrix.get(x, y)) {
                            drawRect(Color.Black, topLeft = Offset(x * cellW, y * cellH), size = Size(cellW, cellH))
                        }
                    }
                }
            }
        }

        ParityCard("Sesión compartida cercana (Wi-Fi / mDNS sin servidor) y Dispositivos vinculados") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    appState.nearbyDiscovery.startDiscovery()
                    appState.showStatus("Buscando dispositivos miliMusic en la red local...")
                }) { Text("Buscar en LAN") }
                OutlinedButton(onClick = { appState.nearbyDiscovery.stopDiscovery() }) { Text("Detener búsqueda") }
            }
            Text("Detectados en LAN: ${nearby.size} • Vinculados guardados: ${linked.size}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// 6. Seguridad, Bloqueo PIN + Windows Hello, Modo Invitado, Sesión Privada y Respaldo Cifrado.
@Composable
fun SecurityAndLockSettingsSection(appState: DesktopAppState) {
    val sec by appState.appLockManager.state.collectAsState()
    var pinInput by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ParityCard("Bloqueo de aplicación (PIN y Windows Hello)") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it.filter(Char::isDigit).take(8) },
                    label = { Text("Nuevo PIN (4 a 8 dígitos)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = {
                    if (appState.appLockManager.setPin(pinInput)) {
                        pinInput = ""
                        appState.showStatus("Bloqueo por PIN activado")
                    } else {
                        appState.showStatus("El PIN debe tener entre 4 y 8 dígitos")
                    }
                }) { Text("Guardar PIN") }
            }
            if (sec.pinEnabled) {
                OutlinedButton(onClick = {
                    appState.appLockManager.clearPin()
                    appState.showStatus("PIN eliminado")
                }) { Text("Desactivar PIN") }
            }
            ParitySwitchRow(
                title = "Usar Windows Hello (huella / rostro / PIN del sistema)",
                subtitle = if (appState.windowsBridge.isWindowsHelloAvailable()) "Windows Hello disponible." else "Requiere Windows Hello configurado en el equipo.",
                checked = sec.windowsHelloEnabled,
                onCheckedChange = { on -> appState.appLockManager.setWindowsHelloEnabled(on) },
            )
            ParitySwitchRow(
                title = "Modo invitado",
                subtitle = "Bloquea cambios en ajustes y edición de biblioteca mientras prestas el equipo.",
                checked = sec.guestModeEnabled,
                onCheckedChange = { on -> appState.appLockManager.setGuestMode(on) },
            )
            ParitySwitchRow(
                title = "Sesión privada",
                subtitle = "Pausa temporalmente el historial de reproducciones y recomendaciones.",
                checked = sec.privateSessionEnabled,
                onCheckedChange = { on -> appState.appLockManager.setPrivateSession(on) },
            )
        }
    }
}

// 7. Biblioteca avanzada, Clips WAV, Duplicados, Papelera, Historial, Cuidado auditivo, Diario, Cápsula y Mini-ventana.
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryToolsAndWellbeingSettingsSection(appState: DesktopAppState) {
    val prod by appState.productivityStore.state.collectAsState()
    val binItems by appState.recycleBin.items.collectAsState()
    val history by appState.settingsHistory.entries.collectAsState()
    var diaryNote by remember { mutableStateOf("") }
    var dedicationTo by remember { mutableStateOf("") }
    var dedicationMsg by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ParityCard("Mini-ventana flotante, Reloj de escritorio y Repetición A-B") {
            ParitySwitchRow(
                title = "Mostrar mini-ventana flotante siempre visible",
                subtitle = "Alternativa de escritorio a los widgets de Android con controles rápidos.",
                checked = prod.miniFloatingWindowEnabled,
                onCheckedChange = { on -> appState.productivityStore.update { it.copy(miniFloatingWindowEnabled = on) } },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val pos = appState.playbackState.value.positionMs
                    appState.abRepeat.setPointA(pos)
                    appState.showStatus("Punto A fijado en ${pos / 1000}s")
                }) { Text("Fijar A") }
                OutlinedButton(onClick = {
                    val pos = appState.playbackState.value.positionMs
                    appState.abRepeat.setPointB(pos)
                    appState.showStatus("Punto B fijado en ${pos / 1000}s")
                }) { Text("Fijar B") }
                OutlinedButton(onClick = {
                    appState.abRepeat.clear()
                    appState.showStatus("Repetición A-B desactivada")
                }) { Text("Limpiar A-B") }
            }
        }

        ParityCard("Cuidado auditivo y Prueba de audición por frecuencias") {
            Text(
                "Exposición hoy: ${appState.hearingCare.dailyMinutes()} min (volumen alto: ${appState.hearingCare.highVolumeMinutes()} min)",
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DesktopHearingCareTracker.TEST_FREQUENCIES_HZ.forEach { hz ->
                    OutlinedButton(onClick = { DesktopHearingCareTracker.playHearingTestToneAsync(hz) }) {
                        Text("$hz Hz")
                    }
                }
            }
        }

        ParityCard("Mantenimiento, Música local, Duplicados, Clips WAV, Papelera e Historial") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val tracks = appState.localMusicScanner.scanFolder(AppPaths.defaultDownloadsDir)
                    appState.showStatus("Música local encontrada: ${tracks.size} archivo(s)")
                }) { Text("Escanear música local") }
                OutlinedButton(onClick = {
                    val dups = DesktopDuplicateFinder.findDuplicates(appState.database.librarySongs())
                    appState.showStatus("Grupos duplicados detectados: ${dups.size}")
                }) { Text("Buscar duplicados") }
                OutlinedButton(onClick = {
                    val lists = DesktopSmartListsEngine.buildSmartLists(appState.database.librarySongs())
                    appState.showStatus("Listas inteligentes generadas: ${lists.size}")
                }) { Text("Actualizar listas inteligentes") }
                OutlinedButton(onClick = {
                    val demo = File(AppPaths.defaultDownloadsDir, "clip_muestra.wav")
                    DesktopAudioClipExporter.writeTestToneWav(demo, durationMs = 3000L)
                    appState.showStatus("Exportador de clips listo (${demo.name})")
                }) { Text("Probar exportador de clips") }
                OutlinedButton(onClick = {
                    appState.recycleBin.purgeOlderThan(30)
                    appState.showStatus("Papelera (${binItems.size} elemento(s)) depurada")
                }) { Text("Papelera (${binItems.size})") }
            }
            Text("Cambios registrados en historial de ajustes: ${history.size}", style = MaterialTheme.typography.bodySmall)
        }

        ParityCard("Diario musical, Dedicatorias, Marcadores y Cápsula del tiempo") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = diaryNote, onValueChange = { diaryNote = it }, label = { Text("Nota de diario musical") }, singleLine = true, modifier = Modifier.weight(1f))
                Button(onClick = {
                    if (diaryNote.isNotBlank()) {
                        appState.productivityStore.addDiaryEntry(appState.playbackState.value.currentSong?.id ?: "general", diaryNote.trim())
                        diaryNote = ""
                        appState.showStatus("Nota guardada en tu diario musical")
                    }
                }) { Text("Guardar") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = dedicationTo, onValueChange = { dedicationTo = it }, label = { Text("Para") }, singleLine = true, modifier = Modifier.weight(0.4f))
                OutlinedTextField(value = dedicationMsg, onValueChange = { dedicationMsg = it }, label = { Text("Dedicatoria") }, singleLine = true, modifier = Modifier.weight(0.6f))
                Button(onClick = {
                    if (dedicationTo.isNotBlank() && dedicationMsg.isNotBlank()) {
                        appState.productivityStore.addDedication(
                            dedicationTo.trim(),
                            appState.playbackState.value.currentSong?.title ?: "Canción",
                            dedicationMsg.trim(),
                        )
                        dedicationTo = ""; dedicationMsg = ""
                        appState.showStatus("Dedicatoria guardada")
                    }
                }) { Text("Crear") }
            }
            Text(
                "Diario: ${prod.diaryEntries.size} • Dedicatorias: ${prod.dedications.size} • Marcadores: ${prod.bookmarks.size} • Cápsulas: ${prod.timeCapsules.size}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

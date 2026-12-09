package com.metrolist.desktop.features

import org.luaj.vm2.Globals
import org.luaj.vm2.LuaValue
import org.luaj.vm2.lib.TwoArgFunction
import org.luaj.vm2.lib.jse.JsePlatform
import java.text.Normalizer

data class AssistantCommandResult(
    val action: String,
    val argument: String = "",
    val reply: String = "",
)

// Intérprete Lua (LuaJ) y comprensor de comandos en español para el Asistente musical de escritorio.
class DesktopLuaAssistant(
    private val onAction: (action: String, arg: String) -> Unit = { _, _ -> },
) {
    private val globals: Globals = JsePlatform.standardGlobals().apply {
        set("mili_accion", object : TwoArgFunction() {
            override fun call(action: LuaValue, arg: LuaValue): LuaValue {
                onAction(action.checkjstring(), if (arg.isnil()) "" else arg.tojstring())
                return LuaValue.TRUE
            }
        })
    }

    fun runLuaScript(script: String): String = runCatching {
        val chunk = globals.load(script)
        val res = chunk.call()
        if (res.isnil()) "" else res.tojstring()
    }.getOrElse { "Error Lua: ${it.message}" }

    fun interpretCommand(rawInput: String): AssistantCommandResult {
        val norm = normalize(rawInput)
        return when {
            norm.contains("pausa") || norm.contains("deten") || norm == "stop" -> {
                onAction("pause", "")
                AssistantCommandResult("pause", reply = "Reproducción pausada.")
            }
            norm.contains("reproducir") || norm.contains("continua") || norm == "play" -> {
                onAction("play", "")
                AssistantCommandResult("play", reply = "Reproduciendo música.")
            }
            norm.contains("siguiente") || norm.contains("salta") || norm.contains("otra cancion") -> {
                onAction("next", "")
                AssistantCommandResult("next", reply = "Pasando a la siguiente canción.")
            }
            norm.contains("anterior") || norm.contains("regresa") -> {
                onAction("previous", "")
                AssistantCommandResult("previous", reply = "Volviendo a la canción anterior.")
            }
            norm.contains("subir volumen") || norm.contains("sube el volumen") || norm.contains("mas fuerte") -> {
                onAction("volume_up", "")
                AssistantCommandResult("volume_up", reply = "Subiendo el volumen.")
            }
            norm.contains("bajar volumen") || norm.contains("baja el volumen") || norm.contains("mas bajo") -> {
                onAction("volume_down", "")
                AssistantCommandResult("volume_down", reply = "Bajando el volumen.")
            }
            norm.contains("activar") && (norm.contains("8d") || norm.contains("3d") || norm.contains("espacial")) -> {
                onAction("spatial_8d_on", "")
                AssistantCommandResult("spatial_8d_on", reply = "Audio 3D/8D activado.")
            }
            norm.contains("desactivar") && (norm.contains("8d") || norm.contains("3d") || norm.contains("espacial")) -> {
                onAction("spatial_8d_off", "")
                AssistantCommandResult("spatial_8d_off", reply = "Audio 3D/8D desactivado.")
            }
            norm.contains("modo noche") -> {
                val enable = !norm.contains("desactivar") && !norm.contains("apagar")
                onAction("night_mode", enable.toString())
                AssistantCommandResult("night_mode", enable.toString(), if (enable) "Modo noche activado." else "Modo noche desactivado.")
            }
            norm.startsWith("busca ") || norm.startsWith("pon ") || norm.startsWith("reproduce ") -> {
                val query = rawInput.substringAfter(" ").trim()
                onAction("search_play", query)
                AssistantCommandResult("search_play", query, "Buscando $query.")
            }
            norm.startsWith("lua:") -> {
                val out = runLuaScript(rawInput.substringAfter("lua:").trim())
                AssistantCommandResult("lua", out, out.ifBlank { "Script Lua ejecutado." })
            }
            else -> AssistantCommandResult("unknown", rawInput, "No reconocí el comando: $rawInput")
        }
    }

    private fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase().trim(), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
    }
}

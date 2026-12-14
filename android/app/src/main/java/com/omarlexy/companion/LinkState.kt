package com.omarlexy.companion

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

data class DiscoveredHost(
    val host: String,
    val ip: String,
    val tlsPort: Int,
    val httpPort: Int,
    val fingerprint: String,
    val user: String,
)

data class RemoteCommand(
    val id: String,
    val label: String,
    val command: String,
)

data class OmarchyMenuEntry(
    val id: String,
    val parent: String,
    val kind: String,
    val hasChildren: Boolean,
    val label: String,
    val description: String,
)

object LinkState {
    val connected = MutableStateFlow(false)
    val pairedHostName = MutableStateFlow("")
    val pairedIp = MutableStateFlow("")
    val pairedPort = MutableStateFlow(45921)
    val statusText = MutableStateFlow("Not connected")
    val discoveredHosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())

    val unlocked = MutableStateFlow(false)
    val authPending = MutableStateFlow(false)
    val authToken = MutableStateFlow("")
    val authError = MutableStateFlow("")
    val unlockedUser = MutableStateFlow("")

    val terminalText = MutableStateFlow("")
    val ptyOpen = MutableStateFlow(false)

    val laptopTheme = MutableStateFlow<JSONObject?>(null)
    val laptopStats = MutableStateFlow<JSONObject?>(null)
    val mediaState = MutableStateFlow<JSONObject?>(null)
    val midiAvailable = MutableStateFlow(false)
    val laptopScreenshot = MutableStateFlow<Bitmap?>(null)
    val customCommands = MutableStateFlow<List<RemoteCommand>>(emptyList())

    val liveScreenActive = MutableStateFlow(false)
    val liveScreenBitmap = MutableStateFlow<Bitmap?>(null)
    val liveScreenError = MutableStateFlow("")

    val omarchyMenuItems = MutableStateFlow<List<OmarchyMenuEntry>>(emptyList())
    val omarchyMenuParent = MutableStateFlow("root")
    val omarchyMenuNotice = MutableStateFlow("")
    val omarchyMenuError = MutableStateFlow("")

    val ringingAlarm = MutableStateFlow(false)

    private val terminalBuilder = StringBuilder()

    @Synchronized
    fun appendTerminal(chunk: String) {
        val cleaned = chunk
            .replace(Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]"), "")
            .replace(Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)"), "")
            .replace("\r\n", "\n")
            .replace("\r", "")
        terminalBuilder.append(cleaned)
        if (terminalBuilder.length > 32000) {
            terminalBuilder.delete(0, terminalBuilder.length - 24000)
        }
        terminalText.value = terminalBuilder.toString()
    }

    @Synchronized
    fun clearTerminal() {
        terminalBuilder.setLength(0)
        terminalText.value = ""
    }
}

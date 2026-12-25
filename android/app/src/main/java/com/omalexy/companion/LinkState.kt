package com.omalexy.companion

import android.graphics.Bitmap
import com.omalexy.companion.terminal.VtTerminalBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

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

data class HerdrSessionInfo(
    val name: String,
    val status: String,
    val directory: String,
)

object LinkState {
    val connected = MutableStateFlow(false)
    val reconnecting = MutableStateFlow(false)
    val pairedHostName = MutableStateFlow("")
    val pairedIp = MutableStateFlow("")
    val pairedPort = MutableStateFlow(45921)
    val pairedFingerprint = MutableStateFlow("")
    val savedHostHint = MutableStateFlow("")
    val laptopLocked = MutableStateFlow(false)
    val statusText = MutableStateFlow("Not connected")
    val discoveredHosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())

    val unlocked = MutableStateFlow(false)
    val authPending = MutableStateFlow(false)
    val authToken = MutableStateFlow("")
    val authError = MutableStateFlow("")
    val unlockedUser = MutableStateFlow("")
    val pendingBioEnrollPassword = MutableStateFlow<String?>(null)
    val bioSessionTrusted = MutableStateFlow(false)
    val pendingPasswordTrust = AtomicBoolean(false)
    val fileAccessUnlocked = MutableStateFlow(false)
    val cameraAccessUnlocked = MutableStateFlow(false)
    val cameraApprovalSeq = MutableStateFlow(0L)
    val pendingCameraFacing = MutableStateFlow("back")

    val terminalBuffer = VtTerminalBuffer(80, 24)
    val terminalRevision = MutableStateFlow(0L)
    val ptyOpen = MutableStateFlow(false)
    val ptyMode = MutableStateFlow("auto")
    val ptyHerdrSession = MutableStateFlow("default")
    val herdrAvailable = MutableStateFlow(false)
    val herdrSessions = MutableStateFlow<List<HerdrSessionInfo>>(emptyList())

    val omarchyTermVisible = MutableStateFlow(false)
    val omarchyTermTitle = MutableStateFlow("")
    val omarchyTermOutput = MutableStateFlow("")

    val laptopTheme = MutableStateFlow<JSONObject?>(null)
    val laptopStats = MutableStateFlow<JSONObject?>(null)
    val mediaState = MutableStateFlow<JSONObject?>(null)
    val midiAvailable = MutableStateFlow(false)
    val laptopScreenshot = MutableStateFlow<Bitmap?>(null)
    val customCommands = MutableStateFlow<List<RemoteCommand>>(emptyList())

    val liveScreenActive = MutableStateFlow(false)
    val liveScreenBitmap = MutableStateFlow<Bitmap?>(null)
    val liveScreenError = MutableStateFlow("")

    val watchConnected = MutableStateFlow(false)
    val watchName = MutableStateFlow("")
    val watchBattery = MutableStateFlow(-1)
    val watchBridgeEnabled = MutableStateFlow(true)
    val watchScreenActive = MutableStateFlow(false)
    val watchScreenBitmap = MutableStateFlow<Bitmap?>(null)
    val watchScreenError = MutableStateFlow("")

    val omarchyMenuItems = MutableStateFlow<List<OmarchyMenuEntry>>(emptyList())
    val omarchyMenuParent = MutableStateFlow("root")
    val omarchyMenuNotice = MutableStateFlow("")
    val omarchyMenuError = MutableStateFlow("")

    val ringingAlarm = MutableStateFlow(false)
    val biometricUnlockPromptSeq = MutableStateFlow(0L)
    val pendingAuthNonce = MutableStateFlow("")
    val pendingAuthPurpose = MutableStateFlow("unlock")
    val pendingAuthCommand = MutableStateFlow("")
    val wifiMicActive = MutableStateFlow(false)
    val laptopHandoffUrl = MutableStateFlow("")
    val laptopHandoffTitle = MutableStateFlow("")
    val clipboardHistory = MutableStateFlow<List<String>>(emptyList())
    val laptopBtAddress = MutableStateFlow("")
    val laptopBtName = MutableStateFlow("")

    private val omarchyTermBuilder = StringBuilder()
    private val ansiCsiRegex = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    private val ansiOscRegex = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")

    private fun cleanAnsi(chunk: String): String = chunk
        .replace(ansiCsiRegex, "")
        .replace(ansiOscRegex, "")
        .replace("\r\n", "\n")
        .replace("\r", "")

    fun feedTerminalBytes(bytes: ByteArray, onReply: ((ByteArray) -> Unit)? = null) {
        terminalBuffer.feed(bytes, onReply)
        terminalRevision.value = terminalBuffer.currentRevision()
    }

    fun clearTerminal() {
        terminalBuffer.reset()
        terminalRevision.value = terminalBuffer.currentRevision()
    }

    @Synchronized
    fun startOmarchyTerm(title: String, command: String) {
        omarchyTermBuilder.setLength(0)
        omarchyTermBuilder.append("$ ").append(command).append("\n")
        omarchyTermTitle.value = title
        omarchyTermOutput.value = omarchyTermBuilder.toString()
        omarchyTermVisible.value = true
    }

    @Synchronized
    fun appendOmarchyTerm(chunk: String) {
        omarchyTermBuilder.append(cleanAnsi(chunk))
        if (omarchyTermBuilder.length > 24000) {
            omarchyTermBuilder.delete(0, omarchyTermBuilder.length - 18000)
        }
        omarchyTermOutput.value = omarchyTermBuilder.toString()
    }
}

import QtQuick
import Quickshell
import Quickshell.Io
import qs.Commons
import qs.Commons as Commons
import qs.Ui

BarWidget {
  id: root
  moduleName: "omalexy.link"
  implicitWidth: barRow.implicitWidth
  implicitHeight: barRow.implicitHeight

  property bool popupOpen: false
  property bool dialerOpen: false
  property string dialNumber: ""
  property bool phoneConnected: false
  property bool biometricReady: false
  property string deviceName: ""
  property int phoneBattery: -1
  property bool phoneCharging: false
  property string phoneWifi: ""
  property string callState: ""
  property string callCaller: ""
  property bool callMuted: false
  property double callStartedAt: 0
  property int callElapsedSec: 0
  property bool hfpConnected: false
  property bool callAudioActive: false
  property var quickContacts: []
  property bool phoneMounted: false
  property bool wifiMicActive: false
  property bool webcamActive: false
  property bool sidecarActive: false
  property bool dndEnabled: false
  property string latestOtpCode: ""
  property string latestOtpSender: ""
  property string handoffUrl: ""
  property string handoffTitle: ""

  readonly property string homeDir: Quickshell.env("HOME")
  readonly property string statePath: homeDir + "/.local/state/omalexy/phone-unlock.json"
  readonly property string continuityPath: homeDir + "/.local/state/omalexy/continuity.json"

  function close() {
    popupOpen = false
    dialerOpen = false
  }

  function sanitize(val, maxLen) {
    if (!val) return ""
    return String(val).replace(/[\r\n\t<>&]/g, "").slice(0, maxLen || 48)
  }

  function updateElapsed() {
    if (callState === "offhook" && callStartedAt > 0) {
      callElapsedSec = Math.max(0, Math.floor((Date.now() - callStartedAt) / 1000))
    } else {
      callElapsedSec = 0
    }
  }

  function formatDuration(sec) {
    const s = Math.max(0, Math.floor(sec))
    const m = Math.floor(s / 60)
    const r = s % 60
    return (m < 10 ? "0" : "") + m + ":" + (r < 10 ? "0" : "") + r
  }

  function parseState(raw) {
    if (!raw) {
      phoneConnected = false
      phoneBattery = -1
      callState = ""
      callCaller = ""
      callMuted = false
      callStartedAt = 0
      callElapsedSec = 0
      hfpConnected = false
      callAudioActive = false
      quickContacts = []
      return
    }
    try {
      const obj = JSON.parse(raw)
      phoneConnected = !!(obj && obj.connected)
      biometricReady = !!(obj && obj.biometricReady)
      deviceName = sanitize(obj && obj.deviceName ? obj.deviceName : "", 36)
      phoneBattery = (obj && typeof obj.phoneBattery === "number") ? Math.round(obj.phoneBattery) : -1
      phoneCharging = !!(obj && obj.phoneCharging)
      phoneWifi = sanitize(obj && obj.phoneWifi ? obj.phoneWifi : "", 24)
      callState = sanitize(obj && obj.callState ? obj.callState : "", 16)
      callCaller = sanitize(obj && obj.callCaller ? obj.callCaller : "", 42)
      callMuted = !!(obj && obj.callMuted)
      callStartedAt = (obj && typeof obj.callStartedAt === "number") ? obj.callStartedAt : 0
      hfpConnected = !!(obj && obj.hfpConnected)
      callAudioActive = !!(obj && obj.callAudioActive)
      quickContacts = (obj && Array.isArray(obj.quickContacts)) ? obj.quickContacts : []
      updateElapsed()
    } catch (_e) {
      phoneConnected = false
      phoneBattery = -1
      callState = ""
      callCaller = ""
      callMuted = false
      callStartedAt = 0
      callElapsedSec = 0
      hfpConnected = false
      callAudioActive = false
      quickContacts = []
    }
  }

  function parseContinuity(raw) {
    if (!raw) {
      phoneMounted = false
      wifiMicActive = false
      webcamActive = false
      sidecarActive = false
      dndEnabled = false
      latestOtpCode = ""
      latestOtpSender = ""
      handoffUrl = ""
      handoffTitle = ""
      return
    }
    try {
      const obj = JSON.parse(raw)
      phoneMounted = !!(obj && obj.phoneMounted)
      wifiMicActive = !!(obj && obj.wifiMicActive)
      webcamActive = !!(obj && obj.webcamActive)
      sidecarActive = !!(obj && obj.sidecarActive)
      dndEnabled = !!(obj && obj.dndEnabled)
      latestOtpCode = sanitize(obj && obj.latestOtpCode ? obj.latestOtpCode : "", 12)
      latestOtpSender = sanitize(obj && obj.latestOtpSender ? obj.latestOtpSender : "", 28)
      handoffUrl = sanitize(obj && obj.handoffUrl ? obj.handoffUrl : "", 120)
      handoffTitle = sanitize(obj && obj.handoffTitle ? obj.handoffTitle : "", 40)
    } catch (_e) {
      phoneMounted = false
      wifiMicActive = false
      webcamActive = false
      sidecarActive = false
      dndEnabled = false
      latestOtpCode = ""
      latestOtpSender = ""
      handoffUrl = ""
      handoffTitle = ""
    }
  }

  function runOmalexy(args) {
    const script = 'for b in "$HOME/.local/bin/omalexy" /usr/local/bin/omalexy /usr/bin/omalexy; do [ -x "$b" ] && exec "$b" "$@"; done; exec omalexy "$@"'
    Quickshell.execDetached(["/bin/sh", "-c", script, "omalexy"].concat(args))
  }

  function triggerFlag(flag) {
    runOmalexy([flag])
  }

  function dialFromBar(num) {
    const clean = String(num || "").replace(/[^0-9+*#]/g, "")
    if (!clean) return
    runOmalexy(["--dial-call", clean])
    dialNumber = ""
    close()
  }

  function batteryDisplay() {
    if (!phoneConnected || phoneBattery < 0) return ""
    return Commons.I18n.formatNumber(phoneBattery) + "%" + (phoneCharging ? "⚡" : "")
  }

  Translations { id: strings; directory: Qt.resolvedUrl("i18n") }

  FileView {
    id: stateFile
    path: root.statePath
    watchChanges: true
    blockLoading: true
    printErrors: false
    onLoaded: root.parseState(text())
    onFileChanged: reload()
    onLoadFailed: root.parseState("")
  }

  FileView {
    id: continuityFile
    path: root.continuityPath
    watchChanges: true
    blockLoading: true
    printErrors: false
    onLoaded: root.parseContinuity(text())
    onFileChanged: reload()
    onLoadFailed: root.parseContinuity("")
  }

  Timer {
    interval: 1000
    running: root.callState === "offhook" && root.callStartedAt > 0
    repeat: true
    onTriggered: root.updateElapsed()
  }

  Row {
    id: barRow
    spacing: Style.space(2)

    WidgetButton {
      id: button
      bar: root.bar
      horizontalMargin: root.callState !== "" ? 5 : 8.5
      active: root.callState === "ringing" || root.callState === "offhook" || root.wifiMicActive || root.sidecarActive
      text: {
        if (root.callState === "ringing") return "󰂔 " + strings.t("bar.ring")
        if (root.callState === "offhook") {
          return root.callStartedAt > 0
            ? "󰏲 " + root.formatDuration(root.callElapsedSec)
            : "󰏲 " + strings.t("bar.call")
        }
        if (root.phoneConnected && root.phoneBattery >= 0) return "󰄜 " + root.batteryDisplay()
        if (root.phoneConnected) return "󰄜 Link"
        return "󰄜"
      }
      tooltipText: root.callState === "ringing"
        ? strings.t("call.incoming").arg(root.callCaller || "Phone")
        : (root.callState === "offhook"
            ? (root.callAudioActive
                ? strings.t("call.activeLaptop").arg(root.callCaller || "Phone")
                : strings.t("call.activePhone").arg(root.callCaller || "Phone"))
            : (root.phoneConnected
                ? strings.t("tooltip.connected").arg(root.deviceName || "Phone").arg(root.batteryDisplay() || root.phoneWifi || "Wi-Fi")
                : strings.t("tooltip.offline")))

      onPressed: function(mouseButton) {
        if (mouseButton === Qt.RightButton) {
          root.triggerFlag("--open-gui")
        } else {
          if (!root.popupOpen) {
            stateFile.reload()
            continuityFile.reload()
          }
          root.popupOpen = !root.popupOpen
        }
      }
    }

    WidgetButton {
      visible: !root.vertical && root.callState === "ringing"
      bar: root.bar
      horizontalMargin: 5
      active: true
      text: (!root.vertical && root.callState === "ringing") ? strings.t("action.answer") : ""
      tooltipText: strings.t("action.answer")
      onPressed: function() { root.triggerFlag("--answer-call") }
    }

    WidgetButton {
      visible: !root.vertical && root.callState === "ringing"
      bar: root.bar
      horizontalMargin: 5
      text: (!root.vertical && root.callState === "ringing") ? strings.t("action.decline") : ""
      tooltipText: strings.t("action.decline")
      onPressed: function() { root.triggerFlag("--decline-call") }
    }

    WidgetButton {
      visible: !root.vertical && root.callState === "offhook"
      bar: root.bar
      horizontalMargin: 5
      active: root.callMuted
      text: (!root.vertical && root.callState === "offhook")
        ? (root.callMuted ? strings.t("action.unmute") : strings.t("action.mute"))
        : ""
      tooltipText: root.callMuted ? strings.t("action.unmute") : strings.t("action.mute")
      onPressed: function() { root.triggerFlag("--toggle-call-mute") }
    }

    WidgetButton {
      visible: !root.vertical && root.callState === "offhook" && (root.hfpConnected || root.callAudioActive)
      bar: root.bar
      horizontalMargin: 5
      text: (!root.vertical && root.callState === "offhook" && (root.hfpConnected || root.callAudioActive))
        ? (root.callAudioActive ? strings.t("action.toPhone") : strings.t("action.toLaptop"))
        : ""
      tooltipText: root.callAudioActive ? strings.t("action.forwardPhone") : strings.t("action.moveLaptop")
      onPressed: function() { root.triggerFlag(root.callAudioActive ? "--call-to-phone" : "--call-to-laptop") }
    }

    WidgetButton {
      visible: !root.vertical && root.callState === "offhook"
      bar: root.bar
      horizontalMargin: 5
      text: (!root.vertical && root.callState === "offhook") ? strings.t("action.endShort") : ""
      tooltipText: strings.t("action.end")
      onPressed: function() { root.triggerFlag("--end-call") }
    }
  }

  PopupCard {
    id: popup
    anchorItem: root
    bar: root.bar
    owner: root
    open: root.popupOpen
    contentWidth: popup.fittedContentWidth(Style.space(320))
    contentHeight: popup.fittedContentHeight(column.implicitHeight)

    Column {
      id: column
      width: parent.width
      spacing: Style.space(8)

      Text {
        textFormat: Text.PlainText
        text: root.deviceName || "Omalexy Link"
        color: Commons.Color.popups.text
        font.family: Style.font.family
        font.pixelSize: Style.font.subtitle
        font.bold: true
      }

      Text {
        textFormat: Text.PlainText
        text: root.phoneConnected
          ? strings.t("status.connected").arg(
              (root.batteryDisplay() ? root.batteryDisplay() + " · " : "") + (root.phoneWifi || "Wi-Fi")
            )
          : strings.t("status.offline")
        color: Commons.Color.popups.text
        font.family: Style.font.family
        font.pixelSize: Style.font.body
        opacity: 0.82
        wrapMode: Text.WordWrap
        width: parent.width
      }

      Button {
        visible: root.phoneConnected && root.latestOtpCode !== ""
        width: parent.width
        active: true
        text: strings.t("action.otp").arg(root.latestOtpCode).arg(root.latestOtpSender || "Phone")
        onClicked: {
          Quickshell.execDetached(["wl-copy", root.latestOtpCode])
          root.close()
        }
      }

      Button {
        visible: root.phoneConnected && root.handoffUrl !== ""
        width: parent.width
        text: strings.t("action.handoff").arg(root.handoffTitle || root.handoffUrl)
        onClicked: {
          root.triggerFlag("--open-handoff")
          root.close()
        }
      }

      Text {
        visible: root.callState === "ringing"
        textFormat: Text.PlainText
        text: strings.t("call.incoming").arg(root.callCaller || "Phone")
        color: Commons.Color.popups.text
        font.family: Style.font.family
        font.pixelSize: Style.font.body
        font.bold: true
        width: parent.width
        wrapMode: Text.WordWrap
      }

      Row {
        visible: root.callState === "ringing"
        spacing: Style.space(6)
        width: parent.width

        Button {
          text: strings.t("action.answer")
          width: (parent.width - Style.space(6)) / 2
          onClicked: { root.triggerFlag("--answer-call"); root.close() }
        }
        Button {
          text: strings.t("action.decline")
          width: (parent.width - Style.space(6)) / 2
          onClicked: { root.triggerFlag("--decline-call"); root.close() }
        }
      }

      Text {
        visible: root.callState === "offhook"
        textFormat: Text.PlainText
        text: (root.callAudioActive
          ? strings.t("call.activeLaptop").arg(root.callCaller || "Phone")
          : strings.t("call.activePhone").arg(root.callCaller || "Phone"))
          + (root.callStartedAt > 0 ? " · " + root.formatDuration(root.callElapsedSec) : "")
        color: Commons.Color.popups.text
        font.family: Style.font.family
        font.pixelSize: Style.font.body
        font.bold: true
        width: parent.width
        wrapMode: Text.WordWrap
      }

      Row {
        visible: root.callState === "offhook"
        spacing: Style.space(6)
        width: parent.width

        Button {
          text: root.callMuted ? strings.t("action.unmute") : strings.t("action.mute")
          active: root.callMuted
          width: (parent.width - Style.space(6)) / 2
          onClicked: { root.triggerFlag("--toggle-call-mute") }
        }
        Button {
          text: strings.t("action.end")
          width: (parent.width - Style.space(6)) / 2
          onClicked: { root.triggerFlag("--end-call"); root.close() }
        }
      }

      Button {
        width: parent.width
        visible: root.callState === "offhook"
        text: root.callAudioActive ? strings.t("action.forwardPhone") : strings.t("action.moveLaptop")
        onClicked: { root.triggerFlag(root.callAudioActive ? "--call-to-phone" : "--call-to-laptop"); root.close() }
      }

      Grid {
        visible: root.phoneConnected
        columns: 2
        spacing: Style.space(6)
        width: parent.width

        Button {
          width: (parent.width - Style.space(6)) / 2
          active: root.phoneMounted
          text: root.phoneMounted ? strings.t("action.filesMounted") : strings.t("action.files")
          onClicked: { root.triggerFlag("--open-phone-files"); root.close() }
        }
        Button {
          width: (parent.width - Style.space(6)) / 2
          active: root.wifiMicActive
          text: strings.t("action.wifiMic")
          onClicked: { root.triggerFlag("--toggle-wifi-mic") }
        }
        Button {
          width: (parent.width - Style.space(6)) / 2
          active: root.webcamActive
          text: strings.t("action.webcam")
          onClicked: { root.triggerFlag("--toggle-webcam") }
        }
        Button {
          width: (parent.width - Style.space(6)) / 2
          active: root.sidecarActive
          text: strings.t("action.sidecar")
          onClicked: { root.triggerFlag("--toggle-sidecar") }
        }
        Button {
          width: (parent.width - Style.space(6)) / 2
          active: root.dndEnabled
          text: strings.t("action.dnd")
          onClicked: { root.triggerFlag("--toggle-dnd") }
        }
        Button {
          width: (parent.width - Style.space(6)) / 2
          text: strings.t("action.mirror")
          onClicked: { root.triggerFlag("--mirror-phone"); root.close() }
        }
      }

      Button {
        width: parent.width
        visible: root.phoneConnected || root.hfpConnected
        text: root.dialerOpen ? strings.t("action.hideDialer") : strings.t("action.makeCall")
        onClicked: { root.dialerOpen = !root.dialerOpen }
      }

      Column {
        visible: root.dialerOpen && (root.phoneConnected || root.hfpConnected)
        width: parent.width
        spacing: Style.space(6)

        Row {
          width: parent.width
          spacing: Style.space(6)

          Text {
            width: parent.width - backspaceBtn.width - Style.space(6)
            anchors.verticalCenter: parent.verticalCenter
            textFormat: Text.PlainText
            text: root.dialNumber !== "" ? root.dialNumber : strings.t("dial.placeholder")
            color: Commons.Color.popups.text
            opacity: root.dialNumber !== "" ? 1.0 : 0.6
            font.family: Style.font.family
            font.pixelSize: Style.font.subtitle
            font.bold: root.dialNumber !== ""
            elide: Text.ElideLeft
          }

          Button {
            id: backspaceBtn
            text: "⌫"
            width: Style.space(42)
            onClicked: {
              if (root.dialNumber.length > 0)
                root.dialNumber = root.dialNumber.slice(0, root.dialNumber.length - 1)
            }
          }
        }

        Grid {
          columns: 3
          spacing: Style.space(4)
          width: parent.width

          Repeater {
            model: ["1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#"]
            delegate: Button {
              required property string modelData
              text: modelData
              width: (parent.width - Style.space(8)) / 3
              onClicked: { root.dialNumber += modelData }
            }
          }
        }

        Row {
          width: parent.width
          spacing: Style.space(6)

          Button {
            text: "+"
            width: Style.space(48)
            onClicked: { root.dialNumber += "+" }
          }
          Button {
            text: strings.t("action.callNow")
            active: root.dialNumber !== ""
            width: parent.width - Style.space(48) - Style.space(6)
            onClicked: { root.dialFromBar(root.dialNumber) }
          }
        }

        Repeater {
          model: root.quickContacts
          delegate: Button {
            required property var modelData
            width: parent.width
            text: "󰏲 " + root.sanitize(modelData.name || modelData.number, 24) + " (" + root.sanitize(modelData.number, 16) + ")"
            onClicked: { root.dialFromBar(modelData.number) }
          }
        }
      }

      Row {
        visible: root.phoneConnected
        spacing: Style.space(6)
        width: parent.width

        Button {
          width: (parent.width - Style.space(6)) / 2
          text: strings.t("action.clipboard")
          onClicked: { root.triggerFlag("--send-clipboard"); root.close() }
        }
        Button {
          width: (parent.width - Style.space(6)) / 2
          text: strings.t("action.ring")
          onClicked: { root.triggerFlag("--ring-phone"); root.close() }
        }
      }

      Button {
        width: parent.width
        visible: root.phoneConnected && root.biometricReady
        text: strings.t("action.unlock")
        onClicked: { root.triggerFlag("--request-phone-unlock"); root.close() }
      }

      Button {
        width: parent.width
        text: strings.t("action.open")
        onClicked: { root.triggerFlag("--open-gui"); root.close() }
      }
    }
  }
}

import QtQuick
import QtQuick.Controls
import QtQuick.Controls.Material
import QtQuick.Layouts

ApplicationWindow {
    id: win
    width: 1120
    height: 740
    minimumWidth: 800
    minimumHeight: 560
    visible: true
    title: "Omarlexy"
    color: theme.background

    Material.theme: theme.light ? Material.Light : Material.Dark
    Material.accent: theme.accent
    Material.background: theme.background
    Material.foreground: theme.foreground

    readonly property bool rightToLeft: Qt.application.layoutDirection === Qt.RightToLeft
    property int mode: 0
    property int inputFocusCount: 0
    readonly property bool typing: help.opened || cmdDialog.opened || inputFocusCount > 0

    // Liquid Glass surface tokens derived live from the Omarchy theme.
    readonly property int glassRadius: Math.max(18, theme.radius)
    readonly property int cardRadius: Math.max(14, theme.radius)
    readonly property int itemRadius: Math.max(10, theme.radius)
    readonly property color glassSurface: theme.light
        ? Qt.rgba(1, 1, 1, 0.78)
        : Qt.rgba(1, 1, 1, 0.055)
    readonly property color glassCard: theme.light
        ? Qt.rgba(1, 1, 1, 0.90)
        : Qt.rgba(1, 1, 1, 0.075)
    readonly property color glassInset: theme.light
        ? Qt.rgba(0, 0, 0, 0.045)
        : Qt.rgba(0, 0, 0, 0.28)
    readonly property color glassBorder: theme.light
        ? Qt.rgba(0, 0, 0, 0.12)
        : Qt.rgba(1, 1, 1, 0.16)
    readonly property color glassHighlight: theme.light
        ? Qt.rgba(1, 1, 1, 0.95)
        : Qt.rgba(1, 1, 1, 0.24)
    readonly property color glassAccentFill: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, theme.light ? 0.16 : 0.22)
    readonly property color glassAccentBorder: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, 0.52)
    readonly property color dangerColor: theme.colors.red || "#FF453A"
    readonly property color successColor: theme.colors.green || "#30D158"
    readonly property color mutedText: Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.72)
    readonly property color subtleText: Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.52)

    Shortcut { sequence: "?"; enabled: !win.typing; onActivated: help.opened ? help.close() : help.open() }
    Shortcut { sequence: "F1"; onActivated: help.opened ? help.close() : help.open() }
    Shortcut { sequence: "Q"; enabled: !win.typing; onActivated: Qt.quit() }
    Shortcut { sequence: "Ctrl+Q"; onActivated: Qt.quit() }
    Shortcut { sequence: "1"; enabled: !win.typing; onActivated: win.mode = 0 }
    Shortcut { sequence: "2"; enabled: !win.typing; onActivated: win.mode = 1 }
    Shortcut { sequence: "3"; enabled: !win.typing; onActivated: win.mode = 2 }
    Shortcut { sequence: "4"; enabled: !win.typing; onActivated: win.mode = 3 }
    Shortcut { sequence: "5"; enabled: !win.typing; onActivated: win.mode = 4 }
    Shortcut { sequence: "6"; enabled: !win.typing; onActivated: win.mode = 5 }
    Shortcut { sequence: "F"; enabled: !win.typing; onActivated: backend.sendFilesPrompt() }
    Shortcut { sequence: "R"; enabled: !win.typing; onActivated: backend.ringPhone(true) }
    Shortcut { sequence: "C"; enabled: !win.typing; onActivated: backend.sendClipboardNow() }
    Shortcut { sequence: "M"; enabled: !win.typing; onActivated: backend.startMirror(false, true) }
    Shortcut { sequence: "L"; enabled: !win.typing; onActivated: backend.lockRemoteAccess() }
    Shortcut {
        sequence: "Space"
        enabled: !win.typing
        onActivated: {
            if (win.mode === 0)
                backend.regenerateCode()
            else if (win.mode === 1)
                backend.sendFilesPrompt()
            else if (win.mode === 2)
                backend.browsePhonePath(backend.phonePath)
            else if (win.mode === 3)
                backend.refreshSmsThreads()
            else if (win.mode === 4)
                backend.startMirror(false, true)
            else
                backend.lockRemoteAccess()
        }
    }
    Shortcut {
        sequence: "Escape"
        enabled: !win.typing
        onActivated: win.mode = 0
    }

    component GlassPillButton: Button {
        id: btn
        property bool primary: false
        property bool danger: false
        focusPolicy: Qt.NoFocus
        Material.roundedScale: theme.radius
        implicitHeight: 38
        leftPadding: 16
        rightPadding: 16
        topPadding: 0
        bottomPadding: 0

        scale: btn.enabled ? (btn.down ? 0.94 : (btn.hovered ? 1.018 : 1.0)) : 1.0
        Behavior on scale {
            NumberAnimation {
                duration: 150
                easing.type: Easing.OutBack
                easing.overshoot: 1.35
            }
        }

        background: Rectangle {
            radius: height / 2
            color: !btn.enabled
                ? Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.05)
                : btn.primary
                    ? (btn.down ? Qt.darker(theme.accent, 1.1) : (btn.hovered ? Qt.lighter(theme.accent, 1.07) : theme.accent))
                    : btn.danger
                        ? Qt.rgba(win.dangerColor.r, win.dangerColor.g, win.dangerColor.b, btn.down ? 0.28 : (btn.hovered ? 0.22 : 0.14))
                        : (btn.down ? win.glassInset : (btn.hovered ? win.glassCard : win.glassSurface))
            border.width: 1
            border.color: !btn.enabled
                ? Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.10)
                : btn.primary
                    ? win.glassHighlight
                    : btn.danger
                        ? Qt.rgba(win.dangerColor.r, win.dangerColor.g, win.dangerColor.b, 0.45)
                        : win.glassBorder

            Behavior on color { ColorAnimation { duration: 130 } }
            Behavior on border.color { ColorAnimation { duration: 150 } }

            Rectangle {
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.top: parent.top
                anchors.leftMargin: parent.radius * 0.65
                anchors.rightMargin: parent.radius * 0.65
                anchors.topMargin: 1
                height: 1
                color: win.glassHighlight
                opacity: btn.enabled ? (btn.hovered ? 0.72 : 0.45) : 0.10
                Behavior on opacity { NumberAnimation { duration: 140 } }
            }
        }
        contentItem: Label {
            text: btn.text
            font.pixelSize: 13
            font.weight: btn.primary ? Font.DemiBold : Font.Medium
            color: !btn.enabled
                ? win.subtleText
                : btn.primary
                    ? theme.accentForeground
                    : (btn.danger ? win.dangerColor : theme.foreground)
            horizontalAlignment: Text.AlignHCenter
            verticalAlignment: Text.AlignVCenter
            elide: Text.ElideRight
        }
    }

    Item {
        anchors.fill: parent
        LayoutMirroring.enabled: win.rightToLeft
        LayoutMirroring.childrenInherit: true

        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop {
                    position: 0.0
                    color: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, theme.light ? 0.10 : 0.12)
                }
                GradientStop {
                    position: 0.48
                    color: Qt.rgba(theme.background.r, theme.background.g, theme.background.b, 0.0)
                }
                GradientStop {
                    position: 1.0
                    color: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, theme.light ? 0.05 : 0.06)
                }
            }
        }

        DropArea {
            anchors.fill: parent
            onDropped: function(drop) {
                if (drop.hasUrls) {
                    const paths = []
                    for (let i = 0; i < drop.urls.length; ++i) {
                        const u = drop.urls[i].toString()
                        if (u.indexOf("file://") === 0)
                            paths.push(decodeURIComponent(u.slice(7)))
                    }
                    if (paths.length > 0)
                        backend.sendFilePaths(paths)
                }
            }
        }

        RowLayout {
            anchors.fill: parent
            anchors.margins: 14
            spacing: 14

            // Floating Liquid Glass Sidebar
            Rectangle {
                Layout.preferredWidth: 256
                Layout.fillHeight: true
                radius: win.glassRadius
                color: win.glassSurface
                border.width: 1
                border.color: win.glassBorder

                Rectangle {
                    anchors.left: parent.left
                    anchors.right: parent.right
                    anchors.top: parent.top
                    anchors.leftMargin: 20
                    anchors.rightMargin: 20
                    anchors.topMargin: 1
                    height: 1
                    color: win.glassHighlight
                    opacity: 0.7
                }

                ColumnLayout {
                    anchors.fill: parent
                    anchors.margins: 14
                    spacing: 10

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 10

                        Rectangle {
                            Layout.preferredWidth: 36
                            Layout.preferredHeight: 36
                            radius: 11
                            color: theme.accent
                            border.width: 1
                            border.color: win.glassHighlight

                            Label {
                                anchors.centerIn: parent
                                text: "O"
                                font.pixelSize: 17
                                font.bold: true
                                color: theme.accentForeground
                            }
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            Label {
                                Layout.fillWidth: true
                                text: "Omarlexy"
                                font.pixelSize: 17
                                font.bold: true
                            }

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 6

                                Rectangle {
                                    Layout.preferredWidth: 8
                                    Layout.preferredHeight: 8
                                    radius: 4
                                    color: backend.phoneConnected ? win.successColor : win.subtleText
                                    Behavior on color { ColorAnimation { duration: 240 } }

                                    SequentialAnimation on scale {
                                        running: backend.phoneConnected
                                        loops: Animation.Infinite
                                        NumberAnimation { to: 1.32; duration: 900; easing.type: Easing.InOutSine }
                                        NumberAnimation { to: 1.0; duration: 900; easing.type: Easing.InOutSine }
                                    }
                                }

                                Label {
                                    objectName: "connectionStatus"
                                    Layout.fillWidth: true
                                    elide: Text.ElideRight
                                    font.pixelSize: 11
                                    color: win.mutedText
                                    text: backend.phoneConnected
                                        ? qsTr("%1 · %2%").arg(backend.deviceName).arg(backend.phoneBattery >= 0 ? backend.phoneBattery : "--")
                                        : qsTr("Waiting on %1:%2").arg(backend.localIp).arg(backend.tlsPort)
                                }
                            }
                        }
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        Layout.preferredHeight: 1
                        color: win.glassBorder
                    }

                    ListView {
                        id: navList
                        objectName: "navList"
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        clip: true
                        spacing: 5
                        currentIndex: win.mode
                        model: [
                            { title: qsTr("Connect & Pair"), key: "1" },
                            { title: qsTr("Share & Clipboard"), key: "2" },
                            { title: qsTr("Device Files"), key: "3" },
                            { title: qsTr("Notifications & SMS"), key: "4" },
                            { title: qsTr("Mirror & Camera"), key: "5" },
                            { title: qsTr("Remote & Security"), key: "6" }
                        ]
                        delegate: Rectangle {
                            required property int index
                            required property var modelData
                            readonly property bool selected: win.mode === index
                            width: ListView.view.width
                            height: 42
                            radius: height / 2
                            color: selected ? win.glassAccentFill : (navHover.hovered ? win.glassCard : "transparent")
                            border.width: 1
                            border.color: selected ? win.glassAccentBorder : "transparent"
                            scale: navMouse.pressed ? 0.96 : (navHover.hovered ? 1.012 : 1.0)

                            Behavior on color { ColorAnimation { duration: 150 } }
                            Behavior on border.color { ColorAnimation { duration: 150 } }
                            Behavior on scale { NumberAnimation { duration: 140; easing.type: Easing.OutBack; easing.overshoot: 1.25 } }

                            HoverHandler { id: navHover }

                            RowLayout {
                                anchors.fill: parent
                                anchors.leftMargin: 14
                                anchors.rightMargin: 12
                                spacing: 8

                                Label {
                                    Layout.fillWidth: true
                                    text: modelData.title
                                    elide: Text.ElideRight
                                    font.pixelSize: 13
                                    font.weight: selected ? Font.DemiBold : Font.Medium
                                    color: selected ? theme.foreground : win.mutedText
                                    Behavior on color { ColorAnimation { duration: 150 } }
                                }

                                Rectangle {
                                    Layout.preferredWidth: 22
                                    Layout.preferredHeight: 22
                                    radius: 11
                                    color: selected ? theme.accent : win.glassInset
                                    Behavior on color { ColorAnimation { duration: 170 } }
                                    Label {
                                        anchors.centerIn: parent
                                        text: modelData.key
                                        font.pixelSize: 11
                                        font.bold: selected
                                        color: selected ? theme.accentForeground : win.mutedText
                                    }
                                }
                            }

                            MouseArea {
                                id: navMouse
                                anchors.fill: parent
                                onClicked: win.mode = index
                            }
                        }
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        visible: backend.liveScreenStreaming
                        radius: win.itemRadius
                        color: win.glassAccentFill
                        border.width: 1
                        border.color: win.glassAccentBorder
                        implicitHeight: streamNoticeCol.implicitHeight + 14

                        ColumnLayout {
                            id: streamNoticeCol
                            anchors.fill: parent
                            anchors.margins: 8
                            spacing: 6
                            Label {
                                Layout.fillWidth: true
                                text: qsTr("Live laptop screen streaming")
                                font.pixelSize: 11
                                font.bold: true
                                color: theme.accent
                            }
                            GlassPillButton {
                                Layout.fillWidth: true
                                text: qsTr("Stop Screen Stream")
                                danger: true
                                onClicked: backend.stopLiveScreen()
                            }
                        }
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        visible: backend.incomingCallText !== ""
                        radius: win.itemRadius
                        color: backend.incomingCallState === "offhook" ? win.glassCard : win.dangerColor
                        border.width: 1
                        border.color: win.glassHighlight
                        implicitHeight: callCol.implicitHeight + 16
                        Behavior on color { ColorAnimation { duration: 200 } }
                        Behavior on implicitHeight { NumberAnimation { duration: 160; easing.type: Easing.OutCubic } }

                        SequentialAnimation on scale {
                            running: backend.incomingCallState === "ringing"
                            loops: Animation.Infinite
                            NumberAnimation { to: 1.022; duration: 480; easing.type: Easing.InOutSine }
                            NumberAnimation { to: 1.0; duration: 480; easing.type: Easing.InOutSine }
                        }

                        ColumnLayout {
                            id: callCol
                            anchors.fill: parent
                            anchors.margins: 8
                            spacing: 8

                            property int callElapsedSec: 0
                            function formatCallDur(sec) {
                                const s = Math.max(0, Math.floor(sec))
                                const m = Math.floor(s / 60)
                                const r = s % 60
                                return (m < 10 ? "0" : "") + m + ":" + (r < 10 ? "0" : "") + r
                            }

                            Timer {
                                interval: 1000
                                running: backend.incomingCallState === "offhook" && backend.callStartedAtMs > 0
                                repeat: true
                                triggeredOnStart: true
                                onTriggered: callCol.callElapsedSec = Math.max(0, Math.floor((Date.now() - backend.callStartedAtMs) / 1000))
                            }

                            Label {
                                id: callLabel
                                Layout.fillWidth: true
                                text: backend.incomingCallState === "offhook" && backend.callStartedAtMs > 0
                                    ? "%1 · %2".arg(backend.incomingCallText).arg(callCol.formatCallDur(callCol.callElapsedSec))
                                    : backend.incomingCallText
                                color: backend.incomingCallState === "offhook" ? theme.foreground : "white"
                                font.bold: true
                                wrapMode: Text.Wrap
                                font.pixelSize: 12
                            }

                            Label {
                                Layout.fillWidth: true
                                visible: backend.callAudioActive || !backend.hfpConnected
                                text: backend.callAudioActive
                                    ? qsTr("Laptop mic & speaker active")
                                    : qsTr("Pair Bluetooth for laptop mic & speaker")
                                color: backend.incomingCallState === "offhook" ? win.mutedText : Qt.rgba(1, 1, 1, 0.88)
                                wrapMode: Text.Wrap
                                font.pixelSize: 11
                            }

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 6
                                visible: backend.incomingCallState === "ringing"

                                GlassPillButton {
                                    Layout.fillWidth: true
                                    text: qsTr("Answer")
                                    primary: true
                                    onClicked: backend.respondToCall("answer")
                                }
                                GlassPillButton {
                                    Layout.fillWidth: true
                                    text: qsTr("Decline")
                                    danger: true
                                    onClicked: backend.respondToCall("decline")
                                }
                            }

                            GlassPillButton {
                                Layout.fillWidth: true
                                visible: !backend.hfpConnected
                                text: qsTr("Enable Laptop Call Audio")
                                onClicked: backend.enableLaptopCallAudio()
                            }

                            ColumnLayout {
                                Layout.fillWidth: true
                                spacing: 6
                                visible: backend.incomingCallState === "offhook"

                                RowLayout {
                                    Layout.fillWidth: true
                                    spacing: 6

                                    GlassPillButton {
                                        Layout.fillWidth: true
                                        leftPadding: 10
                                        rightPadding: 10
                                        text: backend.callMuted ? qsTr("Unmute") : qsTr("Mute")
                                        primary: backend.callMuted
                                        onClicked: backend.respondToCall("mute")
                                    }
                                    GlassPillButton {
                                        Layout.fillWidth: true
                                        leftPadding: 10
                                        rightPadding: 10
                                        text: qsTr("Speaker")
                                        primary: backend.callSpeaker
                                        onClicked: backend.respondToCall("speaker")
                                    }
                                }

                                GlassPillButton {
                                    Layout.fillWidth: true
                                    visible: backend.hfpConnected || backend.hfpPaired
                                    text: backend.callAudioActive ? qsTr("Forward to Phone") : qsTr("Move to Laptop")
                                    onClicked: backend.respondToCall(backend.callAudioActive ? "to_phone" : "to_laptop")
                                }

                                GlassPillButton {
                                    Layout.fillWidth: true
                                    text: qsTr("End Call")
                                    danger: true
                                    onClicked: backend.respondToCall("end")
                                }
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 6
                        visible: (backend.phoneConnected || backend.hfpConnected) && backend.incomingCallText === ""

                        TextField {
                            id: sidebarDialInput
                            Layout.fillWidth: true
                            placeholderText: qsTr("Call number...")
                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                            onAccepted: {
                                if (text.trim() !== "") {
                                    backend.dialNumber(text)
                                    text = ""
                                }
                            }
                        }
                        GlassPillButton {
                            leftPadding: 12
                            rightPadding: 12
                            text: qsTr("Call")
                            primary: true
                            enabled: sidebarDialInput.text.trim() !== ""
                            onClicked: {
                                backend.dialNumber(sidebarDialInput.text)
                                sidebarDialInput.text = ""
                            }
                        }
                    }

                    GlassPillButton {
                        id: ringBtn
                        objectName: "ringPhoneButton"
                        Layout.fillWidth: true
                        text: qsTr("Ring Device")
                        primary: backend.phoneConnected
                        enabled: backend.phoneConnected
                        onClicked: backend.ringPhone(true)
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        implicitHeight: statusFoot.implicitHeight + 14
                        radius: 10
                        color: win.glassInset
                        border.width: 1
                        border.color: win.glassBorder

                        Label {
                            id: statusFoot
                            anchors.fill: parent
                            anchors.margins: 7
                            font.pixelSize: 11
                            color: backend.statusIsError ? win.dangerColor : win.mutedText
                            wrapMode: Text.Wrap
                            maximumLineCount: 2
                            elide: Text.ElideRight
                            text: backend.statusText !== "" ? backend.statusText : qsTr("Press ? for shortcuts")
                        }
                    }
                }
            }

            // Floating Liquid Glass Main Content Pane
            Rectangle {
                Layout.fillWidth: true
                Layout.fillHeight: true
                radius: win.glassRadius
                color: win.glassSurface
                border.width: 1
                border.color: win.glassBorder

                Rectangle {
                    anchors.left: parent.left
                    anchors.right: parent.right
                    anchors.top: parent.top
                    anchors.leftMargin: 24
                    anchors.rightMargin: 24
                    anchors.topMargin: 1
                    height: 1
                    color: win.glassHighlight
                    opacity: 0.7
                }

                NumberAnimation {
                    id: pageFadeAnim
                    property: "opacity"
                    from: 0.65
                    to: 1.0
                    duration: 160
                    easing.type: Easing.OutCubic
                }

                StackLayout {
                    id: pages
                    objectName: "pages"
                    anchors.fill: parent
                    currentIndex: win.mode
                    onCurrentIndexChanged: {
                        const page = pages.children[currentIndex]
                        if (page) {
                            pageFadeAnim.stop()
                            pageFadeAnim.target = page
                            pageFadeAnim.start()
                        }
                    }

                    // Page 0: Connect & Pair
                    Item {
                        ScrollView {
                            id: pairScroll
                            anchors.fill: parent
                            anchors.margins: 24
                            contentWidth: availableWidth
                            clip: true

                            ColumnLayout {
                                width: pairScroll.availableWidth
                                spacing: 18

                                RowLayout {
                                    Layout.fillWidth: true
                                    spacing: 12

                                    ColumnLayout {
                                        Layout.fillWidth: true
                                        spacing: 4

                                        Label {
                                            Layout.fillWidth: true
                                            text: qsTr("Device & Omarchy Link")
                                            font.pixelSize: 24
                                            font.bold: true
                                        }

                                        Label {
                                            Layout.fillWidth: true
                                            wrapMode: Text.Wrap
                                            font.pixelSize: 13
                                            color: win.mutedText
                                            text: backend.phoneConnected
                                                ? qsTr("Connected to %1 (%2) at %3. Battery %4%%5.")
                                                    .arg(backend.deviceName)
                                                    .arg(backend.deviceModel)
                                                    .arg(backend.deviceIp)
                                                    .arg(backend.phoneBattery >= 0 ? backend.phoneBattery : 0)
                                                    .arg(backend.phoneCharging ? qsTr(" charging") : "")
                                                : qsTr("Scan the Pair QR in the Omarlexy Android app, or scan the Web & APK QR from any phone, tablet, or computer.")
                                        }
                                    }

                                    GlassPillButton {
                                        visible: backend.phoneConnected
                                        text: qsTr("Disconnect")
                                        danger: true
                                        onClicked: backend.disconnectPhone()
                                    }
                                }

                                RowLayout {
                                    Layout.fillWidth: true
                                    spacing: 16

                                    Rectangle {
                                        Layout.fillWidth: true
                                        Layout.fillHeight: true
                                        implicitHeight: pairCol.implicitHeight + 32
                                        radius: win.cardRadius
                                        color: win.glassCard
                                        border.width: 1
                                        border.color: win.glassBorder

                                        ColumnLayout {
                                            id: pairCol
                                            anchors.fill: parent
                                            anchors.margins: 16
                                            spacing: 12

                                            Label {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: qsTr("Pair Device QR")
                                                font.pixelSize: 15
                                                font.weight: Font.DemiBold
                                            }

                                            Rectangle {
                                                Layout.alignment: Qt.AlignHCenter
                                                Layout.preferredWidth: 192
                                                Layout.preferredHeight: 192
                                                radius: win.itemRadius
                                                color: "white"

                                                Image {
                                                    anchors.fill: parent
                                                    anchors.margins: 4
                                                    source: backend.pairQrSource
                                                    sourceSize.width: 440
                                                    sourceSize.height: 440
                                                    fillMode: Image.PreserveAspectFit
                                                    smooth: false
                                                }
                                            }

                                            Rectangle {
                                                Layout.alignment: Qt.AlignHCenter
                                                implicitWidth: codeLbl.implicitWidth + 28
                                                implicitHeight: codeLbl.implicitHeight + 12
                                                radius: win.itemRadius
                                                color: win.glassInset
                                                border.width: 1
                                                border.color: win.glassAccentBorder

                                                Label {
                                                    id: codeLbl
                                                    objectName: "pairingCodeLabel"
                                                    anchors.centerIn: parent
                                                    text: qsTr("Code: %1").arg(backend.pairingCode)
                                                    font.pixelSize: 18
                                                    font.bold: true
                                                    font.family: "monospace"
                                                    color: theme.accent
                                                }
                                            }

                                            Label {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: "%1:%2".arg(backend.localIp).arg(backend.tlsPort)
                                                font.pixelSize: 12
                                                color: win.mutedText
                                            }

                                            RowLayout {
                                                Layout.alignment: Qt.AlignHCenter
                                                spacing: 8

                                                GlassPillButton {
                                                    text: qsTr("Copy Code")
                                                    onClicked: backend.copyPairingCode()
                                                }

                                                GlassPillButton {
                                                    text: qsTr("New Code")
                                                    primary: true
                                                    onClicked: backend.regenerateCode()
                                                }
                                            }
                                        }
                                    }

                                    Rectangle {
                                        Layout.fillWidth: true
                                        Layout.fillHeight: true
                                        implicitHeight: apkCol.implicitHeight + 32
                                        radius: win.cardRadius
                                        color: win.glassCard
                                        border.width: 1
                                        border.color: win.glassBorder

                                        ColumnLayout {
                                            id: apkCol
                                            anchors.fill: parent
                                            anchors.margins: 16
                                            spacing: 12

                                            Label {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: qsTr("APK & Web Companion")
                                                font.pixelSize: 15
                                                font.weight: Font.DemiBold
                                            }

                                            Rectangle {
                                                Layout.alignment: Qt.AlignHCenter
                                                Layout.preferredWidth: 192
                                                Layout.preferredHeight: 192
                                                radius: win.itemRadius
                                                color: "white"

                                                Image {
                                                    anchors.fill: parent
                                                    anchors.margins: 4
                                                    source: backend.apkQrSource
                                                    sourceSize.width: 440
                                                    sourceSize.height: 440
                                                    fillMode: Image.PreserveAspectFit
                                                    smooth: false
                                                }
                                            }

                                            Label {
                                                Layout.fillWidth: true
                                                horizontalAlignment: Text.AlignHCenter
                                                wrapMode: Text.Wrap
                                                font.pixelSize: 12
                                                text: backend.apkAvailable
                                                    ? qsTr("Open http://%1:%2/ on any device for Web Companion or APK").arg(backend.localIp).arg(backend.httpPort)
                                                    : qsTr("Web Companion: http://%1:%2/ (APK not built yet)").arg(backend.localIp).arg(backend.httpPort)
                                                color: win.mutedText
                                            }

                                            Item { Layout.fillHeight: true }

                                            GlassPillButton {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: qsTr("Install APK via ADB")
                                                enabled: backend.apkAvailable && backend.adbAvailable
                                                onClicked: backend.installApkOnPhone()
                                            }
                                        }
                                    }
                                }

                                Rectangle {
                                    Layout.fillWidth: true
                                    implicitHeight: callAudioRow.implicitHeight + 24
                                    radius: win.cardRadius
                                    color: win.glassCard
                                    border.width: 1
                                    border.color: backend.hfpConnected ? win.glassAccentBorder : win.glassBorder

                                    RowLayout {
                                        id: callAudioRow
                                        anchors.fill: parent
                                        anchors.margins: 12
                                        spacing: 12

                                        ColumnLayout {
                                            Layout.fillWidth: true
                                            spacing: 3

                                            Label {
                                                Layout.fillWidth: true
                                                text: qsTr("Laptop Call Audio (Bluetooth)")
                                                font.pixelSize: 14
                                                font.weight: Font.DemiBold
                                            }

                                            Label {
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                                font.pixelSize: 12
                                                color: backend.hfpConnected ? win.successColor : win.mutedText
                                                text: backend.callAudioActive
                                                    ? qsTr("Laptop mic & speaker active for phone call")
                                                    : (backend.hfpConnected
                                                        ? qsTr("Connected (%1) — answer calls right on this laptop").arg(backend.hfpDeviceName !== "" ? backend.hfpDeviceName : qsTr("Phone"))
                                                        : (backend.hfpPaired
                                                            ? qsTr("Paired with %1 — click Connect Audio to use laptop mic & speaker").arg(backend.hfpDeviceName !== "" ? backend.hfpDeviceName : qsTr("Phone"))
                                                            : qsTr("Pair Bluetooth once so calls play through your laptop speaker & mic even when your phone is across the room")))
                                            }
                                        }

                                        GlassPillButton {
                                            text: backend.hfpConnected ? qsTr("Reconnect Audio") : qsTr("Enable Laptop Call Audio")
                                            primary: !backend.hfpConnected
                                            onClicked: backend.enableLaptopCallAudio()
                                        }
                                    }
                                }

                                Label {
                                    Layout.fillWidth: true
                                    text: qsTr("Paired Devices")
                                    font.pixelSize: 14
                                    font.weight: Font.DemiBold
                                }

                                Label {
                                    Layout.fillWidth: true
                                    visible: backend.pairedDevices.length === 0
                                    text: qsTr("No devices paired yet.")
                                    color: win.mutedText
                                }

                                Repeater {
                                    model: backend.pairedDevices
                                    delegate: Rectangle {
                                        required property var modelData
                                        Layout.fillWidth: true
                                        implicitHeight: 54
                                        radius: win.itemRadius
                                        color: win.glassCard
                                        border.width: 1
                                        border.color: win.glassBorder

                                        RowLayout {
                                            anchors.fill: parent
                                            anchors.leftMargin: 14
                                            anchors.rightMargin: 12
                                            spacing: 10

                                            Label {
                                                Layout.fillWidth: true
                                                text: "%1 (%2)".arg(modelData.deviceName || qsTr("Android Device")).arg(modelData.model || "")
                                                font.weight: Font.Medium
                                                elide: Text.ElideRight
                                            }
                                            GlassPillButton {
                                                text: qsTr("Unpair")
                                                danger: true
                                                onClicked: backend.unpairDevice(modelData.deviceId)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Page 1: Share & Clipboard
                    Item {
                        ColumnLayout {
                            anchors.fill: parent
                            anchors.margins: 24
                            spacing: 14

                            Label {
                                text: qsTr("Share & Live Clipboard")
                                font.pixelSize: 24
                                font.bold: true
                            }

                            Rectangle {
                                Layout.fillWidth: true
                                implicitHeight: shareTopRow.implicitHeight + 20
                                radius: win.cardRadius
                                color: win.glassCard
                                border.width: 1
                                border.color: win.glassBorder

                                RowLayout {
                                    id: shareTopRow
                                    anchors.fill: parent
                                    anchors.margins: 10
                                    spacing: 10

                                    Switch {
                                        text: qsTr("Auto-sync clipboard with connected device")
                                        checked: backend.clipboardSyncEnabled
                                        onToggled: backend.clipboardSyncEnabled = checked
                                    }

                                    Item { Layout.fillWidth: true }

                                    GlassPillButton {
                                        id: sendFilesBtn
                                        text: qsTr("Send Files (F)")
                                        primary: true
                                        onClicked: backend.sendFilesPrompt()
                                    }

                                    GlassPillButton {
                                        text: qsTr("Push Clipboard (C)")
                                        onClicked: backend.sendClipboardNow()
                                    }
                                }
                            }

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 10

                                TextField {
                                    id: shareInput
                                    Layout.fillWidth: true
                                    Layout.alignment: Qt.AlignVCenter
                                    placeholderText: qsTr("Type text or paste a URL to send to your device...")
                                    onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                    onAccepted: {
                                        if (text.indexOf("http://") === 0 || text.indexOf("https://") === 0)
                                            backend.sendUrlToPhone(text)
                                        else
                                            backend.sendTextToPhone(text)
                                        text = ""
                                    }
                                }
                                GlassPillButton {
                                    Layout.alignment: Qt.AlignVCenter
                                    text: qsTr("Send Text")
                                    primary: true
                                    onClicked: {
                                        backend.sendTextToPhone(shareInput.text)
                                        shareInput.text = ""
                                    }
                                }
                                GlassPillButton {
                                    Layout.alignment: Qt.AlignVCenter
                                    text: qsTr("Open URL")
                                    onClicked: {
                                        backend.sendUrlToPhone(shareInput.text)
                                        shareInput.text = ""
                                    }
                                }
                            }

                            Rectangle {
                                Layout.fillWidth: true
                                visible: backend.transferStatus !== ""
                                implicitHeight: 56
                                radius: win.itemRadius
                                color: win.glassCard
                                border.width: 1
                                border.color: win.glassBorder

                                ColumnLayout {
                                    anchors.fill: parent
                                    anchors.margins: 12
                                    spacing: 5
                                    Label { text: backend.transferStatus; font.pixelSize: 12 }
                                    ProgressBar {
                                        Layout.fillWidth: true
                                        value: backend.transferProgress
                                    }
                                }
                            }

                            Label {
                                text: qsTr("Latest Shared Clipboard")
                                font.pixelSize: 14
                                font.weight: Font.DemiBold
                            }

                            Rectangle {
                                Layout.fillWidth: true
                                Layout.fillHeight: true
                                radius: win.cardRadius
                                color: win.glassInset
                                border.width: 1
                                border.color: win.glassBorder

                                Label {
                                    anchors.fill: parent
                                    anchors.margins: 16
                                    wrapMode: Text.Wrap
                                    text: backend.latestClipboard !== ""
                                        ? backend.latestClipboard
                                        : qsTr("Drop files anywhere on this window or copy text on either device.")
                                    color: backend.latestClipboard !== "" ? theme.foreground : win.mutedText
                                }
                            }
                        }
                    }

                    // Page 2: Device Files Browser
                    Item {
                        ColumnLayout {
                            anchors.fill: parent
                            anchors.margins: 24
                            spacing: 14

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 10

                                Label {
                                    Layout.fillWidth: true
                                    text: qsTr("Device Storage · %1").arg(backend.phonePath)
                                    font.pixelSize: 22
                                    font.bold: true
                                    elide: Text.ElideMiddle
                                }
                                GlassPillButton {
                                    text: qsTr("Up")
                                    onClicked: backend.browsePhoneParent()
                                }
                                GlassPillButton {
                                    text: qsTr("Refresh")
                                    primary: true
                                    onClicked: backend.browsePhonePath(backend.phonePath)
                                }
                            }

                            Rectangle {
                                Layout.fillWidth: true
                                Layout.fillHeight: true
                                radius: win.cardRadius
                                color: win.glassCard
                                border.width: 1
                                border.color: win.glassBorder

                                ListView {
                                    anchors.fill: parent
                                    anchors.margins: 10
                                    clip: true
                                    model: backend.phoneEntries
                                    spacing: 4
                                    delegate: Rectangle {
                                        required property var modelData
                                        width: ListView.view.width
                                        height: 46
                                        radius: win.itemRadius
                                        color: fileHover.hovered ? win.glassInset : "transparent"

                                        HoverHandler { id: fileHover }

                                        RowLayout {
                                            anchors.fill: parent
                                            anchors.leftMargin: 12
                                            anchors.rightMargin: 10
                                            spacing: 10

                                            Label {
                                                text: modelData.isDir ? "[DIR]" : "[FILE]"
                                                color: modelData.isDir ? theme.accent : win.mutedText
                                                font.pixelSize: 11
                                                font.bold: true
                                            }
                                            Label {
                                                Layout.fillWidth: true
                                                text: modelData.name || ""
                                                elide: Text.ElideRight
                                            }
                                            GlassPillButton {
                                                text: modelData.isDir ? qsTr("Open") : qsTr("Download")
                                                onClicked: {
                                                    if (modelData.isDir)
                                                        backend.browsePhonePath(modelData.path)
                                                    else
                                                        backend.downloadPhoneFile(modelData.path)
                                                }
                                            }
                                        }
                                    }
                                }

                                Label {
                                    anchors.centerIn: parent
                                    visible: backend.phoneEntries.length === 0
                                    text: backend.phoneConnected
                                        ? qsTr("Press Refresh to browse device storage")
                                        : qsTr("Connect an Android device to browse files")
                                    color: win.mutedText
                                }
                            }
                        }
                    }

                    // Page 3: Notifications & SMS
                    Item {
                        ColumnLayout {
                            anchors.fill: parent
                            anchors.margins: 24
                            spacing: 14

                            RowLayout {
                                Layout.fillWidth: true
                                Label {
                                    Layout.fillWidth: true
                                    text: qsTr("Notifications & SMS")
                                    font.pixelSize: 24
                                    font.bold: true
                                }
                                GlassPillButton {
                                    text: qsTr("Load SMS Threads")
                                    primary: true
                                    onClicked: backend.refreshSmsThreads()
                                }
                            }

                            RowLayout {
                                Layout.fillWidth: true
                                Layout.fillHeight: true
                                spacing: 14

                                Rectangle {
                                    Layout.fillWidth: true
                                    Layout.fillHeight: true
                                    radius: win.cardRadius
                                    color: win.glassCard
                                    border.width: 1
                                    border.color: win.glassBorder

                                    ListView {
                                        anchors.fill: parent
                                        anchors.margins: 10
                                        clip: true
                                        spacing: 8
                                        model: backend.phoneNotifications
                                        delegate: Rectangle {
                                            required property var modelData
                                            width: ListView.view.width
                                            implicitHeight: notifCol.implicitHeight + 18
                                            radius: win.itemRadius
                                            color: win.glassInset
                                            border.width: 1
                                            border.color: win.glassBorder

                                            ColumnLayout {
                                                id: notifCol
                                                anchors.fill: parent
                                                anchors.margins: 10
                                                spacing: 6

                                                RowLayout {
                                                    Layout.fillWidth: true
                                                    Label {
                                                        Layout.fillWidth: true
                                                        text: "%1 · %2".arg(modelData.app || "").arg(modelData.title || "")
                                                        font.bold: true
                                                        elide: Text.ElideRight
                                                    }
                                                    GlassPillButton {
                                                        text: qsTr("Clear")
                                                        onClicked: backend.dismissNotification(modelData.key)
                                                    }
                                                }
                                                Label {
                                                    Layout.fillWidth: true
                                                    text: modelData.text || ""
                                                    wrapMode: Text.Wrap
                                                }
                                                RowLayout {
                                                    Layout.fillWidth: true
                                                    visible: Boolean(modelData.canReply)
                                                    TextField {
                                                        id: replyBox
                                                        Layout.fillWidth: true
                                                        placeholderText: qsTr("Reply...")
                                                        onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                                        onAccepted: {
                                                            backend.replyNotification(modelData.key, text)
                                                            text = ""
                                                        }
                                                    }
                                                    GlassPillButton {
                                                        text: qsTr("Send")
                                                        primary: true
                                                        onClicked: {
                                                            backend.replyNotification(modelData.key, replyBox.text)
                                                            replyBox.text = ""
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    Label {
                                        anchors.centerIn: parent
                                        visible: backend.phoneNotifications.length === 0
                                        text: qsTr("No active device notifications")
                                        color: win.mutedText
                                    }
                                }

                                Rectangle {
                                    Layout.preferredWidth: 340
                                    Layout.fillHeight: true
                                    radius: win.cardRadius
                                    color: win.glassCard
                                    border.width: 1
                                    border.color: win.glassBorder

                                    ColumnLayout {
                                        anchors.fill: parent
                                        anchors.margins: 14
                                        spacing: 8

                                        RowLayout {
                                            Layout.fillWidth: true
                                            Label {
                                                Layout.fillWidth: true
                                                text: qsTr("Make a Call")
                                                font.pixelSize: 15
                                                font.weight: Font.DemiBold
                                            }
                                            GlassPillButton {
                                                leftPadding: 10
                                                rightPadding: 10
                                                text: qsTr("Contacts")
                                                onClicked: backend.refreshContacts()
                                            }
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 6
                                            TextField {
                                                id: pageDialAddr
                                                Layout.fillWidth: true
                                                placeholderText: qsTr("Number or search contact...")
                                                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                                onAccepted: backend.dialNumber(text)
                                            }
                                            GlassPillButton {
                                                leftPadding: 14
                                                rightPadding: 14
                                                text: qsTr("Call")
                                                primary: true
                                                enabled: pageDialAddr.text.trim() !== ""
                                                onClicked: backend.dialNumber(pageDialAddr.text)
                                            }
                                        }

                                        ListView {
                                            Layout.fillWidth: true
                                            Layout.preferredHeight: backend.phoneContacts.length > 0 ? 110 : 0
                                            visible: backend.phoneContacts.length > 0
                                            clip: true
                                            spacing: 4
                                            model: backend.phoneContacts
                                            delegate: Rectangle {
                                                required property var modelData
                                                readonly property string q: pageDialAddr.text.trim().toLowerCase()
                                                readonly property bool matches: q === ""
                                                    || (modelData.name || "").toLowerCase().indexOf(q) >= 0
                                                    || (modelData.number || "").toLowerCase().indexOf(q) >= 0
                                                width: ListView.view.width
                                                height: matches ? 36 : 0
                                                visible: matches
                                                radius: win.itemRadius
                                                color: win.glassInset
                                                border.width: 1
                                                border.color: win.glassBorder

                                                RowLayout {
                                                    anchors.fill: parent
                                                    anchors.leftMargin: 8
                                                    anchors.rightMargin: 6
                                                    spacing: 6
                                                    Label {
                                                        Layout.fillWidth: true
                                                        text: "%1 · %2".arg(modelData.name || "").arg(modelData.number || "")
                                                        font.pixelSize: 12
                                                        elide: Text.ElideRight
                                                    }
                                                    GlassPillButton {
                                                        implicitHeight: 28
                                                        leftPadding: 10
                                                        rightPadding: 10
                                                        text: qsTr("Call")
                                                        onClicked: backend.dialNumber(modelData.number || "")
                                                    }
                                                }
                                            }
                                        }

                                        Rectangle {
                                            Layout.fillWidth: true
                                            Layout.preferredHeight: 1
                                            color: win.glassBorder
                                        }

                                        Label { text: qsTr("Quick SMS"); font.pixelSize: 15; font.weight: Font.DemiBold }
                                        TextField {
                                            id: smsAddr
                                            Layout.fillWidth: true
                                            placeholderText: qsTr("Phone number")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                        }
                                        TextField {
                                            id: smsBody
                                            Layout.fillWidth: true
                                            placeholderText: qsTr("Message")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onAccepted: {
                                                backend.sendSms(smsAddr.text, smsBody.text)
                                                smsBody.text = ""
                                            }
                                        }
                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 6
                                            GlassPillButton {
                                                Layout.fillWidth: true
                                                text: qsTr("Send SMS")
                                                primary: true
                                                onClicked: {
                                                    backend.sendSms(smsAddr.text, smsBody.text)
                                                    smsBody.text = ""
                                                }
                                            }
                                            GlassPillButton {
                                                leftPadding: 12
                                                rightPadding: 12
                                                text: qsTr("Call")
                                                enabled: smsAddr.text.trim() !== ""
                                                onClicked: backend.dialNumber(smsAddr.text)
                                            }
                                        }
                                        ListView {
                                            Layout.fillWidth: true
                                            Layout.fillHeight: true
                                            clip: true
                                            model: backend.smsThreads
                                            spacing: 5
                                            delegate: Rectangle {
                                                required property var modelData
                                                width: ListView.view.width
                                                height: 46
                                                radius: win.itemRadius
                                                color: win.glassInset
                                                border.width: 1
                                                border.color: win.glassBorder
                                                ColumnLayout {
                                                    anchors.fill: parent
                                                    anchors.margins: 8
                                                    Label {
                                                        text: modelData.address || ""
                                                        font.bold: true
                                                        elide: Text.ElideRight
                                                    }
                                                    Label {
                                                        text: modelData.snippet || ""
                                                        font.pixelSize: 11
                                                        color: win.mutedText
                                                        elide: Text.ElideRight
                                                    }
                                                }
                                                MouseArea {
                                                    anchors.fill: parent
                                                    onClicked: smsAddr.text = modelData.address || ""
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Page 4: Mirror & Camera
                    Item {
                        ScrollView {
                            id: mirrorScroll
                            anchors.fill: parent
                            anchors.margins: 24
                            contentWidth: availableWidth
                            clip: true

                            ColumnLayout {
                                width: mirrorScroll.availableWidth
                                spacing: 16

                                Label {
                                    text: qsTr("Screen Mirror & Device Camera")
                                    font.pixelSize: 24
                                    font.bold: true
                                }

                                Rectangle {
                                    Layout.fillWidth: true
                                    implicitHeight: mirrorCtrlCol.implicitHeight + 28
                                    radius: win.cardRadius
                                    color: win.glassCard
                                    border.width: 1
                                    border.color: win.glassBorder

                                    ColumnLayout {
                                        id: mirrorCtrlCol
                                        anchors.fill: parent
                                        anchors.margins: 14
                                        spacing: 12

                                        Label {
                                            Layout.fillWidth: true
                                            wrapMode: Text.Wrap
                                            color: backend.scrcpyAvailable ? win.mutedText : win.dangerColor
                                            text: backend.scrcpyAvailable
                                                ? qsTr("ADB: %1 · scrcpy ready").arg(backend.adbStatus)
                                                : qsTr("scrcpy is not installed. Run: omarchy pkg add scrcpy android-tools")
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 10

                                            GlassPillButton {
                                                id: mirrorBtn
                                                text: qsTr("Mirror Phone Screen (M)")
                                                primary: true
                                                enabled: backend.scrcpyAvailable
                                                onClicked: backend.startMirror(turnOffSwitch.checked, true)
                                            }
                                            GlassPillButton {
                                                text: qsTr("Camera (scrcpy)")
                                                enabled: backend.scrcpyAvailable
                                                onClicked: backend.startScrcpyCamera("back")
                                            }
                                            GlassPillButton {
                                                text: backend.phoneCameraStreaming ? qsTr("Stop Wi-Fi Cam") : qsTr("Stream Wi-Fi Cam")
                                                enabled: backend.phoneConnected
                                                onClicked: backend.togglePhoneCameraStream("back")
                                            }
                                            GlassPillButton {
                                                visible: backend.scrcpyRunning
                                                text: qsTr("Stop scrcpy")
                                                danger: true
                                                onClicked: backend.stopScrcpy()
                                            }
                                        }

                                        Switch {
                                            id: turnOffSwitch
                                            text: qsTr("Turn off phone screen while mirroring")
                                        }
                                    }
                                }

                                Rectangle {
                                    Layout.fillWidth: true
                                    visible: backend.phoneCameraStreaming || backend.cameraFrameCounter > 0
                                    implicitHeight: 240
                                    radius: win.cardRadius
                                    color: "black"
                                    border.width: 1
                                    border.color: win.glassBorder
                                    Image {
                                        anchors.fill: parent
                                        anchors.margins: 4
                                        fillMode: Image.PreserveAspectFit
                                        source: "image://camera/latest?" + backend.cameraFrameCounter
                                    }
                                }

                                Rectangle {
                                    Layout.fillWidth: true
                                    implicitHeight: adbCol.implicitHeight + 28
                                    radius: win.cardRadius
                                    color: win.glassCard
                                    border.width: 1
                                    border.color: win.glassBorder

                                    ColumnLayout {
                                        id: adbCol
                                        anchors.fill: parent
                                        anchors.margins: 14
                                        spacing: 12

                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 10
                                            Label { Layout.fillWidth: true; text: qsTr("Wireless ADB Setup"); font.pixelSize: 15; font.weight: Font.DemiBold }
                                            GlassPillButton {
                                                text: qsTr("Refresh ADB")
                                                onClicked: backend.refreshAdb()
                                            }
                                            GlassPillButton {
                                                text: qsTr("Enable Wi-Fi 5555")
                                                onClicked: backend.enableTcpipAdb()
                                            }
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 10
                                            TextField {
                                                id: adbHost
                                                Layout.fillWidth: true
                                                Layout.alignment: Qt.AlignVCenter
                                                placeholderText: qsTr("Device IP (e.g. 192.168.1.42)")
                                                text: backend.deviceIp
                                                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            }
                                            TextField {
                                                id: adbPort
                                                Layout.preferredWidth: 112
                                                Layout.alignment: Qt.AlignVCenter
                                                placeholderText: qsTr("Port")
                                                text: "5555"
                                                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            }
                                            TextField {
                                                id: adbCode
                                                Layout.preferredWidth: 128
                                                Layout.alignment: Qt.AlignVCenter
                                                placeholderText: qsTr("Pair code")
                                                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            }
                                            GlassPillButton {
                                                Layout.alignment: Qt.AlignVCenter
                                                text: qsTr("Pair")
                                                onClicked: backend.pairWirelessAdb(adbHost.text, parseInt(adbPort.text), adbCode.text)
                                            }
                                            GlassPillButton {
                                                Layout.alignment: Qt.AlignVCenter
                                                text: qsTr("Connect")
                                                primary: true
                                                onClicked: backend.connectWirelessAdb(adbHost.text, parseInt(adbPort.text))
                                            }
                                        }

                                        Repeater {
                                            model: backend.adbDevices
                                            delegate: Label {
                                                required property var modelData
                                                text: "• %1 (%2) — %3".arg(modelData.model).arg(modelData.serial).arg(modelData.state)
                                                font.pixelSize: 12
                                                color: win.mutedText
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Page 5: Remote & Security
                    Item {
                        ScrollView {
                            id: secScroll
                            anchors.fill: parent
                            anchors.margins: 24
                            contentWidth: availableWidth
                            clip: true

                            ColumnLayout {
                                width: secScroll.availableWidth
                                spacing: 16

                                Label {
                                    text: qsTr("Remote Laptop Access & Security")
                                    font.pixelSize: 24
                                    font.bold: true
                                }

                                Rectangle {
                                    Layout.fillWidth: true
                                    implicitHeight: secCol.implicitHeight + 28
                                    radius: win.cardRadius
                                    color: win.glassCard
                                    border.width: 1
                                    border.color: win.glassBorder

                                    ColumnLayout {
                                        id: secCol
                                        anchors.fill: parent
                                        anchors.margins: 14
                                        spacing: 12

                                        Label {
                                            Layout.fillWidth: true
                                            wrapMode: Text.Wrap
                                            color: win.mutedText
                                            text: qsTr("Full terminal (PTY), live laptop screen, Omarchy Menu, wireless touchpad/keyboard, media, MIDI, and system controls require verifying your laptop login password via PAM.")
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 12

                                            Label {
                                                Layout.fillWidth: true
                                                font.bold: true
                                                text: backend.activeRemoteSessions > 0
                                                    ? qsTr("%Ln active unlocked session(s)", "", backend.activeRemoteSessions)
                                                    : qsTr("Remote control is currently locked")
                                                color: backend.activeRemoteSessions > 0 ? theme.accent : theme.foreground
                                            }

                                            GlassPillButton {
                                                text: qsTr("Lock Remote Access (L)")
                                                danger: backend.activeRemoteSessions > 0
                                                enabled: backend.activeRemoteSessions > 0
                                                onClicked: backend.lockRemoteAccess()
                                            }
                                        }

                                        Rectangle {
                                            Layout.fillWidth: true
                                            Layout.preferredHeight: 1
                                            color: win.glassBorder
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 16

                                            Switch {
                                                text: qsTr("Allow Live Screen Stream")
                                                checked: backend.allowLiveScreen
                                                enabled: backend.grimAvailable
                                                onToggled: backend.allowLiveScreen = checked
                                            }

                                            Switch {
                                                text: qsTr("Allow Omarchy Menu Access")
                                                checked: backend.allowOmarchyMenu
                                                onToggled: backend.allowOmarchyMenu = checked
                                            }
                                        }

                                        Switch {
                                            text: qsTr("Keep running in background when closed or locked")
                                            checked: backend.backgroundServiceEnabled
                                            onToggled: backend.backgroundServiceEnabled = checked
                                        }

                                        Label {
                                            Layout.fillWidth: true
                                            elide: Text.ElideRight
                                            font.pixelSize: 12
                                            color: backend.midiAvailable ? win.successColor : win.mutedText
                                            text: backend.midiAvailable
                                                ? qsTr("MIDI: %1").arg(backend.midiPortName)
                                                : qsTr("MIDI unavailable")
                                        }
                                    }
                                }

                                RowLayout {
                                    Layout.fillWidth: true
                                    Label { Layout.fillWidth: true; text: qsTr("Custom Commands Runnable from Device"); font.pixelSize: 15; font.weight: Font.DemiBold }
                                    GlassPillButton {
                                        text: qsTr("Add Command")
                                        primary: true
                                        onClicked: cmdDialog.open()
                                    }
                                }

                                Repeater {
                                    model: backend.customCommands
                                    delegate: Rectangle {
                                        required property var modelData
                                        Layout.fillWidth: true
                                        implicitHeight: 52
                                        radius: win.itemRadius
                                        color: win.glassCard
                                        border.width: 1
                                        border.color: win.glassBorder

                                        RowLayout {
                                            anchors.fill: parent
                                            anchors.leftMargin: 14
                                            anchors.rightMargin: 12
                                            spacing: 10

                                            Label {
                                                Layout.preferredWidth: 160
                                                text: modelData.label || ""
                                                font.weight: Font.DemiBold
                                                elide: Text.ElideRight
                                            }
                                            Label {
                                                Layout.fillWidth: true
                                                text: modelData.command || ""
                                                color: win.mutedText
                                                elide: Text.ElideRight
                                            }
                                            GlassPillButton {
                                                text: qsTr("Remove")
                                                danger: true
                                                onClicked: backend.removeCustomCommand(modelData.id)
                                            }
                                        }
                                    }
                                }

                                Label { text: qsTr("Recent Activity"); font.pixelSize: 15; font.weight: Font.DemiBold }

                                Rectangle {
                                    Layout.fillWidth: true
                                    visible: backend.activityLog.length > 0
                                    implicitHeight: actCol.implicitHeight + 24
                                    radius: win.cardRadius
                                    color: win.glassInset
                                    border.width: 1
                                    border.color: win.glassBorder

                                    ColumnLayout {
                                        id: actCol
                                        anchors.fill: parent
                                        anchors.margins: 12
                                        spacing: 4

                                        Repeater {
                                            model: backend.activityLog
                                            delegate: Label {
                                                required property var modelData
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                                font.pixelSize: 12
                                                color: modelData.isError ? win.dangerColor : win.mutedText
                                                text: "[%1] %2".arg(modelData.time || "").arg(modelData.message || "")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Dialog {
        id: cmdDialog
        anchors.centerIn: Overlay.overlay
        modal: true
        title: qsTr("Add Remote Command")
        Material.roundedScale: theme.radius
        background: Rectangle {
            color: theme.background
            border.color: win.glassBorder
            radius: win.glassRadius
        }
        standardButtons: Dialog.Ok | Dialog.Cancel
        onOpened: {
            cmdLabelField.text = ""
            cmdExecField.text = ""
            cmdLabelField.forceActiveFocus()
        }
        onAccepted: backend.addCustomCommand(cmdLabelField.text, cmdExecField.text)

        ColumnLayout {
            implicitWidth: 360
            spacing: 10
            LayoutMirroring.enabled: win.rightToLeft
            LayoutMirroring.childrenInherit: true

            TextField {
                id: cmdLabelField
                Layout.fillWidth: true
                placeholderText: qsTr("Button label (e.g. Update Omarchy)")
                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
            }
            TextField {
                id: cmdExecField
                Layout.fillWidth: true
                placeholderText: qsTr("Shell command")
                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                onAccepted: cmdDialog.accept()
            }
        }
    }

    Popup {
        id: help
        objectName: "help"
        anchors.centerIn: Overlay.overlay
        modal: true
        focus: true
        padding: 24
        background: Rectangle {
            color: theme.background
            border.color: win.glassBorder
            radius: win.glassRadius
        }

        ColumnLayout {
            spacing: 10
            LayoutMirroring.enabled: win.rightToLeft
            LayoutMirroring.childrenInherit: true

            Repeater {
                model: [
                    { keys: "1 – 6", action: qsTr("Switch section") },
                    { keys: "Space", action: qsTr("Primary action for current section") },
                    { keys: "F", action: qsTr("Send files to connected device") },
                    { keys: "C", action: qsTr("Push desktop clipboard to device") },
                    { keys: "R", action: qsTr("Ring connected device") },
                    { keys: "M", action: qsTr("Mirror phone screen via scrcpy") },
                    { keys: "L", action: qsTr("Lock remote laptop & terminal access") },
                    { keys: "?", action: qsTr("Show or hide the shortcuts") },
                    { keys: "Q", action: qsTr("Quit") }
                ]
                delegate: RowLayout {
                    required property var modelData
                    spacing: 24

                    Rectangle {
                        Layout.preferredWidth: 74
                        Layout.preferredHeight: 26
                        radius: 13
                        color: win.glassAccentFill
                        border.width: 1
                        border.color: win.glassAccentBorder
                        Label {
                            anchors.centerIn: parent
                            text: modelData.keys
                            color: theme.accent
                            font.pixelSize: 12
                            font.bold: true
                        }
                    }
                    Label { text: modelData.action }
                }
            }
        }
    }
}

import QtQuick
import QtQuick.Controls
import QtQuick.Controls.Material
import QtQuick.Layouts

ApplicationWindow {
    id: win
    width: 1080
    height: 720
    minimumWidth: 760
    minimumHeight: 520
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

    // iOS 26 Liquid Glass surface tokens derived live from the Omarchy theme.
    readonly property int glassRadius: Math.max(18, theme.radius)
    readonly property int cardRadius: Math.max(16, theme.radius)
    readonly property int itemRadius: Math.max(11, theme.radius)
    readonly property color glassSurface: theme.light
        ? Qt.rgba(1, 1, 1, 0.72)
        : Qt.rgba(1, 1, 1, 0.055)
    readonly property color glassCard: theme.light
        ? Qt.rgba(1, 1, 1, 0.84)
        : Qt.rgba(1, 1, 1, 0.075)
    readonly property color glassInset: theme.light
        ? Qt.rgba(0, 0, 0, 0.04)
        : Qt.rgba(0, 0, 0, 0.24)
    readonly property color glassBorder: theme.light
        ? Qt.rgba(0, 0, 0, 0.10)
        : Qt.rgba(1, 1, 1, 0.15)
    readonly property color glassHighlight: theme.light
        ? Qt.rgba(1, 1, 1, 0.95)
        : Qt.rgba(1, 1, 1, 0.26)
    readonly property color glassAccentFill: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, theme.light ? 0.16 : 0.20)
    readonly property color glassAccentBorder: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, 0.48)
    readonly property color mutedText: theme.colors.dark_foreground || theme.colors.muted || Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.65)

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
        focusPolicy: Qt.NoFocus
        Material.roundedScale: theme.radius
        leftPadding: 18
        rightPadding: 18
        topPadding: 9
        bottomPadding: 9
        background: Rectangle {
            radius: height / 2
            color: !btn.enabled
                ? Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.06)
                : btn.primary
                    ? (btn.down ? Qt.darker(theme.accent, 1.1) : (btn.hovered ? Qt.lighter(theme.accent, 1.07) : theme.accent))
                    : (btn.down ? win.glassInset : (btn.hovered ? win.glassCard : win.glassSurface))
            border.width: 1
            border.color: btn.primary ? win.glassHighlight : win.glassBorder

            Behavior on color { ColorAnimation { duration: 130 } }

            // Specular catchlight along the upper glass curve
            Rectangle {
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.top: parent.top
                anchors.leftMargin: parent.radius * 0.65
                anchors.rightMargin: parent.radius * 0.65
                anchors.topMargin: 1
                height: 1
                color: win.glassHighlight
                opacity: btn.enabled ? 0.55 : 0.15
            }
        }
        contentItem: Label {
            text: btn.text
            font.pixelSize: 13
            font.weight: btn.primary ? Font.DemiBold : Font.Medium
            color: !btn.enabled
                ? win.mutedText
                : (btn.primary ? theme.accentForeground : theme.foreground)
            horizontalAlignment: Text.AlignHCenter
            verticalAlignment: Text.AlignVCenter
            elide: Text.ElideRight
        }
    }

    Item {
        anchors.fill: parent
        LayoutMirroring.enabled: win.rightToLeft
        LayoutMirroring.childrenInherit: true

        // Soft ambient Liquid Glass atmosphere behind floating panes
        Rectangle {
            anchors.fill: parent
            gradient: Gradient {
                GradientStop {
                    position: 0.0
                    color: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, theme.light ? 0.10 : 0.12)
                }
                GradientStop {
                    position: 0.45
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
                Layout.preferredWidth: 252
                Layout.fillHeight: true
                radius: win.glassRadius
                color: win.glassSurface
                border.width: 1
                border.color: win.glassBorder

                // Top specular glass rim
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
                            Layout.preferredWidth: 34
                            Layout.preferredHeight: 34
                            radius: 10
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
                            spacing: 1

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
                                    color: backend.phoneConnected
                                        ? (theme.colors.green || "#30D158")
                                        : (theme.colors.muted || "#8E8E93")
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
                            { title: qsTr("Phone Files"), key: "3" },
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

                            Behavior on color { ColorAnimation { duration: 140 } }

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
                                    font.weight: selected ? Font.DemiBold : Font.Normal
                                    color: selected ? theme.foreground : win.mutedText
                                }

                                Rectangle {
                                    Layout.preferredWidth: 22
                                    Layout.preferredHeight: 22
                                    radius: 11
                                    color: selected ? theme.accent : win.glassInset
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
                                anchors.fill: parent
                                onClicked: win.mode = index
                            }
                        }
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        visible: backend.incomingCallText !== ""
                        radius: win.itemRadius
                        color: theme.colors.red || "#FF453A"
                        border.width: 1
                        border.color: win.glassHighlight
                        implicitHeight: callLabel.implicitHeight + 16

                        Label {
                            id: callLabel
                            anchors.fill: parent
                            anchors.margins: 8
                            text: backend.incomingCallText
                            color: "white"
                            font.bold: true
                            wrapMode: Text.Wrap
                            font.pixelSize: 12
                        }
                    }

                    GlassPillButton {
                        id: ringBtn
                        objectName: "ringPhoneButton"
                        Layout.fillWidth: true
                        text: qsTr("Ring S25")
                        primary: backend.phoneConnected
                        onClicked: backend.ringPhone(true)
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        implicitHeight: statusFoot.implicitHeight + 12
                        radius: 10
                        color: win.glassInset
                        border.width: 1
                        border.color: win.glassBorder

                        Label {
                            id: statusFoot
                            anchors.fill: parent
                            anchors.margins: 6
                            font.pixelSize: 11
                            color: backend.statusIsError ? (theme.colors.red || "#FF453A") : win.mutedText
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

                StackLayout {
                    id: pages
                    objectName: "pages"
                    anchors.fill: parent
                    currentIndex: win.mode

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
                                            text: qsTr("Samsung S25 & Omarchy Link")
                                            font.pixelSize: 25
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
                                                : qsTr("Scan the pairing QR in the Omarlexy Android app, or scan the APK QR with your S25 camera to install it first.")
                                        }
                                    }

                                    GlassPillButton {
                                        visible: backend.phoneConnected
                                        text: qsTr("Disconnect Phone")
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

                                        Rectangle {
                                            anchors.left: parent.left
                                            anchors.right: parent.right
                                            anchors.top: parent.top
                                            anchors.leftMargin: 18
                                            anchors.rightMargin: 18
                                            anchors.topMargin: 1
                                            height: 1
                                            color: win.glassHighlight
                                            opacity: 0.65
                                        }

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
                                                Layout.preferredWidth: 196
                                                Layout.preferredHeight: 196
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
                                                radius: height / 2
                                                color: win.glassAccentFill
                                                border.width: 1
                                                border.color: win.glassAccentBorder

                                                Label {
                                                    id: codeLbl
                                                    objectName: "pairingCodeLabel"
                                                    anchors.centerIn: parent
                                                    text: qsTr("Code: %1").arg(backend.pairingCode)
                                                    font.pixelSize: 18
                                                    font.bold: true
                                                    color: theme.accent
                                                }
                                            }

                                            Label {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: "%1:%2".arg(backend.localIp).arg(backend.tlsPort)
                                                font.pixelSize: 12
                                                color: win.mutedText
                                            }

                                            GlassPillButton {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: qsTr("New Pairing Code")
                                                onClicked: backend.regenerateCode()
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

                                        Rectangle {
                                            anchors.left: parent.left
                                            anchors.right: parent.right
                                            anchors.top: parent.top
                                            anchors.leftMargin: 18
                                            anchors.rightMargin: 18
                                            anchors.topMargin: 1
                                            height: 1
                                            color: win.glassHighlight
                                            opacity: 0.65
                                        }

                                        ColumnLayout {
                                            id: apkCol
                                            anchors.fill: parent
                                            anchors.margins: 16
                                            spacing: 12

                                            Label {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: qsTr("Install S25 APK")
                                                font.pixelSize: 15
                                                font.weight: Font.DemiBold
                                            }

                                            Rectangle {
                                                Layout.alignment: Qt.AlignHCenter
                                                Layout.preferredWidth: 196
                                                Layout.preferredHeight: 196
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
                                                    ? qsTr("http://%1:%2/omarlexy.apk").arg(backend.localIp).arg(backend.httpPort)
                                                    : qsTr("APK pending build on disk")
                                                color: win.mutedText
                                            }

                                            Item { Layout.fillHeight: true }

                                            GlassPillButton {
                                                Layout.alignment: Qt.AlignHCenter
                                                text: qsTr("Install via ADB")
                                                enabled: backend.apkAvailable && backend.adbAvailable
                                                onClicked: backend.installApkOnPhone()
                                            }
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
                                    text: qsTr("No phones paired yet.")
                                    color: win.mutedText
                                }

                                Repeater {
                                    model: backend.pairedDevices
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

                                            Label {
                                                Layout.fillWidth: true
                                                text: "%1 (%2)".arg(modelData.deviceName || "Samsung S25").arg(modelData.model || "")
                                                font.weight: Font.Medium
                                                elide: Text.ElideRight
                                            }
                                            GlassPillButton {
                                                text: qsTr("Unpair")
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
                                font.pixelSize: 25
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
                                        text: qsTr("Auto-sync clipboard with S25")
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
                                    placeholderText: qsTr("Type text or paste a URL to send to your S25...")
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
                                    text: qsTr("Send Text")
                                    onClicked: {
                                        backend.sendTextToPhone(shareInput.text)
                                        shareInput.text = ""
                                    }
                                }
                                GlassPillButton {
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

                    // Page 2: Phone Files Browser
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
                                    text: qsTr("Phone Storage · %1").arg(backend.phonePath)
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
                                        height: 44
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
                                        ? qsTr("Press Refresh to browse Samsung S25 storage")
                                        : qsTr("Connect your Samsung S25 to browse files")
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
                                    font.pixelSize: 25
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
                                        text: qsTr("No active phone notifications")
                                        color: win.mutedText
                                    }
                                }

                                Rectangle {
                                    Layout.preferredWidth: 320
                                    Layout.fillHeight: true
                                    radius: win.cardRadius
                                    color: win.glassCard
                                    border.width: 1
                                    border.color: win.glassBorder

                                    ColumnLayout {
                                        anchors.fill: parent
                                        anchors.margins: 14
                                        spacing: 8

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
                                        GlassPillButton {
                                            Layout.fillWidth: true
                                            text: qsTr("Send SMS")
                                            primary: true
                                            onClicked: {
                                                backend.sendSms(smsAddr.text, smsBody.text)
                                                smsBody.text = ""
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
                                    text: qsTr("Screen Mirror & Phone Camera")
                                    font.pixelSize: 25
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
                                            color: backend.scrcpyAvailable ? theme.foreground : (theme.colors.red || "#FF453A")
                                            text: backend.scrcpyAvailable
                                                ? qsTr("ADB: %1 · scrcpy ready").arg(backend.adbStatus)
                                                : qsTr("scrcpy is not installed. Run: omarchy pkg add scrcpy android-tools")
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            spacing: 10

                                            GlassPillButton {
                                                id: mirrorBtn
                                                text: qsTr("Mirror S25 Screen (M)")
                                                primary: true
                                                onClicked: backend.startMirror(turnOffSwitch.checked, true)
                                            }
                                            GlassPillButton {
                                                text: qsTr("Camera (scrcpy)")
                                                onClicked: backend.startScrcpyCamera("back")
                                            }
                                            GlassPillButton {
                                                text: backend.phoneCameraStreaming ? qsTr("Stop Wi-Fi Cam") : qsTr("Stream Wi-Fi Cam")
                                                onClicked: backend.togglePhoneCameraStream("back")
                                            }
                                            GlassPillButton {
                                                visible: backend.scrcpyRunning
                                                text: qsTr("Stop scrcpy")
                                                onClicked: backend.stopScrcpy()
                                            }
                                        }

                                        Switch {
                                            id: turnOffSwitch
                                            text: qsTr("Turn off S25 screen while mirroring")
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
                                        spacing: 10

                                        RowLayout {
                                            Layout.fillWidth: true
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
                                            spacing: 8
                                            TextField {
                                                id: adbHost
                                                Layout.fillWidth: true
                                                placeholderText: qsTr("S25 IP (e.g. 192.168.1.42)")
                                                text: backend.deviceIp
                                                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            }
                                            TextField {
                                                id: adbPort
                                                Layout.preferredWidth: 96
                                                placeholderText: qsTr("Port")
                                                text: "5555"
                                                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            }
                                            TextField {
                                                id: adbCode
                                                Layout.preferredWidth: 110
                                                placeholderText: qsTr("Pair code")
                                                onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            }
                                            GlassPillButton {
                                                text: qsTr("Pair")
                                                onClicked: backend.pairWirelessAdb(adbHost.text, parseInt(adbPort.text), adbCode.text)
                                            }
                                            GlassPillButton {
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
                                    font.pixelSize: 25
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
                                        spacing: 10

                                        Label {
                                            Layout.fillWidth: true
                                            wrapMode: Text.Wrap
                                            color: win.mutedText
                                            text: qsTr("Full terminal (PTY), wireless touchpad/keyboard, system controls, and screenshots require verifying your laptop login password via PAM.")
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
                                                primary: backend.activeRemoteSessions > 0
                                                onClicked: backend.lockRemoteAccess()
                                            }
                                        }
                                    }
                                }

                                RowLayout {
                                    Layout.fillWidth: true
                                    Label { Layout.fillWidth: true; text: qsTr("Custom Commands Runnable from S25"); font.pixelSize: 15; font.weight: Font.DemiBold }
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
                                        implicitHeight: 50
                                        radius: win.itemRadius
                                        color: win.glassCard
                                        border.width: 1
                                        border.color: win.glassBorder

                                        RowLayout {
                                            anchors.fill: parent
                                            anchors.leftMargin: 14
                                            anchors.rightMargin: 12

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
                                                color: modelData.isError ? (theme.colors.red || "#FF453A") : win.mutedText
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
                    { keys: "F", action: qsTr("Send files to Samsung S25") },
                    { keys: "C", action: qsTr("Push desktop clipboard to S25") },
                    { keys: "R", action: qsTr("Ring Samsung S25") },
                    { keys: "M", action: qsTr("Mirror S25 screen via scrcpy") },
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

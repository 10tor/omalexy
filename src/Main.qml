import QtQuick
import QtQuick.Controls
import QtQuick.Controls.Material
import QtQuick.Layouts

ApplicationWindow {
    id: win
    width: 1040
    height: 700
    minimumWidth: 740
    minimumHeight: 500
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

    Item {
        anchors.fill: parent
        LayoutMirroring.enabled: win.rightToLeft
        LayoutMirroring.childrenInherit: true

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
            spacing: 0

            // Left navigation sidebar
            Rectangle {
                Layout.preferredWidth: 236
                Layout.fillHeight: true
                color: theme.colors.lighter_background || theme.background

                ColumnLayout {
                    anchors.fill: parent
                    anchors.margins: 12
                    spacing: 8

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 10

                        Rectangle {
                            Layout.preferredWidth: 10
                            Layout.preferredHeight: 10
                            radius: 5
                            color: backend.phoneConnected
                                ? (theme.colors.green || "#30D158")
                                : (theme.colors.muted || "#8E8E93")
                        }
                        Label {
                            Layout.fillWidth: true
                            text: "Omarlexy"
                            font.pixelSize: 18
                            font.bold: true
                        }
                    }

                    Label {
                        objectName: "connectionStatus"
                        Layout.fillWidth: true
                        wrapMode: Text.Wrap
                        font.pixelSize: 12
                        color: theme.colors.dark_foreground || theme.foreground
                        text: backend.phoneConnected
                            ? qsTr("%1 · %2%").arg(backend.deviceName).arg(backend.phoneBattery >= 0 ? backend.phoneBattery : "--")
                            : qsTr("Waiting on %1:%2").arg(backend.localIp).arg(backend.tlsPort)
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        Layout.preferredHeight: 1
                        color: theme.colors.selection
                    }

                    ListView {
                        id: navList
                        objectName: "navList"
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        clip: true
                        spacing: 4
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
                            width: ListView.view.width
                            height: 40
                            radius: Math.min(6, theme.radius)
                            color: win.mode === index ? theme.colors.selection : "transparent"

                            RowLayout {
                                anchors.fill: parent
                                anchors.leftMargin: 10
                                anchors.rightMargin: 10
                                spacing: 8

                                Label {
                                    Layout.fillWidth: true
                                    text: modelData.title
                                    elide: Text.ElideRight
                                    font.bold: win.mode === index
                                }
                                Label {
                                    text: modelData.key
                                    font.pixelSize: 11
                                    color: win.mode === index ? theme.accent : (theme.colors.muted || theme.foreground)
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
                        radius: Math.min(6, theme.radius)
                        color: theme.colors.red || "#FF453A"
                        implicitHeight: callLabel.implicitHeight + 14

                        Label {
                            id: callLabel
                            anchors.fill: parent
                            anchors.margins: 7
                            text: backend.incomingCallText
                            color: "white"
                            wrapMode: Text.Wrap
                            font.pixelSize: 12
                        }
                    }

                    Button {
                        id: ringBtn
                        objectName: "ringPhoneButton"
                        Layout.fillWidth: true
                        text: qsTr("Ring S25")
                        highlighted: backend.phoneConnected
                        Material.roundedScale: theme.radius
                        focusPolicy: Qt.NoFocus
                        onClicked: backend.ringPhone(true)
                        contentItem: Label {
                            text: ringBtn.text
                            font: ringBtn.font
                            color: backend.phoneConnected ? theme.accentForeground : theme.foreground
                            horizontalAlignment: Text.AlignHCenter
                            verticalAlignment: Text.AlignVCenter
                        }
                    }

                    Label {
                        Layout.fillWidth: true
                        font.pixelSize: 11
                        color: backend.statusIsError ? (theme.colors.red || "#FF453A") : (theme.colors.muted || theme.foreground)
                        wrapMode: Text.Wrap
                        maximumLineCount: 2
                        elide: Text.ElideRight
                        text: backend.statusText !== "" ? backend.statusText : qsTr("Press ? for shortcuts")
                    }
                }
            }

            Rectangle {
                Layout.preferredWidth: 1
                Layout.fillHeight: true
                color: theme.colors.selection
            }

            // Right content area
            StackLayout {
                id: pages
                objectName: "pages"
                Layout.fillWidth: true
                Layout.fillHeight: true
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

                            Label {
                                Layout.fillWidth: true
                                text: qsTr("Samsung S25 & Omarchy Link")
                                font.pixelSize: 24
                                font.bold: true
                            }

                            Label {
                                Layout.fillWidth: true
                                wrapMode: Text.Wrap
                                color: theme.colors.dark_foreground || theme.foreground
                                text: backend.phoneConnected
                                    ? qsTr("Connected to %1 (%2) at %3. Battery %4%%5.")
                                        .arg(backend.deviceName)
                                        .arg(backend.deviceModel)
                                        .arg(backend.deviceIp)
                                        .arg(backend.phoneBattery >= 0 ? backend.phoneBattery : 0)
                                        .arg(backend.phoneCharging ? qsTr(" charging") : "")
                                    : qsTr("Scan the pairing QR in the Omarlexy Android app, or scan the APK QR with your S25 camera to install it first.")
                            }

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 16

                                Rectangle {
                                    Layout.fillWidth: true
                                    Layout.fillHeight: true
                                    implicitHeight: pairCol.implicitHeight + 28
                                    radius: theme.radius
                                    color: theme.colors.lighter_background || theme.background
                                    border.color: theme.colors.selection

                                    ColumnLayout {
                                        id: pairCol
                                        anchors.fill: parent
                                        anchors.margins: 14
                                        spacing: 10

                                        Label {
                                            text: qsTr("Pair Device QR")
                                            font.bold: true
                                        }

                                        Rectangle {
                                            Layout.alignment: Qt.AlignHCenter
                                            Layout.preferredWidth: 196
                                            Layout.preferredHeight: 196
                                            radius: Math.min(4, theme.radius)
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

                                        Label {
                                            objectName: "pairingCodeLabel"
                                            Layout.alignment: Qt.AlignHCenter
                                            text: qsTr("Code: %1").arg(backend.pairingCode)
                                            font.pixelSize: 20
                                            font.bold: true
                                            color: theme.accent
                                        }

                                        Label {
                                            Layout.alignment: Qt.AlignHCenter
                                            text: "%1:%2".arg(backend.localIp).arg(backend.tlsPort)
                                            font.pixelSize: 12
                                            color: theme.colors.muted || theme.foreground
                                        }

                                        Button {
                                            Layout.alignment: Qt.AlignHCenter
                                            text: qsTr("New Pairing Code")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
                                            onClicked: backend.regenerateCode()
                                        }
                                    }
                                }

                                Rectangle {
                                    Layout.fillWidth: true
                                    Layout.fillHeight: true
                                    implicitHeight: apkCol.implicitHeight + 28
                                    radius: theme.radius
                                    color: theme.colors.lighter_background || theme.background
                                    border.color: theme.colors.selection

                                    ColumnLayout {
                                        id: apkCol
                                        anchors.fill: parent
                                        anchors.margins: 14
                                        spacing: 10

                                        Label {
                                            text: qsTr("Install S25 APK")
                                            font.bold: true
                                        }

                                        Rectangle {
                                            Layout.alignment: Qt.AlignHCenter
                                            Layout.preferredWidth: 196
                                            Layout.preferredHeight: 196
                                            radius: Math.min(4, theme.radius)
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
                                            color: theme.colors.muted || theme.foreground
                                        }

                                        Button {
                                            Layout.alignment: Qt.AlignHCenter
                                            text: qsTr("Install via ADB")
                                            enabled: backend.apkAvailable && backend.adbAvailable
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
                                            onClicked: backend.installApkOnPhone()
                                        }
                                    }
                                }
                            }

                            RowLayout {
                                Layout.fillWidth: true
                                visible: backend.phoneConnected
                                spacing: 10

                                Button {
                                    text: qsTr("Disconnect Phone")
                                    Material.roundedScale: theme.radius
                                    focusPolicy: Qt.NoFocus
                                    onClicked: backend.disconnectPhone()
                                }
                            }

                            Label {
                                Layout.fillWidth: true
                                text: qsTr("Paired Devices")
                                font.bold: true
                            }

                            Label {
                                Layout.fillWidth: true
                                visible: backend.pairedDevices.length === 0
                                text: qsTr("No phones paired yet.")
                                color: theme.colors.muted || theme.foreground
                            }

                            Repeater {
                                model: backend.pairedDevices
                                delegate: Rectangle {
                                    required property var modelData
                                    Layout.fillWidth: true
                                    implicitHeight: 48
                                    radius: Math.min(6, theme.radius)
                                    color: theme.colors.lighter_background || theme.background
                                    border.color: theme.colors.selection

                                    RowLayout {
                                        anchors.fill: parent
                                        anchors.leftMargin: 12
                                        anchors.rightMargin: 12

                                        Label {
                                            Layout.fillWidth: true
                                            text: "%1 (%2)".arg(modelData.deviceName || "Samsung S25").arg(modelData.model || "")
                                            elide: Text.ElideRight
                                        }
                                        Button {
                                            text: qsTr("Unpair")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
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

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 12

                            Switch {
                                text: qsTr("Auto-sync clipboard with S25")
                                checked: backend.clipboardSyncEnabled
                                onToggled: backend.clipboardSyncEnabled = checked
                            }

                            Item { Layout.fillWidth: true }

                            Button {
                                id: sendFilesBtn
                                text: qsTr("Send Files (F)")
                                highlighted: true
                                Material.roundedScale: theme.radius
                                focusPolicy: Qt.NoFocus
                                onClicked: backend.sendFilesPrompt()
                                contentItem: Label {
                                    text: sendFilesBtn.text
                                    font: sendFilesBtn.font
                                    color: theme.accentForeground
                                    horizontalAlignment: Text.AlignHCenter
                                    verticalAlignment: Text.AlignVCenter
                                }
                            }

                            Button {
                                text: qsTr("Push Clipboard (C)")
                                Material.roundedScale: theme.radius
                                focusPolicy: Qt.NoFocus
                                onClicked: backend.sendClipboardNow()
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
                            Button {
                                text: qsTr("Send Text")
                                Material.roundedScale: theme.radius
                                focusPolicy: Qt.NoFocus
                                onClicked: {
                                    backend.sendTextToPhone(shareInput.text)
                                    shareInput.text = ""
                                }
                            }
                            Button {
                                text: qsTr("Open URL")
                                Material.roundedScale: theme.radius
                                focusPolicy: Qt.NoFocus
                                onClicked: {
                                    backend.sendUrlToPhone(shareInput.text)
                                    shareInput.text = ""
                                }
                            }
                        }

                        Rectangle {
                            Layout.fillWidth: true
                            visible: backend.transferStatus !== ""
                            implicitHeight: 52
                            radius: theme.radius
                            color: theme.colors.lighter_background || theme.background
                            border.color: theme.colors.selection

                            ColumnLayout {
                                anchors.fill: parent
                                anchors.margins: 10
                                spacing: 4
                                Label { text: backend.transferStatus; font.pixelSize: 12 }
                                ProgressBar {
                                    Layout.fillWidth: true
                                    value: backend.transferProgress
                                }
                            }
                        }

                        Label {
                            text: qsTr("Latest Shared Clipboard")
                            font.bold: true
                        }

                        Rectangle {
                            Layout.fillWidth: true
                            Layout.fillHeight: true
                            radius: theme.radius
                            color: theme.colors.lighter_background || theme.background
                            border.color: theme.colors.selection

                            Label {
                                anchors.fill: parent
                                anchors.margins: 14
                                wrapMode: Text.Wrap
                                text: backend.latestClipboard !== ""
                                    ? backend.latestClipboard
                                    : qsTr("Drop files anywhere on this window or copy text on either device.")
                                color: backend.latestClipboard !== "" ? theme.foreground : (theme.colors.muted || theme.foreground)
                            }
                        }
                    }
                }

                // Page 2: Phone Files Browser
                Item {
                    ColumnLayout {
                        anchors.fill: parent
                        anchors.margins: 24
                        spacing: 12

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 10

                            Label {
                                Layout.fillWidth: true
                                text: qsTr("Phone Storage · %1").arg(backend.phonePath)
                                font.pixelSize: 20
                                font.bold: true
                                elide: Text.ElideMiddle
                            }
                            Button {
                                text: qsTr("Up")
                                Material.roundedScale: theme.radius
                                focusPolicy: Qt.NoFocus
                                onClicked: backend.browsePhoneParent()
                            }
                            Button {
                                text: qsTr("Refresh")
                                Material.roundedScale: theme.radius
                                focusPolicy: Qt.NoFocus
                                onClicked: backend.browsePhonePath(backend.phonePath)
                            }
                        }

                        Rectangle {
                            Layout.fillWidth: true
                            Layout.fillHeight: true
                            radius: theme.radius
                            color: theme.colors.lighter_background || theme.background
                            border.color: theme.colors.selection

                            ListView {
                                anchors.fill: parent
                                anchors.margins: 8
                                clip: true
                                model: backend.phoneEntries
                                spacing: 2
                                delegate: Rectangle {
                                    required property var modelData
                                    width: ListView.view.width
                                    height: 40
                                    radius: Math.min(4, theme.radius)
                                    color: "transparent"

                                    RowLayout {
                                        anchors.fill: parent
                                        anchors.leftMargin: 10
                                        anchors.rightMargin: 10
                                        spacing: 10

                                        Label {
                                            text: modelData.isDir ? "[DIR]" : "[FILE]"
                                            color: modelData.isDir ? theme.accent : (theme.colors.muted || theme.foreground)
                                            font.pixelSize: 11
                                        }
                                        Label {
                                            Layout.fillWidth: true
                                            text: modelData.name || ""
                                            elide: Text.ElideRight
                                        }
                                        Button {
                                            text: modelData.isDir ? qsTr("Open") : qsTr("Download")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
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
                                color: theme.colors.muted || theme.foreground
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
                            Button {
                                text: qsTr("Load SMS Threads")
                                Material.roundedScale: theme.radius
                                focusPolicy: Qt.NoFocus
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
                                radius: theme.radius
                                color: theme.colors.lighter_background || theme.background
                                border.color: theme.colors.selection

                                ListView {
                                    anchors.fill: parent
                                    anchors.margins: 8
                                    clip: true
                                    spacing: 8
                                    model: backend.phoneNotifications
                                    delegate: Rectangle {
                                        required property var modelData
                                        width: ListView.view.width
                                        implicitHeight: notifCol.implicitHeight + 16
                                        radius: Math.min(6, theme.radius)
                                        color: theme.background
                                        border.color: theme.colors.selection

                                        ColumnLayout {
                                            id: notifCol
                                            anchors.fill: parent
                                            anchors.margins: 8
                                            spacing: 4

                                            RowLayout {
                                                Layout.fillWidth: true
                                                Label {
                                                    Layout.fillWidth: true
                                                    text: "%1 · %2".arg(modelData.app || "").arg(modelData.title || "")
                                                    font.bold: true
                                                    elide: Text.ElideRight
                                                }
                                                Button {
                                                    text: qsTr("Clear")
                                                    Material.roundedScale: theme.radius
                                                    focusPolicy: Qt.NoFocus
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
                                                Button {
                                                    text: qsTr("Send")
                                                    Material.roundedScale: theme.radius
                                                    focusPolicy: Qt.NoFocus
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
                                    color: theme.colors.muted || theme.foreground
                                }
                            }

                            Rectangle {
                                Layout.preferredWidth: 320
                                Layout.fillHeight: true
                                radius: theme.radius
                                color: theme.colors.lighter_background || theme.background
                                border.color: theme.colors.selection

                                ColumnLayout {
                                    anchors.fill: parent
                                    anchors.margins: 10
                                    spacing: 8

                                    Label { text: qsTr("Quick SMS"); font.bold: true }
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
                                    Button {
                                        Layout.fillWidth: true
                                        text: qsTr("Send SMS")
                                        Material.roundedScale: theme.radius
                                        focusPolicy: Qt.NoFocus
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
                                        spacing: 4
                                        delegate: Rectangle {
                                            required property var modelData
                                            width: ListView.view.width
                                            height: 44
                                            radius: Math.min(4, theme.radius)
                                            color: theme.background
                                            ColumnLayout {
                                                anchors.fill: parent
                                                anchors.margins: 6
                                                Label {
                                                    text: modelData.address || ""
                                                    font.bold: true
                                                    elide: Text.ElideRight
                                                }
                                                Label {
                                                    text: modelData.snippet || ""
                                                    font.pixelSize: 11
                                                    color: theme.colors.muted || theme.foreground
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
                            spacing: 14

                            Label {
                                text: qsTr("Screen Mirror & Phone Camera")
                                font.pixelSize: 24
                                font.bold: true
                            }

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

                                Button {
                                    id: mirrorBtn
                                    text: qsTr("Mirror S25 Screen (M)")
                                    highlighted: true
                                    Material.roundedScale: theme.radius
                                    focusPolicy: Qt.NoFocus
                                    onClicked: backend.startMirror(turnOffSwitch.checked, true)
                                    contentItem: Label {
                                        text: mirrorBtn.text
                                        font: mirrorBtn.font
                                        color: theme.accentForeground
                                        horizontalAlignment: Text.AlignHCenter
                                        verticalAlignment: Text.AlignVCenter
                                    }
                                }
                                Button {
                                    text: qsTr("Camera (scrcpy)")
                                    Material.roundedScale: theme.radius
                                    focusPolicy: Qt.NoFocus
                                    onClicked: backend.startScrcpyCamera("back")
                                }
                                Button {
                                    text: backend.phoneCameraStreaming ? qsTr("Stop Wi-Fi Cam") : qsTr("Stream Wi-Fi Cam")
                                    Material.roundedScale: theme.radius
                                    focusPolicy: Qt.NoFocus
                                    onClicked: backend.togglePhoneCameraStream("back")
                                }
                                Button {
                                    visible: backend.scrcpyRunning
                                    text: qsTr("Stop scrcpy")
                                    Material.roundedScale: theme.radius
                                    focusPolicy: Qt.NoFocus
                                    onClicked: backend.stopScrcpy()
                                }
                            }

                            Switch {
                                id: turnOffSwitch
                                text: qsTr("Turn off S25 screen while mirroring")
                            }

                            Rectangle {
                                Layout.fillWidth: true
                                visible: backend.phoneCameraStreaming || backend.cameraFrameCounter > 0
                                implicitHeight: 240
                                radius: theme.radius
                                color: "black"
                                Image {
                                    anchors.fill: parent
                                    fillMode: Image.PreserveAspectFit
                                    source: "image://camera/latest?" + backend.cameraFrameCounter
                                }
                            }

                            Rectangle {
                                Layout.fillWidth: true
                                implicitHeight: adbCol.implicitHeight + 24
                                radius: theme.radius
                                color: theme.colors.lighter_background || theme.background
                                border.color: theme.colors.selection

                                ColumnLayout {
                                    id: adbCol
                                    anchors.fill: parent
                                    anchors.margins: 12
                                    spacing: 8

                                    RowLayout {
                                        Layout.fillWidth: true
                                        Label { Layout.fillWidth: true; text: qsTr("Wireless ADB Setup"); font.bold: true }
                                        Button {
                                            text: qsTr("Refresh ADB")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
                                            onClicked: backend.refreshAdb()
                                        }
                                        Button {
                                            text: qsTr("Enable Wi-Fi 5555")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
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
                                        Button {
                                            text: qsTr("Pair")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
                                            onClicked: backend.pairWirelessAdb(adbHost.text, parseInt(adbPort.text), adbCode.text)
                                        }
                                        Button {
                                            text: qsTr("Connect")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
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
                            spacing: 14

                            Label {
                                text: qsTr("Remote Laptop Access & Security")
                                font.pixelSize: 24
                                font.bold: true
                            }

                            Rectangle {
                                Layout.fillWidth: true
                                implicitHeight: secCol.implicitHeight + 24
                                radius: theme.radius
                                color: theme.colors.lighter_background || theme.background
                                border.color: theme.colors.selection

                                ColumnLayout {
                                    id: secCol
                                    anchors.fill: parent
                                    anchors.margins: 12
                                    spacing: 8

                                    Label {
                                        Layout.fillWidth: true
                                        wrapMode: Text.Wrap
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

                                        Button {
                                            text: qsTr("Lock Remote Access (L)")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
                                            onClicked: backend.lockRemoteAccess()
                                        }
                                    }
                                }
                            }

                            RowLayout {
                                Layout.fillWidth: true
                                Label { Layout.fillWidth: true; text: qsTr("Custom Commands Runnable from S25"); font.bold: true }
                                Button {
                                    text: qsTr("Add Command")
                                    Material.roundedScale: theme.radius
                                    focusPolicy: Qt.NoFocus
                                    onClicked: cmdDialog.open()
                                }
                            }

                            Repeater {
                                model: backend.customCommands
                                delegate: Rectangle {
                                    required property var modelData
                                    Layout.fillWidth: true
                                    implicitHeight: 46
                                    radius: Math.min(6, theme.radius)
                                    color: theme.colors.lighter_background || theme.background
                                    border.color: theme.colors.selection

                                    RowLayout {
                                        anchors.fill: parent
                                        anchors.leftMargin: 12
                                        anchors.rightMargin: 12

                                        Label {
                                            Layout.preferredWidth: 160
                                            text: modelData.label || ""
                                            font.bold: true
                                            elide: Text.ElideRight
                                        }
                                        Label {
                                            Layout.fillWidth: true
                                            text: modelData.command || ""
                                            color: theme.colors.muted || theme.foreground
                                            elide: Text.ElideRight
                                        }
                                        Button {
                                            text: qsTr("Remove")
                                            Material.roundedScale: theme.radius
                                            focusPolicy: Qt.NoFocus
                                            onClicked: backend.removeCustomCommand(modelData.id)
                                        }
                                    }
                                }
                            }

                            Label { text: qsTr("Recent Activity"); font.bold: true }

                            Repeater {
                                model: backend.activityLog
                                delegate: Label {
                                    required property var modelData
                                    Layout.fillWidth: true
                                    wrapMode: Text.Wrap
                                    font.pixelSize: 12
                                    color: modelData.isError ? (theme.colors.red || "#FF453A") : (theme.colors.dark_foreground || theme.foreground)
                                    text: "[%1] %2".arg(modelData.time || "").arg(modelData.message || "")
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
            border.color: theme.colors.selection
            radius: theme.radius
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
            border.color: theme.colors.selection
            radius: theme.radius
        }

        ColumnLayout {
            spacing: 8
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

                    Label {
                        Layout.preferredWidth: 72
                        text: modelData.keys
                        color: theme.accent
                        font.bold: true
                    }
                    Label { text: modelData.action }
                }
            }
        }
    }
}

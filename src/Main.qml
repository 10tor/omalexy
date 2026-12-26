import QtQuick
import QtQuick.Controls
import QtQuick.Controls.Material
import QtQuick.Controls.impl
import QtQuick.Layouts

ApplicationWindow {
    id: win
    width: 1280
    height: 800
    minimumWidth: 800
    minimumHeight: 560
    visible: true
    title: "Omalexy"
    color: canvasBg

    Material.theme: theme.light ? Material.Light : Material.Dark
    Material.accent: theme.accent
    Material.background: theme.background
    Material.foreground: theme.foreground

    readonly property bool rightToLeft: Qt.application.layoutDirection === Qt.RightToLeft
    property int mode: 0
    property int inputFocusCount: 0
    readonly property bool typing: help.opened || cmdDialog.opened || inputFocusCount > 0

    // Vercel-inspired monochrome + Omarchy live theme tokens
    readonly property color canvasBg: theme.light
        ? theme.background
        : (Qt.colorEqual(theme.background, "#0e0e10") ? "#0a0a0a" : theme.background)
    readonly property color sidebarBg: theme.light
        ? Qt.rgba(0, 0, 0, 0.025)
        : (Qt.colorEqual(theme.background, "#0e0e10") ? "#0e0e0e" : Qt.darker(theme.background, 1.12))
    readonly property color hairlineDivider: theme.light
        ? Qt.rgba(0, 0, 0, 0.09)
        : Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.11)
    readonly property color tonalSurface: theme.light
        ? Qt.rgba(0, 0, 0, 0.05)
        : Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.065)
    readonly property color pillPrimaryBg: theme.light
        ? "#171717"
        : (Qt.colorEqual(theme.accent, "#FFD60A") ? "#ededed" : theme.accent)
    readonly property color pillPrimaryFg: theme.light
        ? "#ffffff"
        : (Qt.colorEqual(theme.accent, "#FFD60A") ? "#0a0a0a" : theme.accentForeground)
    readonly property string monoFontFamily: "JetBrainsMono Nerd Font, monospace"

    // Surface tokens derived live from the Omarchy theme.
    readonly property int glassRadius: Math.max(12, theme.radius)
    readonly property int cardRadius: Math.max(10, theme.radius)
    readonly property int itemRadius: Math.max(8, theme.radius)
    readonly property color glassSurface: sidebarBg
    readonly property color glassCard: theme.light
        ? Qt.rgba(1, 1, 1, 0.92)
        : Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.045)
    readonly property color glassInset: theme.light
        ? Qt.rgba(0, 0, 0, 0.045)
        : Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.06)
    readonly property color glassBorder: hairlineDivider
    readonly property color glassHighlight: theme.light
        ? Qt.rgba(1, 1, 1, 0.95)
        : Qt.rgba(1, 1, 1, 0.12)
    readonly property color glassAccentFill: tonalSurface
    readonly property color glassAccentBorder: Qt.rgba(theme.accent.r, theme.accent.g, theme.accent.b, 0.42)
    readonly property color dangerColor: theme.colors.red || "#FF453A"
    readonly property color successColor: theme.colors.green || "#3291FF"
    readonly property color mutedText: Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.68)
    readonly property color subtleText: Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.44)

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
    Shortcut { sequence: "7"; enabled: !win.typing; onActivated: win.mode = 6 }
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
        onActivated: win.mode = backend.phoneConnected ? 1 : 0
    }

    Connections {
        target: backend
        function onConnectionChanged() {
            if (backend.phoneConnected && win.mode === 0)
                win.mode = 1
        }
    }

    function normalizeDigits(raw) {
        return String(raw || "").replace(/[^0-9]/g, "")
    }

    readonly property var _contactLookup: {
        const list = backend.phoneContacts || []
        const exact = Object.create(null)
        const tail7 = Object.create(null)
        for (let i = 0; i < list.length; ++i) {
            const c = list[i]
            const cNum = String(c.number || "").trim()
            const name = c.name || cNum
            if (!cNum) continue
            if (!(cNum in exact))
                exact[cNum] = name
            const cDigits = normalizeDigits(cNum)
            if (cDigits.length >= 7) {
                const key = cDigits.slice(-7)
                if (!(key in tail7))
                    tail7[key] = name
            }
        }
        return { exact: exact, tail7: tail7 }
    }

    function contactNameFor(addr) {
        const clean = String(addr || "").trim()
        if (!clean) return ""
        const lookup = win._contactLookup
        if (clean in lookup.exact)
            return lookup.exact[clean]
        const digits = normalizeDigits(clean)
        if (digits.length >= 7) {
            const key = digits.slice(-7)
            if (key in lookup.tail7)
                return lookup.tail7[key]
        }
        return clean
    }

    function findThreadIdForAddress(addr) {
        const digits = normalizeDigits(addr)
        const threads = backend.smsThreads || []
        for (let i = 0; i < threads.length; ++i) {
            const t = threads[i]
            if (String(t.address || "").trim() === String(addr || "").trim())
                return t.threadId || ""
            const tDigits = normalizeDigits(t.address)
            if (digits.length >= 7 && tDigits.length >= 7 &&
                (tDigits.endsWith(digits.slice(-7)) || digits.endsWith(tDigits.slice(-7)))) {
                return t.threadId || ""
            }
        }
        return ""
    }

    function formatEventTime(startMs, allDay) {
        if (!startMs || startMs <= 0) return ""
        const d = new Date(startMs)
        return allDay
            ? Qt.formatDate(d, "ddd, MMM d") + " · " + qsTr("All day")
            : Qt.formatDateTime(d, "ddd, MMM d · hh:mm")
    }

    component PhSvgIcon: IconImage {
        property url iconSource: ""
        property color iconColor: theme.foreground
        property int iconSize: 16
        width: iconSize
        height: iconSize
        source: iconSource
        sourceSize.width: iconSize
        sourceSize.height: iconSize
        color: iconColor
        smooth: true
    }

    component GlassPillButton: Button {
        id: btn
        property bool primary: false
        property bool danger: false
        focusPolicy: Qt.NoFocus
        Material.roundedScale: theme.radius
        implicitHeight: 36
        leftPadding: 16
        rightPadding: 16
        topPadding: 0
        bottomPadding: 0

        scale: btn.enabled ? (btn.down ? 0.96 : 1.0) : 1.0
        Behavior on scale {
            NumberAnimation {
                duration: 120
                easing.type: Easing.OutCubic
            }
        }

        background: Rectangle {
            radius: height / 2
            color: !btn.enabled
                ? Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.04)
                : btn.primary
                    ? (btn.down ? Qt.darker(win.pillPrimaryBg, 1.1) : (btn.hovered ? Qt.lighter(win.pillPrimaryBg, 1.06) : win.pillPrimaryBg))
                    : btn.danger
                        ? Qt.rgba(win.dangerColor.r, win.dangerColor.g, win.dangerColor.b, btn.down ? 0.28 : (btn.hovered ? 0.22 : 0.14))
                        : (btn.down ? win.glassInset : (btn.hovered ? Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.11) : win.tonalSurface))
            border.width: btn.danger ? 1 : 0
            border.color: btn.danger
                ? Qt.rgba(win.dangerColor.r, win.dangerColor.g, win.dangerColor.b, 0.45)
                : "transparent"

            Behavior on color { ColorAnimation { duration: 120 } }
        }
        contentItem: Label {
            text: btn.text
            font.pixelSize: 13
            font.weight: Font.Medium
            color: !btn.enabled
                ? win.subtleText
                : btn.primary
                    ? win.pillPrimaryFg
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
            color: win.canvasBg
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
            spacing: 0

            // 240px Left Sidebar (#0E0E0E with 1px right hairline)
            Rectangle {
                Layout.preferredWidth: 240
                Layout.fillHeight: true
                color: win.sidebarBg

                Rectangle {
                    anchors.right: parent.right
                    anchors.top: parent.top
                    anchors.bottom: parent.bottom
                    width: 1
                    color: win.hairlineDivider
                }

                ColumnLayout {
                    anchors.fill: parent
                    anchors.leftMargin: 16
                    anchors.rightMargin: 16
                    anchors.topMargin: 20
                    anchors.bottomMargin: 16
                    spacing: 14

                    // Brand Header
                    ColumnLayout {
                        Layout.fillWidth: true
                        spacing: 8

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 10

                            PhSvgIcon {
                                iconSource: "qrc:/omalexy.svg"
                                iconSize: 26
                                iconColor: theme.foreground
                            }

                            Label {
                                Layout.fillWidth: true
                                text: "Omalexy"
                                font.pixelSize: 17
                                font.weight: Font.DemiBold
                                color: theme.foreground
                            }

                            ToolButton {
                                visible: backend.phoneConnected
                                implicitWidth: 28
                                implicitHeight: 28
                                padding: 0
                                ToolTip.visible: hovered
                                ToolTip.text: qsTr("Devices & Link")
                                onClicked: win.mode = 0
                                background: Rectangle {
                                    radius: 6
                                    color: parent.hovered ? win.tonalSurface : "transparent"
                                }
                                contentItem: PhSvgIcon {
                                    anchors.centerIn: parent
                                    iconSource: "qrc:/icons/qr_code.svg"
                                    iconSize: 15
                                    iconColor: win.mode === 0 ? theme.foreground : win.mutedText
                                }
                            }

                            ToolButton {
                                visible: backend.phoneConnected
                                implicitWidth: 28
                                implicitHeight: 28
                                padding: 0
                                ToolTip.visible: hovered
                                ToolTip.text: qsTr("Disconnect")
                                onClicked: backend.disconnectPhone()
                                background: Rectangle {
                                    radius: 6
                                    color: parent.hovered ? Qt.rgba(win.dangerColor.r, win.dangerColor.g, win.dangerColor.b, 0.16) : "transparent"
                                }
                                contentItem: PhSvgIcon {
                                    anchors.centerIn: parent
                                    iconSource: "qrc:/icons/power.svg"
                                    iconSize: 15
                                    iconColor: parent.hovered ? win.dangerColor : win.mutedText
                                }
                            }
                        }

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 6

                            Rectangle {
                                Layout.preferredWidth: 6
                                Layout.preferredHeight: 6
                                radius: 3
                                color: backend.phoneConnected ? win.successColor : "#3291FF"
                                Behavior on color { ColorAnimation { duration: 240 } }
                            }

                            Label {
                                objectName: "connectionStatus"
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                                font.pixelSize: 11
                                font.family: win.monoFontFamily
                                color: win.mutedText
                                text: backend.phoneConnected
                                    ? qsTr("%1 · %2%").arg(backend.deviceName).arg(backend.phoneBattery >= 0 ? backend.phoneBattery : "--")
                                    : qsTr("Waiting on %1:%2").arg(backend.localIp).arg(backend.tlsPort)
                            }
                        }
                    }

                    // Navigation Rows with Shortcut Pills (Connect & Pair hides automatically once connected)
                    ListView {
                        id: navList
                        objectName: "navList"
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        clip: true
                        spacing: 4
                        model: {
                            const items = []
                            if (!backend.phoneConnected) {
                                items.push({ title: qsTr("Connect & Pair"), key: "1", icon: "qrc:/icons/qr_code.svg", page: 0 })
                            }
                            items.push({ title: qsTr("Share & Clipboard"), key: "2", icon: "qrc:/icons/clipboard_text.svg", page: 1 })
                            items.push({ title: qsTr("Device Files"), key: "3", icon: "qrc:/icons/folder.svg", page: 2 })
                            items.push({ title: qsTr("Calls & Messages"), key: "7", icon: "qrc:/icons/phone.svg", page: 6 })
                            items.push({ title: qsTr("Notifications & Events"), key: "4", icon: "qrc:/icons/bell.svg", page: 3 })
                            items.push({ title: qsTr("Mirror & Camera"), key: "5", icon: "qrc:/icons/camera.svg", page: 4 })
                            items.push({ title: qsTr("Remote & Security"), key: "6", icon: "qrc:/icons/lock_simple.svg", page: 5 })
                            return items
                        }
                        delegate: Rectangle {
                            required property int index
                            required property var modelData
                            readonly property bool selected: win.mode === modelData.page
                            width: ListView.view.width
                            height: 36
                            radius: 6
                            color: selected ? win.tonalSurface : (navHover.hovered ? Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.04) : "transparent")

                            Behavior on color { ColorAnimation { duration: 120 } }

                            HoverHandler { id: navHover }

                            RowLayout {
                                anchors.fill: parent
                                anchors.leftMargin: 10
                                anchors.rightMargin: 10
                                spacing: 8

                                PhSvgIcon {
                                    iconSource: modelData.icon
                                    iconSize: 16
                                    iconColor: selected ? theme.foreground : win.mutedText
                                }

                                Label {
                                    Layout.fillWidth: true
                                    text: modelData.title
                                    elide: Text.ElideRight
                                    font.pixelSize: 13
                                    font.weight: selected ? Font.Medium : Font.Normal
                                    color: selected ? theme.foreground : win.mutedText
                                    Behavior on color { ColorAnimation { duration: 120 } }
                                }

                                Rectangle {
                                    Layout.preferredWidth: 20
                                    Layout.preferredHeight: 18
                                    radius: 4
                                    color: selected ? Qt.rgba(theme.foreground.r, theme.foreground.g, theme.foreground.b, 0.10) : win.tonalSurface
                                    Label {
                                        anchors.centerIn: parent
                                        text: modelData.key
                                        font.pixelSize: 11
                                        font.family: win.monoFontFamily
                                        color: selected ? theme.foreground : win.subtleText
                                    }
                                }
                            }

                            MouseArea {
                                id: navMouse
                                anchors.fill: parent
                                onClicked: win.mode = modelData.page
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

                    GlassPillButton {
                        id: ringBtn
                        objectName: "ringPhoneButton"
                        Layout.fillWidth: true
                        visible: backend.phoneConnected
                        text: qsTr("Ring Device")
                        primary: backend.phoneConnected
                        enabled: backend.phoneConnected
                        onClicked: backend.ringPhone(true)
                    }

                    // Quiet Bottom Hint separated by 1px hairline
                    Rectangle {
                        Layout.fillWidth: true
                        Layout.preferredHeight: 1
                        color: win.hairlineDivider
                    }

                    RowLayout {
                        Layout.fillWidth: true

                        Label {
                            Layout.fillWidth: true
                            font.pixelSize: 11
                            font.family: win.monoFontFamily
                            color: backend.statusIsError ? win.dangerColor : win.subtleText
                            elide: Text.ElideRight
                            text: backend.statusText !== "" ? backend.statusText : qsTr("? Shortcuts")
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: help.open()
                            }
                        }

                        Label {
                            font.pixelSize: 11
                            font.family: win.monoFontFamily
                            color: win.subtleText
                            text: "v2.4"
                        }
                    }
                }
            }

            // Open Main Content Canvas (#0A0A0A, zero outer card box)
            Item {
                Layout.fillWidth: true
                Layout.fillHeight: true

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
                            if (page.everActive !== undefined)
                                page.everActive = true
                            pageFadeAnim.stop()
                            pageFadeAnim.target = page
                            pageFadeAnim.start()
                        }
                    }
                    Component.onCompleted: {
                        const page = pages.children[currentIndex]
                        if (page && page.everActive !== undefined)
                            page.everActive = true
                    }

                    // Page 0: Connect & Pair (Cardless 2-Column Layout + 1px Hairlines)
                    Item {
                        ScrollView {
                            id: pairScroll
                            anchors.fill: parent
                            anchors.margins: 32
                            contentWidth: availableWidth
                            clip: true

                            ColumnLayout {
                                width: Math.min(pairScroll.availableWidth, 920)
                                spacing: 26

                                // Editorial Header
                                RowLayout {
                                    Layout.fillWidth: true
                                    spacing: 12

                                    ColumnLayout {
                                        Layout.fillWidth: true
                                        spacing: 6

                                        Label {
                                            Layout.fillWidth: true
                                            text: qsTr("Device & Omarchy Link")
                                            font.pixelSize: 28
                                            font.weight: Font.DemiBold
                                        }

                                        Label {
                                            Layout.fillWidth: true
                                            wrapMode: Text.Wrap
                                            font.pixelSize: 15
                                            color: win.mutedText
                                            text: backend.phoneConnected
                                                ? qsTr("Connected to %1 (%2) at %3. Battery %4%%5.")
                                                    .arg(backend.deviceName)
                                                    .arg(backend.deviceModel)
                                                    .arg(backend.deviceIp)
                                                    .arg(backend.phoneBattery >= 0 ? backend.phoneBattery : 0)
                                                    .arg(backend.phoneCharging ? qsTr(" charging") : "")
                                                : qsTr("Scan the Pair QR in the Omalexy Android app, or scan the Web & APK QR from any phone, tablet, or computer.")
                                        }
                                    }

                                    GlassPillButton {
                                        visible: backend.phoneConnected
                                        text: qsTr("Disconnect")
                                        danger: true
                                        onClicked: backend.disconnectPhone()
                                    }
                                }

                                // Open 2-Column QR Pairing Area separated by 1px vertical hairline
                                RowLayout {
                                    Layout.fillWidth: true
                                    spacing: 32

                                    // Left Column: Pair Device QR
                                    ColumnLayout {
                                        Layout.fillWidth: true
                                        Layout.alignment: Qt.AlignTop
                                        spacing: 14

                                        Label {
                                            text: qsTr("PAIR DEVICE QR")
                                            font.pixelSize: 11
                                            font.weight: Font.Medium
                                            font.family: win.monoFontFamily
                                            color: win.subtleText
                                        }

                                        Rectangle {
                                            Layout.preferredWidth: 180
                                            Layout.preferredHeight: 180
                                            radius: 12
                                            color: "white"

                                            Image {
                                                anchors.fill: parent
                                                anchors.margins: 10
                                                source: backend.pairQrSource
                                                sourceSize.width: 440
                                                sourceSize.height: 440
                                                fillMode: Image.PreserveAspectFit
                                                smooth: false
                                            }
                                        }

                                        ColumnLayout {
                                            spacing: 4

                                            Rectangle {
                                                implicitWidth: codeLbl.implicitWidth + 24
                                                implicitHeight: codeLbl.implicitHeight + 10
                                                radius: height / 2
                                                color: win.tonalSurface

                                                Label {
                                                    id: codeLbl
                                                    objectName: "pairingCodeLabel"
                                                    anchors.centerIn: parent
                                                    text: qsTr("Code: %1").arg(backend.pairingCode)
                                                    font.pixelSize: 15
                                                    font.weight: Font.Medium
                                                    font.family: win.monoFontFamily
                                                    color: theme.foreground
                                                }
                                            }

                                            Label {
                                                text: "%1:%2".arg(backend.localIp).arg(backend.tlsPort)
                                                font.pixelSize: 11
                                                font.family: win.monoFontFamily
                                                color: win.mutedText
                                            }
                                        }

                                        RowLayout {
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

                                    // 1px Vertical Hairline Divider
                                    Rectangle {
                                        Layout.preferredWidth: 1
                                        Layout.fillHeight: true
                                        color: win.hairlineDivider
                                    }

                                    // Right Column: APK & Web Companion
                                    ColumnLayout {
                                        Layout.fillWidth: true
                                        Layout.alignment: Qt.AlignTop
                                        spacing: 14

                                        Label {
                                            text: qsTr("APK & WEB COMPANION")
                                            font.pixelSize: 11
                                            font.weight: Font.Medium
                                            font.family: win.monoFontFamily
                                            color: win.subtleText
                                        }

                                        Rectangle {
                                            Layout.preferredWidth: 180
                                            Layout.preferredHeight: 180
                                            radius: 12
                                            color: "white"

                                            Image {
                                                anchors.fill: parent
                                                anchors.margins: 10
                                                source: backend.apkQrSource
                                                sourceSize.width: 440
                                                sourceSize.height: 440
                                                fillMode: Image.PreserveAspectFit
                                                smooth: false
                                            }
                                        }

                                        ColumnLayout {
                                            Layout.fillWidth: true
                                            spacing: 4

                                            Label {
                                                Layout.fillWidth: true
                                                text: "http://%1:%2/".arg(backend.localIp).arg(backend.httpPort)
                                                font.pixelSize: 15
                                                font.weight: Font.Medium
                                                font.family: win.monoFontFamily
                                                color: theme.foreground
                                                elide: Text.ElideRight
                                            }

                                            Label {
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                                font.pixelSize: 11
                                                font.family: win.monoFontFamily
                                                color: win.mutedText
                                                text: backend.apkAvailable
                                                    ? qsTr("Open http://%1:%2/ on any device for Web Companion or APK").arg(backend.localIp).arg(backend.httpPort)
                                                    : qsTr("Web Companion: http://%1:%2/ (APK not built yet)").arg(backend.localIp).arg(backend.httpPort)
                                            }
                                        }

                                        GlassPillButton {
                                            text: qsTr("Install APK via ADB")
                                            enabled: backend.apkAvailable && backend.adbAvailable
                                            onClicked: backend.installApkOnPhone()
                                        }
                                    }
                                }

                                // Hairline-Separated Row: Laptop Call Audio · Bluetooth
                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 0

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        Layout.topMargin: 20
                                        Layout.bottomMargin: 20
                                        spacing: 14

                                        Rectangle {
                                            Layout.preferredWidth: 40
                                            Layout.preferredHeight: 40
                                            radius: 20
                                            color: win.tonalSurface

                                            PhSvgIcon {
                                                anchors.centerIn: parent
                                                iconSource: "qrc:/icons/bluetooth.svg"
                                                iconSize: 20
                                                iconColor: backend.hfpConnected ? win.successColor : theme.foreground
                                            }
                                        }

                                        ColumnLayout {
                                            Layout.fillWidth: true
                                            spacing: 3

                                            Label {
                                                Layout.fillWidth: true
                                                text: qsTr("Laptop Call Audio (Bluetooth)")
                                                font.pixelSize: 15
                                                font.weight: Font.Medium
                                            }

                                            Label {
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                                font.pixelSize: 13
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

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                }

                                // Paired Devices Hairline List
                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 8

                                    Label {
                                        Layout.fillWidth: true
                                        text: qsTr("Paired Devices")
                                        font.pixelSize: 11
                                        font.weight: Font.Medium
                                        font.family: win.monoFontFamily
                                        color: win.subtleText
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        visible: backend.pairedDevices.length === 0
                                        text: qsTr("No devices paired yet.")
                                        font.pixelSize: 13
                                        color: win.mutedText
                                    }

                                    Repeater {
                                        model: backend.pairedDevices
                                        delegate: ColumnLayout {
                                            required property var modelData
                                            Layout.fillWidth: true
                                            spacing: 0

                                            RowLayout {
                                                Layout.fillWidth: true
                                                Layout.topMargin: 12
                                                Layout.bottomMargin: 12
                                                spacing: 12

                                                Rectangle {
                                                    Layout.preferredWidth: 8
                                                    Layout.preferredHeight: 8
                                                    radius: 4
                                                    color: backend.phoneConnected && backend.deviceName === (modelData.deviceName || "")
                                                        ? win.successColor
                                                        : win.subtleText
                                                }

                                                Label {
                                                    Layout.fillWidth: true
                                                    text: "%1 (%2)".arg(modelData.deviceName || qsTr("Android Device")).arg(modelData.model || "")
                                                    font.pixelSize: 14
                                                    font.weight: Font.Medium
                                                    elide: Text.ElideRight
                                                }

                                                GlassPillButton {
                                                    text: qsTr("Unpair")
                                                    danger: true
                                                    onClicked: backend.unpairDevice(modelData.deviceId)
                                                }
                                            }

                                            Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Page 1: Share & Clipboard (lazy-loaded on first visit)
                    Loader {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        property bool everActive: false
                        active: everActive
                        sourceComponent: Component {
                        Item {
                        ScrollView {
                            id: shareScroll
                            anchors.fill: parent
                            anchors.margins: 32
                            contentWidth: availableWidth
                            clip: true

                            ColumnLayout {
                                width: Math.min(shareScroll.availableWidth, 920)
                                spacing: 24

                                Label {
                                    Layout.fillWidth: true
                                    text: qsTr("Share & Live Clipboard")
                                    font.pixelSize: 28
                                    font.weight: Font.DemiBold
                                }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 0

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        Layout.topMargin: 16
                                        Layout.bottomMargin: 16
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

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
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

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    visible: backend.transferStatus !== ""
                                    spacing: 8

                                    Label {
                                        text: backend.transferStatus
                                        font.pixelSize: 12
                                        font.family: win.monoFontFamily
                                        color: win.mutedText
                                    }
                                    ProgressBar {
                                        Layout.fillWidth: true
                                        value: backend.transferProgress
                                    }
                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 10

                                    Label {
                                        text: qsTr("Latest Shared Clipboard")
                                        font.pixelSize: 11
                                        font.weight: Font.Medium
                                        font.family: win.monoFontFamily
                                        color: win.subtleText
                                    }

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                    Label {
                                        Layout.fillWidth: true
                                        Layout.topMargin: 8
                                        Layout.bottomMargin: 8
                                        wrapMode: Text.Wrap
                                        font.pixelSize: 15
                                        text: backend.latestClipboard !== ""
                                            ? backend.latestClipboard
                                            : qsTr("Drop files anywhere on this window or copy text on either device.")
                                        color: backend.latestClipboard !== "" ? theme.foreground : win.mutedText
                                    }

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                }
                            }
                        }
                        }
                        }
                    }

                    // Page 2: Device Files Browser (lazy-loaded on first visit)
                    Loader {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        property bool everActive: false
                        active: everActive
                        sourceComponent: Component {
                        Item {
                        ColumnLayout {
                            anchors.fill: parent
                            anchors.margins: 32
                            spacing: 20

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 10

                                Label {
                                    Layout.fillWidth: true
                                    text: qsTr("Device Storage · %1").arg(backend.phonePath)
                                    font.pixelSize: 28
                                    font.weight: Font.DemiBold
                                    elide: Text.ElideMiddle
                                }
                                GlassPillButton {
                                    visible: backend.phoneConnected && !backend.phoneFilesLocked
                                    text: qsTr("Lock Files")
                                    onClicked: backend.lockPhoneFiles()
                                }
                                GlassPillButton {
                                    visible: !backend.phoneFilesLocked
                                    text: qsTr("Up")
                                    onClicked: backend.browsePhoneParent()
                                }
                                GlassPillButton {
                                    text: qsTr("Refresh")
                                    primary: !backend.phoneFilesLocked
                                    onClicked: backend.browsePhonePath(backend.phonePath)
                                }
                            }

                            Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                            Item {
                                Layout.fillWidth: true
                                Layout.fillHeight: true

                                ListView {
                                    anchors.fill: parent
                                    visible: !backend.phoneFilesLocked
                                    clip: true
                                    model: backend.phoneEntries
                                    spacing: 0
                                    delegate: Column {
                                        required property var modelData
                                        width: ListView.view.width

                                        Rectangle {
                                            width: parent.width
                                            height: 52
                                            radius: 6
                                            color: fileHover.hovered ? win.tonalSurface : "transparent"

                                            HoverHandler { id: fileHover }

                                            RowLayout {
                                                anchors.fill: parent
                                                anchors.leftMargin: 8
                                                anchors.rightMargin: 8
                                                spacing: 12

                                                Label {
                                                    text: modelData.isDir ? "[DIR]" : "[FILE]"
                                                    color: modelData.isDir ? win.successColor : win.subtleText
                                                    font.pixelSize: 11
                                                    font.family: win.monoFontFamily
                                                    font.weight: Font.Medium
                                                }
                                                Label {
                                                    Layout.fillWidth: true
                                                    text: modelData.name || ""
                                                    font.pixelSize: 14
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

                                        Rectangle {
                                            width: parent.width
                                            height: 1
                                            color: win.hairlineDivider
                                        }
                                    }
                                }

                                // Phone File Password Gate
                                ColumnLayout {
                                    anchors.centerIn: parent
                                    width: Math.min(parent.width - 40, 380)
                                    visible: backend.phoneFilesLocked
                                    spacing: 14

                                    Rectangle {
                                        Layout.alignment: Qt.AlignHCenter
                                        Layout.preferredWidth: 52
                                        Layout.preferredHeight: 52
                                        radius: 26
                                        color: win.tonalSurface

                                        PhSvgIcon {
                                            anchors.centerIn: parent
                                            iconSource: "qrc:/icons/lock_simple.svg"
                                            iconSize: 24
                                            iconColor: theme.foreground
                                        }
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        horizontalAlignment: Text.AlignHCenter
                                        text: qsTr("Device Files Locked")
                                        font.pixelSize: 20
                                        font.weight: Font.DemiBold
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        horizontalAlignment: Text.AlignHCenter
                                        wrapMode: Text.Wrap
                                        text: qsTr("Enter the file password configured in Omalexy on your phone to browse storage.")
                                        font.pixelSize: 13
                                        color: win.mutedText
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        horizontalAlignment: Text.AlignHCenter
                                        visible: backend.phoneFileUnlockError !== ""
                                        wrapMode: Text.Wrap
                                        text: backend.phoneFileUnlockError
                                        font.pixelSize: 12
                                        color: win.dangerColor
                                    }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        spacing: 8

                                        TextField {
                                            id: fileUnlockInput
                                            Layout.fillWidth: true
                                            echoMode: TextInput.Password
                                            placeholderText: qsTr("Phone file password")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onAccepted: {
                                                backend.unlockPhoneFiles(text)
                                                text = ""
                                            }
                                        }

                                        GlassPillButton {
                                            text: qsTr("Unlock")
                                            primary: true
                                            enabled: fileUnlockInput.text.length > 0
                                            onClicked: {
                                                backend.unlockPhoneFiles(fileUnlockInput.text)
                                                fileUnlockInput.text = ""
                                            }
                                        }
                                    }
                                }

                                Label {
                                    anchors.centerIn: parent
                                    visible: !backend.phoneFilesLocked && backend.phoneEntries.length === 0
                                    font.pixelSize: 14
                                    text: backend.phoneConnected
                                        ? qsTr("Press Refresh to browse device storage")
                                        : qsTr("Connect an Android device to browse files")
                                    color: win.mutedText
                                }
                            }
                        }
                        }
                        }
                    }

                    // Page 3: Notifications & Events (lazy-loaded on first visit)
                    Loader {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        property bool everActive: false
                        active: everActive
                        sourceComponent: Component {
                        Item {
                        ColumnLayout {
                            anchors.fill: parent
                            anchors.margins: 32
                            spacing: 20

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 10

                                Label {
                                    Layout.fillWidth: true
                                    text: qsTr("Notifications & Events")
                                    font.pixelSize: 28
                                    font.weight: Font.DemiBold
                                }
                                Switch {
                                    text: qsTr("Desktop Popups")
                                    checked: backend.desktopNotificationPopups
                                    onToggled: backend.desktopNotificationPopups = checked
                                }
                                GlassPillButton {
                                    text: qsTr("Clear All")
                                    enabled: backend.phoneNotifications.length > 0
                                    onClicked: backend.clearAllNotifications()
                                }
                                GlassPillButton {
                                    text: qsTr("Sync Events")
                                    primary: true
                                    onClicked: backend.refreshPhoneEvents()
                                }
                            }

                            Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                            RowLayout {
                                Layout.fillWidth: true
                                Layout.fillHeight: true
                                spacing: 24

                                // Left Column: Phone Notifications Inbox
                                Item {
                                    Layout.fillWidth: true
                                    Layout.fillHeight: true

                                    ListView {
                                        anchors.fill: parent
                                        clip: true
                                        spacing: 0
                                        model: backend.phoneNotifications
                                        delegate: Column {
                                            required property var modelData
                                            width: ListView.view.width

                                            ColumnLayout {
                                                width: parent.width
                                                spacing: 6

                                                Item { Layout.preferredHeight: 8 }

                                                RowLayout {
                                                    Layout.fillWidth: true
                                                    spacing: 8
                                                    Label {
                                                        Layout.fillWidth: true
                                                        text: "%1 · %2".arg(modelData.app || "").arg(modelData.title || "")
                                                        font.pixelSize: 14
                                                        font.weight: Font.Medium
                                                        elide: Text.ElideRight
                                                    }
                                                    GlassPillButton {
                                                        implicitHeight: 28
                                                        leftPadding: 10
                                                        rightPadding: 10
                                                        text: backend.isNotificationAppMuted(modelData.app || "") ? qsTr("Unmute") : qsTr("Mute App")
                                                        onClicked: backend.toggleMuteNotificationApp(modelData.app || "")
                                                    }
                                                    GlassPillButton {
                                                        implicitHeight: 28
                                                        leftPadding: 10
                                                        rightPadding: 10
                                                        text: qsTr("Clear")
                                                        onClicked: backend.dismissNotification(modelData.key)
                                                    }
                                                }
                                                Label {
                                                    Layout.fillWidth: true
                                                    text: modelData.text || ""
                                                    color: win.mutedText
                                                    font.pixelSize: 13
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

                                                Item { Layout.preferredHeight: 10 }

                                                Rectangle {
                                                    Layout.fillWidth: true
                                                    Layout.preferredHeight: 1
                                                    color: win.hairlineDivider
                                                }
                                            }
                                        }
                                    }

                                    Label {
                                        anchors.centerIn: parent
                                        visible: backend.phoneNotifications.length === 0
                                        font.pixelSize: 14
                                        text: qsTr("No active device notifications")
                                        color: win.mutedText
                                    }
                                }

                                Rectangle {
                                    Layout.preferredWidth: 1
                                    Layout.fillHeight: true
                                    color: win.hairlineDivider
                                }

                                // Right Column: Synced Calendar Events
                                ColumnLayout {
                                    Layout.preferredWidth: 360
                                    Layout.fillHeight: true
                                    spacing: 10

                                    RowLayout {
                                        Layout.fillWidth: true
                                        Label {
                                            Layout.fillWidth: true
                                            text: qsTr("Upcoming Events")
                                            font.pixelSize: 15
                                            font.weight: Font.DemiBold
                                        }
                                        Label {
                                            text: qsTr("Next 14 days")
                                            font.pixelSize: 11
                                            font.family: win.monoFontFamily
                                            color: win.subtleText
                                        }
                                    }

                                    Item {
                                        Layout.fillWidth: true
                                        Layout.fillHeight: true

                                        ListView {
                                            anchors.fill: parent
                                            clip: true
                                            model: backend.phoneEvents
                                            spacing: 0
                                            delegate: Column {
                                                required property var modelData
                                                width: ListView.view.width

                                                ColumnLayout {
                                                    width: parent.width
                                                    spacing: 3

                                                    Item { Layout.preferredHeight: 8 }

                                                    Label {
                                                        Layout.fillWidth: true
                                                        text: modelData.title || ""
                                                        font.pixelSize: 14
                                                        font.weight: Font.Medium
                                                        elide: Text.ElideRight
                                                    }
                                                    Label {
                                                        Layout.fillWidth: true
                                                        text: win.formatEventTime(modelData.startMs, Boolean(modelData.allDay))
                                                        font.pixelSize: 11
                                                        font.family: win.monoFontFamily
                                                        color: win.successColor
                                                    }
                                                    Label {
                                                        Layout.fillWidth: true
                                                        visible: (modelData.location || "") !== "" || (modelData.calendar || "") !== ""
                                                        text: {
                                                            const loc = modelData.location || ""
                                                            const cal = modelData.calendar || ""
                                                            return (loc && cal) ? (loc + " · " + cal) : (loc || cal)
                                                        }
                                                        font.pixelSize: 11
                                                        color: win.mutedText
                                                        elide: Text.ElideRight
                                                    }

                                                    Item { Layout.preferredHeight: 8 }
                                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                                }
                                            }
                                        }

                                        Label {
                                            anchors.centerIn: parent
                                            width: parent.width - 24
                                            horizontalAlignment: Text.AlignHCenter
                                            wrapMode: Text.Wrap
                                            visible: backend.phoneEvents.length === 0
                                            font.pixelSize: 13
                                            text: backend.phoneConnected
                                                ? qsTr("No upcoming calendar events synced yet. Grant Calendar access on your phone and click Sync Events.")
                                                : qsTr("Connect your phone to sync upcoming calendar events")
                                            color: win.mutedText
                                        }
                                    }
                                }
                            }
                        }
                        }
                        }
                    }

                    // Page 4: Mirror & Camera (lazy-loaded on first visit)
                    Loader {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        property bool everActive: false
                        active: everActive
                        sourceComponent: Component {
                        Item {
                        id: mirrorCamPage
                        property string camFacing: "back"
                        ScrollView {
                            id: mirrorScroll
                            anchors.fill: parent
                            anchors.margins: 32
                            contentWidth: availableWidth
                            clip: true

                            ColumnLayout {
                                width: Math.min(mirrorScroll.availableWidth, 920)
                                spacing: 24

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 6

                                    Label {
                                        Layout.fillWidth: true
                                        text: qsTr("Phone Webcam & Screen Mirror")
                                        font.pixelSize: 28
                                        font.weight: Font.DemiBold
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        wrapMode: Text.Wrap
                                        font.pixelSize: 13
                                        font.family: win.monoFontFamily
                                        color: backend.webcamActive ? win.successColor : win.mutedText
                                        text: backend.webcamActive
                                            ? qsTr("PipeWire virtual camera 'Omalexy-Webcam' is live (no USB debugging required)")
                                            : (backend.webcamAvailable
                                                ? qsTr("Stream your phone camera over Wi-Fi as a real PipeWire webcam — no USB or ADB debugging needed")
                                                : qsTr("Install gstreamer gst-launch-1.0 to expose PipeWire virtual webcam"))
                                    }
                                }

                                RowLayout {
                                    Layout.fillWidth: true
                                    spacing: 10

                                    GlassPillButton {
                                        text: backend.webcamActive ? qsTr("Stop Phone Webcam") : qsTr("Start Phone Webcam (Wi-Fi)")
                                        primary: !backend.webcamActive
                                        danger: backend.webcamActive
                                        enabled: backend.phoneConnected && backend.webcamAvailable
                                        onClicked: backend.toggleVirtualWebcam(mirrorCamPage.camFacing)
                                    }

                                    GlassPillButton {
                                        text: mirrorCamPage.camFacing === "back" ? qsTr("Lens: Back") : qsTr("Lens: Front")
                                        onClicked: {
                                            mirrorCamPage.camFacing = mirrorCamPage.camFacing === "back" ? "front" : "back"
                                            if (backend.phoneCameraStreaming)
                                                backend.togglePhoneCameraStream(mirrorCamPage.camFacing)
                                        }
                                    }

                                    GlassPillButton {
                                        text: backend.phoneCameraStreaming ? qsTr("Stop Preview") : qsTr("Preview Only")
                                        enabled: backend.phoneConnected
                                        onClicked: backend.togglePhoneCameraStream(mirrorCamPage.camFacing)
                                    }

                                    GlassPillButton {
                                        visible: backend.phoneConnected && !backend.phoneCameraLocked && (backend.phoneCameraStreaming || backend.webcamActive)
                                        text: qsTr("Lock Camera")
                                        onClicked: backend.lockPhoneCamera()
                                    }
                                }

                                // Phone Webcam Verification Gate (Fingerprint on Phone or Phone Password)
                                ColumnLayout {
                                    Layout.fillWidth: true
                                    visible: backend.phoneCameraLocked
                                    spacing: 10

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        spacing: 12

                                        PhSvgIcon {
                                            iconSource: "qrc:/icons/lock_simple.svg"
                                            iconSize: 20
                                            iconColor: theme.foreground
                                        }

                                        ColumnLayout {
                                            Layout.fillWidth: true
                                            spacing: 2

                                            Label {
                                                text: qsTr("Phone Verification Required for Webcam")
                                                font.pixelSize: 15
                                                font.weight: Font.DemiBold
                                            }
                                            Label {
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                                text: backend.phoneCameraUnlockError !== ""
                                                    ? backend.phoneCameraUnlockError
                                                    : qsTr("Approve the fingerprint/PIN prompt on your phone, or enter your phone access password below.")
                                                font.pixelSize: 12
                                                color: backend.phoneCameraUnlockError !== "" ? win.dangerColor : win.mutedText
                                            }
                                        }

                                        GlassPillButton {
                                            text: qsTr("Prompt Phone Fingerprint")
                                            primary: !backend.phoneCameraHasPassword
                                            onClicked: backend.promptPhoneCameraApproval(mirrorCamPage.camFacing)
                                        }
                                    }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        visible: backend.phoneCameraHasPassword
                                        spacing: 8

                                        TextField {
                                            id: webcamPwField
                                            Layout.fillWidth: true
                                            echoMode: TextInput.Password
                                            placeholderText: qsTr("Phone access password")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onAccepted: {
                                                backend.unlockPhoneCamera(text, mirrorCamPage.camFacing)
                                                text = ""
                                            }
                                        }

                                        GlassPillButton {
                                            text: qsTr("Unlock Camera")
                                            primary: true
                                            enabled: webcamPwField.text.length > 0
                                            onClicked: {
                                                backend.unlockPhoneCamera(webcamPwField.text, mirrorCamPage.camFacing)
                                                webcamPwField.text = ""
                                            }
                                        }
                                    }

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                }

                                Rectangle {
                                    Layout.fillWidth: true
                                    visible: backend.phoneCameraStreaming || backend.cameraFrameCounter > 0
                                    implicitHeight: 280
                                    radius: 10
                                    color: "black"
                                    border.width: 1
                                    border.color: win.hairlineDivider
                                    Image {
                                        anchors.fill: parent
                                        anchors.margins: 4
                                        fillMode: Image.PreserveAspectFit
                                        cache: false
                                        source: (win.mode === 4 && (backend.phoneCameraStreaming || backend.cameraFrameCounter > 0))
                                            ? ("image://camera/latest?" + backend.cameraFrameCounter)
                                            : ""
                                    }
                                }

                                Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                // Watch Bridge & Live Display (Headless Watch -> Laptop & Phone)
                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 12

                                    Label {
                                        Layout.fillWidth: true
                                        text: qsTr("Watch Bridge & Display")
                                        font.pixelSize: 18
                                        font.weight: Font.DemiBold
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        wrapMode: Text.Wrap
                                        font.pixelSize: 12
                                        font.family: win.monoFontFamily
                                        color: backend.watchConnected ? win.successColor : win.mutedText
                                        text: backend.watchConnected
                                            ? qsTr("%1 (%2) · Battery %3% · Bridge %4")
                                                .arg(backend.watchName !== "" ? backend.watchName : qsTr("Watch"))
                                                .arg(backend.watchIp)
                                                .arg(backend.watchBattery >= 0 ? backend.watchBattery : 0)
                                                .arg(backend.watchBridgeEnabled ? qsTr("ON") : qsTr("OFF"))
                                            : qsTr("No watch bridge connected — pair your watch APK to forward BT keyboard & mirror its display")
                                    }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        visible: backend.watchConnected && !backend.watchInputUnlocked
                                        spacing: 8

                                        TextField {
                                            id: watchUnlockPwField
                                            Layout.fillWidth: true
                                            echoMode: TextInput.Password
                                            placeholderText: qsTr("Laptop password to authorize watch keyboard input")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onAccepted: {
                                                backend.unlockWatchInput(text)
                                                text = ""
                                            }
                                        }

                                        GlassPillButton {
                                            text: qsTr("Authorize Watch Input")
                                            primary: true
                                            enabled: watchUnlockPwField.text.length > 0
                                            onClicked: {
                                                backend.unlockWatchInput(watchUnlockPwField.text)
                                                watchUnlockPwField.text = ""
                                            }
                                        }
                                    }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        visible: backend.watchConnected
                                        spacing: 10

                                        GlassPillButton {
                                            text: backend.watchScreenStreaming ? qsTr("Stop Watch Display") : qsTr("View Watch Display")
                                            primary: !backend.watchScreenStreaming
                                            danger: backend.watchScreenStreaming
                                            onClicked: backend.toggleWatchScreenStream()
                                        }

                                        GlassPillButton {
                                            text: backend.watchBridgeEnabled ? qsTr("BT Passthrough: ON") : qsTr("BT Passthrough: OFF")
                                            onClicked: backend.toggleWatchBridge()
                                        }

                                        GlassPillButton {
                                            text: qsTr("Ring Watch")
                                            onClicked: backend.ringWatch(true)
                                        }

                                        GlassPillButton {
                                            text: qsTr("Disconnect Watch")
                                            onClicked: backend.disconnectWatch()
                                        }
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        visible: backend.watchConnected && backend.watchScreenError !== ""
                                        wrapMode: Text.Wrap
                                        font.pixelSize: 12
                                        color: win.dangerColor
                                        text: backend.watchScreenError
                                    }

                                    Rectangle {
                                        Layout.fillWidth: true
                                        visible: backend.watchConnected && (backend.watchScreenStreaming || backend.watchScreenCounter > 0)
                                        implicitHeight: 340
                                        radius: 10
                                        color: "black"
                                        border.width: 1
                                        border.color: win.hairlineDivider

                                        Image {
                                            id: watchScreenImg
                                            anchors.fill: parent
                                            anchors.margins: 6
                                            fillMode: Image.PreserveAspectFit
                                            cache: false
                                            source: (win.mode === 4 && backend.watchConnected && (backend.watchScreenStreaming || backend.watchScreenCounter > 0))
                                                ? ("image://watchscreen/latest?" + backend.watchScreenCounter)
                                                : ""
                                        }

                                        MouseArea {
                                            anchors.fill: watchScreenImg
                                            property real downX: 0
                                            property real downY: 0
                                            function toNorm(mx, my) {
                                                var pw = watchScreenImg.paintedWidth
                                                var ph = watchScreenImg.paintedHeight
                                                if (pw <= 1 || ph <= 1)
                                                    return { ok: false, x: 0.5, y: 0.5 }
                                                var ox = (watchScreenImg.width - pw) * 0.5
                                                var oy = (watchScreenImg.height - ph) * 0.5
                                                var nx = (mx - ox) / pw
                                                var ny = (my - oy) / ph
                                                return {
                                                    ok: true,
                                                    x: Math.max(0, Math.min(1, nx)),
                                                    y: Math.max(0, Math.min(1, ny))
                                                }
                                            }
                                            onPressed: function(mouse) {
                                                var pt = toNorm(mouse.x, mouse.y)
                                                downX = pt.x
                                                downY = pt.y
                                            }
                                            onReleased: function(mouse) {
                                                var pt = toNorm(mouse.x, mouse.y)
                                                if (!pt.ok)
                                                    return
                                                var dist = Math.hypot((pt.x - downX) * watchScreenImg.paintedWidth,
                                                                      (pt.y - downY) * watchScreenImg.paintedHeight)
                                                if (dist >= 14)
                                                    backend.sendWatchSwipe(downX, downY, pt.x, pt.y)
                                                else
                                                    backend.sendWatchTap(pt.x, pt.y)
                                            }
                                        }
                                    }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        visible: backend.watchConnected
                                        spacing: 8

                                        GlassPillButton { text: qsTr("Back"); onClicked: backend.sendWatchAction("back") }
                                        GlassPillButton { text: qsTr("Home"); onClicked: backend.sendWatchAction("home") }
                                        GlassPillButton { text: qsTr("Recents"); onClicked: backend.sendWatchAction("recents") }
                                        GlassPillButton { text: qsTr("Wake"); onClicked: backend.sendWatchAction("wake") }

                                        TextField {
                                            id: watchTypeField
                                            Layout.fillWidth: true
                                            placeholderText: qsTr("Type text into watch...")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onAccepted: {
                                                if (text.length > 0) {
                                                    backend.sendWatchText(text)
                                                    text = ""
                                                }
                                            }
                                        }
                                    }

                                    ColumnLayout {
                                        Layout.fillWidth: true
                                        spacing: 8

                                        Label {
                                            Layout.fillWidth: true
                                            wrapMode: Text.Wrap
                                            font.pixelSize: 12
                                            font.family: win.monoFontFamily
                                            color: backend.voiceBusy ? win.accentColor : win.mutedText
                                            text: backend.voiceBusy
                                                ? qsTr("Watch AI busy (Superwhisper / agy)...")
                                                : qsTr("Voice Match: %1 (%2 samples) · Provision URL: http://%3:45925/")
                                                    .arg(backend.voiceEnrolled ? (backend.voiceMatchEnabled ? qsTr("Active") : qsTr("Paused")) : qsTr("Not enrolled"))
                                                    .arg(backend.voiceSampleCount)
                                                    .arg(backend.watchIp !== "" ? backend.watchIp : "watch")
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            visible: backend.watchConnected
                                            spacing: 8

                                            GlassPillButton {
                                                text: qsTr("Ask Watch AI (Mic)")
                                                primary: true
                                                enabled: !backend.voiceBusy
                                                onClicked: backend.triggerWatchVoice(false)
                                            }
                                            GlassPillButton {
                                                text: qsTr("Enroll Voice Sample")
                                                enabled: !backend.voiceBusy
                                                onClicked: backend.triggerWatchVoice(true)
                                            }
                                            GlassPillButton {
                                                visible: backend.voiceEnrolled
                                                text: backend.voiceMatchEnabled ? qsTr("Voice Match: ON") : qsTr("Voice Match: OFF")
                                                onClicked: backend.voiceMatchEnabled = !backend.voiceMatchEnabled
                                            }
                                            GlassPillButton {
                                                text: backend.voiceTtsStyle === "ava" ? qsTr("Voice: Ava (Neural)") : qsTr("Voice: Amy (Fast)")
                                                onClicked: backend.voiceTtsStyle = backend.voiceTtsStyle === "ava" ? "amy" : "ava"
                                            }
                                            GlassPillButton {
                                                visible: backend.voiceEnrolled
                                                text: qsTr("Reset Voice")
                                                onClicked: backend.clearVoiceprint()
                                            }
                                        }

                                        RowLayout {
                                            Layout.fillWidth: true
                                            visible: backend.voicePendingApproval !== ""
                                            spacing: 8

                                            Label {
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                                font.pixelSize: 12
                                                color: win.dangerColor
                                                text: qsTr("Sensitive voice request pending: %1").arg(backend.voicePendingApproval)
                                            }
                                            GlassPillButton {
                                                text: qsTr("Approve")
                                                primary: true
                                                onClicked: backend.approvePendingVoiceTask()
                                            }
                                            GlassPillButton {
                                                text: qsTr("Cancel")
                                                danger: true
                                                onClicked: backend.cancelPendingVoiceTask()
                                            }
                                        }

                                        Label {
                                            Layout.fillWidth: true
                                            visible: backend.voiceLastTranscript !== ""
                                            wrapMode: Text.Wrap
                                            font.pixelSize: 12
                                            color: win.mutedText
                                            text: qsTr("Heard: %1").arg(backend.voiceLastTranscript)
                                        }

                                        Label {
                                            Layout.fillWidth: true
                                            visible: backend.voiceLastReply !== ""
                                            wrapMode: Text.Wrap
                                            font.pixelSize: 12
                                            color: theme.foreground
                                            text: qsTr("AI Reply: %1").arg(backend.voiceLastReply)
                                        }
                                    }
                                }

                                Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 6

                                    Label {
                                        Layout.fillWidth: true
                                        text: qsTr("Screen Mirror (scrcpy / ADB)")
                                        font.pixelSize: 18
                                        font.weight: Font.DemiBold
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        wrapMode: Text.Wrap
                                        font.pixelSize: 12
                                        font.family: win.monoFontFamily
                                        color: backend.scrcpyAvailable ? win.mutedText : win.dangerColor
                                        text: backend.scrcpyAvailable
                                            ? qsTr("ADB: %1 · scrcpy ready").arg(backend.adbStatus)
                                            : qsTr("scrcpy is not installed. Run: omarchy pkg add scrcpy android-tools")
                                    }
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
                                        onClicked: backend.startScrcpyCamera(mirrorCamPage.camFacing)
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

                                Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 14

                                    RowLayout {
                                        Layout.fillWidth: true
                                        spacing: 10
                                        Label {
                                            Layout.fillWidth: true
                                            text: qsTr("Wireless ADB Setup")
                                            font.pixelSize: 17
                                            font.weight: Font.DemiBold
                                        }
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
                                            font.family: win.monoFontFamily
                                            color: win.mutedText
                                        }
                                    }
                                }
                            }
                        }
                        }
                        }
                    }

                    // Page 5: Remote & Security (lazy-loaded on first visit)
                    Loader {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        property bool everActive: false
                        active: everActive
                        sourceComponent: Component {
                        Item {
                        ScrollView {
                            id: secScroll
                            anchors.fill: parent
                            anchors.margins: 32
                            contentWidth: availableWidth
                            clip: true

                            ColumnLayout {
                                width: Math.min(secScroll.availableWidth, 920)
                                spacing: 24

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 6

                                    Label {
                                        Layout.fillWidth: true
                                        text: qsTr("Remote Laptop Access & Security")
                                        font.pixelSize: 28
                                        font.weight: Font.DemiBold
                                    }

                                    Label {
                                        Layout.fillWidth: true
                                        wrapMode: Text.Wrap
                                        font.pixelSize: 14
                                        color: win.mutedText
                                        text: qsTr("Full terminal (PTY), live laptop screen, Omarchy Menu, wireless touchpad/keyboard, media, MIDI, and system controls require verifying your laptop login password via PAM.")
                                    }
                                }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 0

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        Layout.topMargin: 16
                                        Layout.bottomMargin: 16
                                        spacing: 12

                                        Label {
                                            Layout.fillWidth: true
                                            font.pixelSize: 15
                                            font.weight: Font.Medium
                                            text: backend.activeRemoteSessions > 0
                                                ? qsTr("%Ln active unlocked session(s)", "", backend.activeRemoteSessions)
                                                : qsTr("Remote control is currently locked")
                                            color: backend.activeRemoteSessions > 0 ? win.successColor : theme.foreground
                                        }

                                        GlassPillButton {
                                            text: qsTr("Lock Remote Access (L)")
                                            danger: backend.activeRemoteSessions > 0
                                            enabled: backend.activeRemoteSessions > 0
                                            onClicked: backend.lockRemoteAccess()
                                        }
                                    }

                                    Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 10

                                    RowLayout {
                                        Layout.fillWidth: true
                                        spacing: 20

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
                                        font.family: win.monoFontFamily
                                        color: backend.midiAvailable ? win.successColor : win.mutedText
                                        text: backend.midiAvailable
                                            ? qsTr("MIDI: %1").arg(backend.midiPortName)
                                            : qsTr("MIDI unavailable")
                                    }
                                }

                                Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 8

                                    RowLayout {
                                        Layout.fillWidth: true
                                        Label {
                                            Layout.fillWidth: true
                                            text: qsTr("Custom Commands Runnable from Device")
                                            font.pixelSize: 15
                                            font.weight: Font.DemiBold
                                        }
                                        GlassPillButton {
                                            text: qsTr("Add Command")
                                            primary: true
                                            onClicked: cmdDialog.open()
                                        }
                                    }

                                    Repeater {
                                        model: backend.customCommands
                                        delegate: ColumnLayout {
                                            required property var modelData
                                            Layout.fillWidth: true
                                            spacing: 0

                                            RowLayout {
                                                Layout.fillWidth: true
                                                Layout.topMargin: 12
                                                Layout.bottomMargin: 12
                                                spacing: 12

                                                Label {
                                                    Layout.preferredWidth: 160
                                                    text: modelData.label || ""
                                                    font.weight: Font.Medium
                                                    elide: Text.ElideRight
                                                }
                                                Label {
                                                    Layout.fillWidth: true
                                                    text: modelData.command || ""
                                                    font.family: win.monoFontFamily
                                                    font.pixelSize: 12
                                                    color: win.mutedText
                                                    elide: Text.ElideRight
                                                }
                                                GlassPillButton {
                                                    text: qsTr("Remove")
                                                    danger: true
                                                    onClicked: backend.removeCustomCommand(modelData.id)
                                                }
                                            }
                                            Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }
                                        }
                                    }
                                }

                                ColumnLayout {
                                    Layout.fillWidth: true
                                    spacing: 8

                                    Label {
                                        text: qsTr("Recent Activity")
                                        font.pixelSize: 11
                                        font.weight: Font.Medium
                                        font.family: win.monoFontFamily
                                        color: win.subtleText
                                    }

                                    ColumnLayout {
                                        Layout.fillWidth: true
                                        visible: backend.activityLog.length > 0
                                        spacing: 4

                                        Repeater {
                                            model: win.mode === 5 ? backend.activityLog : []
                                            delegate: Label {
                                                required property var modelData
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                                font.pixelSize: 12
                                                font.family: win.monoFontFamily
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

                    // Page 6: Dedicated Calls & Messages Section (lazy-loaded on first visit)
                    Loader {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        property bool everActive: false
                        active: everActive
                        sourceComponent: Component {
                        Item {
                        id: callsMsgsPage
                        property string selectedNumber: ""
                        property string selectedLabel: ""

                        function selectRecipient(name, number) {
                            selectedNumber = number || ""
                            selectedLabel = name || number || ""
                            const tid = win.findThreadIdForAddress(selectedNumber)
                            if (tid !== "")
                                backend.openSmsThread(tid)
                        }

                        ColumnLayout {
                            anchors.fill: parent
                            anchors.margins: 32
                            spacing: 20

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 10

                                Label {
                                    Layout.fillWidth: true
                                    text: qsTr("Calls & Messages")
                                    font.pixelSize: 28
                                    font.weight: Font.DemiBold
                                }
                                GlassPillButton {
                                    text: backend.hfpConnected ? qsTr("Laptop Call Audio Ready") : qsTr("Enable Call Audio")
                                    primary: !backend.hfpConnected
                                    onClicked: backend.enableLaptopCallAudio()
                                }
                                GlassPillButton {
                                    text: qsTr("Sync Contacts")
                                    onClicked: backend.refreshContacts()
                                }
                                GlassPillButton {
                                    text: qsTr("Load Threads")
                                    primary: true
                                    onClicked: backend.refreshSmsThreads()
                                }
                            }

                            Rectangle { Layout.fillWidth: true; Layout.preferredHeight: 1; color: win.hairlineDivider }

                            RowLayout {
                                Layout.fillWidth: true
                                Layout.fillHeight: true
                                spacing: 24

                                // Left Column: Contacts + Quick Dial
                                ColumnLayout {
                                    Layout.preferredWidth: 340
                                    Layout.fillHeight: true
                                    spacing: 12

                                    Label {
                                        text: qsTr("CONTACTS & DIALER")
                                        font.pixelSize: 11
                                        font.weight: Font.Medium
                                        font.family: win.monoFontFamily
                                        color: win.subtleText
                                    }

                                    RowLayout {
                                        Layout.fillWidth: true
                                        spacing: 8
                                        TextField {
                                            id: contactSearchField
                                            Layout.fillWidth: true
                                            placeholderText: qsTr("Search contact or type number...")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onAccepted: backend.dialNumber(text)
                                        }
                                        GlassPillButton {
                                            leftPadding: 14
                                            rightPadding: 14
                                            text: qsTr("Call")
                                            primary: true
                                            enabled: contactSearchField.text.trim() !== ""
                                            onClicked: backend.dialNumber(contactSearchField.text)
                                        }
                                    }

                                    Item {
                                        Layout.fillWidth: true
                                        Layout.fillHeight: true

                                        ListView {
                                            id: contactsListView
                                            anchors.fill: parent
                                            clip: true
                                            property string filteredQuery: ""
                                            Timer {
                                                id: contactFilterTimer
                                                interval: 100
                                                onTriggered: contactsListView.filteredQuery = contactSearchField.text.trim().toLowerCase()
                                            }
                                            Connections {
                                                target: contactSearchField
                                                function onTextChanged() {
                                                    if (contactSearchField.text.trim() === "") {
                                                        contactFilterTimer.stop()
                                                        contactsListView.filteredQuery = ""
                                                    } else {
                                                        contactFilterTimer.restart()
                                                    }
                                                }
                                            }
                                            model: {
                                                const list = backend.phoneContacts || []
                                                const q = filteredQuery
                                                if (q === "") return list
                                                const out = []
                                                for (let i = 0; i < list.length; ++i) {
                                                    const item = list[i]
                                                    if ((item.name || "").toLowerCase().indexOf(q) >= 0
                                                        || (item.number || "").toLowerCase().indexOf(q) >= 0) {
                                                        out.push(item)
                                                    }
                                                }
                                                return out
                                            }
                                            spacing: 0
                                            delegate: Column {
                                                required property var modelData
                                                width: ListView.view.width
                                                height: 55

                                                RowLayout {
                                                    width: parent.width
                                                    height: 54
                                                    spacing: 8

                                                    ColumnLayout {
                                                        Layout.fillWidth: true
                                                        spacing: 2
                                                        Label {
                                                            Layout.fillWidth: true
                                                            text: modelData.name || modelData.number || ""
                                                            font.pixelSize: 14
                                                            font.weight: Font.Medium
                                                            elide: Text.ElideRight
                                                        }
                                                        Label {
                                                            Layout.fillWidth: true
                                                            text: modelData.number || ""
                                                            font.pixelSize: 11
                                                            font.family: win.monoFontFamily
                                                            color: win.mutedText
                                                            elide: Text.ElideRight
                                                        }
                                                    }

                                                    GlassPillButton {
                                                        implicitHeight: 28
                                                        leftPadding: 10
                                                        rightPadding: 10
                                                        text: qsTr("Msg")
                                                        onClicked: callsMsgsPage.selectRecipient(modelData.name || "", modelData.number || "")
                                                    }

                                                    GlassPillButton {
                                                        implicitHeight: 28
                                                        leftPadding: 10
                                                        rightPadding: 10
                                                        text: qsTr("Call")
                                                        primary: true
                                                        onClicked: backend.dialNumber(modelData.number || "")
                                                    }
                                                }
                                                Rectangle { width: parent.width; height: 1; color: win.hairlineDivider }
                                            }
                                        }

                                        Label {
                                            anchors.centerIn: parent
                                            width: parent.width - 24
                                            horizontalAlignment: Text.AlignHCenter
                                            wrapMode: Text.Wrap
                                            visible: backend.phoneContacts.length === 0
                                            font.pixelSize: 13
                                            text: backend.phoneConnected
                                                ? qsTr("No contacts loaded yet. Grant Contacts access on phone and click Sync Contacts.")
                                                : qsTr("Connect your phone to view contacts")
                                            color: win.mutedText
                                        }
                                    }
                                }

                                Rectangle {
                                    Layout.preferredWidth: 1
                                    Layout.fillHeight: true
                                    color: win.hairlineDivider
                                }

                                // Right Column: SMS Threads & Chat View
                                ColumnLayout {
                                    Layout.fillWidth: true
                                    Layout.fillHeight: true
                                    spacing: 12

                                    RowLayout {
                                        Layout.fillWidth: true
                                        Label {
                                            Layout.fillWidth: true
                                            text: callsMsgsPage.selectedLabel !== ""
                                                ? qsTr("MESSAGES · %1").arg(callsMsgsPage.selectedLabel)
                                                : qsTr("SMS CONVERSATIONS")
                                            font.pixelSize: 11
                                            font.weight: Font.Medium
                                            font.family: win.monoFontFamily
                                            color: win.subtleText
                                            elide: Text.ElideRight
                                        }
                                        GlassPillButton {
                                            visible: callsMsgsPage.selectedNumber !== ""
                                            implicitHeight: 28
                                            leftPadding: 12
                                            rightPadding: 12
                                            text: qsTr("Call %1").arg(callsMsgsPage.selectedLabel)
                                            onClicked: backend.dialNumber(callsMsgsPage.selectedNumber)
                                        }
                                    }

                                    // Recent SMS Threads Strip
                                    ListView {
                                        Layout.fillWidth: true
                                        Layout.preferredHeight: backend.smsThreads.length > 0 ? 156 : 0
                                        visible: backend.smsThreads.length > 0
                                        clip: true
                                        model: backend.smsThreads
                                        spacing: 0
                                        delegate: Column {
                                            required property var modelData
                                            readonly property string displayContact: win.contactNameFor(modelData.address || "")
                                            readonly property bool isCurrent: backend.activeSmsThreadId === (modelData.threadId || "")
                                            width: ListView.view.width

                                            Rectangle {
                                                width: parent.width
                                                height: 50
                                                radius: 6
                                                color: isCurrent ? win.tonalSurface : "transparent"

                                                ColumnLayout {
                                                    anchors.fill: parent
                                                    anchors.leftMargin: 8
                                                    anchors.rightMargin: 8
                                                    anchors.topMargin: 6
                                                    anchors.bottomMargin: 6
                                                    spacing: 2
                                                    Label {
                                                        Layout.fillWidth: true
                                                        text: displayContact !== (modelData.address || "")
                                                            ? "%1 · %2".arg(displayContact).arg(modelData.address || "")
                                                            : displayContact
                                                        font.pixelSize: 13
                                                        font.weight: Font.Medium
                                                        elide: Text.ElideRight
                                                    }
                                                    Label {
                                                        Layout.fillWidth: true
                                                        text: modelData.snippet || ""
                                                        font.pixelSize: 11
                                                        color: win.mutedText
                                                        elide: Text.ElideRight
                                                    }
                                                }
                                                MouseArea {
                                                    anchors.fill: parent
                                                    onClicked: {
                                                        callsMsgsPage.selectedNumber = modelData.address || ""
                                                        callsMsgsPage.selectedLabel = displayContact
                                                        backend.openSmsThread(modelData.threadId || "")
                                                    }
                                                }
                                            }
                                            Rectangle { width: parent.width; height: 1; color: win.hairlineDivider }
                                        }
                                    }

                                    Rectangle {
                                        Layout.fillWidth: true
                                        Layout.preferredHeight: 1
                                        visible: backend.smsThreads.length > 0
                                        color: win.hairlineDivider
                                    }

                                    // Active Chat Messages
                                    Item {
                                        Layout.fillWidth: true
                                        Layout.fillHeight: true

                                        ListView {
                                            id: smsMsgList
                                            anchors.fill: parent
                                            clip: true
                                            spacing: 8
                                            model: backend.smsMessages
                                            onCountChanged: positionViewAtEnd()
                                            delegate: RowLayout {
                                                required property var modelData
                                                width: ListView.view.width
                                                readonly property bool incoming: Boolean(modelData.incoming)

                                                Item { Layout.fillWidth: !incoming }

                                                Rectangle {
                                                    Layout.maximumWidth: smsMsgList.width * 0.72
                                                    implicitWidth: msgLbl.implicitWidth + 24
                                                    implicitHeight: msgLbl.implicitHeight + 16
                                                    radius: 10
                                                    color: incoming ? win.tonalSurface : win.pillPrimaryBg

                                                    Label {
                                                        id: msgLbl
                                                        anchors.fill: parent
                                                        anchors.leftMargin: 12
                                                        anchors.rightMargin: 12
                                                        anchors.topMargin: 8
                                                        anchors.bottomMargin: 8
                                                        text: modelData.body || ""
                                                        wrapMode: Text.Wrap
                                                        font.pixelSize: 13
                                                        color: incoming ? theme.foreground : win.pillPrimaryFg
                                                    }
                                                }

                                                Item { Layout.fillWidth: incoming }
                                            }
                                        }

                                        Label {
                                            anchors.centerIn: parent
                                            visible: backend.smsMessages.length === 0
                                            font.pixelSize: 13
                                            color: win.mutedText
                                            text: callsMsgsPage.selectedNumber !== ""
                                                ? qsTr("Send a message below to %1").arg(callsMsgsPage.selectedLabel)
                                                : qsTr("Pick a contact on the left or a conversation above")
                                        }
                                    }

                                    // Composer
                                    RowLayout {
                                        Layout.fillWidth: true
                                        spacing: 8

                                        TextField {
                                            id: composeNumber
                                            Layout.preferredWidth: 165
                                            text: callsMsgsPage.selectedNumber
                                            placeholderText: qsTr("Number or pick contact")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onTextEdited: {
                                                callsMsgsPage.selectedNumber = text
                                                callsMsgsPage.selectedLabel = win.contactNameFor(text)
                                            }
                                        }

                                        TextField {
                                            id: composeBody
                                            Layout.fillWidth: true
                                            placeholderText: qsTr("Type a message...")
                                            onActiveFocusChanged: win.inputFocusCount += activeFocus ? 1 : -1
                                            onAccepted: {
                                                if (composeNumber.text.trim() !== "" && text.trim() !== "") {
                                                    backend.sendSms(composeNumber.text, text)
                                                    text = ""
                                                }
                                            }
                                        }

                                        GlassPillButton {
                                            text: qsTr("Send SMS")
                                            primary: true
                                            enabled: composeNumber.text.trim() !== "" && composeBody.text.trim() !== ""
                                            onClicked: {
                                                backend.sendSms(composeNumber.text, composeBody.text)
                                                composeBody.text = ""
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
        }
    }

    Dialog {
        id: cmdDialog
        anchors.centerIn: Overlay.overlay
        modal: true
        title: qsTr("Add Remote Command")
        Material.roundedScale: theme.radius
        background: Rectangle {
            color: theme.light ? "#FFFFFF" : "#141414"
            border.color: win.hairlineDivider
            radius: 12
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
            color: theme.light ? "#FFFFFF" : "#141414"
            border.color: win.hairlineDivider
            radius: 12
        }

        ColumnLayout {
            spacing: 10
            LayoutMirroring.enabled: win.rightToLeft
            LayoutMirroring.childrenInherit: true

            Repeater {
                model: [
                    { keys: "1 – 7", action: qsTr("Switch section") },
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
                        radius: 6
                        color: win.tonalSurface
                        border.width: 1
                        border.color: win.hairlineDivider
                        Label {
                            anchors.centerIn: parent
                            text: modelData.keys
                            color: theme.foreground
                            font.pixelSize: 12
                            font.family: win.monoFontFamily
                            font.weight: Font.Medium
                        }
                    }
                    Label { text: modelData.action }
                }
            }
        }
    }
}

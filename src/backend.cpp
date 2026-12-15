#include "backend.h"

#include "portalfilepicker.h"

#include <QCoreApplication>
#include <QDateTime>
#include <QDir>
#include <QFileInfo>
#include <QStandardPaths>
#include <QWindow>

namespace {

Backend::Options defaultOptions() {
    Backend::Options opts;
    opts.configDir = QStandardPaths::writableLocation(QStandardPaths::ConfigLocation) + "/omarlexy";
    opts.downloadDir = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation) + "/Omarlexy";
    return opts;
}

} // namespace

Backend::Backend(QObject *parent) : QObject(parent) {
    Options opts = defaultOptions();
    opts.apkPath = defaultApkPath();
    init(opts);
}

Backend::Backend(const Options &opts, QObject *parent) : QObject(parent) {
    Options resolved = opts;
    if (resolved.configDir.isEmpty())
        resolved.configDir = defaultOptions().configDir;
    if (resolved.downloadDir.isEmpty())
        resolved.downloadDir = defaultOptions().downloadDir;
    if (resolved.apkPath.isEmpty())
        resolved.apkPath = defaultApkPath();
    init(resolved);
}

Backend::~Backend() = default;

QString Backend::defaultApkPath() {
    const QString appDir = QCoreApplication::applicationDirPath();
    const QStringList candidates = {
        appDir + "/Omarlexy.apk",
        appDir + "/../share/omarlexy/Omarlexy.apk",
        QDir::homePath() + "/Work/omarlexy/android/app/build/outputs/apk/debug/app-debug.apk",
        QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation) + "/omarlexy/Omarlexy.apk",
    };
    for (const QString &p : candidates) {
        if (QFileInfo::exists(p))
            return p;
    }
    return candidates[2];
}

void Backend::init(const Options &opts) {
    if (opts.filePicker) {
        m_picker = opts.filePicker;
    } else {
        m_ownedPicker = std::make_unique<PortalFilePicker>(this);
        m_picker = m_ownedPicker.get();
    }

    m_pamAuth = std::make_unique<PamAuth>(this, opts.authVerifier);
    m_bridge = std::make_unique<DesktopBridge>(opts.configDir, this);
    m_input = std::make_unique<WaylandInput>(this);
    m_midi = std::make_unique<MidiBridge>(this);
    m_callBridge = std::make_unique<CallBridge>(this);

    NetworkServer::Config netCfg;
    netCfg.configDir = opts.configDir;
    netCfg.downloadDir = opts.downloadDir;
    netCfg.apkPath = opts.apkPath;
    netCfg.discoveryPort = opts.discoveryPort;
    netCfg.tlsPort = opts.tlsPort;
    netCfg.httpPort = opts.httpPort;
    m_server = std::make_unique<NetworkServer>(netCfg, m_pamAuth.get(), m_bridge.get(), m_input.get(), m_midi.get(), m_callBridge.get(), this);

    connect(m_picker, &FilePicker::filesPicked, this, &Backend::sendFilePaths);
    connect(m_picker, &FilePicker::failed, this, [this](const QString &msg) {
        pushLog(tr("File picker failed: %1").arg(msg), true);
    });

    connect(m_bridge.get(), &DesktopBridge::clipboardChangedByUser, this, [this](const QString &text) {
        m_latestClipboard = text;
        emit latestClipboardChanged();
        if (m_clipboardSyncEnabled && m_server->isPhoneConnected())
            m_server->sendClipboard(text);
    });
    connect(m_bridge.get(), &DesktopBridge::toolsChanged, this, &Backend::toolsChanged);
    connect(m_bridge.get(), &DesktopBridge::adbChanged, this, &Backend::adbChanged);
    connect(m_bridge.get(), &DesktopBridge::scrcpyRunningChanged, this, &Backend::scrcpyRunningChanged);
    connect(m_bridge.get(), &DesktopBridge::liveScreenChanged, this, &Backend::liveScreenChanged);
    connect(m_bridge.get(), &DesktopBridge::customCommandsChanged, this, &Backend::customCommandsChanged);
    connect(m_bridge.get(), &DesktopBridge::mediaChanged, this, &Backend::mediaChanged);
    connect(m_bridge.get(), &DesktopBridge::statusMessage, this, &Backend::pushLog);
    connect(m_midi.get(), &MidiBridge::statusChanged, this, &Backend::midiChanged);
    connect(m_callBridge.get(), &CallBridge::stateChanged, this, &Backend::callAudioChanged);
    connect(m_callBridge.get(), &CallBridge::statusMessage, this, &Backend::pushLog);

    connect(m_pamAuth.get(), &PamAuth::sessionsChanged, this, &Backend::securityChanged);
    connect(m_pamAuth.get(), &PamAuth::failedAttemptsChanged, this, &Backend::securityChanged);

    connect(m_server.get(), &NetworkServer::connectionChanged, this, [this]() {
        if (!m_server->isPhoneConnected()) {
            m_phoneBattery = -1;
            m_phoneCharging = false;
            m_phoneWifi.clear();
            m_phoneCameraStreaming = false;
            emit telemetryChanged();
            emit cameraChanged();
        }
        emit connectionChanged();
    });
    connect(m_server.get(), &NetworkServer::pairingChanged, this, [this]() {
        refreshQrPayloads();
        emit pairingChanged();
    });
    connect(m_server.get(), &NetworkServer::pairedDevicesChanged, this, &Backend::pairedDevicesChanged);

    connect(m_server.get(), &NetworkServer::phoneTelemetryUpdated, this, [this](const QVariantMap &t) {
        if (t.contains("battery"))
            m_phoneBattery = t.value("battery").toInt();
        if (t.contains("charging"))
            m_phoneCharging = t.value("charging").toBool();
        if (t.contains("wifi"))
            m_phoneWifi = t.value("wifi").toString();
        emit telemetryChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneClipboardReceived, this, [this](const QString &text) {
        m_latestClipboard = text;
        emit latestClipboardChanged();
        pushLog(tr("Clipboard updated from connected device"), false);
    });

    connect(m_server.get(), &NetworkServer::phoneNotificationReceived, this, [this](const QVariantMap &n) {
        const QString key = n.value("key").toString();
        for (int i = 0; i < m_phoneNotifications.size(); ++i) {
            if (m_phoneNotifications[i].toMap().value("key").toString() == key) {
                m_phoneNotifications[i] = n;
                emit notificationsChanged();
                return;
            }
        }
        m_phoneNotifications.prepend(n);
        if (m_phoneNotifications.size() > 50)
            m_phoneNotifications.removeLast();
        emit notificationsChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneNotificationRemoved, this, [this](const QString &key) {
        for (int i = 0; i < m_phoneNotifications.size(); ++i) {
            if (m_phoneNotifications[i].toMap().value("key").toString() == key) {
                m_phoneNotifications.removeAt(i);
                emit notificationsChanged();
                return;
            }
        }
    });

    connect(m_server.get(), &NetworkServer::phoneDirReceived, this, [this](const QString &path, const QVariantList &entries) {
        m_phonePath = path;
        m_phoneEntries = entries;
        emit phoneFilesChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneSmsThreadsReceived, this, [this](const QVariantList &threads) {
        m_smsThreads = threads;
        emit smsChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneSmsMessagesReceived, this, [this](const QString &tid, const QVariantList &msgs) {
        m_activeSmsThreadId = tid;
        m_smsMessages = msgs;
        emit smsChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneContactsReceived, this, [this](const QVariantList &contacts) {
        m_phoneContacts = contacts;
        emit contactsChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneCallEventReceived, this, [this](const QVariantMap &callInfo) {
        const QString state = callInfo.value("state").toString();
        const QString dn = callInfo.value("displayName").toString();
        const QString num = callInfo.value("number").toString();
        const QString who = !dn.isEmpty() ? dn : (!num.isEmpty() ? num : m_callCaller);
        if (!who.isEmpty())
            m_callCaller = who;
        if (callInfo.contains("muted"))
            m_callMuted = callInfo.value("muted").toBool();
        if (callInfo.contains("speaker"))
            m_callSpeaker = callInfo.value("speaker").toBool();

        if (state == QLatin1String("ringing")) {
            m_incomingCallState = QStringLiteral("ringing");
            m_incomingCallText = tr("Incoming call: %1").arg(m_callCaller.isEmpty() ? tr("Unknown caller") : m_callCaller);
            m_callStartedAtMs = 0;
        } else if (state == QLatin1String("offhook")) {
            m_incomingCallState = QStringLiteral("offhook");
            m_incomingCallText = m_callCaller.isEmpty()
                ? tr("Active call on phone")
                : tr("In call: %1").arg(m_callCaller);
            const qint64 started = callInfo.value("callStartedAt").toLongLong();
            if (started > 0)
                m_callStartedAtMs = started;
            else if (m_callStartedAtMs == 0)
                m_callStartedAtMs = QDateTime::currentMSecsSinceEpoch();
        } else if (state == QLatin1String("idle")) {
            m_incomingCallState.clear();
            m_incomingCallText.clear();
            m_callCaller.clear();
            m_callMuted = false;
            m_callSpeaker = false;
            m_callStartedAtMs = 0;
        }
        emit callChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneCameraFrameReceived, this, [this](const QByteArray &jpeg) {
        if (m_cameraProvider)
            m_cameraProvider->setFrame(jpeg);
        ++m_cameraFrameCounter;
        emit cameraChanged();
    });

    connect(m_server.get(), &NetworkServer::fileTransferProgress, this, [this](const QString &label, double pct) {
        m_transferStatus = pct >= 1.0 ? tr("Completed: %1").arg(label) : tr("Transferring %1").arg(label);
        m_transferProgress = pct;
        emit transferChanged();
    });

    connect(m_server.get(), &NetworkServer::activityLogged, this, &Backend::pushLog);

    if (opts.startServer) {
        QString err;
        if (!m_server->start(&err)) {
            pushLog(err, true);
        } else {
            pushLog(tr("Listening on %1:%2 (TLS)").arg(m_server->localIp()).arg(m_server->tlsPort()), false);
        }
    }
    refreshQrPayloads();
}

void Backend::setThemePalette(const QVariantMap &palette) {
    m_server->setThemePalette(palette);
}

void Backend::setAllowLiveScreen(bool allow) {
    if (m_server->allowLiveScreen() == allow)
        return;
    m_server->setAllowLiveScreen(allow);
    emit remotePolicyChanged();
}

void Backend::setAllowOmarchyMenu(bool allow) {
    if (m_server->allowOmarchyMenu() == allow)
        return;
    m_server->setAllowOmarchyMenu(allow);
    emit remotePolicyChanged();
}

void Backend::setBackgroundServiceEnabled(bool enabled) {
    QString err;
    if (!m_bridge->setBackgroundServiceEnabled(enabled, &err) && !err.isEmpty())
        pushLog(err, true);
    emit backgroundServiceChanged();
}

QrProvider *Backend::createQrProvider() {
    m_qrProvider = new QrProvider();
    refreshQrPayloads();
    return m_qrProvider;
}

CameraProvider *Backend::createCameraProvider() {
    m_cameraProvider = new CameraProvider();
    return m_cameraProvider;
}

void Backend::refreshQrPayloads() {
    ++m_qrVersion;
    if (m_qrProvider) {
        m_qrProvider->setPayload(QStringLiteral("pair"), m_server->pairQrUri());
        m_qrProvider->setPayload(QStringLiteral("apk"), m_server->apkQrUrl());
    }
}

void Backend::pushLog(const QString &msg, bool isError) {
    m_statusText = msg;
    m_statusIsError = isError;
    emit statusChanged();

    m_activityLog.prepend(QVariantMap{
        {"time", QDateTime::currentDateTime().toString("HH:mm:ss")},
        {"message", msg},
        {"isError", isError},
    });
    if (m_activityLog.size() > 60)
        m_activityLog.removeLast();
    emit activityChanged();
}

void Backend::setClipboardSyncEnabled(bool enabled) {
    if (m_clipboardSyncEnabled == enabled)
        return;
    m_clipboardSyncEnabled = enabled;
    m_bridge->setClipboardSyncEnabled(enabled);
    emit clipboardSyncChanged();
}

void Backend::regenerateCode() {
    m_server->regeneratePairingCode();
}

void Backend::disconnectPhone() {
    m_server->disconnectPhone();
}

void Backend::unpairDevice(const QString &deviceId) {
    m_server->unpairDevice(deviceId);
}

void Backend::ringPhone(bool active) {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("No device connected to ring"), true);
        return;
    }
    m_server->ringPhone(active);
    pushLog(active ? tr("Ringing connected device...") : tr("Stopped ringing device"), false);
}

void Backend::respondToCall(const QString &action) {
    if (!m_server->isPhoneConnected() && !(m_callBridge && m_callBridge->hfpConnected())) {
        pushLog(tr("Connect a device before answering calls"), true);
        return;
    }
    m_server->sendCallAction(action);
}

void Backend::dialNumber(const QString &number) {
    m_server->dialNumber(number);
}

void Backend::refreshContacts() {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to load contacts"), true);
        return;
    }
    m_server->requestContacts();
}

void Backend::enableLaptopCallAudio() {
    if (!m_callBridge)
        return;
    QString addr;
    QString name;
    bool needsPairing = false;
    const QString status = m_callBridge->enableLaptopCallAudio(&addr, &name, &needsPairing);
    if (needsPairing && m_server->isPhoneConnected() && !addr.isEmpty())
        m_server->sendBluetoothPairHint(addr, name);
    if (!status.isEmpty())
        pushLog(status, false);
}

void Backend::sendFilesPrompt() {
    m_picker->openFiles(m_window, tr("Send files to connected device"));
}

void Backend::sendFilePaths(const QStringList &paths) {
    if (!paths.isEmpty())
        m_server->sendFiles(paths);
}

void Backend::sendClipboardNow() {
    const QString text = m_bridge->clipboardText();
    if (text.isEmpty()) {
        pushLog(tr("Desktop clipboard is empty"), true);
        return;
    }
    m_latestClipboard = text;
    emit latestClipboardChanged();
    m_server->sendClipboard(text);
    pushLog(tr("Sent desktop clipboard to device"), false);
}

void Backend::sendTextToPhone(const QString &text) {
    if (text.trimmed().isEmpty())
        return;
    m_latestClipboard = text;
    emit latestClipboardChanged();
    m_server->sendClipboard(text);
    pushLog(tr("Sent text to device"), false);
}

void Backend::sendUrlToPhone(const QString &url) {
    if (url.trimmed().isEmpty())
        return;
    m_server->sendUrl(url.trimmed());
    pushLog(tr("Sent link to device"), false);
}

void Backend::copyPairingCode() {
    m_bridge->setClipboardText(m_server->pairingCode());
    pushLog(tr("Copied pairing code %1").arg(m_server->pairingCode()), false);
}

void Backend::browsePhonePath(const QString &path) {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to browse files"), true);
        return;
    }
    m_server->requestPhoneDir(path.isEmpty() ? m_phonePath : path);
}

void Backend::browsePhoneParent() {
    if (m_phonePath == QLatin1String("/sdcard") || m_phonePath == QLatin1String("/"))
        return;
    const QString parent = QFileInfo(m_phonePath).path();
    browsePhonePath(parent.isEmpty() ? QStringLiteral("/sdcard") : parent);
}

void Backend::downloadPhoneFile(const QString &remotePath) {
    m_server->downloadPhoneFile(remotePath);
}

void Backend::replyNotification(const QString &key, const QString &text) {
    if (key.isEmpty() || text.trimmed().isEmpty())
        return;
    m_server->replyPhoneNotification(key, text.trimmed());
}

void Backend::dismissNotification(const QString &key) {
    for (int i = 0; i < m_phoneNotifications.size(); ++i) {
        if (m_phoneNotifications[i].toMap().value("key").toString() == key) {
            m_phoneNotifications.removeAt(i);
            emit notificationsChanged();
            return;
        }
    }
}

void Backend::refreshSmsThreads() {
    m_server->requestSmsThreads();
}

void Backend::openSmsThread(const QString &threadId) {
    m_activeSmsThreadId = threadId;
    emit smsChanged();
    m_server->requestSmsMessages(threadId);
}

void Backend::sendSms(const QString &address, const QString &body) {
    if (address.trimmed().isEmpty() || body.trimmed().isEmpty())
        return;
    m_server->sendSms(address.trimmed(), body.trimmed());
    pushLog(tr("Sent SMS to %1").arg(address.trimmed()), false);
}

void Backend::refreshAdb() {
    m_bridge->refreshAdbDevices();
}

void Backend::connectWirelessAdb(const QString &host, int port) {
    m_bridge->connectWirelessAdb(host, port);
}

void Backend::pairWirelessAdb(const QString &host, int port, const QString &code) {
    m_bridge->pairWirelessAdb(host, port, code);
}

void Backend::enableTcpipAdb() {
    m_bridge->enableTcpipAdb();
}

void Backend::installApkOnPhone() {
    m_bridge->installApkViaAdb(m_server->apkPath());
}

void Backend::startMirror(bool turnScreenOff, bool stayAwake) {
    m_bridge->launchScrcpyScreen(turnScreenOff, stayAwake);
}

void Backend::startScrcpyCamera(const QString &facing) {
    m_bridge->launchScrcpyCamera(facing);
}

void Backend::stopScrcpy() {
    m_bridge->stopScrcpy();
}

void Backend::stopLiveScreen() {
    m_bridge->stopLiveScreen();
    pushLog(tr("Stopped live screen stream"), false);
}

void Backend::togglePhoneCameraStream(const QString &facing) {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to stream its camera"), true);
        return;
    }
    m_phoneCameraStreaming = !m_phoneCameraStreaming;
    m_server->togglePhoneCameraStream(m_phoneCameraStreaming, facing);
    emit cameraChanged();
}

void Backend::lockRemoteAccess() {
    m_bridge->stopLiveScreen();
    m_pamAuth->revokeAll();
    pushLog(tr("Locked remote laptop & terminal access"), false);
}

void Backend::addCustomCommand(const QString &label, const QString &command) {
    m_bridge->addCustomCommand(label, command);
}

void Backend::removeCustomCommand(const QString &id) {
    m_bridge->removeCustomCommand(id);
}

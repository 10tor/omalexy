#include "backend.h"

#include "portalfilepicker.h"

#include <QCoreApplication>
#include <QDateTime>
#include <QDesktopServices>
#include <QDir>
#include <QFileInfo>
#include <QJsonDocument>
#include <QJsonObject>
#include <QPointer>
#include <QProcess>
#include <QMutex>
#include <QMutexLocker>
#include <QSaveFile>
#include <QStandardPaths>
#include <QThreadPool>
#include <QUrl>
#include <QWindow>
#include <cerrno>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

namespace {

Backend::Options defaultOptions() {
    Backend::Options opts;
    opts.configDir = QStandardPaths::writableLocation(QStandardPaths::ConfigLocation) + "/omalexy";
    opts.downloadDir = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation) + "/Omalexy";
    return opts;
}

} // namespace

struct Backend::ContinuityWriter {
    QMutex mutex;
    QByteArray pendingPayload;
    bool hasPending = false;
    bool running = false;
};

void Backend::scheduleContinuityWrite(Backend *owner,
                                      const std::shared_ptr<ContinuityWriter> &writer,
                                      const QString &dirPath,
                                      const QByteArray &payload) {
    bool startWorker = false;
    {
        QMutexLocker locker(&writer->mutex);
        writer->pendingPayload = payload;
        writer->hasPending = true;
        if (!writer->running) {
            writer->running = true;
            startWorker = true;
        }
    }
    if (!startWorker)
        return;

    QPointer<Backend> guard(owner);
    QThreadPool::globalInstance()->start([guard, writer, dirPath]() {
        const QString finalPath = dirPath + QStringLiteral("/continuity.json");
        const QByteArray finalEncoded = QFile::encodeName(finalPath);
        const QByteArray dirEncoded = QFile::encodeName(dirPath);
        const QByteArray tmpPath = QFile::encodeName(finalPath + QStringLiteral(".tmp.%1").arg(::getpid()));
        while (true) {
            QByteArray data;
            {
                QMutexLocker locker(&writer->mutex);
                if (!writer->hasPending) {
                    writer->running = false;
                    break;
                }
                data = std::move(writer->pendingPayload);
                writer->hasPending = false;
            }
            QDir().mkpath(dirPath);
            ::chmod(dirEncoded.constData(), 0700);
            ::unlink(tmpPath.constData());
            bool persisted = false;
            const int fd = ::open(tmpPath.constData(), O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0600);
            if (fd >= 0) {
                ::fchmod(fd, 0600);
                const char *ptr = data.constData();
                qsizetype remaining = data.size();
                bool writeOk = true;
                while (remaining > 0) {
                    const ssize_t w = ::write(fd, ptr, static_cast<size_t>(remaining));
                    if (w <= 0) {
                        if (w < 0 && errno == EINTR)
                            continue;
                        writeOk = false;
                        break;
                    }
                    ptr += w;
                    remaining -= w;
                }
                if (writeOk && ::fsync(fd) != 0)
                    writeOk = false;
                ::close(fd);
                if (writeOk && ::rename(tmpPath.constData(), finalEncoded.constData()) == 0) {
                    persisted = true;
                } else {
                    ::unlink(tmpPath.constData());
                }
            }
            if (!persisted && guard) {
                QMetaObject::invokeMethod(guard.data(), [guard, data]() {
                    if (guard && guard->m_lastContinuityJson == data)
                        guard->m_lastContinuityJson.clear();
                }, Qt::QueuedConnection);
            }
        }
    });
}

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

Backend::~Backend() {
    m_voiceStatsPool.clear();
    // Drain completely before m_bridge and this are destroyed (readSystemStats is bounded by 400ms).
    m_voiceStatsPool.waitForDone();
}

QString Backend::defaultApkPath() {
    const QString appDir = QCoreApplication::applicationDirPath();
    const QStringList candidates = {
        appDir + "/Omalexy.apk",
        appDir + "/../share/omalexy/Omalexy.apk",
        QDir::homePath() + "/Work/omalexy/android/app/build/outputs/apk/debug/app-debug.apk",
        QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation) + "/omalexy/Omalexy.apk",
    };
    for (const QString &p : candidates) {
        if (QFileInfo::exists(p))
            return p;
    }
    return candidates[2];
}

void Backend::init(const Options &opts) {
    m_voiceStatsPool.setMaxThreadCount(1);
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
    m_voiceAgent = std::make_unique<VoiceAgent>(opts.configDir, this);
    connect(m_voiceAgent.get(), &VoiceAgent::voiceprintChanged, this, &Backend::voiceChanged);

    NetworkServer::Config netCfg;
    netCfg.configDir = opts.configDir;
    netCfg.downloadDir = opts.downloadDir;
    netCfg.apkPath = opts.apkPath;
    netCfg.discoveryPort = opts.discoveryPort;
    netCfg.tlsPort = opts.tlsPort;
    netCfg.httpPort = opts.httpPort;
    m_server = std::make_unique<NetworkServer>(netCfg, m_pamAuth.get(), m_bridge.get(), m_input.get(), m_midi.get(), m_callBridge.get(), this);
    m_startServerEnabled = opts.startServer;
    m_phoneFuse = std::make_unique<PhoneFuse>(
        [this](const QJsonObject &req, int timeoutMs) {
            return m_server->requestFsRpc(req, timeoutMs);
        },
        this);
    connect(m_phoneFuse.get(), &PhoneFuse::mountStateChanged, this, [this](bool) {
        emit phoneMountChanged();
        emit continuityChanged();
    });
    connect(m_phoneFuse.get(), &PhoneFuse::accessLocked, this, [this]() {
        m_phoneFilesLocked = true;
        m_phoneFileUnlockError = tr("Phone file password required");
        emit phoneFilesChanged();
    });
    connect(m_phoneFuse.get(), &PhoneFuse::statusMessage, this, &Backend::pushLog);

    connect(m_picker, &FilePicker::filesPicked, this, &Backend::sendFilePaths);
    connect(m_picker, &FilePicker::failed, this, [this](const QString &msg) {
        pushLog(tr("File picker failed: %1").arg(msg), true);
    });

    connect(m_bridge.get(), &DesktopBridge::clipboardChangedByUser, this, [this](const QString &text) {
        m_latestClipboard = text;
        emit latestClipboardChanged();
        emit continuityChanged();
        if (m_clipboardSyncEnabled && m_server->isPhoneConnected())
            m_server->sendClipboard(text);
    });
    connect(m_bridge.get(), &DesktopBridge::clipboardImageChangedByUser, this, [this](const QByteArray &png, const QString &hash) {
        if (m_clipboardSyncEnabled && m_server->isPhoneConnected())
            m_server->sendClipboardImage(png, hash);
    });
    connect(m_bridge.get(), &DesktopBridge::desktopDndChanged, this, [this](bool enabled) {
        if (m_server->isPhoneConnected())
            m_server->sendDndState(enabled);
        emit continuityChanged();
    });
    connect(m_bridge.get(), &DesktopBridge::wifiMicChanged, this, [this]() {
        emit wifiMicChanged();
        emit continuityChanged();
    });
    connect(m_bridge.get(), &DesktopBridge::sidecarChanged, this, [this]() {
        emit sidecarChanged();
        emit continuityChanged();
    });
    connect(m_bridge.get(), &DesktopBridge::toolsChanged, this, &Backend::toolsChanged);
    connect(m_bridge.get(), &DesktopBridge::adbChanged, this, &Backend::adbChanged);
    connect(m_bridge.get(), &DesktopBridge::scrcpyRunningChanged, this, &Backend::scrcpyRunningChanged);
    connect(m_bridge.get(), &DesktopBridge::liveScreenChanged, this, &Backend::liveScreenChanged);
    connect(m_bridge.get(), &DesktopBridge::webcamChanged, this, &Backend::webcamChanged);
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
            m_phoneCameraLocked = false;
            m_phoneCameraHasPassword = false;
            m_phoneCameraUnlockError.clear();
            m_phoneFilesLocked = false;
            m_phoneFileUnlockError.clear();
            m_phoneEvents.clear();
            m_latestOtpCode.clear();
            m_latestOtpSender.clear();
            m_handoffUrl.clear();
            m_handoffTitle.clear();
            m_bridge->stopVirtualWebcam();
            m_bridge->stopWifiPhoneMic();
            m_bridge->stopLaptopAudioForward();
            m_bridge->stopSidecar();
            if (m_phoneFuse && m_phoneFuse->isMounted())
                m_phoneFuse->unmount();
            emit telemetryChanged();
            emit phoneFilesChanged();
            emit eventsChanged();
            emit cameraChanged();
        } else if (m_autoMountPhoneFiles && m_startServerEnabled
                   && qEnvironmentVariable("QT_QPA_PLATFORM") != QLatin1String("offscreen")
                   && PhoneFuse::isSupported() && m_phoneFuse && !m_phoneFuse->isMounted()) {
            QString err;
            m_phoneFuse->mount(PhoneFuse::defaultMountPoint(), m_server->connectedDeviceName(), true, &err);
        }
        emit connectionChanged();
        emit continuityChanged();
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
        emit continuityChanged();
        pushLog(tr("Clipboard updated from connected device"), false);
    });

    connect(m_server.get(), &NetworkServer::phoneClipboardImageReceived, this, [this](const QByteArray &, const QString &) {
        pushLog(tr("Image copied from connected device"), false);
    });

    connect(m_server.get(), &NetworkServer::phoneOtpReceived, this, [this](const QVariantMap &otp) {
        m_latestOtpCode = otp.value(QStringLiteral("code")).toString();
        m_latestOtpSender = otp.value(QStringLiteral("sender")).toString();
        emit continuityChanged();
        pushLog(tr("OTP %1 copied from %2").arg(m_latestOtpCode, m_latestOtpSender.isEmpty() ? tr("Phone") : m_latestOtpSender), false);
    });

    connect(m_server.get(), &NetworkServer::phoneMicStateChanged, this, [this](bool active, const QString &err) {
        if (!active && !err.isEmpty())
            pushLog(err, true);
        emit wifiMicChanged();
        emit continuityChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneHandoffReceived, this, [this](const QString &url, const QString &title) {
        m_handoffUrl = url;
        m_handoffTitle = title;
        emit continuityChanged();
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
        m_phoneFilesLocked = false;
        m_phoneFileUnlockError.clear();
        emit phoneFilesChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneFilesLockChanged, this, [this](bool locked, const QString &error) {
        m_phoneFilesLocked = locked;
        m_phoneFileUnlockError = error;
        if (locked)
            m_phoneEntries.clear();
        emit phoneFilesChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneEventsReceived, this, [this](const QVariantList &events) {
        m_phoneEvents = events;
        emit eventsChanged();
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
        if (m_phoneCameraLocked) {
            m_phoneCameraLocked = false;
            m_phoneCameraUnlockError.clear();
        }
        QImage decoded;
        if (m_cameraProvider)
            decoded = m_cameraProvider->setFrame(jpeg);
        if (m_bridge->webcamActive()) {
            if (!decoded.isNull())
                m_bridge->feedVirtualWebcamFrame(decoded);
            else
                m_bridge->feedVirtualWebcamFrame(jpeg);
        }
        ++m_cameraFrameCounter;
        emit cameraChanged();
    });

    connect(m_server.get(), &NetworkServer::phoneCameraLockChanged, this, [this](bool locked, bool hasPassword, const QString &error) {
        m_phoneCameraLocked = locked;
        m_phoneCameraHasPassword = hasPassword;
        m_phoneCameraUnlockError = error;
        if (locked)
            m_phoneCameraStreaming = false;
        else
            m_phoneCameraStreaming = true;
        emit cameraChanged();
    });

    connect(m_server.get(), &NetworkServer::watchConnectionChanged, this, [this]() {
        if (!m_server->isWatchConnected()) {
            m_watchBattery = -1;
            m_watchCharging = false;
            m_watchWifi.clear();
            m_watchBtKeyboard.clear();
            m_watchBtMouse.clear();
            m_watchLastKey.clear();
            m_watchScreenStreaming = false;
            m_watchScreenError.clear();
            emit watchScreenChanged();
        } else if (m_voiceAgent && qEnvironmentVariable("QT_QPA_PLATFORM") != QLatin1String("offscreen")) {
            m_voiceAgent->warmUp();
        }
        emit watchChanged();
        emit continuityChanged();
    });

    connect(m_server.get(), &NetworkServer::watchTelemetryUpdated, this, [this](const QVariantMap &t) {
        if (t.contains("battery"))
            m_watchBattery = t.value("battery").toInt();
        if (t.contains("charging"))
            m_watchCharging = t.value("charging").toBool();
        if (t.contains("wifi"))
            m_watchWifi = t.value("wifi").toString();
        if (t.contains("btKeyboard"))
            m_watchBtKeyboard = t.value("btKeyboard").toString();
        if (t.contains("btMouse"))
            m_watchBtMouse = t.value("btMouse").toString();
        if (t.contains("lastKey"))
            m_watchLastKey = t.value("lastKey").toString();
        emit watchChanged();
    });

    connect(m_server.get(), &NetworkServer::watchScreenFrameReceived, this, [this](const QByteArray &jpeg) {
        if (m_watchScreenProvider)
            m_watchScreenProvider->setFrame(jpeg);
        m_watchScreenStreaming = true;
        m_watchScreenError.clear();
        ++m_watchScreenCounter;
        emit watchScreenChanged();
    });

    connect(m_server.get(), &NetworkServer::watchScreenStatusChanged, this, [this](bool active, const QString &error) {
        m_watchScreenStreaming = active;
        m_watchScreenError = error;
        emit watchScreenChanged();
    });

    connect(m_server.get(), &NetworkServer::watchVoicePromptReceived, this,
            [this](const QByteArray &wavBytes, bool enrollOnly) {
        if (!m_voiceAgent)
            return;
        if (!m_server->isWatchInputUnlocked()) {
            pushLog(tr("Rejected watch voice prompt: watch is not unlocked"), true);
            speakOnWatch(tr("Unlock the watch first"));
            return;
        }
        const quint64 seq = ++m_voiceSeq;
        if (enrollOnly) {
            QString err;
            if (m_voiceAgent->enrollSample(wavBytes, &err)) {
                const int cnt = m_voiceAgent->enrolledSamples();
                pushLog(tr("Enrolled watch voice sample #%1").arg(cnt), false);
                speakOnWatch(tr("Voice sample %1 saved").arg(cnt));
            } else {
                pushLog(tr("Voice enrollment failed: %1").arg(err), true);
                speakOnWatch(tr("Could not hear speech, try again"));
            }
            return;
        }

        const VoiceAgent::VoiceCheck chk = m_voiceAgent->verifyVoice(wavBytes);
        m_voiceLastScore = chk.score;
        emit voiceChanged();
        if (m_voiceAgent->voiceMatchEnabled() && !chk.matched) {
            if (!chk.enrolled) {
                pushLog(tr("Rejected watch voice: no voiceprint enrolled"), true);
                speakOnWatch(tr("Enroll your voice first"));
            } else {
                pushLog(tr("Rejected watch voice (similarity %1 < %2)")
                            .arg(QString::number(chk.score, 'f', 2), QString::number(chk.threshold, 'f', 2)),
                        true);
                speakOnWatch(tr("Voice not recognized"));
            }
            return;
        }

        m_voiceBusy = true;
        emit voiceChanged();
        m_voiceAgent->transcribeWav(wavBytes, [this, seq](bool ok, const QString &text, const QString &err) {
            if (seq != m_voiceSeq)
                return;
            if (!ok || text.isEmpty()) {
                m_voiceBusy = false;
                emit voiceChanged();
                pushLog(tr("Watch voice transcription failed: %1").arg(err), true);
                speakOnWatch(tr("Sorry, I could not understand that"));
                return;
            }
            m_voiceLastTranscript = text;
            emit voiceChanged();
            pushLog(tr("Watch voice request: %1").arg(text), false);

            if (VoiceAgent::isSensitivePrompt(text)) {
                m_voicePendingApproval = text;
                m_voiceBusy = false;
                emit voiceChanged();
                if (m_server->isPhoneConnected() &&
                    m_server->requestPhoneBiometricUnlock(QStringLiteral("voice_agent"), text)) {
                    speakOnWatch(tr("Sensitive request. Approve with your phone fingerprint."));
                } else {
                    speakOnWatch(tr("Sensitive request waiting for laptop approval."));
                }
                return;
            }
            if (tryFastVoiceIntent(text)) {
                m_voiceBusy = false;
                emit voiceChanged();
                return;
            }
            executeVoiceAgyPrompt(text);
        });
    });

    connect(m_server.get(), &NetworkServer::phoneBiometricChallengeVerified, this,
            [this](const QString &purpose, const QString &, bool ok, const QString &err) {
        if (purpose != QLatin1String("voice_agent") || m_voicePendingApproval.isEmpty())
            return;
        const QString prompt = m_voicePendingApproval;
        m_voicePendingApproval.clear();
        if (ok) {
            pushLog(tr("Phone fingerprint approved watch task: %1").arg(prompt), false);
            m_voiceBusy = true;
            emit voiceChanged();
            executeVoiceAgyPrompt(prompt);
        } else {
            emit voiceChanged();
            pushLog(tr("Watch task biometric denied: %1").arg(err), true);
            speakOnWatch(tr("Sensitive request denied"));
        }
    });

    connect(m_server.get(), &NetworkServer::fileTransferProgress, this, [this](const QString &label, double pct) {
        m_transferStatus = pct >= 1.0 ? tr("Completed: %1").arg(label) : tr("Transferring %1").arg(label);
        m_transferProgress = pct;
        emit transferChanged();
    });

    connect(m_server.get(), &NetworkServer::activityLogged, this, &Backend::pushLog);

    m_continuityWriter = std::make_shared<ContinuityWriter>();
    const QString continuityDir = QDir::homePath() + QStringLiteral("/.local/state/omalexy");
    auto writeContinuityFile = [this, continuityDir]() {
        const QByteArray payload = QJsonDocument(QJsonObject::fromVariantMap(continuitySnapshot())).toJson(QJsonDocument::Compact);
        if (payload == m_lastContinuityJson)
            return;
        m_lastContinuityJson = payload;
        emit continuityJsonChanged(payload);
        if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
            return;
        scheduleContinuityWrite(this, m_continuityWriter, continuityDir, payload);
    };
    connect(this, &Backend::continuityChanged, this, writeContinuityFile);
    connect(this, &Backend::callChanged, this, writeContinuityFile);
    connect(this, &Backend::telemetryChanged, this, writeContinuityFile);

    if (opts.startServer) {
        QString err;
        if (!m_server->start(&err)) {
            pushLog(err, true);
        } else {
            pushLog(tr("Listening on %1:%2 (TLS)").arg(m_server->localIp()).arg(m_server->tlsPort()), false);
        }
    }
    refreshQrPayloads();
    writeContinuityFile();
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

CameraProvider *Backend::createWatchScreenProvider() {
    m_watchScreenProvider = new CameraProvider();
    return m_watchScreenProvider;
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

void Backend::mountPhoneFiles() {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to mount phone storage"), true);
        return;
    }
    if (!PhoneFuse::isSupported()) {
        pushLog(tr("FUSE3 is unavailable on this system"), true);
        return;
    }
    QString err;
    if (!m_phoneFuse->mount(PhoneFuse::defaultMountPoint(), m_server->connectedDeviceName(), true, &err))
        pushLog(err.isEmpty() ? tr("Failed to mount phone storage") : err, true);
}

void Backend::unmountPhoneFiles() {
    if (m_phoneFuse)
        m_phoneFuse->unmount();
}

void Backend::openPhoneInFiles() {
    if (!m_phoneFuse || !m_phoneFuse->isMounted())
        mountPhoneFiles();
    const QString target = phoneMountPath();
    if (const QString folio = QStandardPaths::findExecutable(QStringLiteral("folio")); !folio.isEmpty()) {
        QProcess::startDetached(folio, {target});
    } else {
        QDesktopServices::openUrl(QUrl::fromLocalFile(target));
    }
}

void Backend::toggleWifiMic() {
    if (m_bridge->wifiMicActive()) {
        m_bridge->stopWifiPhoneMic();
        if (m_server->isPhoneConnected())
            m_server->toggleWifiMic(false);
        return;
    }
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to use its microphone over Wi-Fi"), true);
        return;
    }
    if (m_bridge->startWifiPhoneMic(48000, 1))
        m_server->toggleWifiMic(true);
}

void Backend::toggleSidecar() {
    if (m_bridge->sidecarActive()) {
        m_bridge->stopSidecar();
        return;
    }
    m_bridge->startSidecar(1600, 1000, 1.0);
}

void Backend::toggleDndSync() {
    const bool next = !m_bridge->desktopDnd();
    m_bridge->setDesktopDnd(next);
}

void Backend::openHandoffUrl() {
    if (!m_handoffUrl.isEmpty())
        m_bridge->openSafeUrl(m_handoffUrl);
}

void Backend::sendLaptopTabHandoff(const QString &url, const QString &title) {
    m_server->sendLaptopHandoff(url, title);
}

QVariantMap Backend::continuitySnapshot() const {
    return QVariantMap{
        {QStringLiteral("connected"), phoneConnected()},
        {QStringLiteral("deviceName"), deviceName()},
        {QStringLiteral("deviceIp"), deviceIp()},
        {QStringLiteral("battery"), m_phoneBattery},
        {QStringLiteral("charging"), m_phoneCharging},
        {QStringLiteral("wifi"), m_phoneWifi},
        {QStringLiteral("phoneMounted"), phoneMounted()},
        {QStringLiteral("phoneMountPath"), phoneMountPath()},
        {QStringLiteral("wifiMicActive"), wifiMicActive()},
        {QStringLiteral("webcamActive"), webcamActive()},
        {QStringLiteral("sidecarActive"), sidecarActive()},
        {QStringLiteral("dndEnabled"), m_bridge->desktopDnd()},
        {QStringLiteral("latestOtpCode"), m_latestOtpCode},
        {QStringLiteral("latestOtpSender"), m_latestOtpSender},
        {QStringLiteral("handoffUrl"), m_handoffUrl},
        {QStringLiteral("handoffTitle"), m_handoffTitle},
        {QStringLiteral("latestClipboard"), m_latestClipboard},
        {QStringLiteral("pairingCode"), pairingCode()},
        {QStringLiteral("pairQrUri"), m_server->pairQrUri()},
        {QStringLiteral("apkQrUrl"), m_server->apkQrUrl()},
        {QStringLiteral("callState"), m_incomingCallState},
        {QStringLiteral("callCaller"), m_callCaller},
        {QStringLiteral("callMuted"), m_callMuted},
        {QStringLiteral("callAudioActive"), callAudioActive()},
        {QStringLiteral("hfpConnected"), hfpConnected()},
        {QStringLiteral("recentNotifications"), m_phoneNotifications.mid(0, 6)},
    };
}

void Backend::unlockPhoneFiles(const QString &password) {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to unlock files"), true);
        return;
    }
    m_phoneFileUnlockError.clear();
    emit phoneFilesChanged();
    m_server->unlockPhoneFiles(password, m_phonePath);
}

void Backend::lockPhoneFiles() {
    if (!m_server->isPhoneConnected())
        return;
    m_server->lockPhoneFiles();
}

void Backend::setDesktopNotificationPopups(bool enabled) {
    if (m_bridge->desktopNotificationPopups() == enabled)
        return;
    m_bridge->setDesktopNotificationPopups(enabled);
    emit notificationPolicyChanged();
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

void Backend::clearAllNotifications() {
    if (m_phoneNotifications.isEmpty())
        return;
    m_phoneNotifications.clear();
    emit notificationsChanged();
}

void Backend::toggleMuteNotificationApp(const QString &appName) {
    const bool muted = m_bridge->isAppNotificationMuted(appName);
    m_bridge->setAppNotificationMuted(appName, !muted);
    emit notificationPolicyChanged();
    pushLog(!muted ? tr("Muted desktop popups from %1").arg(appName)
                   : tr("Unmuted desktop popups from %1").arg(appName),
            false);
}

bool Backend::isNotificationAppMuted(const QString &appName) const {
    return m_bridge->isAppNotificationMuted(appName);
}

void Backend::refreshPhoneEvents() {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to sync events"), true);
        return;
    }
    m_server->requestEvents();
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
    const QString useFacing = facing.isEmpty() ? m_phoneCameraFacing : facing;
    if (m_phoneCameraStreaming && useFacing != m_phoneCameraFacing) {
        m_phoneCameraFacing = useFacing;
        m_server->togglePhoneCameraStream(true, useFacing);
        emit cameraChanged();
        return;
    }
    m_phoneCameraStreaming = !m_phoneCameraStreaming;
    m_phoneCameraFacing = useFacing;
    m_server->togglePhoneCameraStream(m_phoneCameraStreaming, useFacing);
    if (!m_phoneCameraStreaming)
        m_bridge->stopVirtualWebcam();
    emit cameraChanged();
}

void Backend::toggleVirtualWebcam(const QString &facing) {
    if (m_bridge->webcamActive()) {
        m_bridge->stopVirtualWebcam();
        if (m_phoneCameraStreaming) {
            m_phoneCameraStreaming = false;
            m_server->togglePhoneCameraStream(false, m_phoneCameraFacing);
            emit cameraChanged();
        }
        return;
    }
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to start phone webcam"), true);
        return;
    }
    if (!m_bridge->startVirtualWebcam())
        return;
    const QString useFacing = facing.isEmpty() ? m_phoneCameraFacing : facing;
    m_phoneCameraFacing = useFacing;
    if (!m_phoneCameraStreaming) {
        m_phoneCameraStreaming = true;
        m_server->togglePhoneCameraStream(true, useFacing);
        emit cameraChanged();
    }
}

void Backend::unlockPhoneCamera(const QString &password, const QString &facing) {
    if (!m_server->isPhoneConnected()) {
        pushLog(tr("Connect a device to unlock webcam"), true);
        return;
    }
    const QString useFacing = facing.isEmpty() ? m_phoneCameraFacing : facing;
    m_phoneCameraFacing = useFacing;
    m_phoneCameraUnlockError.clear();
    emit cameraChanged();
    m_server->unlockPhoneCamera(password, useFacing);
}

void Backend::lockPhoneCamera() {
    if (!m_server->isPhoneConnected())
        return;
    m_bridge->stopVirtualWebcam();
    m_phoneCameraStreaming = false;
    m_server->lockPhoneCamera();
    emit cameraChanged();
}

void Backend::promptPhoneCameraApproval(const QString &facing) {
    if (!m_server->isPhoneConnected())
        return;
    const QString useFacing = facing.isEmpty() ? m_phoneCameraFacing : facing;
    m_phoneCameraFacing = useFacing;
    m_server->togglePhoneCameraStream(true, useFacing);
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

void Backend::disconnectWatch() {
    m_server->disconnectWatch();
}

void Backend::unlockWatchInput(const QString &password) {
    if (!m_server->isWatchConnected() || password.isEmpty())
        return;
    m_server->unlockWatchInputWithPassword(password);
}

void Backend::toggleWatchScreenStream() {
    if (!m_server->isWatchConnected()) {
        pushLog(tr("Connect your watch bridge to view its display"), true);
        return;
    }
    m_watchScreenStreaming = !m_watchScreenStreaming;
    m_watchScreenError.clear();
    m_server->setLaptopWatchScreenStream(m_watchScreenStreaming, 10, 55);
    emit watchScreenChanged();
}

void Backend::stopWatchScreenStream() {
    if (!m_watchScreenStreaming)
        return;
    m_watchScreenStreaming = false;
    m_server->setLaptopWatchScreenStream(false);
    emit watchScreenChanged();
}

void Backend::sendWatchTap(double normX, double normY) {
    m_server->sendWatchTap(normX, normY);
}

void Backend::sendWatchSwipe(double startX, double startY, double endX, double endY) {
    m_server->sendWatchSwipe(startX, startY, endX, endY, 220);
}

void Backend::sendWatchAction(const QString &action) {
    m_server->sendWatchAction(action);
}

void Backend::sendWatchText(const QString &text) {
    m_server->sendWatchText(text);
}

void Backend::toggleWatchBridge() {
    m_server->setWatchBridgeEnabled(!m_server->watchBridgeEnabled());
}

void Backend::ringWatch(bool active) {
    m_server->ringWatch(active);
}

void Backend::setVoiceMatchEnabled(bool enabled) {
    if (m_voiceAgent)
        m_voiceAgent->setVoiceMatchEnabled(enabled);
}

void Backend::setVoiceTtsStyle(const QString &style) {
    if (m_voiceAgent)
        m_voiceAgent->setTtsVoice(style);
}

bool Backend::tryFastVoiceIntent(const QString &prompt) {
    if (!m_bridge)
        return false;
    const QString low = prompt.toLower().trimmed();
    auto replyFast = [this](const QString &msg) {
        m_voiceLastReply = msg;
        emit voiceChanged();
        pushLog(tr("Watch voice fast-reply: %1").arg(msg), false);
        speakOnWatch(msg);
        return true;
    };

    // Time / date queries
    if ((low.contains("what time") || low.contains("current time")) && !low.contains("timer")) {
        return replyFast(QStringLiteral("It is %1.").arg(QDateTime::currentDateTime().toString("h:mm AP")));
    }
    if (low.contains("what date") || low.contains("what day") || low.contains("today's date")) {
        return replyFast(QStringLiteral("Today is %1.").arg(QDateTime::currentDateTime().toString("dddd, MMMM d")));
    }

    // Laptop / device / system status (offloaded so readSystemStats never blocks GUI thread)
    if (low.contains("system status") || low.contains("device status") || low.contains("laptop status")
        || low.contains("battery") || (low.contains("cpu") && low.contains("ram"))
        || low.contains("how is my laptop")) {
        QPointer<Backend> guard(this);
        DesktopBridge *bridge = m_bridge.get();
        const quint64 voiceSeq = m_voiceSeq;
        const int watchBat = m_watchBattery;
        // Lifetime invariant: ~Backend() calls m_voiceStatsPool.waitForDone()
        // before m_bridge or this are destroyed.
        m_voiceStatsPool.start([guard, bridge, voiceSeq, watchBat]() {
            const QVariantMap st = bridge->readSystemStats();
            const int cpu = st.value("cpuPercent", -1).toInt();
            const int mem = st.value("memPercent", -1).toInt();
            const int bat = st.value("batteryPercent", -1).toInt();
            const bool ac = st.value("acOnline", false).toBool();
            const int temp = st.value("cpuTempC", -1).toInt();
            QStringList parts;
            if (cpu >= 0)
                parts << QStringLiteral("CPU is at %1 percent").arg(cpu);
            if (mem >= 0)
                parts << QStringLiteral("memory at %1 percent").arg(mem);
            if (bat >= 0)
                parts << QStringLiteral("laptop battery is %1 percent%2").arg(bat).arg(ac ? QStringLiteral(" and charging") : QString());
            if (temp > 0)
                parts << QStringLiteral("%1 degrees").arg(temp);
            if (watchBat >= 0)
                parts << QStringLiteral("watch battery is %1 percent").arg(watchBat);
            if (parts.isEmpty())
                return;
            const QString msg = parts.join(QStringLiteral(", ")) + QStringLiteral(".");
            if (!guard)
                return;
            QMetaObject::invokeMethod(guard.data(), [guard, voiceSeq, msg]() {
                if (!guard || voiceSeq != guard->m_voiceSeq)
                    return;
                guard->m_voiceLastReply = msg;
                emit guard->voiceChanged();
                guard->pushLog(guard->tr("Watch voice fast-reply: %1").arg(msg), false);
                guard->speakOnWatch(msg);
            }, Qt::QueuedConnection);
        });
        return true;
    }

    // Instant Hyprland workspaces, Brave URLs, apps, and live browser Search+Play
    const VoiceAgent::FastDesktopCommand cmd = VoiceAgent::parseFastDesktopCommand(prompt);
    switch (cmd.kind) {
    case VoiceAgent::FastDesktopCommand::SwitchWorkspace:
        m_bridge->switchWorkspace(cmd.workspaceId);
        return replyFast(QStringLiteral("Switched to workspace %1.").arg(cmd.workspaceId));
    case VoiceAgent::FastDesktopCommand::MoveWindowToWorkspace:
        m_bridge->moveWindowToWorkspace(QString(), cmd.workspaceId);
        return replyFast(QStringLiteral("Moved window to workspace %1.").arg(cmd.workspaceId));
    case VoiceAgent::FastDesktopCommand::OpenUrl:
        if (m_bridge->openUrlOnWorkspace(cmd.url, cmd.workspaceId)) {
            const QString target = cmd.label.isEmpty() ? QStringLiteral("the website") : cmd.label;
            return replyFast(cmd.workspaceId > 0
                                 ? QStringLiteral("Opened %1 on workspace %2.").arg(target).arg(cmd.workspaceId)
                                 : QStringLiteral("Opened %1.").arg(target));
        }
        break;
    case VoiceAgent::FastDesktopCommand::LaunchApp:
        if (m_bridge->launchAppByNameOnWorkspace(cmd.label, cmd.workspaceId)) {
            return replyFast(cmd.workspaceId > 0
                                 ? QStringLiteral("Opened %1 on workspace %2.").arg(cmd.label).arg(cmd.workspaceId)
                                 : QStringLiteral("Opened %1.").arg(cmd.label));
        }
        break;
    case VoiceAgent::FastDesktopCommand::BrowserPlay: {
        m_voiceBusy = true;
        emit voiceChanged();
        const quint64 seq = m_voiceSeq;
        m_bridge->controlBrowserPlay(
            cmd.urlMatch, cmd.url, cmd.workspaceId, cmd.query,
            [this, cmd, seq](bool ok, const QString &detail) {
                if (seq != m_voiceSeq)
                    return;
                m_voiceBusy = false;
                QString reply;
                if (ok) {
                    reply = cmd.workspaceId > 0
                        ? QStringLiteral("Playing %1 on workspace %2.").arg(detail).arg(cmd.workspaceId)
                        : QStringLiteral("Playing %1.").arg(detail);
                } else if (detail == QLatin1String("extension_not_connected")) {
                    reply = cmd.workspaceId > 0
                        ? QStringLiteral("Opened %1 search for %2 on workspace %3. Restart or reload Brave once to activate auto-play.")
                              .arg(cmd.label, cmd.query)
                              .arg(cmd.workspaceId)
                        : QStringLiteral("Opened %1 search for %2. Restart or reload Brave once to activate auto-play.")
                              .arg(cmd.label, cmd.query);
                } else {
                    reply = QStringLiteral("Opened %1, though playback failed: %2").arg(cmd.label, detail);
                }
                m_voiceLastReply = reply;
                emit voiceChanged();
                pushLog(tr("Watch voice fast-reply: %1").arg(reply), !ok && detail != QLatin1String("extension_not_connected"));
                speakOnWatch(reply);
            });
        return true;
    }
    case VoiceAgent::FastDesktopCommand::SetVolume:
        m_bridge->setVolume(cmd.intValue);
        return replyFast(QStringLiteral("Volume set to %1 percent.").arg(cmd.intValue));
    case VoiceAgent::FastDesktopCommand::AdjustVolume:
        m_bridge->adjustVolume(cmd.intValue);
        return replyFast(cmd.intValue > 0 ? QStringLiteral("Turned volume up.") : QStringLiteral("Turned volume down."));
    case VoiceAgent::FastDesktopCommand::SetBrightness:
        m_bridge->setBrightness(cmd.intValue);
        return replyFast(QStringLiteral("Brightness set to %1 percent.").arg(cmd.intValue));
    case VoiceAgent::FastDesktopCommand::AdjustBrightness:
        m_bridge->adjustBrightness(cmd.intValue);
        return replyFast(cmd.intValue > 0 ? QStringLiteral("Increased brightness.") : QStringLiteral("Decreased brightness."));
    case VoiceAgent::FastDesktopCommand::WindowAction:
        m_bridge->windowAction(cmd.label);
        return replyFast(QStringLiteral("Done."));
    case VoiceAgent::FastDesktopCommand::LockScreen:
        m_bridge->lockScreen();
        return replyFast(QStringLiteral("Locked laptop screen."));
    case VoiceAgent::FastDesktopCommand::None:
        break;
    }

    // Quick media & system controls (only short direct commands)
    if (low.size() <= 45) {
        if (low.contains("pause music") || low.contains("pause media") || low == "pause" || low == "pause.") {
            m_bridge->mediaAction(QStringLiteral("play-pause"));
            return replyFast(QStringLiteral("Paused."));
        }
        if (low.contains("play music") || low.contains("play the music") || low.contains("resume music")
            || low == "play" || low == "resume") {
            m_bridge->mediaAction(QStringLiteral("play-pause"));
            return replyFast(QStringLiteral("Playing."));
        }
        if (low.contains("next track") || low.contains("next song") || low.contains("skip song")) {
            m_bridge->mediaAction(QStringLiteral("next"));
            return replyFast(QStringLiteral("Skipped to the next track."));
        }
        if (low.contains("previous track") || low.contains("previous song")) {
            m_bridge->mediaAction(QStringLiteral("previous"));
            return replyFast(QStringLiteral("Back to the previous track."));
        }
        if (low.contains("mute laptop") || low == "mute" || low == "unmute") {
            m_bridge->toggleMute();
            return replyFast(QStringLiteral("Toggled mute."));
        }
        if (low.contains("night light")) {
            m_bridge->quickToggle(QStringLiteral("nightlight"));
            return replyFast(QStringLiteral("Toggled night light."));
        }
        if (low.contains("stay awake")) {
            m_bridge->quickToggle(QStringLiteral("idle"));
            return replyFast(QStringLiteral("Toggled stay awake."));
        }
        if (low.contains("do not disturb")) {
            m_bridge->quickToggle(QStringLiteral("dnd"));
            return replyFast(QStringLiteral("Toggled do not disturb."));
        }
    }
    return false;
}

void Backend::triggerWatchVoice(bool enrollOnly) {
    if (!m_server->isWatchConnected()) {
        pushLog(tr("Connect your watch bridge first"), true);
        return;
    }
    m_server->sendWatchVoiceRecord(true, enrollOnly);
}

void Backend::clearVoiceprint() {
    if (m_voiceAgent)
        m_voiceAgent->clearVoiceprint();
    pushLog(tr("Cleared saved voiceprint"), false);
}

void Backend::approvePendingVoiceTask() {
    if (m_voicePendingApproval.isEmpty())
        return;
    const QString prompt = m_voicePendingApproval;
    m_voicePendingApproval.clear();
    m_voiceBusy = true;
    emit voiceChanged();
    executeVoiceAgyPrompt(prompt);
}

void Backend::cancelPendingVoiceTask() {
    if (m_voicePendingApproval.isEmpty())
        return;
    m_voicePendingApproval.clear();
    emit voiceChanged();
    speakOnWatch(tr("Cancelled"));
}

void Backend::speakOnWatch(const QString &text) {
    if (!m_server->isWatchConnected() || text.trimmed().isEmpty())
        return;
    const quint64 seq = m_voiceSeq;
    if (m_voiceAgent) {
        m_voiceAgent->synthesizeSpeechWav(text, [this, text, seq](bool ok, const QByteArray &wav) {
            if (seq != m_voiceSeq)
                return;
            if (ok && !wav.isEmpty())
                m_server->sendWatchSpeakAudio(wav, text);
            else
                m_server->sendWatchSpeak(text);
        });
    } else {
        m_server->sendWatchSpeak(text);
    }
}

void Backend::executeVoiceAgyPrompt(const QString &prompt) {
    if (!m_voiceAgent)
        return;
    const quint64 seq = m_voiceSeq;
    const QString workDir = QDir(QDir::homePath() + "/Work").exists()
        ? (QDir::homePath() + "/Work")
        : QDir::homePath();
    m_voiceAgent->runAgyPrompt(prompt, workDir, [this, seq](bool ok, const QString &reply, const QString &err) {
        if (seq != m_voiceSeq)
            return;
        m_voiceBusy = false;
        if (ok) {
            m_voiceLastReply = reply;
            emit voiceChanged();
            pushLog(tr("Watch AI task completed"), false);
            QString spoken = reply.simplified();
            if (spoken.size() > 260)
                spoken = spoken.left(257) + QStringLiteral("...");
            speakOnWatch(spoken);
        } else {
            m_voiceLastReply = err;
            emit voiceChanged();
            pushLog(tr("Watch AI task failed: %1").arg(err), true);
            speakOnWatch(tr("Task failed: %1").arg(err.left(120)));
        }
    });
}

#include "call_bridge.h"

#include <QDBusArgument>
#include <QDBusConnection>
#include <QDBusObjectPath>
#include <QDBusPendingCall>
#include <QDBusPendingCallWatcher>
#include <QDBusVariant>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMap>
#include <QStandardPaths>
#include <QVariantMap>

namespace {

constexpr auto kHfpAgUuid = "0000111f-0000-1000-8000-00805f9b34fb";

using ManagedObjectMap = QMap<QString, QMap<QString, QVariantMap>>;

ManagedObjectMap parseManagedObjects(const QDBusMessage &reply) {
    ManagedObjectMap out;
    if (reply.type() != QDBusMessage::ReplyMessage || reply.arguments().isEmpty())
        return out;
    const QVariant first = reply.arguments().constFirst();
    if (!first.canConvert<QDBusArgument>())
        return out;
    const QDBusArgument outer = first.value<QDBusArgument>();
    outer.beginMap();
    while (!outer.atEnd()) {
        outer.beginMapEntry();
        QDBusObjectPath path;
        outer >> path;
        QMap<QString, QVariantMap> ifaces;
        outer.beginMap();
        while (!outer.atEnd()) {
            outer.beginMapEntry();
            QString ifaceName;
            QVariantMap props;
            outer >> ifaceName >> props;
            ifaces.insert(ifaceName, props);
            outer.endMapEntry();
        }
        outer.endMap();
        out.insert(path.path(), ifaces);
        outer.endMapEntry();
    }
    outer.endMap();
    return out;
}

void stopOwnedLoopback(QProcess *&slot, QObject *receiver) {
    QProcess *proc = slot;
    if (!proc)
        return;
    slot = nullptr;
    proc->disconnect(receiver);
    if (proc->state() != QProcess::NotRunning) {
        proc->terminate();
        if (!proc->waitForFinished(300)) {
            proc->kill();
            proc->waitForFinished(150);
        }
    }
    proc->deleteLater();
}

void setDbusProperty(QDBusConnection bus,
                     const QString &service,
                     const QString &path,
                     const QString &iface,
                     const QString &prop,
                     const QVariant &value) {
    if (!bus.isConnected() || path.isEmpty())
        return;
    QDBusMessage msg = QDBusMessage::createMethodCall(
        service, path, QStringLiteral("org.freedesktop.DBus.Properties"), QStringLiteral("Set"));
    msg << iface << prop << QVariant::fromValue(QDBusVariant(value));
    bus.asyncCall(msg);
}

bool hasHfpAgUuid(const QVariantMap &devProps) {
    const QStringList uuids = devProps.value(QStringLiteral("UUIDs")).toStringList();
    for (const QString &u : uuids) {
        if (u.compare(QLatin1String(kHfpAgUuid), Qt::CaseInsensitive) == 0)
            return true;
    }
    return false;
}

} // namespace

CallBridge::CallBridge(QObject *parent) : QObject(parent) {
    m_pwLoopbackPath = QStandardPaths::findExecutable(QStringLiteral("pw-loopback"));
    m_pwDumpPath = QStandardPaths::findExecutable(QStringLiteral("pw-dump"));
    m_wpctlPath = QStandardPaths::findExecutable(QStringLiteral("wpctl"));

    m_scoRetryTimer.setInterval(350);
    connect(&m_scoRetryTimer, &QTimer::timeout, this, &CallBridge::tryStartScoLoopbacks);
    m_telephonyRefreshTimer.setSingleShot(true);
    m_telephonyRefreshTimer.setInterval(150);
    connect(&m_telephonyRefreshTimer, &QTimer::timeout, this, &CallBridge::refreshTelephonyState);
    m_bluezRefreshTimer.setSingleShot(true);
    m_bluezRefreshTimer.setInterval(150);
    connect(&m_bluezRefreshTimer, &QTimer::timeout, this, &CallBridge::refreshBluezState);

    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;

    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (sessionBus.isConnected()) {
        sessionBus.connect(QStringLiteral("org.pipewire.Telephony"),
                           QStringLiteral("/org/pipewire/Telephony"),
                           QStringLiteral("org.freedesktop.DBus.ObjectManager"),
                           QStringLiteral("InterfacesAdded"),
                           this, SLOT(onTelephonyChanged(QDBusMessage)));
        sessionBus.connect(QStringLiteral("org.pipewire.Telephony"),
                           QStringLiteral("/org/pipewire/Telephony"),
                           QStringLiteral("org.freedesktop.DBus.ObjectManager"),
                           QStringLiteral("InterfacesRemoved"),
                           this, SLOT(onTelephonyChanged(QDBusMessage)));
        sessionBus.connect(QStringLiteral("org.pipewire.Telephony"),
                           QString(),
                           QStringLiteral("org.freedesktop.DBus.Properties"),
                           QStringLiteral("PropertiesChanged"),
                           this, SLOT(onTelephonyChanged(QDBusMessage)));
    }

    QDBusConnection sysBus = QDBusConnection::systemBus();
    if (sysBus.isConnected()) {
        sysBus.connect(QStringLiteral("org.bluez"),
                       QStringLiteral("/"),
                       QStringLiteral("org.freedesktop.DBus.ObjectManager"),
                       QStringLiteral("InterfacesAdded"),
                       this, SLOT(onBluezChanged(QDBusMessage)));
        sysBus.connect(QStringLiteral("org.bluez"),
                       QStringLiteral("/"),
                       QStringLiteral("org.freedesktop.DBus.ObjectManager"),
                       QStringLiteral("InterfacesRemoved"),
                       this, SLOT(onBluezChanged(QDBusMessage)));
        sysBus.connect(QStringLiteral("org.bluez"),
                       QString(),
                       QStringLiteral("org.freedesktop.DBus.Properties"),
                       QStringLiteral("PropertiesChanged"),
                       this, SLOT(onBluezChanged(QDBusMessage)));
    }

    // Kick off non-blocking refreshes while acting on cached adapter/device state.
    refreshBluezState();
    refreshTelephonyState();
}

CallBridge::~CallBridge() {
    stopCallAudioBridge();
}

void CallBridge::onTelephonyChanged(const QDBusMessage &) {
    if (!m_telephonyRefreshTimer.isActive())
        m_telephonyRefreshTimer.start();
}

void CallBridge::onBluezChanged(const QDBusMessage &) {
    if (!m_bluezRefreshTimer.isActive())
        m_bluezRefreshTimer.start();
}

void CallBridge::refreshBluezState() {
    if (m_bluezRefreshInFlight)
        return;
    QDBusConnection sysBus = QDBusConnection::systemBus();
    if (!sysBus.isConnected())
        return;
    m_bluezRefreshInFlight = true;
    QDBusMessage call = QDBusMessage::createMethodCall(
        QStringLiteral("org.bluez"), QStringLiteral("/"),
        QStringLiteral("org.freedesktop.DBus.ObjectManager"), QStringLiteral("GetManagedObjects"));
    QDBusPendingCall pending = sysBus.asyncCall(call, 400);
    auto *watcher = new QDBusPendingCallWatcher(pending, this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [this](QDBusPendingCallWatcher *w) {
        m_bluezRefreshInFlight = false;
        const QDBusMessage reply = w->reply();
        w->deleteLater();
        applyBluezManagedObjects(reply);
    });
}

void CallBridge::applyBluezManagedObjects(const QDBusMessage &reply) {
    QDBusConnection sysBus = QDBusConnection::systemBus();
    const ManagedObjectMap objs = parseManagedObjects(reply);

    QString adapterPath;
    QString adapterAddr;
    QString adapterName;
    bool adapterPowered = false;

    QString pairedPhonePath;
    QString pairedPhoneName;
    QString connectedPhonePath;
    QString connectedPhoneName;
    bool bluezHfpConnected = false;

    for (auto it = objs.cbegin(); it != objs.cend(); ++it) {
        const QString &path = it.key();
        const auto &ifaces = it.value();
        if (ifaces.contains(QStringLiteral("org.bluez.Adapter1")) && adapterPath.isEmpty()) {
            const QVariantMap props = ifaces.value(QStringLiteral("org.bluez.Adapter1"));
            adapterPath = path;
            adapterAddr = props.value(QStringLiteral("Address")).toString();
            adapterName = props.value(QStringLiteral("Alias")).toString();
            if (adapterName.isEmpty())
                adapterName = props.value(QStringLiteral("Name")).toString();
            adapterPowered = props.value(QStringLiteral("Powered")).toBool();
        }
        if (ifaces.contains(QStringLiteral("org.bluez.Device1"))) {
            const QVariantMap props = ifaces.value(QStringLiteral("org.bluez.Device1"));
            const bool paired = props.value(QStringLiteral("Paired")).toBool();
            const bool connected = props.value(QStringLiteral("Connected")).toBool();
            const bool isPhoneAg = hasHfpAgUuid(props);
            if (isPhoneAg && paired) {
                QString name = props.value(QStringLiteral("Alias")).toString();
                if (name.isEmpty())
                    name = props.value(QStringLiteral("Name")).toString();
                if (!props.value(QStringLiteral("Trusted")).toBool()) {
                    setDbusProperty(sysBus, QStringLiteral("org.bluez"), path,
                                    QStringLiteral("org.bluez.Device1"), QStringLiteral("Trusted"), true);
                }
                if (pairedPhonePath.isEmpty()) {
                    pairedPhonePath = path;
                    pairedPhoneName = name;
                }
                if (connected) {
                    connectedPhonePath = path;
                    connectedPhoneName = name;
                    bluezHfpConnected = true;
                }
            }
        }
    }

    const bool changed = (adapterPath != m_adapterPath || adapterAddr != m_adapterAddress
                          || adapterName != m_adapterName || adapterPowered != m_adapterPowered
                          || pairedPhonePath != m_pairedPhonePath || pairedPhoneName != m_pairedPhoneName
                          || connectedPhonePath != m_connectedPhonePath
                          || bluezHfpConnected != m_bluezHfpConnected);
    m_adapterPath = adapterPath;
    m_adapterAddress = adapterAddr;
    m_adapterName = adapterName;
    m_adapterPowered = adapterPowered;
    m_pairedPhonePath = pairedPhonePath;
    m_pairedPhoneName = pairedPhoneName;
    m_connectedPhonePath = connectedPhonePath;
    m_bluezHfpConnected = bluezHfpConnected;
    if (!connectedPhoneName.isEmpty())
        m_hfpDeviceName = connectedPhoneName;
    else if (!pairedPhoneName.isEmpty())
        m_hfpDeviceName = pairedPhoneName;
    else
        m_hfpDeviceName.clear();

    updateHfpConnectedFlag();
    if (changed)
        emit stateChanged();
}

void CallBridge::refreshTelephonyState() {
    if (m_telephonyRefreshInFlight)
        return;
    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (!sessionBus.isConnected())
        return;
    m_telephonyRefreshInFlight = true;
    QDBusMessage call = QDBusMessage::createMethodCall(
        QStringLiteral("org.pipewire.Telephony"), QStringLiteral("/org/pipewire/Telephony"),
        QStringLiteral("org.freedesktop.DBus.ObjectManager"), QStringLiteral("GetManagedObjects"));
    QDBusPendingCall pending = sessionBus.asyncCall(call, 400);
    auto *watcher = new QDBusPendingCallWatcher(pending, this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [this](QDBusPendingCallWatcher *w) {
        m_telephonyRefreshInFlight = false;
        const QDBusMessage reply = w->reply();
        w->deleteLater();
        applyTelephonyManagedObjects(reply);
    });
}

void CallBridge::applyTelephonyManagedObjects(const QDBusMessage &reply) {
    const ManagedObjectMap objs = parseManagedObjects(reply);

    QString agPath;
    QString agAddress;
    QString transportState;
    QString callPath;
    QString callState;
    QString caller;

    for (auto it = objs.cbegin(); it != objs.cend(); ++it) {
        const QString &path = it.key();
        const auto &ifaces = it.value();
        if (ifaces.contains(QStringLiteral("org.pipewire.Telephony.AudioGateway1")) && agPath.isEmpty()) {
            agPath = path;
            agAddress = ifaces.value(QStringLiteral("org.pipewire.Telephony.AudioGateway1"))
                            .value(QStringLiteral("Address")).toString();
            transportState = ifaces.value(QStringLiteral("org.pipewire.Telephony.AudioGatewayTransport1"))
                                 .value(QStringLiteral("State")).toString();
        }
        if (ifaces.contains(QStringLiteral("org.pipewire.Telephony.Call1"))) {
            const QVariantMap props = ifaces.value(QStringLiteral("org.pipewire.Telephony.Call1"));
            const QString st = props.value(QStringLiteral("State")).toString();
            const QString name = props.value(QStringLiteral("Name")).toString();
            const QString line = props.value(QStringLiteral("LineIdentification")).toString();
            const QString inc = props.value(QStringLiteral("IncomingLine")).toString();
            const QString who = !name.isEmpty() ? name : (!line.isEmpty() ? line : inc);

            const bool preferThis = callPath.isEmpty()
                || st == QLatin1String("incoming")
                || st == QLatin1String("active");
            if (preferThis && st != QLatin1String("disconnected")) {
                callPath = path;
                callState = st;
                caller = who;
            }
        }
    }

    const QString prevCallState = m_hfpCallState;
    const QString prevCaller = m_hfpCaller;
    const QString prevAg = m_agPath;
    const QString prevTransport = m_transportState;

    m_agPath = agPath;
    m_agAddress = agAddress;
    m_transportState = transportState;
    m_hfpCallPath = callPath;
    m_hfpCallState = callState;
    m_hfpCaller = caller;

    updateHfpConnectedFlag();

    if (m_hfpCallState == QLatin1String("active") || m_transportState == QLatin1String("active")) {
        ensureAudioBridgeForActiveCall();
    } else if (m_hfpCallState.isEmpty()
               && (prevCallState == QLatin1String("active")
                   || (prevTransport == QLatin1String("active") && m_transportState != QLatin1String("active")))) {
        stopCallAudioBridge();
    }

    if (m_hfpCallState != prevCallState || m_hfpCaller != prevCaller)
        emit hfpCallUpdated(m_hfpCallState, m_hfpCaller);

    if (prevAg != m_agPath || prevTransport != m_transportState
        || prevCallState != m_hfpCallState || prevCaller != m_hfpCaller) {
        emit stateChanged();
    }
}

void CallBridge::updateHfpConnectedFlag() {
    const bool next = !m_agPath.isEmpty() || m_bluezHfpConnected;
    if (next != m_hfpConnected) {
        m_hfpConnected = next;
        if (m_hfpConnected && m_pendingTransferToLaptop) {
            m_pendingTransferToLaptop = false;
            QTimer::singleShot(250, this, &CallBridge::ensureAudioBridgeForActiveCall);
        } else if (!m_hfpConnected && m_callAudioActive) {
            stopCallAudioBridge();
        }
    }
}

bool CallBridge::hasIncomingHfpCall() const {
    return !m_hfpCallPath.isEmpty()
        && (m_hfpCallState == QLatin1String("incoming") || m_hfpCallState == QLatin1String("waiting"));
}

bool CallBridge::hasActiveHfpCall() const {
    return !m_hfpCallPath.isEmpty() && !m_hfpCallState.isEmpty();
}

bool CallBridge::answerHfpCall() {
    if (!hasIncomingHfpCall())
        return false;
    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (!sessionBus.isConnected())
        return false;

    QDBusMessage msg = QDBusMessage::createMethodCall(
        QStringLiteral("org.pipewire.Telephony"),
        m_hfpCallPath,
        QStringLiteral("org.pipewire.Telephony.Call1"),
        QStringLiteral("Answer"));
    const QDBusMessage reply = sessionBus.call(msg, QDBus::Block, 1500);
    if (reply.type() == QDBusMessage::ErrorMessage) {
        emit statusMessage(tr("Bluetooth HFP answer failed: %1").arg(reply.errorMessage()), true);
        return false;
    }
    ensureAudioBridgeForActiveCall();
    return true;
}

bool CallBridge::hangupHfpCall() {
    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (!sessionBus.isConnected())
        return false;

    if (!m_hfpCallPath.isEmpty()) {
        QDBusMessage msg = QDBusMessage::createMethodCall(
            QStringLiteral("org.pipewire.Telephony"),
            m_hfpCallPath,
            QStringLiteral("org.pipewire.Telephony.Call1"),
            QStringLiteral("Hangup"));
        const QDBusMessage reply = sessionBus.call(msg, QDBus::Block, 1200);
        stopCallAudioBridge();
        return reply.type() != QDBusMessage::ErrorMessage;
    }
    if (!m_agPath.isEmpty()) {
        QDBusMessage msg = QDBusMessage::createMethodCall(
            QStringLiteral("org.pipewire.Telephony"),
            m_agPath,
            QStringLiteral("org.pipewire.Telephony.AudioGateway1"),
            QStringLiteral("HangupAll"));
        const QDBusMessage reply = sessionBus.call(msg, QDBus::Block, 1200);
        stopCallAudioBridge();
        return reply.type() != QDBusMessage::ErrorMessage;
    }
    return false;
}

bool CallBridge::dialHfpCall(const QString &number) {
    if (m_agPath.isEmpty())
        return false;
    QString clean;
    for (const QChar c : number.trimmed()) {
        if (c.isDigit() || c == QLatin1Char('+') || c == QLatin1Char('*') || c == QLatin1Char('#'))
            clean.append(c);
    }
    if (clean.isEmpty())
        return false;

    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (!sessionBus.isConnected())
        return false;

    QDBusMessage msg = QDBusMessage::createMethodCall(
        QStringLiteral("org.pipewire.Telephony"),
        m_agPath,
        QStringLiteral("org.pipewire.Telephony.AudioGateway1"),
        QStringLiteral("Dial"));
    msg << clean;
    const QDBusMessage reply = sessionBus.call(msg, QDBus::Block, 1500);
    if (reply.type() == QDBusMessage::ErrorMessage) {
        emit statusMessage(tr("Bluetooth HFP dial failed: %1").arg(reply.errorMessage()), true);
        return false;
    }
    ensureAudioBridgeForActiveCall();
    return true;
}

void CallBridge::activateTransportIfNeeded() {
    if (m_agPath.isEmpty() || m_transportState == QLatin1String("active"))
        return;
    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (!sessionBus.isConnected())
        return;
    QDBusMessage msg = QDBusMessage::createMethodCall(
        QStringLiteral("org.pipewire.Telephony"),
        m_agPath,
        QStringLiteral("org.pipewire.Telephony.AudioGatewayTransport1"),
        QStringLiteral("Activate"));
    sessionBus.asyncCall(msg);
}

void CallBridge::ensureAudioBridgeForActiveCall() {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    if (m_pwLoopbackPath.isEmpty() || !m_hfpConnected)
        return;

    m_wantAudioBridge = true;
    m_scoRetryCount = 0;
    activateTransportIfNeeded();
    tryStartScoLoopbacks();
    if (!m_callAudioActive && !m_scoRetryTimer.isActive())
        m_scoRetryTimer.start();
}

void CallBridge::tryStartScoLoopbacks() {
    if (!m_wantAudioBridge || !m_hfpConnected || m_pwLoopbackPath.isEmpty()) {
        m_scoRetryTimer.stop();
        return;
    }
    if (m_pwDumpPath.isEmpty() || m_scoProbeInFlight)
        return;

    m_scoProbeInFlight = true;
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int exitCode, QProcess::ExitStatus status) {
                m_scoProbeInFlight = false;
                const QByteArray out = (status == QProcess::NormalExit && exitCode == 0)
                    ? proc->readAllStandardOutput()
                    : QByteArray();
                proc->deleteLater();

                if (!m_wantAudioBridge || !m_hfpConnected || m_pwLoopbackPath.isEmpty()) {
                    m_scoRetryTimer.stop();
                    return;
                }

                const QJsonDocument doc = QJsonDocument::fromJson(out);
                QString scoSource;
                QString scoSink;
                bool nativeStream = false;
                int txNodeId = -1;
                int scoFallbackId = -1;
                if (doc.isArray()) {
                    const QJsonArray arr = doc.array();
                    for (const QJsonValue &v : arr) {
                        const QJsonObject obj = v.toObject();
                        if (obj.value(QStringLiteral("type")).toString() != QLatin1String("PipeWire:Interface:Node"))
                            continue;
                        const QJsonObject props = obj.value(QStringLiteral("info")).toObject()
                                                      .value(QStringLiteral("props")).toObject();
                        const QString name = props.value(QStringLiteral("node.name")).toString();
                        const QString factory = props.value(QStringLiteral("factory.name")).toString();
                        const QString deviceApi = props.value(QStringLiteral("device.api")).toString();
                        if (name == QLatin1String("input.omalexy.call.tx"))
                            txNodeId = obj.value(QStringLiteral("id")).toInt(-1);
                        else if (deviceApi == QLatin1String("bluez5") && factory == QLatin1String("api.bluez5.sco.sink"))
                            scoFallbackId = obj.value(QStringLiteral("id")).toInt(-1);

                        if (deviceApi != QLatin1String("bluez5"))
                            continue;
                        const QString profile = props.value(QStringLiteral("api.bluez5.profile")).toString();
                        const bool isScoFactory = (factory == QLatin1String("api.bluez5.sco.source")
                                                   || factory == QLatin1String("api.bluez5.sco.sink"));
                        if (!isScoFactory && profile != QLatin1String("headset-audio-gateway"))
                            continue;
                        const QString mediaClass = props.value(QStringLiteral("media.class")).toString();
                        if ((mediaClass == QLatin1String("Stream/Output/Audio") || factory == QLatin1String("api.bluez5.sco.source"))
                            && scoSource.isEmpty()) {
                            scoSource = name;
                            if (mediaClass == QLatin1String("Stream/Output/Audio"))
                                nativeStream = true;
                        } else if ((mediaClass == QLatin1String("Stream/Input/Audio") || factory == QLatin1String("api.bluez5.sco.sink"))
                                   && scoSink.isEmpty()) {
                            scoSink = name;
                            if (mediaClass == QLatin1String("Stream/Input/Audio"))
                                nativeStream = true;
                        } else if (mediaClass == QLatin1String("Audio/Source") && scoSource.isEmpty()) {
                            scoSource = name;
                        } else if (mediaClass == QLatin1String("Audio/Sink") && scoSink.isEmpty()) {
                            scoSink = name;
                        }
                    }
                }
                if (txNodeId > 0)
                    m_cachedTxNodeId = txNodeId;
                else if (scoFallbackId > 0)
                    m_cachedTxNodeId = scoFallbackId;

                if (scoSource.isEmpty() || scoSink.isEmpty()) {
                    if (++m_scoRetryCount >= 18)
                        m_scoRetryTimer.stop();
                    else if (m_scoRetryCount % 4 == 0)
                        activateTransportIfNeeded();
                    return;
                }
                startScoLoopbacksFromNodes(scoSource, scoSink, nativeStream);
            });
    proc->start(m_pwDumpPath, {});
}

void CallBridge::startScoLoopbacksFromNodes(const QString &scoSource, const QString &scoSink, bool nativeStream) {
    m_scoRetryTimer.stop();

    if (nativeStream) {
        stopLoopbackProcesses();
        m_activeScoSource = scoSource;
        m_activeScoSink = scoSink;
        if (!m_callAudioActive) {
            m_callAudioActive = true;
            if (m_laptopMicMuted)
                applyMicMuteToPipeWire(true);
            emit stateChanged();
        }
        return;
    }

    if (m_rxLoopback && m_txLoopback
        && m_rxLoopback->state() != QProcess::NotRunning
        && m_txLoopback->state() != QProcess::NotRunning
        && m_activeScoSource == scoSource
        && m_activeScoSink == scoSink) {
        return;
    }

    stopLoopbackProcesses();
    m_activeScoSource = scoSource;
    m_activeScoSink = scoSink;

    auto *rxProc = new QProcess(this);
    m_rxLoopback = rxProc;
    connect(rxProc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, rxProc](int, QProcess::ExitStatus) {
                if (m_rxLoopback == rxProc) {
                    m_rxLoopback = nullptr;
                    if (!m_txLoopback && m_callAudioActive) {
                        m_callAudioActive = false;
                        emit stateChanged();
                    }
                }
                rxProc->deleteLater();
            });
    rxProc->start(m_pwLoopbackPath, {
        QStringLiteral("-n"), QStringLiteral("omalexy.call.rx"),
        QStringLiteral("-c"), QStringLiteral("1"),
        QStringLiteral("-m"), QStringLiteral("[ MONO ]"),
        QStringLiteral("-l"), QStringLiteral("20"),
        QStringLiteral("-C"), scoSource,
        QStringLiteral("-o"), QStringLiteral("media.role=Communication node.description=\"Phone Call Audio\""),
    });

    auto *txProc = new QProcess(this);
    m_txLoopback = txProc;
    connect(txProc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, txProc](int, QProcess::ExitStatus) {
                if (m_txLoopback == txProc) {
                    m_txLoopback = nullptr;
                    if (!m_rxLoopback && m_callAudioActive) {
                        m_callAudioActive = false;
                        emit stateChanged();
                    }
                }
                txProc->deleteLater();
            });
    txProc->start(m_pwLoopbackPath, {
        QStringLiteral("-n"), QStringLiteral("omalexy.call.tx"),
        QStringLiteral("-c"), QStringLiteral("1"),
        QStringLiteral("-m"), QStringLiteral("[ MONO ]"),
        QStringLiteral("-l"), QStringLiteral("20"),
        QStringLiteral("-P"), scoSink,
        QStringLiteral("-i"), QStringLiteral("media.role=Communication node.description=\"Phone Call Microphone\""),
    });

    const bool rxOk = rxProc->waitForStarted(350);
    const bool txOk = txProc->waitForStarted(350);
    if (!rxOk)
        stopOwnedLoopback(m_rxLoopback, this);
    if (!txOk)
        stopOwnedLoopback(m_txLoopback, this);

    m_callAudioActive = (m_rxLoopback != nullptr || m_txLoopback != nullptr);
    if (m_callAudioActive && m_laptopMicMuted)
        applyMicMuteToPipeWire(true);
    emit stateChanged();
}

void CallBridge::stopLoopbackProcesses() {
    stopOwnedLoopback(m_rxLoopback, this);
    stopOwnedLoopback(m_txLoopback, this);
    m_activeScoSource.clear();
    m_activeScoSink.clear();
    m_cachedTxNodeId = -1;
}

void CallBridge::stopCallAudioBridge() {
    m_wantAudioBridge = false;
    m_pendingTransferToLaptop = false;
    m_scoRetryTimer.stop();
    stopLoopbackProcesses();
    if (m_callAudioActive || m_laptopMicMuted) {
        m_callAudioActive = false;
        m_laptopMicMuted = false;
        emit stateChanged();
    }
}

bool CallBridge::findScoNodes(QString *sourceNodeOut, QString *sinkNodeOut, bool *nativeStreamOut) const {
    if (m_pwDumpPath.isEmpty())
        return false;
    QProcess proc;
    proc.start(m_pwDumpPath, {});
    if (!proc.waitForFinished(700)) {
        proc.kill();
        proc.waitForFinished(100);
        return false;
    }
    const QJsonDocument doc = QJsonDocument::fromJson(proc.readAllStandardOutput());
    if (!doc.isArray())
        return false;

    QString src;
    QString sink;
    bool nativeStream = false;
    const QJsonArray arr = doc.array();
    for (const QJsonValue &v : arr) {
        const QJsonObject obj = v.toObject();
        if (obj.value(QStringLiteral("type")).toString() != QLatin1String("PipeWire:Interface:Node"))
            continue;
        const QJsonObject props = obj.value(QStringLiteral("info")).toObject()
                                      .value(QStringLiteral("props")).toObject();
        if (props.value(QStringLiteral("device.api")).toString() != QLatin1String("bluez5"))
            continue;
        const QString factory = props.value(QStringLiteral("factory.name")).toString();
        const QString profile = props.value(QStringLiteral("api.bluez5.profile")).toString();
        const bool isScoFactory = (factory == QLatin1String("api.bluez5.sco.source")
                                   || factory == QLatin1String("api.bluez5.sco.sink"));
        if (!isScoFactory && profile != QLatin1String("headset-audio-gateway"))
            continue;
        const QString name = props.value(QStringLiteral("node.name")).toString();
        const QString mediaClass = props.value(QStringLiteral("media.class")).toString();
        if ((mediaClass == QLatin1String("Stream/Output/Audio") || factory == QLatin1String("api.bluez5.sco.source"))
            && src.isEmpty()) {
            src = name;
            if (mediaClass == QLatin1String("Stream/Output/Audio"))
                nativeStream = true;
        } else if ((mediaClass == QLatin1String("Stream/Input/Audio") || factory == QLatin1String("api.bluez5.sco.sink"))
                   && sink.isEmpty()) {
            sink = name;
            if (mediaClass == QLatin1String("Stream/Input/Audio"))
                nativeStream = true;
        } else if (mediaClass == QLatin1String("Audio/Source") && src.isEmpty()) {
            src = name;
        } else if (mediaClass == QLatin1String("Audio/Sink") && sink.isEmpty()) {
            sink = name;
        }
    }
    if (src.isEmpty() || sink.isEmpty())
        return false;
    if (sourceNodeOut)
        *sourceNodeOut = src;
    if (sinkNodeOut)
        *sinkNodeOut = sink;
    if (nativeStreamOut)
        *nativeStreamOut = nativeStream;
    return true;
}

int CallBridge::findTxStreamNodeId() const {
    if (m_pwDumpPath.isEmpty())
        return -1;
    QProcess proc;
    proc.start(m_pwDumpPath, {});
    if (!proc.waitForFinished(700)) {
        proc.kill();
        proc.waitForFinished(100);
        return -1;
    }
    const QJsonDocument doc = QJsonDocument::fromJson(proc.readAllStandardOutput());
    if (!doc.isArray())
        return -1;

    int scoFallbackId = -1;
    const QJsonArray arr = doc.array();
    for (const QJsonValue &v : arr) {
        const QJsonObject obj = v.toObject();
        if (obj.value(QStringLiteral("type")).toString() != QLatin1String("PipeWire:Interface:Node"))
            continue;
        const QJsonObject props = obj.value(QStringLiteral("info")).toObject()
                                      .value(QStringLiteral("props")).toObject();
        const QString name = props.value(QStringLiteral("node.name")).toString();
        if (name == QLatin1String("input.omalexy.call.tx"))
            return obj.value(QStringLiteral("id")).toInt(-1);
        if (props.value(QStringLiteral("device.api")).toString() == QLatin1String("bluez5")
            && props.value(QStringLiteral("factory.name")).toString() == QLatin1String("api.bluez5.sco.sink")) {
            scoFallbackId = obj.value(QStringLiteral("id")).toInt(-1);
        }
    }
    return scoFallbackId;
}

void CallBridge::applyMicMuteToPipeWire(bool muted) {
    if (m_wpctlPath.isEmpty())
        return;
    if (m_cachedTxNodeId > 0) {
        QProcess::startDetached(m_wpctlPath, {
            QStringLiteral("set-mute"),
            QString::number(m_cachedTxNodeId),
            muted ? QStringLiteral("1") : QStringLiteral("0"),
        });
        return;
    }
    if (m_pwDumpPath.isEmpty() || m_txNodeProbeInFlight)
        return;
    m_txNodeProbeInFlight = true;
    auto *proc = new QProcess(this);
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished),
            this, [this, proc](int exitCode, QProcess::ExitStatus status) {
                m_txNodeProbeInFlight = false;
                const QByteArray out = (status == QProcess::NormalExit && exitCode == 0)
                    ? proc->readAllStandardOutput()
                    : QByteArray();
                proc->deleteLater();
                const QJsonDocument doc = QJsonDocument::fromJson(out);
                if (!doc.isArray())
                    return;
                int txId = -1;
                int scoFallbackId = -1;
                const QJsonArray arr = doc.array();
                for (const QJsonValue &v : arr) {
                    const QJsonObject obj = v.toObject();
                    if (obj.value(QStringLiteral("type")).toString() != QLatin1String("PipeWire:Interface:Node"))
                        continue;
                    const QJsonObject props = obj.value(QStringLiteral("info")).toObject()
                                                  .value(QStringLiteral("props")).toObject();
                    if (props.value(QStringLiteral("node.name")).toString() == QLatin1String("input.omalexy.call.tx")) {
                        txId = obj.value(QStringLiteral("id")).toInt(-1);
                        break;
                    }
                    if (props.value(QStringLiteral("device.api")).toString() == QLatin1String("bluez5")
                        && props.value(QStringLiteral("factory.name")).toString() == QLatin1String("api.bluez5.sco.sink")) {
                        scoFallbackId = obj.value(QStringLiteral("id")).toInt(-1);
                    }
                }
                const int resolved = txId > 0 ? txId : scoFallbackId;
                if (resolved > 0) {
                    m_cachedTxNodeId = resolved;
                    QProcess::startDetached(m_wpctlPath, {
                        QStringLiteral("set-mute"),
                        QString::number(resolved),
                        m_laptopMicMuted ? QStringLiteral("1") : QStringLiteral("0"),
                    });
                }
            });
    proc->start(m_pwDumpPath, {});
}

bool CallBridge::toggleLaptopMicMute() {
    m_laptopMicMuted = !m_laptopMicMuted;
    applyMicMuteToPipeWire(m_laptopMicMuted);
    emit stateChanged();
    return m_laptopMicMuted;
}

bool CallBridge::transferCallToPhone() {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return false;

    m_pendingTransferToLaptop = false;
    stopCallAudioBridge();

    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (sessionBus.isConnected() && !m_agPath.isEmpty()) {
        setDbusProperty(sessionBus, QStringLiteral("org.pipewire.Telephony"), m_agPath,
                        QStringLiteral("org.pipewire.Telephony.AudioGatewayTransport1"),
                        QStringLiteral("RejectSCO"), true);
    }

    QDBusConnection sysBus = QDBusConnection::systemBus();
    const QString devPath = !m_connectedPhonePath.isEmpty() ? m_connectedPhonePath : m_pairedPhonePath;
    if (sysBus.isConnected() && !devPath.isEmpty()) {
        QDBusMessage msg = QDBusMessage::createMethodCall(
            QStringLiteral("org.bluez"),
            devPath,
            QStringLiteral("org.bluez.Device1"),
            QStringLiteral("DisconnectProfile"));
        msg << QString::fromLatin1(kHfpAgUuid);
        sysBus.asyncCall(msg);
    }
    emit stateChanged();
    return true;
}

bool CallBridge::transferCallToLaptop() {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return false;

    m_pendingTransferToLaptop = true;
    QDBusConnection sessionBus = QDBusConnection::sessionBus();
    if (sessionBus.isConnected() && !m_agPath.isEmpty()) {
        setDbusProperty(sessionBus, QStringLiteral("org.pipewire.Telephony"), m_agPath,
                        QStringLiteral("org.pipewire.Telephony.AudioGatewayTransport1"),
                        QStringLiteral("RejectSCO"), false);
    }

    QDBusConnection sysBus = QDBusConnection::systemBus();
    const QString devPath = !m_connectedPhonePath.isEmpty() ? m_connectedPhonePath : m_pairedPhonePath;
    if (sysBus.isConnected() && !devPath.isEmpty()) {
        QDBusMessage msg = QDBusMessage::createMethodCall(
            QStringLiteral("org.bluez"),
            devPath,
            QStringLiteral("org.bluez.Device1"),
            QStringLiteral("ConnectProfile"));
        msg << QString::fromLatin1(kHfpAgUuid);
        sysBus.asyncCall(msg);
    }
    ensureAudioBridgeForActiveCall();
    emit stateChanged();
    return true;
}

QString CallBridge::enableLaptopCallAudio(QString *btAddressOut,
                                          QString *btNameOut,
                                          bool *needsPairingOut) {
    if (needsPairingOut)
        *needsPairingOut = false;

    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return tr("Bluetooth call audio ready");

    // Kick off non-blocking refreshes while acting on cached adapter/device state.
    refreshBluezState();
    refreshTelephonyState();

    if (m_adapterPath.isEmpty())
        return tr("No Bluetooth adapter found on this laptop");

    QDBusConnection sysBus = QDBusConnection::systemBus();
    if (!m_adapterPowered) {
        setDbusProperty(sysBus, QStringLiteral("org.bluez"), m_adapterPath,
                        QStringLiteral("org.bluez.Adapter1"), QStringLiteral("Powered"), true);
    }
    setDbusProperty(sysBus, QStringLiteral("org.bluez"), m_adapterPath,
                    QStringLiteral("org.bluez.Adapter1"), QStringLiteral("Pairable"), true);
    setDbusProperty(sysBus, QStringLiteral("org.bluez"), m_adapterPath,
                    QStringLiteral("org.bluez.Adapter1"), QStringLiteral("DiscoverableTimeout"), 180u);
    setDbusProperty(sysBus, QStringLiteral("org.bluez"), m_adapterPath,
                    QStringLiteral("org.bluez.Adapter1"), QStringLiteral("Discoverable"), true);

    if (btAddressOut)
        *btAddressOut = m_adapterAddress;
    if (btNameOut)
        *btNameOut = m_adapterName;

    if (m_hfpConnected)
        return tr("Bluetooth call audio already connected (%1)").arg(m_hfpDeviceName.isEmpty() ? tr("Phone") : m_hfpDeviceName);

    if (!m_pairedPhonePath.isEmpty()) {
        setDbusProperty(sysBus, QStringLiteral("org.bluez"), m_pairedPhonePath,
                        QStringLiteral("org.bluez.Device1"), QStringLiteral("Trusted"), true);
        QDBusMessage msg = QDBusMessage::createMethodCall(
            QStringLiteral("org.bluez"),
            m_pairedPhonePath,
            QStringLiteral("org.bluez.Device1"),
            QStringLiteral("ConnectProfile"));
        msg << QString::fromLatin1(kHfpAgUuid);
        sysBus.asyncCall(msg);

        QDBusMessage connMsg = QDBusMessage::createMethodCall(
            QStringLiteral("org.bluez"),
            m_pairedPhonePath,
            QStringLiteral("org.bluez.Device1"),
            QStringLiteral("Connect"));
        sysBus.asyncCall(connMsg);

        return tr("Connecting Bluetooth call audio to %1...").arg(m_pairedPhoneName.isEmpty() ? tr("Phone") : m_pairedPhoneName);
    }

    if (needsPairingOut)
        *needsPairingOut = true;
    return tr("Laptop Bluetooth is discoverable as '%1' — accept pairing on your phone").arg(
        m_adapterName.isEmpty() ? QStringLiteral("omarchy") : m_adapterName);
}

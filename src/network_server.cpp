#include "network_server.h"

#include <QDir>
#include <QElapsedTimer>
#include <QFileInfo>
#include <QHostAddress>
#include <QHostInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QNetworkInterface>
#include <QPointer>
#include <QProcess>
#include <QRandomGenerator>
#include <QRegularExpression>
#include <QSaveFile>
#include <QSemaphore>
#include <QSslConfiguration>
#include <QStandardPaths>
#include <QThread>
#include <QThreadPool>
#include <QUrl>
#include <QUrlQuery>
#include <QUuid>
#include <QtEndian>
#include <cstring>
#include <fcntl.h>
#include <openssl/crypto.h>
#include <sys/stat.h>
#include <unistd.h>

namespace {

constexpr quint32 kMaxFrameBytes = 16 * 1024 * 1024;
constexpr int kChunkSizeBytes = 256 * 1024;
constexpr qint64 kHttpStreamChunkBytes = 64 * 1024;
constexpr qint64 kMaxWebUploadBytes = 256LL * 1024 * 1024;
constexpr qint64 kMaxHttpJsonBodyBytes = 1024 * 1024;
constexpr int kMaxPairingFailures = 5;
constexpr qint64 kPairingLockoutMs = 30 * 1000;
constexpr int kMaxIncomingTransfers = 8;

bool constantTimeEqualStr(const QString &a, const QString &b) {
    const QByteArray ba = a.toUtf8();
    const QByteArray bb = b.toUtf8();
    if (ba.size() != bb.size())
        return false;
    return CRYPTO_memcmp(ba.constData(), bb.constData(), static_cast<size_t>(ba.size())) == 0;
}

bool writePrivateAtomicFile(const QString &path, const QByteArray &data) {
    const QString dirPath = QFileInfo(path).absolutePath();
    QDir().mkpath(dirPath);
    ::chmod(QFile::encodeName(dirPath).constData(), 0700);
    const QByteArray tmpPath = QFile::encodeName(path + QStringLiteral(".tmp.%1").arg(::getpid()));
    ::unlink(tmpPath.constData());
    const int fd = ::open(tmpPath.constData(), O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0600);
    if (fd < 0)
        return false;
    ::fchmod(fd, 0600);
    const ssize_t w = ::write(fd, data.constData(), static_cast<size_t>(data.size()));
    ::close(fd);
    if (w == data.size() && ::rename(tmpPath.constData(), QFile::encodeName(path).constData()) == 0)
        return true;
    ::unlink(tmpPath.constData());
    return false;
}

QString sanitizeFileName(const QString &raw) {
    QString name = QFileInfo(raw).fileName();
    name.replace('/', '_').replace('\\', '_');
    if (name.isEmpty() || name == "." || name == "..")
        name = QStringLiteral("transfer.bin");
    return name;
}

QString uniqueTargetPath(const QString &dirPath, const QString &fileName) {
    QDir dir(dirPath);
    dir.mkpath(".");
    const QString clean = sanitizeFileName(fileName);
    const QFileInfo fi(clean);
    const QString base = fi.completeBaseName();
    const QString ext = fi.suffix();

    QString candidate = dir.filePath(clean);
    int counter = 1;
    while (QFileInfo::exists(candidate)) {
        const QString numbered = ext.isEmpty()
            ? QStringLiteral("%1 (%2)").arg(base).arg(counter)
            : QStringLiteral("%1 (%2).%3").arg(base).arg(counter).arg(ext);
        candidate = dir.filePath(numbered);
        ++counter;
    }
    return candidate;
}

QString findHerdrExecutable() {
    return QStandardPaths::findExecutable(QStringLiteral("herdr"));
}

bool isValidHerdrSessionName(const QString &name) {
    static const QRegularExpression re(QStringLiteral("^[A-Za-z0-9._-]{1,64}$"));
    return re.match(name).hasMatch();
}

struct HerdrSessionInfo {
    QString name;
    QString status;
    QString directory;
};

QList<HerdrSessionInfo> queryHerdrSessions(const QString &herdrExe) {
    QList<HerdrSessionInfo> out;
    if (herdrExe.isEmpty())
        return out;

    QProcess proc;
    proc.start(herdrExe, {QStringLiteral("session"), QStringLiteral("list")});
    if (proc.waitForFinished(1500) && proc.exitStatus() == QProcess::NormalExit && proc.exitCode() == 0) {
        const QString raw = QString::fromUtf8(proc.readAllStandardOutput());
        const QStringList lines = raw.split('\n', Qt::SkipEmptyParts);
        static const QRegularExpression wsRe(QStringLiteral("\\s+"));
        for (int i = 0; i < lines.size(); ++i) {
            const QString line = lines.at(i).trimmed();
            if (line.isEmpty())
                continue;
            const QStringList cols = line.split(wsRe, Qt::SkipEmptyParts);
            if (cols.size() < 2)
                continue;
            if (i == 0 && cols.at(0) == QLatin1String("name") && cols.at(1) == QLatin1String("status"))
                continue;
            HerdrSessionInfo info;
            info.name = cols.at(0);
            info.status = cols.at(1);
            if (cols.size() >= 3)
                info.directory = cols.at(2);
            if (isValidHerdrSessionName(info.name))
                out.append(info);
        }
    }

    if (out.isEmpty()) {
        out.append(HerdrSessionInfo{QStringLiteral("default"), QStringLiteral("stopped"), QString()});
    } else {
        std::stable_sort(out.begin(), out.end(), [](const HerdrSessionInfo &a, const HerdrSessionInfo &b) {
            const bool aRun = a.status == QLatin1String("running");
            const bool bRun = b.status == QLatin1String("running");
            return aRun && !bRun;
        });
    }
    return out;
}

QJsonObject buildHerdrSessionsResponse(const QString &herdrExe) {
    QJsonArray arr;
    const QList<HerdrSessionInfo> list = queryHerdrSessions(herdrExe);
    for (const HerdrSessionInfo &s : list) {
        arr.append(QJsonObject{
            {"name", s.name},
            {"status", s.status},
            {"directory", s.directory},
        });
    }
    return QJsonObject{
        {"type", "herdr.sessions_resp"},
        {"available", !herdrExe.isEmpty()},
        {"sessions", arr},
    };
}

} // namespace

NetworkServer::NetworkServer(const Config &config,
                             PamAuth *pamAuth,
                             DesktopBridge *bridge,
                             WaylandInput *input,
                             MidiBridge *midi,
                             CallBridge *callBridge,
                             QObject *parent)
    : QObject(parent),
      m_config(config),
      m_pamAuth(pamAuth),
      m_bridge(bridge),
      m_input(input),
      m_midi(midi),
      m_callBridge(callBridge),
      m_localIp(detectBestLanIp()),
      m_hostname(QHostInfo::localHostName()),
      m_pairingCode(generatePairingCode()) {
    m_workerPool.setMaxThreadCount(1);
    loadPairedDevices();

    connect(&m_udpSocket, &QUdpSocket::readyRead, this, &NetworkServer::onDiscoveryDatagram);
    connect(&m_tlsServer, &QSslServer::pendingConnectionAvailable,
            this, &NetworkServer::onTlsPendingConnection);
    connect(&m_httpServer, &QTcpServer::newConnection,
            this, &NetworkServer::onHttpConnection);

    if (m_pamAuth) {
        connect(m_pamAuth, &PamAuth::sessionsChanged, this, [this]() {
            for (ClientState *c : std::as_const(m_clients)) {
                if (!c->authToken.isEmpty() && !m_pamAuth->isTokenValid(c->authToken)) {
                    c->authToken.clear();
                    cleanupClientPtys(c);
                    if (m_bridge && m_activeClient == c)
                        m_bridge->stopLiveScreen();
                    sendJson(c->socket, QJsonObject{{"type", "auth.revoked"}});
                }
            }
        });
    }

    if (m_bridge) {
        connect(m_bridge, &DesktopBridge::laptopNotificationReceived, this, [this](const QVariantMap &notif) {
            if (!m_activeClient || !m_activeClient->socket || !m_activeClient->paired)
                return;
            QJsonObject pkt = QJsonObject::fromVariantMap(notif);
            pkt.insert("type", "laptop.notification");
            sendJson(m_activeClient->socket, pkt);
        });
    }
    if (m_callBridge) {
        connect(m_callBridge, &CallBridge::stateChanged, this, [this]() {
            writePhoneUnlockStateFile();
        });
        connect(m_callBridge, &CallBridge::hfpCallUpdated, this, [this](const QString &state, const QString &caller) {
            if (state == QLatin1String("incoming") || state == QLatin1String("waiting")) {
                const bool wasRinging = (m_callState == QLatin1String("ringing"));
                m_callState = QStringLiteral("ringing");
                if (!caller.isEmpty() && (m_callCaller.isEmpty() || m_callCaller == tr("Unknown caller")))
                    m_callCaller = caller;
                writePhoneUnlockStateFile();
                QVariantMap ev{{"state", QStringLiteral("ringing")}};
                if (!m_callCaller.isEmpty())
                    ev.insert(QStringLiteral("displayName"), m_callCaller);
                emit phoneCallEventReceived(ev);
                if (!wasRinging && m_bridge) {
                    m_bridge->startCallRing();
                    m_bridge->showIncomingCallNotification(m_callCaller, [this](const QString &action) {
                        sendCallAction(action);
                    });
                }
            } else if (state == QLatin1String("active") || state == QLatin1String("dialing") || state == QLatin1String("alerting")) {
                m_callState = QStringLiteral("offhook");
                if (m_callStartedAtMs == 0)
                    m_callStartedAtMs = QDateTime::currentMSecsSinceEpoch();
                if (!caller.isEmpty() && m_callCaller.isEmpty())
                    m_callCaller = caller;
                if (m_bridge) {
                    m_bridge->stopCallRing();
                    m_bridge->pauseMediaForCall();
                }
                writePhoneUnlockStateFile();
                QVariantMap ev{{"state", QStringLiteral("offhook")}, {"callStartedAt", m_callStartedAtMs}};
                if (!m_callCaller.isEmpty())
                    ev.insert(QStringLiteral("displayName"), m_callCaller);
                emit phoneCallEventReceived(ev);
            } else if (state.isEmpty() && !m_callState.isEmpty() && !isPhoneConnected()) {
                m_callState.clear();
                m_callCaller.clear();
                m_callMuted = false;
                m_callStartedAtMs = 0;
                if (m_bridge) {
                    m_bridge->stopCallRing();
                    m_bridge->resumeMediaAfterCall();
                }
                writePhoneUnlockStateFile();
                emit phoneCallEventReceived(QVariantMap{{"state", QStringLiteral("idle")}});
            }
        });
    }
    writePhoneUnlockStateFile();
}

NetworkServer::~NetworkServer() {
    stop();
}

QString NetworkServer::detectBestLanIp() {
    QString fallback = QStringLiteral("127.0.0.1");
    for (const QNetworkInterface &iface : QNetworkInterface::allInterfaces()) {
        const auto flags = iface.flags();
        if (!flags.testFlag(QNetworkInterface::IsUp)
            || !flags.testFlag(QNetworkInterface::IsRunning)
            || flags.testFlag(QNetworkInterface::IsLoopBack)) {
            continue;
        }
        const QString name = iface.name();
        if (name.startsWith("docker") || name.startsWith("br-") || name.startsWith("veth"))
            continue;
        for (const QNetworkAddressEntry &entry : iface.addressEntries()) {
            const QHostAddress addr = entry.ip();
            if (addr.protocol() == QAbstractSocket::IPv4Protocol && !addr.isLoopback()) {
                if (name.startsWith("wl") || name.startsWith("en") || name.startsWith("eth"))
                    return addr.toString();
                fallback = addr.toString();
            }
        }
    }
    return fallback;
}

QString NetworkServer::generatePairingCode() {
    const quint32 n = QRandomGenerator::system()->bounded(1000000U);
    return QStringLiteral("%1").arg(n, 6, 10, QLatin1Char('0'));
}

QString NetworkServer::generateDeviceToken() {
    QByteArray raw(24, Qt::Uninitialized);
    auto *rng = QRandomGenerator::system();
    for (int i = 0; i < raw.size(); i += 4) {
        const quint32 v = rng->generate();
        std::memcpy(raw.data() + i, &v, 4);
    }
    return QString::fromLatin1(raw.toHex());
}

bool NetworkServer::start(QString *errorOut) {
    m_shuttingDown.store(false);
    QString certErr;
    m_tlsCert = TlsCert::loadOrCreate(m_config.configDir, &certErr);
    if (!m_tlsCert.isValid()) {
        if (errorOut)
            *errorOut = certErr;
        return false;
    }

    QSslConfiguration sslConfig = QSslConfiguration::defaultConfiguration();
    sslConfig.setLocalCertificate(m_tlsCert.certificate());
    sslConfig.setPrivateKey(m_tlsCert.privateKey());
    sslConfig.setPeerVerifyMode(QSslSocket::VerifyNone);
    sslConfig.setProtocol(QSsl::TlsV1_2OrLater);
    m_tlsServer.setSslConfiguration(sslConfig);

    // During GUI<->daemon handoff the outgoing process can still hold the
    // port for a moment. Retry AddressInUse briefly instead of failing the
    // whole start (and leaving a dead bridge) on the first attempt.
    auto listenWithRetry = [](auto &server, quint16 port) {
        QElapsedTimer deadline;
        deadline.start();
        while (true) {
            if (server.listen(QHostAddress::AnyIPv4, port))
                return true;
            if (server.serverError() != QAbstractSocket::AddressInUseError || deadline.elapsed() >= 5000)
                return false;
            QThread::msleep(100);
        }
    };

    if (!listenWithRetry(m_tlsServer, m_config.tlsPort)) {
        if (errorOut)
            *errorOut = QStringLiteral("TLS server failed: ") + m_tlsServer.errorString();
        return false;
    }

    if (!listenWithRetry(m_httpServer, m_config.httpPort)) {
        if (errorOut)
            *errorOut = QStringLiteral("HTTP server failed: ") + m_httpServer.errorString();
        m_tlsServer.close();
        return false;
    }

    if (m_config.discoveryPort > 0) {
        m_udpSocket.bind(QHostAddress::AnyIPv4, m_config.discoveryPort,
                         QUdpSocket::ShareAddress | QUdpSocket::ReuseAddressHint);
    }

    m_localIp = detectBestLanIp();
    emit pairingChanged();
    return true;
}

void NetworkServer::stop() {
    m_shuttingDown.store(true);
    m_workerPool.clear();
    m_workerPool.waitForDone();
    if (m_bridge)
        m_bridge->stopLiveScreen();
    m_udpSocket.close();
    m_tlsServer.close();
    m_httpServer.close();

    const auto clients = m_clients.values();
    m_clients.clear();
    m_activeClient = nullptr;
    m_watchClient = nullptr;
    for (ClientState *c : clients) {
        cleanupClientPtys(c);
        if (c->socket) {
            c->socket->disconnect(this);
            c->socket->close();
            c->socket->deleteLater();
        }
        delete c;
    }

    for (IncomingTransfer *t : std::as_const(m_incomingTransfers)) {
        if (t->file)
            t->file->close();
        if (!t->targetPath.isEmpty())
            ::unlink(QFile::encodeName(t->targetPath).constData());
        delete t;
    }
    m_incomingTransfers.clear();
    failAllPendingFsRpcs(QStringLiteral("Server stopped"));
    writePhoneUnlockStateFile();
}

quint16 NetworkServer::tlsPort() const {
    return m_tlsServer.isListening() ? m_tlsServer.serverPort() : m_config.tlsPort;
}

quint16 NetworkServer::httpPort() const {
    return m_httpServer.isListening() ? m_httpServer.serverPort() : m_config.httpPort;
}

bool NetworkServer::apkExists() const {
    return !m_config.apkPath.isEmpty() && QFileInfo::exists(m_config.apkPath);
}

QString NetworkServer::pairQrUri() const {
    QUrl url;
    url.setScheme("omalexy");
    url.setHost("pair");
    QUrlQuery q;
    q.addQueryItem("ip", m_localIp);
    q.addQueryItem("port", QString::number(tlsPort()));
    q.addQueryItem("http", QString::number(httpPort()));
    q.addQueryItem("code", m_pairingCode);
    q.addQueryItem("fp", m_tlsCert.fingerprintSha256());
    q.addQueryItem("host", m_hostname);
    url.setQuery(q);
    return url.toString();
}

QString NetworkServer::apkQrUrl() const {
    return QStringLiteral("http://%1:%2/").arg(m_localIp).arg(httpPort());
}

QString NetworkServer::connectedDeviceId() const {
    return m_activeClient ? m_activeClient->deviceId : QString();
}

QString NetworkServer::connectedDeviceName() const {
    return m_activeClient ? m_activeClient->deviceName : QString();
}

QString NetworkServer::connectedDeviceModel() const {
    return m_activeClient ? m_activeClient->deviceModel : QString();
}

QString NetworkServer::connectedDeviceIp() const {
    return (m_activeClient && m_activeClient->socket)
        ? m_activeClient->socket->peerAddress().toString()
        : QString();
}

bool NetworkServer::isWatchInputUnlocked() const {
    return m_watchClient && m_pamAuth && !m_watchClient->authToken.isEmpty()
        && m_pamAuth->validateToken(m_watchClient->authToken);
}

QString NetworkServer::watchDeviceName() const {
    return m_watchClient ? m_watchClient->deviceName : QString();
}

QString NetworkServer::watchDeviceIp() const {
    return (m_watchClient && m_watchClient->socket)
        ? m_watchClient->socket->peerAddress().toString()
        : QString();
}

void NetworkServer::setThemePalette(const QVariantMap &palette) {
    m_themePalette = palette;
    if (m_activeClient && m_activeClient->socket)
        sendThemePalette(m_activeClient->socket);
}

void NetworkServer::setAllowLiveScreen(bool allow) {
    m_allowLiveScreen = allow;
    if (!allow && m_bridge)
        m_bridge->stopLiveScreen();
}

void NetworkServer::setAllowOmarchyMenu(bool allow) {
    m_allowOmarchyMenu = allow;
}

void NetworkServer::sendThemePalette(QSslSocket *socket) {
    if (!socket || m_themePalette.isEmpty())
        return;
    QJsonObject obj = QJsonObject::fromVariantMap(m_themePalette);
    obj.insert("type", "theme.palette");
    sendJson(socket, obj);
}

void NetworkServer::regeneratePairingCode() {
    m_pairingCode = generatePairingCode();
    emit pairingChanged();
}

void NetworkServer::disconnectPhone() {
    if (m_bridge)
        m_bridge->stopLiveScreen();
    if (!m_activeClient || !m_activeClient->socket)
        return;
    m_activeClient->socket->disconnectFromHost();
}

void NetworkServer::disconnectWatch() {
    if (!m_watchClient || !m_watchClient->socket)
        return;
    m_watchClient->socket->disconnectFromHost();
}

void NetworkServer::unpairDevice(const QString &deviceId) {
    for (int i = 0; i < m_pairedDevices.size(); ++i) {
        if (m_pairedDevices[i].toMap().value("deviceId").toString() == deviceId) {
            m_pairedDevices.removeAt(i);
            savePairedDevices();
            emit pairedDevicesChanged();
            break;
        }
    }
    if (m_pamAuth)
        m_pamAuth->revokeDevice(deviceId);
    if (m_activeClient && m_activeClient->deviceId == deviceId)
        disconnectPhone();
    if (m_watchClient && m_watchClient->deviceId == deviceId)
        disconnectWatch();
}

void NetworkServer::loadPairedDevices() {
    QDir(m_config.configDir).mkpath(".");
    QFile f(QDir(m_config.configDir).filePath("paired_devices.json"));
    if (!f.open(QIODevice::ReadOnly))
        return;
    const QJsonArray arr = QJsonDocument::fromJson(f.readAll()).array();
    m_pairedDevices.clear();
    for (const QJsonValue &v : arr)
        m_pairedDevices.append(v.toObject().toVariantMap());
}

void NetworkServer::savePairedDevices() {
    QDir(m_config.configDir).mkpath(".");
    QJsonArray arr;
    for (const QVariant &v : m_pairedDevices)
        arr.append(QJsonObject::fromVariantMap(v.toMap()));
    writePrivateAtomicFile(QDir(m_config.configDir).filePath("paired_devices.json"),
                           QJsonDocument(arr).toJson(QJsonDocument::Indented));
}

bool NetworkServer::isPairingLockedOut() const {
    return m_pairingLockoutUntilMs > QDateTime::currentMSecsSinceEpoch();
}

void NetworkServer::recordPairingFailure() {
    if (++m_pairingFailures >= kMaxPairingFailures) {
        m_pairingLockoutUntilMs = QDateTime::currentMSecsSinceEpoch() + kPairingLockoutMs;
        m_pairingFailures = 0;
        regeneratePairingCode();
    }
}

void NetworkServer::resetPairingFailures() {
    m_pairingFailures = 0;
    m_pairingLockoutUntilMs = 0;
}

bool NetworkServer::isDeviceTokenValid(const QString &deviceId, const QString &token) const {
    if (deviceId.isEmpty() || token.isEmpty())
        return false;
    bool ok = false;
    for (const QVariant &v : m_pairedDevices) {
        const QVariantMap m = v.toMap();
        if (m.value("deviceId").toString() == deviceId
            && constantTimeEqualStr(m.value("deviceToken").toString(), token)) {
            ok = true;
        }
    }
    return ok;
}

void NetworkServer::addOrUpdatePairedDevice(const QString &deviceId, const QString &name,
                                            const QString &model, const QString &token) {
    QVariantMap entry{
        {"deviceId", deviceId},
        {"deviceName", name},
        {"model", model},
        {"deviceToken", token},
        {"pairedAt", QDateTime::currentDateTimeUtc().toString(Qt::ISODate)},
    };
    bool updated = false;
    for (int i = 0; i < m_pairedDevices.size(); ++i) {
        if (m_pairedDevices[i].toMap().value("deviceId").toString() == deviceId) {
            m_pairedDevices[i] = entry;
            updated = true;
            break;
        }
    }
    if (!updated)
        m_pairedDevices.append(entry);
    savePairedDevices();
    emit pairedDevicesChanged();
}

void NetworkServer::onDiscoveryDatagram() {
    while (m_udpSocket.hasPendingDatagrams()) {
        QByteArray data;
        data.resize(static_cast<int>(m_udpSocket.pendingDatagramSize()));
        QHostAddress sender;
        quint16 senderPort = 0;
        m_udpSocket.readDatagram(data.data(), data.size(), &sender, &senderPort);

        if (data.trimmed().startsWith("OMALEXY_DISCOVER")) {
            const qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
            if (m_localIp.isEmpty() || nowMs - m_lastLocalIpCheckMs >= 30000) {
                m_localIp = detectBestLanIp();
                m_lastLocalIpCheckMs = nowMs;
            }
            const QJsonObject reply{
                {"type", "omalexy.beacon"},
                {"host", m_hostname},
                {"ip", m_localIp},
                {"tlsPort", static_cast<int>(tlsPort())},
                {"httpPort", static_cast<int>(httpPort())},
                {"fingerprint", m_tlsCert.fingerprintSha256()},
                {"user", m_pamAuth ? m_pamAuth->username() : qEnvironmentVariable("USER")},
            };
            m_udpSocket.writeDatagram(QJsonDocument(reply).toJson(QJsonDocument::Compact),
                                      sender, senderPort);
        }
    }
}

void NetworkServer::onTlsPendingConnection() {
    while (m_tlsServer.hasPendingConnections()) {
        auto *socket = qobject_cast<QSslSocket *>(m_tlsServer.nextPendingConnection());
        if (!socket)
            continue;
        socket->setSocketOption(QAbstractSocket::LowDelayOption, 1);
        socket->setSocketOption(QAbstractSocket::KeepAliveOption, 1);
        auto *state = new ClientState{};
        state->socket = socket;
        m_clients.insert(socket, state);

        connect(socket, &QIODevice::readyRead, this, [this, socket]() { onClientReadyRead(socket); });
        connect(socket, &QAbstractSocket::disconnected, this, [this, socket]() { onClientDisconnected(socket); });
    }
}

void NetworkServer::onClientReadyRead(QSslSocket *socket) {
    ClientState *client = m_clients.value(socket);
    if (!client)
        return;

    client->rxBuffer.append(socket->readAll());

    QVector<QByteArray> frames;
    qsizetype offset = 0;
    const qsizetype bufSize = client->rxBuffer.size();
    while (bufSize - offset >= 4) {
        const quint32 frameLen = qFromBigEndian<quint32>(
            reinterpret_cast<const uchar *>(client->rxBuffer.constData() + offset));
        if (frameLen == 0 || frameLen > kMaxFrameBytes) {
            socket->disconnectFromHost();
            return;
        }
        if (bufSize - offset < static_cast<qsizetype>(4 + frameLen))
            break;

        frames.append(client->rxBuffer.mid(offset + 4, static_cast<qsizetype>(frameLen)));
        offset += static_cast<qsizetype>(4 + frameLen);
    }
    if (offset >= bufSize)
        client->rxBuffer.clear();
    else if (offset > 0)
        client->rxBuffer.remove(0, offset);

    QPointer<QSslSocket> sockGuard(socket);
    for (const QByteArray &payload : std::as_const(frames)) {
        if (!sockGuard || !m_clients.contains(sockGuard.data()))
            return;
        QJsonParseError err{};
        const QJsonDocument doc = QJsonDocument::fromJson(payload, &err);
        if (err.error == QJsonParseError::NoError && doc.isObject())
            handlePacket(m_clients.value(sockGuard.data()), doc.object());
    }
}

void NetworkServer::onClientDisconnected(QSslSocket *socket) {
    ClientState *client = m_clients.take(socket);
    if (client) {
        cleanupClientPtys(client);
        for (auto it = m_incomingTransfers.begin(); it != m_incomingTransfers.end();) {
            if (it.value()->owner == client) {
                if (it.value()->file)
                    it.value()->file->close();
                if (!it.value()->targetPath.isEmpty())
                    ::unlink(QFile::encodeName(it.value()->targetPath).constData());
                delete it.value();
                it = m_incomingTransfers.erase(it);
            } else {
                ++it;
            }
        }
        const bool wasActive = (m_activeClient == client);
        const bool wasWatch = (m_watchClient == client);
        if (wasActive) {
            m_activeClient = nullptr;
            m_phoneBattery = -1;
            m_phoneCharging = false;
            m_phoneWifi.clear();
            m_callState.clear();
            m_callCaller.clear();
            m_callMuted = false;
            m_callStartedAtMs = 0;
            m_phoneWatchingScreen = false;
            updateWatchScreenStream();
            if (m_bridge) {
                m_bridge->stopLiveScreen();
                m_bridge->stopVirtualWebcam();
                m_bridge->stopWifiPhoneMic();
                m_bridge->stopLaptopAudioForward();
                m_bridge->stopSidecar();
                m_bridge->stopCallRing();
                m_bridge->resumeMediaAfterCall();
            }
            if (m_callBridge)
                m_callBridge->stopCallAudioBridge();
            failAllPendingFsRpcs(QStringLiteral("Device disconnected"));
            writePhoneUnlockStateFile();
        }
        if (wasWatch) {
            m_watchClient = nullptr;
            m_watchBattery = -1;
            m_watchCharging = false;
            m_watchWifi.clear();
            m_laptopWatchingScreen = false;
            m_phoneWatchingScreen = false;
            if (m_input)
                m_input->releaseAllKeys();
        }
        const QString name = client->deviceName;
        delete client;
        if (wasActive) {
            emit connectionChanged();
            emit activityLogged(tr("%1 disconnected").arg(name.isEmpty() ? tr("Phone") : name), false);
        }
        if (wasWatch) {
            emit watchConnectionChanged();
            emit watchScreenStatusChanged(false, QString());
            pushWatchStatusToPhone();
            emit activityLogged(tr("Watch disconnected: %1").arg(name.isEmpty() ? tr("Watch") : name), false);
        }
    }
    socket->deleteLater();
}

void NetworkServer::cleanupClientPtys(ClientState *client) {
    for (PtySession *pty : std::as_const(client->ptys)) {
        pty->disconnect(this);
        pty->stop();
        pty->deleteLater();
    }
    client->ptys.clear();
}

void NetworkServer::sendJson(QSslSocket *socket, const QJsonObject &obj) {
    if (!socket || socket->state() != QAbstractSocket::ConnectedState)
        return;
    const QByteArray payload = QJsonDocument(obj).toJson(QJsonDocument::Compact);
    QByteArray frame(4 + payload.size(), Qt::Uninitialized);
    qToBigEndian<quint32>(static_cast<quint32>(payload.size()),
                          reinterpret_cast<uchar *>(frame.data()));
    std::memcpy(frame.data() + 4, payload.constData(), static_cast<size_t>(payload.size()));
    socket->write(frame);
}

void NetworkServer::sendJsonToActive(const QJsonObject &obj) {
    if (m_activeClient && m_activeClient->socket)
        sendJson(m_activeClient->socket, obj);
}

void NetworkServer::sendJsonOffThread(QSslSocket *socket, std::function<QJsonObject()> work) {
    QPointer<QSslSocket> sockGuard(socket);
    // Run on a dedicated single-thread FIFO pool drained in stop()/~NetworkServer(),
    // so per-client action/reply ordering is preserved, `this` and `m_bridge` remain
    // alive for the full task, and QPointers are only read on the owning GUI thread.
    m_workerPool.start([this, sockGuard, work = std::move(work)]() mutable {
        if (m_shuttingDown.load())
            return;
        QJsonObject resp = work();
        if (m_shuttingDown.load())
            return;
        QMetaObject::invokeMethod(this, [this, sockGuard, resp = std::move(resp)]() {
            if (!m_shuttingDown.load() && sockGuard)
                sendJson(sockGuard.data(), resp);
        }, Qt::QueuedConnection);
    });
}

void NetworkServer::handlePacket(ClientState *client, const QJsonObject &obj) {
    const QString type = obj.value("type").toString();

    if (type == QLatin1String("pair.request")) {
        const QString deviceId = obj.value("deviceId").toString();
        const QString deviceName = obj.value("deviceName").toString("Android Device");
        const QString model = obj.value("model").toString("Android");
        const QString role = obj.value("role").toString();
        const QString code = obj.value("code").toString();
        const QString token = obj.value("deviceToken").toString();

        const bool tokenOk = isDeviceTokenValid(deviceId, token);
        const bool codeOk = !isPairingLockedOut() && !code.isEmpty() && constantTimeEqualStr(code, m_pairingCode);
        if (!tokenOk && !codeOk) {
            if (!code.isEmpty())
                recordPairingFailure();
            sendJson(client->socket, QJsonObject{
                {"type", "pair.result"},
                {"ok", false},
                {"error", isPairingLockedOut() ? "Too many failed pairing attempts; code rotated" : "Invalid pairing code"},
            });
            emit activityLogged(tr("Rejected pairing attempt from %1").arg(deviceName), true);
            return;
        }
        if (codeOk)
            resetPairingFailures();

        const QString issuedToken = tokenOk ? token : generateDeviceToken();
        addOrUpdatePairedDevice(deviceId, deviceName, model, issuedToken);
        if (codeOk)
            regeneratePairingCode();

        const bool isWatchRole = (role == QLatin1String("watch"));
        if (isWatchRole) {
            if (m_watchClient && m_watchClient != client && m_watchClient->socket)
                m_watchClient->socket->disconnectFromHost();
        } else {
            if (m_activeClient && m_activeClient != client && m_activeClient->socket)
                m_activeClient->socket->disconnectFromHost();
        }

        client->paired = true;
        client->isWatch = isWatchRole;
        client->biometricReady = obj.value("biometricEnrolled").toBool(false);
        client->deviceId = deviceId;
        client->deviceName = deviceName;
        client->deviceModel = model;
        if (isWatchRole)
            m_watchClient = client;
        else
            m_activeClient = client;

        const QString savedAuth = obj.value("authToken").toString();
        const bool restoredUnlock = m_pamAuth && !savedAuth.isEmpty()
            && m_pamAuth->validateTokenForDevice(savedAuth, deviceId);
        if (restoredUnlock)
            client->authToken = savedAuth;

        QJsonObject pairResp{
            {"type", "pair.result"},
            {"ok", true},
            {"role", isWatchRole ? QStringLiteral("watch") : QStringLiteral("phone")},
            {"deviceToken", issuedToken},
            {"host", m_hostname},
            {"user", m_pamAuth ? m_pamAuth->username() : qEnvironmentVariable("USER")},
            {"laptopLocked", m_bridge ? m_bridge->isScreenLocked() : false},
            {"btAddress", m_callBridge ? m_callBridge->bluetoothAdapterAddress() : QString()},
            {"unlocked", restoredUnlock},
            {"watchConnected", m_watchClient != nullptr},
        };
        if (restoredUnlock)
            pairResp.insert("authToken", savedAuth);
        sendJson(client->socket, pairResp);
        if (!isWatchRole) {
            sendThemePalette(client->socket);
            writePhoneUnlockStateFile();
            emit connectionChanged();
            if (m_watchClient)
                pushWatchStatusToPhone();
        } else {
            emit watchConnectionChanged();
            pushWatchStatusToPhone();
        }
        emit activityLogged(tr("Connected to %1 (%2)").arg(deviceName, model), false);
        return;
    }

    if (!client->paired) {
        sendJson(client->socket, QJsonObject{{"type", "pair.required"}});
        return;
    }

    if (type == QLatin1String("auth.login")) {
        const QString password = obj.value("password").toString();
        const bool unlockScreen = obj.value("unlockScreen").toBool(false);
        QPointer<QSslSocket> sockGuard(client->socket);
        if (!m_pamAuth)
            return;
        m_pamAuth->verifyAndCreateSession(
            client->deviceId, client->deviceName, password,
            [this, sockGuard, password, unlockScreen](bool ok, const QString &authToken, const QString &error) {
                if (!sockGuard)
                    return;
                ClientState *c = m_clients.value(sockGuard.data());
                if (!c)
                    return;
                if (ok) {
                    c->authToken = authToken;
                    if (unlockScreen && m_bridge)
                        m_bridge->unlockScreenWithPassword(password);
                    sendJson(c->socket, QJsonObject{
                        {"type", "auth.result"},
                        {"ok", true},
                        {"authToken", authToken},
                        {"user", m_pamAuth->username()},
                        {"laptopLocked", m_bridge ? m_bridge->isScreenLocked() : false},
                    });
                    sendThemePalette(c->socket);
                    if (c->isWatch)
                        emit watchConnectionChanged();
                    emit activityLogged(tr("Unlocked remote laptop access for %1").arg(c->deviceName), false);
                } else {
                    sendJson(c->socket, QJsonObject{
                        {"type", "auth.result"},
                        {"ok", false},
                        {"error", error},
                        {"lockedOut", m_pamAuth->lockedOut()},
                    });
                    emit activityLogged(tr("Failed laptop password from %1").arg(c->deviceName), true);
                }
            });
        return;
    }

    if (type == QLatin1String("auth.logout")) {
        if (m_pamAuth && !client->authToken.isEmpty()) {
            m_pamAuth->revokeDevice(client->deviceId);
            client->authToken.clear();
        }
        if (m_bridge)
            m_bridge->stopLiveScreen();
        cleanupClientPtys(client);
        sendJson(client->socket, QJsonObject{{"type", "auth.revoked"}});
        return;
    }

    if (type == QLatin1String("ping")) {
        sendJson(client->socket, QJsonObject{{"type", "pong"}});
        return;
    }

    if (type == QLatin1String("telemetry")) {
        if (obj.contains("biometricEnrolled")) {
            client->biometricReady = obj.value("biometricEnrolled").toBool(false);
        }
        m_phoneBattery = obj.value("battery").toInt(-1);
        m_phoneCharging = obj.value("charging").toBool(false);
        m_phoneWifi = obj.value("wifi").toString();
        writePhoneUnlockStateFile();
        emit phoneTelemetryUpdated(obj.toVariantMap());
        return;
    }

    if (type == QLatin1String("clipboard.push")) {
        const QString text = obj.value("text").toString();
        if (m_bridge)
            m_bridge->setClipboardText(text);
        emit phoneClipboardReceived(text);
        return;
    }

    if (type == QLatin1String("clipboard.image")) {
        const QByteArray pngBytes = QByteArray::fromBase64(obj.value("dataBase64").toString().toLatin1());
        const QString hash = obj.value("hash").toString();
        if (!pngBytes.isEmpty()) {
            if (m_bridge)
                m_bridge->setClipboardImage(pngBytes, hash);
            emit phoneClipboardImageReceived(pngBytes, hash);
        }
        return;
    }

    if (type == QLatin1String("otp.push")) {
        const QString code = obj.value("code").toString().trimmed();
        const QString sender = obj.value("sender").toString().trimmed();
        const QString appName = obj.value("app").toString().trimmed();
        if (!code.isEmpty()) {
            if (m_bridge)
                m_bridge->showOtpNotification(code, sender, appName, true);
            emit phoneOtpReceived(obj.toVariantMap());
        }
        return;
    }

    if (type == QLatin1String("dnd.sync")) {
        const bool enabled = obj.value("enabled").toBool(false);
        if (m_bridge)
            m_bridge->setDesktopDnd(enabled);
        emit phoneDndReceived(enabled);
        return;
    }

    if (type == QLatin1String("audio.mic_frame")) {
        const QByteArray pcm = QByteArray::fromBase64(obj.value("dataBase64").toString().toLatin1());
        const int sampleRate = obj.value("sampleRate").toInt(48000);
        const int channels = obj.value("channels").toInt(1);
        if (!pcm.isEmpty()) {
            if (m_bridge && m_bridge->wifiMicActive())
                m_bridge->feedWifiPhoneMicPcm(pcm);
            emit phoneMicFrameReceived(pcm, sampleRate, channels);
        }
        return;
    }

    if (type == QLatin1String("audio.mic_state")) {
        const bool active = obj.value("active").toBool(false);
        const QString err = obj.value("error").toString();
        if (!active && m_bridge)
            m_bridge->stopWifiPhoneMic();
        emit phoneMicStateChanged(active, err);
        return;
    }

    if (type == QLatin1String("handoff.url")) {
        const QString url = obj.value("url").toString().trimmed();
        const QString title = obj.value("title").toString().trimmed();
        if (!url.isEmpty())
            emit phoneHandoffReceived(url, title);
        return;
    }

    if (type == QLatin1String("auth.challenge_resp")) {
        const QString nonce = obj.value("nonce").toString();
        const bool ok = obj.value("ok").toBool(false);
        // Always use server-stored purpose/command — never trust client-supplied fields.
        const QString purpose = m_pendingAuthPurpose;
        const QString command = m_pendingAuthCommand;
        const qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
        const bool validNonce = !m_pendingAuthNonce.isEmpty()
            && constantTimeEqualStr(nonce, m_pendingAuthNonce)
            && nowMs <= m_pendingAuthExpiresAtMs;
        if (validNonce) {
            m_pendingAuthNonce.clear();
            m_pendingAuthPurpose.clear();
            m_pendingAuthCommand.clear();
        }
        const bool verified = ok && validNonce;
        const QString err = verified ? QString() : (validNonce ? obj.value("error").toString(QStringLiteral("Biometric denied"))
                                                               : QStringLiteral("Challenge expired or invalid"));
        emit phoneBiometricChallengeVerified(purpose, command, verified, err);
        return;
    }

    if (type == QLatin1String("share.url")) {
        const QString url = obj.value("url").toString();
        if (m_bridge)
            m_bridge->openSafeUrl(url);
        emit activityLogged(tr("Opened link from device: %1").arg(url), false);
        return;
    }

    if (type == QLatin1String("find.laptop")) {
        if (m_bridge)
            m_bridge->ringLaptop();
        emit activityLogged(tr("Find My Laptop pinged from %1").arg(client->deviceName), false);
        return;
    }

    if (type == QLatin1String("notification.push")) {
        const QVariantMap map = obj.toVariantMap();
        if (m_bridge) {
            m_bridge->showDesktopNotification(
                obj.value("app").toString(),
                obj.value("title").toString(),
                obj.value("text").toString());
        }
        emit phoneNotificationReceived(map);
        return;
    }

    if (type == QLatin1String("notification.clear")) {
        emit phoneNotificationRemoved(obj.value("key").toString());
        return;
    }

    if (type == QLatin1String("call.event")) {
        const QString state = obj.value("state").toString();
        QString caller = obj.value("displayName").toString(obj.value("number").toString()).trimmed();
        if (caller.isEmpty() && m_callBridge && !m_callBridge->hfpCaller().isEmpty())
            caller = m_callBridge->hfpCaller();
        if (state == QLatin1String("idle")) {
            m_callState.clear();
            m_callCaller.clear();
            m_callMuted = false;
            m_callStartedAtMs = 0;
        } else {
            m_callState = state;
            if (state == QLatin1String("offhook") && m_callStartedAtMs == 0)
                m_callStartedAtMs = QDateTime::currentMSecsSinceEpoch();
            if (!caller.isEmpty())
                m_callCaller = caller;
        }
        if (obj.contains("muted"))
            m_callMuted = obj.value("muted").toBool();
        QVariantMap map = obj.toVariantMap();
        if (m_callStartedAtMs > 0)
            map.insert("callStartedAt", m_callStartedAtMs);
        if (!m_callCaller.isEmpty() && map.value("displayName").toString().isEmpty())
            map.insert("displayName", m_callCaller);
        emit phoneCallEventReceived(map);
        writePhoneUnlockStateFile();
        if (m_bridge) {
            if (state == QLatin1String("ringing")) {
                m_bridge->pauseMediaForCall();
                m_bridge->startCallRing();
                m_bridge->showIncomingCallNotification(m_callCaller, [this](const QString &action) {
                    sendCallAction(action);
                });
            } else if (state == QLatin1String("offhook")) {
                m_bridge->pauseMediaForCall();
                m_bridge->stopCallRing();
            } else {
                m_bridge->stopCallRing();
                m_bridge->resumeMediaAfterCall();
            }
        }
        if (m_callBridge) {
            if (state == QLatin1String("offhook"))
                m_callBridge->ensureAudioBridgeForActiveCall();
            else if (state == QLatin1String("idle"))
                m_callBridge->stopCallAudioBridge();
        }
        return;
    }

    if (type == QLatin1String("call.action_result")) {
        const bool ok = obj.value("ok").toBool();
        const QString action = obj.value("action").toString();
        const QString msg = obj.value("message").toString();
        if (m_bridge && (action == QLatin1String("answer") || action == QLatin1String("decline") || action == QLatin1String("end")))
            m_bridge->stopCallRing();
        if (ok) {
            if (action == QLatin1String("answer") || action == QLatin1String("dial")) {
                m_callState = QStringLiteral("offhook");
                if (m_callStartedAtMs == 0)
                    m_callStartedAtMs = QDateTime::currentMSecsSinceEpoch();
                if (m_bridge)
                    m_bridge->pauseMediaForCall();
                if (m_callBridge)
                    m_callBridge->ensureAudioBridgeForActiveCall();
            } else if (action == QLatin1String("decline") || action == QLatin1String("end")) {
                m_callState.clear();
                m_callCaller.clear();
                m_callMuted = false;
                m_callStartedAtMs = 0;
                if (m_bridge)
                    m_bridge->resumeMediaAfterCall();
                if (m_callBridge)
                    m_callBridge->stopCallAudioBridge();
            }
            if (obj.contains("muted"))
                m_callMuted = obj.value("muted").toBool();
            writePhoneUnlockStateFile();
        } else if (m_bridge && !msg.isEmpty()) {
            m_bridge->showDesktopNotification(QStringLiteral("Phone Call"), tr("Unable to %1 call").arg(action), msg);
        }
        emit activityLogged(ok ? (msg.isEmpty() ? tr("Sent call action: %1").arg(action) : msg)
                               : (msg.isEmpty() ? tr("Call action failed: %1").arg(action) : msg),
                            !ok);
        QVariantMap map = obj.toVariantMap();
        if (m_callStartedAtMs > 0)
            map.insert("callStartedAt", m_callStartedAtMs);
        if (ok && !map.contains("state")) {
            if (action == QLatin1String("answer") || action == QLatin1String("dial"))
                map.insert("state", QStringLiteral("offhook"));
            else if (action == QLatin1String("decline") || action == QLatin1String("end"))
                map.insert("state", QStringLiteral("idle"));
        }
        if (map.contains("state") || map.contains("muted") || map.contains("speaker"))
            emit phoneCallEventReceived(map);
        return;
    }

    if (type == QLatin1String("fs.stat_resp") || type == QLatin1String("fs.read_resp")
        || type == QLatin1String("fs.write_resp") || type == QLatin1String("fs.op_resp")) {
        completeFsRpcIfMatched(obj);
        return;
    }

    if (type == QLatin1String("fs.list_resp")) {
        if (completeFsRpcIfMatched(obj))
            return;
        const QString path = obj.value("path").toString();
        const QVariantList entries = obj.value("entries").toArray().toVariantList();
        emit phoneFilesLockChanged(false, QString());
        emit phoneDirReceived(path, entries);
        return;
    }

    if (type == QLatin1String("fs.locked")) {
        QJsonObject lockedObj = obj;
        lockedObj.insert(QStringLiteral("ok"), false);
        lockedObj.insert(QStringLiteral("locked"), true);
        if (completeFsRpcIfMatched(lockedObj))
            return;
        emit phoneFilesLockChanged(true, obj.value("error").toString());
        return;
    }

    if (type == QLatin1String("fs.unlock_resp")) {
        if (obj.value("ok").toBool())
            emit phoneFilesLockChanged(false, QString());
        else
            emit phoneFilesLockChanged(true, obj.value("error").toString(tr("Incorrect phone file password")));
        return;
    }

    if (type == QLatin1String("sms.threads_resp")) {
        emit phoneSmsThreadsReceived(obj.value("threads").toArray().toVariantList());
        return;
    }

    if (type == QLatin1String("sms.messages_resp")) {
        emit phoneSmsMessagesReceived(obj.value("threadId").toString(),
                                      obj.value("messages").toArray().toVariantList());
        return;
    }

    if (type == QLatin1String("contacts.list_resp")) {
        m_cachedContacts = obj.value("contacts").toArray().toVariantList();
        writePhoneUnlockStateFile();
        emit phoneContactsReceived(m_cachedContacts);
        return;
    }

    if (type == QLatin1String("events.list_resp")) {
        emit phoneEventsReceived(obj.value("events").toArray().toVariantList());
        return;
    }

    if (type == QLatin1String("camera.frame")) {
        const QByteArray jpeg = QByteArray::fromBase64(obj.value("jpegBase64").toString().toLatin1());
        if (!jpeg.isEmpty())
            emit phoneCameraFrameReceived(jpeg);
        return;
    }

    if (type == QLatin1String("camera.locked")) {
        emit phoneCameraLockChanged(true, obj.value("hasPassword").toBool(false), obj.value("error").toString());
        return;
    }

    if (type == QLatin1String("camera.unlock_resp")) {
        if (obj.value("ok").toBool())
            emit phoneCameraLockChanged(false, false, QString());
        else
            emit phoneCameraLockChanged(true, obj.value("hasPassword").toBool(false),
                                        obj.value("error").toString(tr("Webcam verification failed")));
        return;
    }

    if (type == QLatin1String("file.offer")) {
        const QString id = obj.value("id").toString();
        const QString name = obj.value("name").toString();
        const qint64 size = obj.value("size").toVariant().toLongLong();
        if (id.isEmpty() || size < 0 || size > kMaxWebUploadBytes
            || m_incomingTransfers.contains(id)
            || m_incomingTransfers.size() >= kMaxIncomingTransfers) {
            sendJson(client->socket, QJsonObject{{"type", "file.ack"}, {"id", id}, {"ok", false}});
            return;
        }

        const QString target = uniqueTargetPath(m_config.downloadDir, name);
        const int fd = ::open(QFile::encodeName(target).constData(),
                              O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0600);
        if (fd < 0) {
            sendJson(client->socket, QJsonObject{{"type", "file.ack"}, {"id", id}, {"ok", false}});
            return;
        }
        auto *t = new IncomingTransfer();
        t->id = id;
        t->owner = client;
        t->fileName = QFileInfo(target).fileName();
        t->targetPath = target;
        t->totalBytes = size;
        t->file = std::make_unique<QFile>();
        if (!t->file->open(fd, QIODevice::WriteOnly, QFileDevice::AutoCloseHandle)) {
            ::close(fd);
            ::unlink(QFile::encodeName(target).constData());
            delete t;
            sendJson(client->socket, QJsonObject{{"type", "file.ack"}, {"id", id}, {"ok", false}});
            return;
        }
        t->locker = std::make_unique<QEventLoopLocker>();
        m_incomingTransfers.insert(id, t);
        sendJson(client->socket, QJsonObject{{"type", "file.ack"}, {"id", id}, {"ok", true}});
        emit fileTransferProgress(t->fileName, 0.0);
        return;
    }

    if (type == QLatin1String("file.chunk")) {
        const QString id = obj.value("id").toString();
        IncomingTransfer *t = m_incomingTransfers.value(id);
        if (!t || !t->file || t->owner != client)
            return;
        const QByteArray raw = QByteArray::fromBase64(obj.value("dataBase64").toString().toLatin1());
        if (t->receivedBytes + raw.size() > kMaxWebUploadBytes
            || (t->totalBytes > 0 && t->receivedBytes + raw.size() > t->totalBytes)) {
            m_incomingTransfers.remove(id);
            t->file->close();
            if (!t->targetPath.isEmpty())
                ::unlink(QFile::encodeName(t->targetPath).constData());
            delete t;
            return;
        }
        if (t->file->write(raw) != raw.size()) {
            m_incomingTransfers.remove(id);
            t->file->close();
            if (!t->targetPath.isEmpty())
                ::unlink(QFile::encodeName(t->targetPath).constData());
            delete t;
            return;
        }
        t->receivedBytes += raw.size();
        const double pct = t->totalBytes > 0
            ? qBound(0.0, static_cast<double>(t->receivedBytes) / t->totalBytes, 1.0)
            : 1.0;
        emit fileTransferProgress(t->fileName, pct);
        return;
    }

    if (type == QLatin1String("file.cancel")) {
        const QString id = obj.value("id").toString();
        IncomingTransfer *t = m_incomingTransfers.value(id);
        if (!t || t->owner != client)
            return;
        m_incomingTransfers.remove(id);
        if (t->file)
            t->file->close();
        if (!t->targetPath.isEmpty())
            ::unlink(QFile::encodeName(t->targetPath).constData());
        delete t;
        return;
    }

    if (type == QLatin1String("file.complete")) {
        const QString id = obj.value("id").toString();
        IncomingTransfer *t = m_incomingTransfers.value(id);
        if (!t || t->owner != client)
            return;
        m_incomingTransfers.remove(id);
        if (t->file)
            t->file->close();
        emit fileTransferProgress(t->fileName, 1.0);
        emit activityLogged(tr("Saved file from device: %1").arg(t->targetPath), false);
        delete t;
        return;
    }

    if (type == QLatin1String("watch.telemetry") && client->isWatch) {
        m_watchBattery = obj.value("battery").toInt(m_watchBattery);
        m_watchCharging = obj.value("charging").toBool(m_watchCharging);
        if (obj.contains("wifi"))
            m_watchWifi = obj.value("wifi").toString();
        if (obj.contains("bridgeEnabled")) {
            const bool nextBridge = obj.value("bridgeEnabled").toBool(true);
            if (!nextBridge && m_watchBridgeEnabled && m_input)
                m_input->releaseAllKeys();
            m_watchBridgeEnabled = nextBridge;
        }
        emit watchTelemetryUpdated(obj.toVariantMap());
        pushWatchStatusToPhone();
        return;
    }

    if (type == QLatin1String("watch.screen_frame") && client->isWatch) {
        const QString b64 = obj.value("jpegBase64").toString();
        const QByteArray jpeg = QByteArray::fromBase64(b64.toLatin1());
        if (!jpeg.isEmpty()) {
            if (m_laptopWatchingScreen)
                emit watchScreenFrameReceived(jpeg);
            if (m_phoneWatchingScreen && m_activeClient && m_activeClient->socket) {
                sendJson(m_activeClient->socket, QJsonObject{
                    {"type", "watch.screen_frame"},
                    {"jpegBase64", b64},
                    {"width", obj.value("width").toInt(360)},
                    {"height", obj.value("height").toInt(640)},
                });
            }
        }
        return;
    }

    if (type == QLatin1String("watch.screen_status") && client->isWatch) {
        const bool active = obj.value("active").toBool(false);
        const QString err = obj.value("error").toString();
        emit watchScreenStatusChanged(active, err);
        if (m_activeClient && m_activeClient->socket) {
            sendJson(m_activeClient->socket, QJsonObject{
                {"type", "watch.screen_status"},
                {"active", active},
                {"error", err},
            });
        }
        return;
    }

    if (type == QLatin1String("watch.voice_prompt") && client->isWatch) {
        const QByteArray wav = QByteArray::fromBase64(obj.value("wavBase64").toString().toLatin1());
        const bool enrollOnly = obj.value("enrollOnly").toBool(false);
        if (!wav.isEmpty())
            emit watchVoicePromptReceived(wav, enrollOnly);
        return;
    }

    // Everything below is privileged laptop control and requires valid PAM session token.
    if (type.startsWith("pty.") || type.startsWith("input.") || type.startsWith("system.")
        || type.startsWith("screen.") || type.startsWith("omarchy.") || type.startsWith("media.")
        || type.startsWith("midi.") || type.startsWith("watch.")
        || type == QLatin1String("herdr.sessions_req")
        || type == QLatin1String("clipboard.history_req")) {
        const QString token = obj.value("authToken").toString(client->authToken);
        if (!m_pamAuth || !m_pamAuth->validateTokenForDevice(token, client->deviceId)) {
            sendJson(client->socket, QJsonObject{
                {"type", "auth.required"},
                {"reason", "Laptop password authentication required"},
            });
            return;
        }
        handlePrivilegedPacket(client, type, obj);
    }
}

void NetworkServer::handlePrivilegedPacket(ClientState *client, const QString &type, const QJsonObject &obj) {
    if (type == QLatin1String("herdr.sessions_req")) {
        sendJson(client->socket, buildHerdrSessionsResponse(findHerdrExecutable()));
        return;
    }

    if (type == QLatin1String("pty.open")) {
        const QString sid = obj.value("sessionId").toString(QStringLiteral("default"));
        const int cols = obj.value("cols").toInt(80);
        const int rows = obj.value("rows").toInt(24);
        const QString requestedMode = obj.value("mode").toString(QStringLiteral("shell"));
        const QString requestedHerdrSession = obj.value("herdrSession").toString().trimmed();

        const QString herdrExe = findHerdrExecutable();
        const bool herdrAvailable = !herdrExe.isEmpty();
        const bool useHerdr = herdrAvailable && (requestedMode == QLatin1String("herdr") || requestedMode == QLatin1String("auto"));

        QString usedMode = QStringLiteral("shell");
        QString usedHerdrSession;
        QString program;
        QStringList args;
        if (useHerdr) {
            usedMode = QStringLiteral("herdr");
            if (isValidHerdrSessionName(requestedHerdrSession)) {
                usedHerdrSession = requestedHerdrSession;
            } else {
                const QList<HerdrSessionInfo> sessions = queryHerdrSessions(herdrExe);
                usedHerdrSession = sessions.isEmpty() ? QStringLiteral("default") : sessions.first().name;
            }
            program = herdrExe;
            if (usedHerdrSession != QLatin1String("default"))
                args << QStringLiteral("--session") << usedHerdrSession;
        }

        if (auto *existing = client->ptys.take(sid)) {
            existing->stop();
            existing->deleteLater();
        }
        auto *pty = new PtySession(sid, this);
        QPointer<QSslSocket> sockGuard(client->socket);
        connect(pty, &PtySession::outputReady, this, [this, sockGuard](const QString &id, const QByteArray &data) {
            if (!sockGuard)
                return;
            sendJson(sockGuard.data(), QJsonObject{
                {"type", "pty.output"},
                {"sessionId", id},
                {"dataBase64", QString::fromLatin1(data.toBase64())},
            });
        });
        connect(pty, &PtySession::exited, this, [this, sockGuard](const QString &id, int code) {
            if (!sockGuard)
                return;
            if (ClientState *c = m_clients.value(sockGuard.data())) {
                if (auto *p = c->ptys.take(id))
                    p->deleteLater();
            }
            sendJson(sockGuard.data(), QJsonObject{
                {"type", "pty.exited"},
                {"sessionId", id},
                {"exitCode", code},
            });
        });

        if (pty->start(cols, rows, QString(), program, args)) {
            client->ptys.insert(sid, pty);
            sendJson(client->socket, QJsonObject{
                {"type", "pty.opened"},
                {"sessionId", sid},
                {"mode", usedMode},
                {"herdrSession", usedHerdrSession},
                {"herdrAvailable", herdrAvailable},
            });
            if (herdrAvailable)
                sendJson(client->socket, buildHerdrSessionsResponse(herdrExe));
            emit activityLogged(tr("Opened remote terminal session for %1").arg(client->deviceName), false);
        } else {
            pty->deleteLater();
            sendJson(client->socket, QJsonObject{{"type", "pty.error"}, {"error", "Failed to start PTY"}});
        }
        return;
    }

    if (type == QLatin1String("pty.input")) {
        const QString sid = obj.value("sessionId").toString(QStringLiteral("default"));
        if (PtySession *pty = client->ptys.value(sid))
            pty->writeInput(QByteArray::fromBase64(obj.value("dataBase64").toString().toLatin1()));
        return;
    }

    if (type == QLatin1String("pty.resize")) {
        const QString sid = obj.value("sessionId").toString(QStringLiteral("default"));
        if (PtySession *pty = client->ptys.value(sid))
            pty->resize(obj.value("cols").toInt(80), obj.value("rows").toInt(24));
        return;
    }

    if (type == QLatin1String("pty.close")) {
        const QString sid = obj.value("sessionId").toString(QStringLiteral("default"));
        if (PtySession *pty = client->ptys.take(sid)) {
            pty->stop();
            pty->deleteLater();
        }
        return;
    }

    if (type == QLatin1String("input.mouse_move") && m_input) {
        m_input->movePointer(obj.value("dx").toDouble(), obj.value("dy").toDouble());
        return;
    }
    if (type == QLatin1String("input.mouse_click") && m_input) {
        m_input->clickButton(obj.value("button").toString("left"),
                             obj.value("down").toBool(true),
                             obj.value("up").toBool(true));
        return;
    }
    if (type == QLatin1String("input.scroll") && m_input) {
        m_input->scroll(obj.value("dx").toDouble(), obj.value("dy").toDouble());
        return;
    }
    if (type == QLatin1String("input.text") && m_input) {
        m_input->sendText(obj.value("text").toString());
        return;
    }
    if (type == QLatin1String("input.key") && m_input) {
        QStringList mods;
        for (const QJsonValue &v : obj.value("modifiers").toArray())
            mods << v.toString();
        m_input->sendKey(obj.value("key").toString(), mods);
        return;
    }
    if (type == QLatin1String("input.raw_key") && m_input) {
        const uint32_t evdev = static_cast<uint32_t>(obj.value("evdev").toInt(0));
        const bool pressed = obj.value("pressed").toBool(false);
        m_input->sendRawKey(evdev, pressed);
        return;
    }

    if (type == QLatin1String("watch.screen_stream")) {
        m_phoneWatchingScreen = obj.value("active").toBool(false);
        updateWatchScreenStream(obj.value("fps").toInt(10), obj.value("quality").toInt(55));
        return;
    }
    if (type == QLatin1String("watch.tap")) {
        sendWatchTap(obj.value("normX").toDouble(0.5), obj.value("normY").toDouble(0.5));
        return;
    }
    if (type == QLatin1String("watch.swipe")) {
        sendWatchSwipe(obj.value("startX").toDouble(0.5), obj.value("startY").toDouble(0.8),
                       obj.value("endX").toDouble(0.5), obj.value("endY").toDouble(0.2),
                       obj.value("durationMs").toInt(220));
        return;
    }
    if (type == QLatin1String("watch.action")) {
        sendWatchAction(obj.value("action").toString());
        return;
    }
    if (type == QLatin1String("watch.text")) {
        sendWatchText(obj.value("text").toString());
        return;
    }
    if (type == QLatin1String("watch.bridge_set")) {
        setWatchBridgeEnabled(obj.value("enabled").toBool(true));
        return;
    }
    if (type == QLatin1String("watch.ring")) {
        ringWatch(obj.value("active").toBool(true));
        return;
    }
    if (type == QLatin1String("watch.status_req")) {
        pushWatchStatusToPhone();
        return;
    }
    if (type == QLatin1String("watch.voice_prompt")) {
        const QByteArray wav = QByteArray::fromBase64(obj.value("wavBase64").toString().toLatin1());
        const bool enrollOnly = obj.value("enrollOnly").toBool(false);
        if (!wav.isEmpty())
            emit watchVoicePromptReceived(wav, enrollOnly);
        return;
    }
    if (type == QLatin1String("watch.voice_record")) {
        sendWatchVoiceRecord(obj.value("active").toBool(true), obj.value("enrollOnly").toBool(false));
        return;
    }

    if (type == QLatin1String("midi.event")) {
        if (!m_midi || !m_midi->isAvailable())
            return;
        const QString kind = obj.value("kind").toString();
        const int ch = obj.value("channel").toInt(0);
        const int d1 = obj.value("data1").toInt(60);
        const int d2 = obj.value("data2").toInt(100);
        if (kind == QLatin1String("note_on"))
            m_midi->sendNoteOn(ch, d1, d2);
        else if (kind == QLatin1String("note_off"))
            m_midi->sendNoteOff(ch, d1);
        else if (kind == QLatin1String("cc"))
            m_midi->sendControlChange(ch, d1, d2);
        else if (kind == QLatin1String("pc"))
            m_midi->sendProgramChange(ch, d1);
        return;
    }

    if (!m_bridge)
        return;

    if (type == QLatin1String("screen.stream")) {
        const bool active = obj.value("active").toBool();
        if (!active) {
            m_bridge->stopLiveScreen();
            sendJson(client->socket, QJsonObject{{"type", "screen.status"}, {"active", false}});
            return;
        }
        if (!m_allowLiveScreen) {
            sendJson(client->socket, QJsonObject{
                {"type", "screen.status"},
                {"active", false},
                {"error", "Live screen streaming is disabled in Omalexy desktop settings"},
            });
            return;
        }
        const QString monitor = obj.value("monitor").toString();
        const double scale = obj.value("scale").toDouble(0.45);
        const int quality = obj.value("quality").toInt(62);
        const int fps = obj.value("fps").toInt(8);
        QPointer<QSslSocket> sockGuard(client->socket);
        m_bridge->startLiveScreen(monitor, scale, quality, fps,
            [this, sockGuard](const QByteArray &jpeg, const QString &mon) {
                if (!sockGuard)
                    return;
                sendJson(sockGuard.data(), QJsonObject{
                    {"type", "screen.frame"},
                    {"monitor", mon},
                    {"jpegBase64", QString::fromLatin1(jpeg.toBase64())},
                });
            });
        sendJson(client->socket, QJsonObject{{"type", "screen.status"}, {"active", true}});
        emit activityLogged(tr("Started live laptop screen stream to %1").arg(client->deviceName), false);
        return;
    }

    if (type == QLatin1String("screen.tap") && m_input) {
        double dx = 0.5;
        double dy = 0.5;
        m_bridge->resolveMonitorExtent(obj.value("monitor").toString(),
                                       obj.value("normX").toDouble(0.5),
                                       obj.value("normY").toDouble(0.5),
                                       &dx, &dy);
        m_input->movePointerAbsolute(dx, dy);
        if (!obj.value("moveOnly").toBool(false)) {
            const QString btn = obj.value("button").toString("left");
            m_input->clickButton(btn, true, true);
            if (obj.value("doubleTap").toBool(false))
                m_input->clickButton(btn, true, true);
        }
        return;
    }

    if (type == QLatin1String("omarchy.menu_list")) {
        if (!m_allowOmarchyMenu) {
            sendJson(client->socket, QJsonObject{
                {"type", "omarchy.menu_resp"},
                {"ok", false},
                {"error", "Omarchy Menu access is disabled on laptop"},
            });
            return;
        }
        const QString parentId = obj.value("parent").toString(QStringLiteral("root"));
        const QString query = obj.value("query").toString();
        const QVariantList items = m_bridge->omarchyMenuItems(parentId, query);
        QJsonArray arr;
        for (const QVariant &v : items)
            arr.append(QJsonObject::fromVariantMap(v.toMap()));
        sendJson(client->socket, QJsonObject{
            {"type", "omarchy.menu_resp"},
            {"ok", true},
            {"parent", parentId},
            {"query", query},
            {"items", arr},
        });
        return;
    }

    if (type == QLatin1String("omarchy.menu_exec")) {
        if (!m_allowOmarchyMenu) {
            sendJson(client->socket, QJsonObject{
                {"type", "omarchy.menu_exec_resp"},
                {"ok", false},
                {"error", "Omarchy Menu access is disabled on laptop"},
            });
            return;
        }
        const QString itemId = obj.value("id").toString();
        QString label;
        QString terminalCmd;
        QString err;
        if (!m_bridge->resolveOmarchyMenuAction(itemId, &label, &terminalCmd, &err)) {
            sendJson(client->socket, QJsonObject{
                {"type", "omarchy.menu_exec_resp"},
                {"ok", false},
                {"label", label},
                {"error", err},
            });
            return;
        }

        if (!terminalCmd.isEmpty()) {
            const QString sid = QStringLiteral("omarchy");
            if (auto *existing = client->ptys.take(sid)) {
                existing->stop();
                existing->deleteLater();
            }
            auto *pty = new PtySession(sid, this);
            QPointer<QSslSocket> sockGuard(client->socket);
            connect(pty, &PtySession::outputReady, this, [this, sockGuard](const QString &id, const QByteArray &data) {
                if (!sockGuard)
                    return;
                sendJson(sockGuard.data(), QJsonObject{
                    {"type", "pty.output"},
                    {"sessionId", id},
                    {"dataBase64", QString::fromLatin1(data.toBase64())},
                });
            });
            connect(pty, &PtySession::exited, this, [this, sockGuard](const QString &id, int code) {
                if (!sockGuard)
                    return;
                if (ClientState *c = m_clients.value(sockGuard.data())) {
                    if (auto *p = c->ptys.take(id))
                        p->deleteLater();
                }
                sendJson(sockGuard.data(), QJsonObject{
                    {"type", "pty.exited"},
                    {"sessionId", id},
                    {"exitCode", code},
                });
            });
            if (pty->start(84, 24)) {
                client->ptys.insert(sid, pty);
                pty->writeInput((terminalCmd + QStringLiteral("\n")).toUtf8());
                sendJson(client->socket, QJsonObject{
                    {"type", "omarchy.term_started"},
                    {"sessionId", sid},
                    {"title", label},
                    {"command", terminalCmd},
                });
                sendJson(client->socket, QJsonObject{
                    {"type", "omarchy.menu_exec_resp"},
                    {"ok", true},
                    {"label", label},
                    {"terminal", true},
                });
                emit activityLogged(tr("Omarchy Menu: %1").arg(label), false);
            } else {
                pty->deleteLater();
                sendJson(client->socket, QJsonObject{
                    {"type", "omarchy.menu_exec_resp"},
                    {"ok", false},
                    {"label", label},
                    {"error", "Failed to open terminal preview session"},
                });
            }
            return;
        }

        const bool ok = m_bridge->execOmarchyMenuItem(itemId, &label, &err);
        sendJson(client->socket, QJsonObject{
            {"type", "omarchy.menu_exec_resp"},
            {"ok", ok},
            {"label", label},
            {"error", err},
        });
        return;
    }

    if (type == QLatin1String("omarchy.menu_laptop")) {
        if (!m_allowOmarchyMenu)
            return;
        m_bridge->triggerOmarchyMenuOnLaptop(
            obj.value("verb").toString(QStringLiteral("toggle")),
            obj.value("route").toString(QStringLiteral("root")));
        return;
    }

    if (type == QLatin1String("system.stats_req")) {
        const bool midiAvailable = m_midi ? m_midi->isAvailable() : false;
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge, midiAvailable]() {
            QJsonObject resp;
            if (bridge)
                resp = QJsonObject::fromVariantMap(bridge->readSystemStats());
            resp.insert("type", "system.stats");
            resp.insert("midiAvailable", midiAvailable);
            return resp;
        });
    } else if (type == QLatin1String("media.state_req")) {
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge]() {
            QJsonObject resp;
            if (bridge)
                resp = QJsonObject::fromVariantMap(bridge->readMediaState());
            resp.insert("type", "media.state");
            return resp;
        });
    } else if (type == QLatin1String("system.volume")) {
        if (obj.value("muteToggle").toBool())
            m_bridge->toggleMute();
        else
            m_bridge->setVolume(obj.value("percent").toInt(50));
    } else if (type == QLatin1String("system.brightness")) {
        m_bridge->setBrightness(obj.value("percent").toInt(50));
    } else if (type == QLatin1String("system.media")) {
        const QString act = obj.value("action").toString();
        const qint64 positionMs = obj.value("positionMs").toInteger(0);
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge, act, positionMs]() {
            QJsonObject st;
            if (bridge) {
                if (act == QLatin1String("seek_to"))
                    bridge->seekMediaTo(positionMs);
                else
                    bridge->mediaAction(act);
                st = QJsonObject::fromVariantMap(bridge->readMediaState());
            }
            st.insert("type", "media.state");
            return st;
        });
    } else if (type == QLatin1String("system.workspace")) {
        const int id = obj.value("id").toInt(1);
        const bool midiAvailable = m_midi ? m_midi->isAvailable() : false;
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge, id, midiAvailable]() {
            QJsonObject resp;
            if (bridge) {
                bridge->switchWorkspace(id);
                resp = QJsonObject::fromVariantMap(bridge->readSystemStats());
            }
            resp.insert("type", "system.stats");
            resp.insert("midiAvailable", midiAvailable);
            return resp;
        });
    } else if (type == QLatin1String("system.window_focus")) {
        const QString address = obj.value("address").toString();
        const bool midiAvailable = m_midi ? m_midi->isAvailable() : false;
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge, address, midiAvailable]() {
            QJsonObject resp;
            if (bridge) {
                bridge->focusWindow(address);
                resp = QJsonObject::fromVariantMap(bridge->readSystemStats());
            }
            resp.insert("type", "system.stats");
            resp.insert("midiAvailable", midiAvailable);
            return resp;
        });
    } else if (type == QLatin1String("system.window_move")) {
        const QString address = obj.value("address").toString();
        const int workspaceId = obj.value("workspaceId").toInt(1);
        const bool midiAvailable = m_midi ? m_midi->isAvailable() : false;
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge, address, workspaceId, midiAvailable]() {
            QJsonObject resp;
            if (bridge) {
                bridge->moveWindowToWorkspace(address, workspaceId);
                resp = QJsonObject::fromVariantMap(bridge->readSystemStats());
            }
            resp.insert("type", "system.stats");
            resp.insert("midiAvailable", midiAvailable);
            return resp;
        });
    } else if (type == QLatin1String("system.window_action")) {
        const QString targetAddr = obj.value("address").toString();
        const QString action = obj.value("action").toString();
        const bool midiAvailable = m_midi ? m_midi->isAvailable() : false;
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge, targetAddr, action, midiAvailable]() {
            QJsonObject resp;
            if (bridge) {
                if (!targetAddr.isEmpty())
                    bridge->focusWindow(targetAddr);
                bridge->windowAction(action);
                resp = QJsonObject::fromVariantMap(bridge->readSystemStats());
            }
            resp.insert("type", "system.stats");
            resp.insert("midiAvailable", midiAvailable);
            return resp;
        });
    } else if (type == QLatin1String("system.quick_toggle")) {
        const QString toggleId = obj.value("id").toString();
        const bool midiAvailable = m_midi ? m_midi->isAvailable() : false;
        DesktopBridge *bridge = m_bridge;
        sendJsonOffThread(client->socket, [bridge, toggleId, midiAvailable]() {
            QJsonObject resp;
            if (bridge) {
                bridge->quickToggle(toggleId);
                resp = QJsonObject::fromVariantMap(bridge->readSystemStats());
            }
            resp.insert("type", "system.stats");
            resp.insert("midiAvailable", midiAvailable);
            return resp;
        });
    } else if (type == QLatin1String("system.power")) {
        m_bridge->powerAction(obj.value("action").toString());
    } else if (type == QLatin1String("system.launch_app")) {
        m_bridge->launchDesktopApp(obj.value("id").toString());
    } else if (type == QLatin1String("clipboard.history_req")) {
        const QStringList items = m_bridge->readClipboardHistory(12);
        QJsonArray arr;
        for (const QString &it : items)
            arr.append(it);
        sendJson(client->socket, QJsonObject{
            {"type", "clipboard.history_resp"},
            {"items", arr},
        });
    } else if (type == QLatin1String("system.lock")) {
        m_bridge->lockScreen();
    } else if (type == QLatin1String("system.unlock_screen")) {
        const QString password = obj.value("password").toString();
        if (m_pamAuth && !password.isEmpty()) {
            QPointer<QSslSocket> sockGuard(client->socket);
            m_pamAuth->verifyAndCreateSession(
                client->deviceId, client->deviceName, password,
                [this, sockGuard, password](bool ok, const QString &, const QString &err) {
                    if (!sockGuard)
                        return;
                    if (ok && m_bridge) {
                        m_bridge->unlockScreenWithPassword(password);
                        emit activityLogged(tr("Unlocked laptop screen from %1").arg(
                            m_clients.value(sockGuard.data()) ? m_clients.value(sockGuard.data())->deviceName : QStringLiteral("device")), false);
                    }
                    sendJson(sockGuard.data(), QJsonObject{
                        {"type", "system.unlock_screen_resp"},
                        {"ok", ok},
                        {"error", err},
                    });
                });
        }
    } else if (type == QLatin1String("system.screenshot")) {
        QPointer<QSslSocket> sockGuard(client->socket);
        m_bridge->captureScreenshot([this, sockGuard](bool ok, const QByteArray &png, const QString &err) {
            if (!sockGuard)
                return;
            sendJson(sockGuard.data(), QJsonObject{
                {"type", "system.screenshot_resp"},
                {"ok", ok},
                {"pngBase64", ok ? QString::fromLatin1(png.toBase64()) : QString()},
                {"error", err},
            });
        });
    } else if (type == QLatin1String("system.sidecar")) {
        const bool active = obj.value("active").toBool(false);
        if (active) {
            const int w = obj.value("width").toInt(1600);
            const int h = obj.value("height").toInt(1000);
            const double sc = obj.value("scale").toDouble(1.0);
            const bool ok = m_bridge->startSidecar(w, h, sc);
            sendJson(client->socket, QJsonObject{
                {"type", "system.sidecar_resp"},
                {"active", ok},
                {"monitor", ok ? m_bridge->sidecarMonitor() : QString()},
            });
        } else {
            m_bridge->stopSidecar();
            sendJson(client->socket, QJsonObject{
                {"type", "system.sidecar_resp"},
                {"active", false},
            });
        }
    } else if (type == QLatin1String("system.commands_req")) {
        QJsonArray arr;
        for (const QVariant &v : m_bridge->customCommands())
            arr.append(QJsonObject::fromVariantMap(v.toMap()));
        sendJson(client->socket, QJsonObject{{"type", "system.commands"}, {"commands", arr}});
    } else if (type == QLatin1String("system.command_run")) {
        QString err;
        const bool ok = m_bridge->runCustomCommand(obj.value("id").toString(), &err);
        sendJson(client->socket, QJsonObject{{"type", "system.command_resp"}, {"ok", ok}, {"error", err}});
    }
}

void NetworkServer::sendClipboard(const QString &text) {
    sendJsonToActive(QJsonObject{{"type", "clipboard.push"}, {"text", text}});
}

void NetworkServer::sendClipboardImage(const QByteArray &pngBytes, const QString &hashHex) {
    if (pngBytes.isEmpty())
        return;
    sendJsonToActive(QJsonObject{
        {"type", "clipboard.image"},
        {"mime", QStringLiteral("image/png")},
        {"hash", hashHex},
        {"dataBase64", QString::fromLatin1(pngBytes.toBase64())},
    });
}

void NetworkServer::sendDndState(bool enabled) {
    sendJsonToActive(QJsonObject{{"type", "dnd.sync"}, {"enabled", enabled}});
}

void NetworkServer::toggleWifiMic(bool active) {
    sendJsonToActive(QJsonObject{
        {"type", "audio.mic_control"},
        {"active", active},
        {"sampleRate", 48000},
        {"channels", 1},
    });
}

void NetworkServer::sendUrl(const QString &url) {
    sendJsonToActive(QJsonObject{{"type", "share.url"}, {"url", url}});
}

void NetworkServer::sendLaptopHandoff(const QString &url, const QString &title) {
    const QString cleanUrl = url.trimmed();
    if (!cleanUrl.startsWith(QLatin1String("http://")) && !cleanUrl.startsWith(QLatin1String("https://")))
        return;
    sendJsonToActive(QJsonObject{
        {"type", "handoff.laptop_tab"},
        {"url", cleanUrl},
        {"title", title.trimmed().left(160)},
    });
}

void NetworkServer::ringPhone(bool start) {
    sendJsonToActive(QJsonObject{{"type", "find.phone"}, {"active", start}});
}

void NetworkServer::sendFiles(const QStringList &paths) {
    for (const QString &p : paths)
        sendFileAsync(p, QString());
}

void NetworkServer::uploadFileToPhone(const QString &localPath, const QString &remoteDir) {
    sendFileAsync(localPath, remoteDir);
}

void NetworkServer::sendFileAsync(const QString &localPath, const QString &remoteDir) {
    if (!m_activeClient || !m_activeClient->socket) {
        emit activityLogged(tr("Connect a device before sending files"), true);
        return;
    }
    const QFileInfo fi(localPath);
    if (!fi.exists() || !fi.isFile()) {
        emit activityLogged(tr("File not found: %1").arg(localPath), true);
        return;
    }

    const QString id = QUuid::createUuid().toString(QUuid::WithoutBraces);
    const QString name = fi.fileName();
    const qint64 total = fi.size();

    sendJsonToActive(QJsonObject{
        {"type", "file.offer"},
        {"id", id},
        {"name", name},
        {"size", total},
        {"remoteDir", remoteDir},
    });

    QPointer<NetworkServer> guard(this);
    QPointer<QSslSocket> sockGuard(m_activeClient->socket);
    auto locker = std::make_shared<QEventLoopLocker>();
    auto credits = std::make_shared<QSemaphore>(4);

    auto *thread = QThread::create([guard, sockGuard, locker, credits, id, localPath, name, total]() {
        QFile f(localPath);
        if (f.open(QIODevice::ReadOnly)) {
            qint64 sent = 0;
            while (!f.atEnd() && sockGuard && guard) {
                while (!credits->tryAcquire(1, 50)) {
                    if (!sockGuard || !guard)
                        break;
                }
                if (!sockGuard || !guard)
                    break;
                const QByteArray chunk = f.read(kChunkSizeBytes);
                if (chunk.isEmpty()) {
                    credits->release();
                    break;
                }
                sent += chunk.size();
                const double pct = total > 0 ? static_cast<double>(sent) / total : 1.0;
                const QString b64 = QString::fromLatin1(chunk.toBase64());
                const bool posted = QMetaObject::invokeMethod(
                    guard.data(),
                    [guard, sockGuard, credits, id, name, b64, pct]() {
                        if (guard && sockGuard) {
                            guard->sendJson(sockGuard.data(), QJsonObject{
                                {"type", "file.chunk"},
                                {"id", id},
                                {"dataBase64", b64},
                            });
                            emit guard->fileTransferProgress(name, pct);
                        }
                        credits->release();
                    },
                    Qt::QueuedConnection);
                if (!posted) {
                    credits->release();
                    break;
                }
            }
        }
        if (guard) {
            QMetaObject::invokeMethod(guard.data(), [guard, sockGuard, locker, id, name]() {
                if (guard && sockGuard) {
                    guard->sendJson(sockGuard.data(), QJsonObject{{"type", "file.complete"}, {"id", id}});
                    emit guard->fileTransferProgress(name, 1.0);
                    emit guard->activityLogged(tr("Sent file to device: %1").arg(name), false);
                }
            }, Qt::QueuedConnection);
        }
    });
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

void NetworkServer::requestPhoneDir(const QString &path) {
    sendJsonToActive(QJsonObject{{"type", "fs.list"}, {"path", path}});
}

QJsonObject NetworkServer::requestFsRpc(const QJsonObject &req, int timeoutMs) {
    const QString reqId = QUuid::createUuid().toString(QUuid::WithoutBraces);
    QJsonObject packet = req;
    packet.insert(QStringLiteral("reqId"), reqId);

    auto waiter = std::make_shared<PendingFsRpc>();
    {
        QMutexLocker lock(&m_fsRpcMutex);
        m_pendingFsRpcs.insert(reqId, waiter);
    }

    auto dispatch = [this, reqId, packet]() {
        if (!m_activeClient || !m_activeClient->socket || !m_activeClient->paired) {
            QMutexLocker lock(&m_fsRpcMutex);
            auto w = m_pendingFsRpcs.take(reqId);
            if (w) {
                QMutexLocker wl(&w->mutex);
                w->response = QJsonObject{{QStringLiteral("ok"), false}, {QStringLiteral("error"), QStringLiteral("Device disconnected")}};
                w->done = true;
                w->cond.wakeAll();
            }
            return;
        }
        sendJson(m_activeClient->socket, packet);
    };

    if (QThread::currentThread() == thread()) {
        dispatch();
    } else {
        QMetaObject::invokeMethod(this, dispatch, Qt::QueuedConnection);
    }

    QMutexLocker wlock(&waiter->mutex);
    if (!waiter->done)
        waiter->cond.wait(&waiter->mutex, static_cast<unsigned long>(qMax(500, timeoutMs)));
    if (!waiter->done) {
        QMutexLocker lock(&m_fsRpcMutex);
        m_pendingFsRpcs.remove(reqId);
        return QJsonObject{{QStringLiteral("ok"), false}, {QStringLiteral("error"), QStringLiteral("Request timeout")}};
    }
    return waiter->response;
}

bool NetworkServer::completeFsRpcIfMatched(const QJsonObject &obj) {
    const QString reqId = obj.value(QStringLiteral("reqId")).toString();
    if (reqId.isEmpty())
        return false;
    std::shared_ptr<PendingFsRpc> waiter;
    {
        QMutexLocker lock(&m_fsRpcMutex);
        waiter = m_pendingFsRpcs.take(reqId);
    }
    if (!waiter)
        return false;
    QMutexLocker wlock(&waiter->mutex);
    waiter->response = obj;
    waiter->done = true;
    waiter->cond.wakeAll();
    return true;
}

void NetworkServer::failAllPendingFsRpcs(const QString &error) {
    QList<std::shared_ptr<PendingFsRpc>> waiters;
    {
        QMutexLocker lock(&m_fsRpcMutex);
        waiters = m_pendingFsRpcs.values();
        m_pendingFsRpcs.clear();
    }
    for (const auto &w : waiters) {
        if (!w)
            continue;
        QMutexLocker wlock(&w->mutex);
        w->response = QJsonObject{{QStringLiteral("ok"), false}, {QStringLiteral("error"), error}};
        w->done = true;
        w->cond.wakeAll();
    }
}

void NetworkServer::unlockPhoneFiles(const QString &password, const QString &path) {
    sendJsonToActive(QJsonObject{{"type", "fs.unlock"}, {"password", password}, {"path", path}});
}

void NetworkServer::lockPhoneFiles() {
    sendJsonToActive(QJsonObject{{"type", "fs.lock"}});
}

void NetworkServer::downloadPhoneFile(const QString &remotePath) {
    sendJsonToActive(QJsonObject{{"type", "fs.download"}, {"path", remotePath}});
}

void NetworkServer::replyPhoneNotification(const QString &notifKey, const QString &replyText) {
    sendJsonToActive(QJsonObject{
        {"type", "notification.reply"},
        {"key", notifKey},
        {"text", replyText},
    });
}

void NetworkServer::requestSmsThreads() {
    sendJsonToActive(QJsonObject{{"type", "sms.threads"}});
}

void NetworkServer::requestSmsMessages(const QString &threadId) {
    sendJsonToActive(QJsonObject{{"type", "sms.messages"}, {"threadId", threadId}});
}

void NetworkServer::sendSms(const QString &address, const QString &body) {
    sendJsonToActive(QJsonObject{{"type", "sms.send"}, {"address", address}, {"body", body}});
}

void NetworkServer::requestEvents() {
    sendJsonToActive(QJsonObject{{"type", "events.list"}});
}

void NetworkServer::togglePhoneCameraStream(bool start, const QString &facing) {
    sendJsonToActive(QJsonObject{{"type", "camera.stream"}, {"active", start}, {"facing", facing}});
}

void NetworkServer::unlockPhoneCamera(const QString &password, const QString &facing) {
    sendJsonToActive(QJsonObject{{"type", "camera.unlock"}, {"password", password}, {"facing", facing}});
}

void NetworkServer::lockPhoneCamera() {
    sendJsonToActive(QJsonObject{{"type", "camera.lock"}});
}

void NetworkServer::sendCallAction(const QString &action) {
    const QString act = action.trimmed().toLower();
    if (act.isEmpty())
        return;
    if (m_bridge && (act == QLatin1String("answer") || act == QLatin1String("decline") || act == QLatin1String("end")))
        m_bridge->stopCallRing();

    if (act == QLatin1String("answer")) {
        if (m_callBridge && m_callBridge->answerHfpCall()) {
            m_callState = QStringLiteral("offhook");
            if (m_callStartedAtMs == 0)
                m_callStartedAtMs = QDateTime::currentMSecsSinceEpoch();
            if (m_bridge)
                m_bridge->pauseMediaForCall();
            writePhoneUnlockStateFile();
            emit phoneCallEventReceived(QVariantMap{{"state", QStringLiteral("offhook")}, {"callStartedAt", m_callStartedAtMs}});
            emit activityLogged(tr("Answered call on laptop (Bluetooth HFP)"), false);
            if (isPhoneConnected())
                sendJsonToActive(QJsonObject{{"type", "call.action"}, {"action", act}});
            return;
        }
    } else if (act == QLatin1String("decline") || act == QLatin1String("end")) {
        bool endedViaHfp = false;
        if (m_callBridge) {
            m_callBridge->stopCallAudioBridge();
            endedViaHfp = m_callBridge->hangupHfpCall();
        }
        if (endedViaHfp && !isPhoneConnected()) {
            m_callState.clear();
            m_callCaller.clear();
            m_callMuted = false;
            m_callStartedAtMs = 0;
            if (m_bridge)
                m_bridge->resumeMediaAfterCall();
            writePhoneUnlockStateFile();
            emit phoneCallEventReceived(QVariantMap{{"state", QStringLiteral("idle")}});
            emit activityLogged(tr("Ended call on laptop"), false);
            return;
        }
    } else if (act == QLatin1String("mute")) {
        if (m_callBridge && m_callBridge->callAudioActive()) {
            const bool muted = m_callBridge->toggleLaptopMicMute();
            m_callMuted = muted;
            writePhoneUnlockStateFile();
            emit phoneCallEventReceived(QVariantMap{{"muted", muted}});
            emit activityLogged(muted ? tr("Laptop call mic muted") : tr("Laptop call mic unmuted"), false);
            return;
        }
    } else if (act == QLatin1String("to_phone") || act == QLatin1String("transfer_phone")) {
        if (m_callBridge)
            m_callBridge->transferCallToPhone();
        writePhoneUnlockStateFile();
        emit activityLogged(tr("Forwarded call audio to phone"), false);
        sendJsonToActive(QJsonObject{{"type", "call.action"}, {"action", "to_phone"}});
        return;
    } else if (act == QLatin1String("to_laptop") || act == QLatin1String("transfer_laptop")) {
        if (m_callBridge)
            m_callBridge->transferCallToLaptop();
        writePhoneUnlockStateFile();
        emit activityLogged(tr("Forwarded call audio to laptop"), false);
        sendJsonToActive(QJsonObject{{"type", "call.action"}, {"action", "to_laptop"}});
        return;
    }

    sendJsonToActive(QJsonObject{{"type", "call.action"}, {"action", act}});
}

void NetworkServer::dialNumber(const QString &number) {
    QString clean;
    for (const QChar c : number.trimmed()) {
        if (c.isDigit() || c == QLatin1Char('+') || c == QLatin1Char('*') || c == QLatin1Char('#'))
            clean.append(c);
    }
    if (clean.isEmpty()) {
        emit activityLogged(tr("Enter a phone number to call"), true);
        return;
    }

    QString display = clean;
    for (const QVariant &v : std::as_const(m_cachedContacts)) {
        const QVariantMap m = v.toMap();
        if (m.value("number").toString() == number.trimmed() || m.value("number").toString() == clean) {
            const QString n = m.value("name").toString();
            if (!n.isEmpty()) {
                display = n;
                break;
            }
        }
    }

    for (int i = 0; i < m_recentCallers.size(); ++i) {
        if (m_recentCallers[i].toMap().value("number").toString() == clean) {
            m_recentCallers.removeAt(i);
            break;
        }
    }
    m_recentCallers.prepend(QVariantMap{{"name", display}, {"number", clean}});
    while (m_recentCallers.size() > 5)
        m_recentCallers.removeLast();

    m_callCaller = display;
    if (m_callBridge && m_callBridge->hfpConnected() && m_callBridge->dialHfpCall(clean)) {
        m_callState = QStringLiteral("offhook");
        m_callMuted = false;
        m_callStartedAtMs = QDateTime::currentMSecsSinceEpoch();
        if (m_bridge)
            m_bridge->pauseMediaForCall();
        writePhoneUnlockStateFile();
        emit phoneCallEventReceived(QVariantMap{
            {"state", QStringLiteral("offhook")},
            {"displayName", display},
            {"callStartedAt", m_callStartedAtMs},
        });
        emit activityLogged(tr("Calling %1 on laptop (Bluetooth HFP)").arg(display), false);
        return;
    }
    if (isPhoneConnected()) {
        sendJsonToActive(QJsonObject{{"type", "call.dial"}, {"number", clean}});
        emit activityLogged(tr("Calling %1...").arg(display), false);
        return;
    }
    emit activityLogged(tr("Connect a device before making calls"), true);
}

void NetworkServer::requestContacts() {
    sendJsonToActive(QJsonObject{{"type", "contacts.list"}});
}

void NetworkServer::sendBluetoothPairHint(const QString &adapterAddress, const QString &adapterName) {
    sendJsonToActive(QJsonObject{
        {"type", "bt.pair_hint"},
        {"address", adapterAddress},
        {"name", adapterName},
    });
}

bool NetworkServer::requestPhoneBiometricUnlock(const QString &purpose, const QString &command) {
    if (!m_activeClient || !m_activeClient->socket || !m_activeClient->paired)
        return false;
    m_pendingAuthNonce = generateDeviceToken().left(32);
    m_pendingAuthPurpose = purpose.isEmpty() ? QStringLiteral("unlock") : purpose;
    m_pendingAuthCommand = command;
    m_pendingAuthExpiresAtMs = QDateTime::currentMSecsSinceEpoch() + 90000;
    sendJson(m_activeClient->socket, QJsonObject{
        {"type", "auth.biometric_prompt"},
        {"host", m_hostname},
        {"nonce", m_pendingAuthNonce},
        {"purpose", m_pendingAuthPurpose},
        {"command", m_pendingAuthCommand},
    });
    m_activeClient->socket->flush();
    return true;
}

void NetworkServer::writePhoneUnlockStateFile() {
    if (qEnvironmentVariable("QT_QPA_PLATFORM") == QLatin1String("offscreen"))
        return;
    const QString dirPath = QDir::homePath() + QStringLiteral("/.local/state/omalexy");
    QDir().mkpath(dirPath);
    const bool connected = m_activeClient != nullptr && m_activeClient->paired;
    const bool ready = connected && m_activeClient->biometricReady;
    const bool hfpReady = m_callBridge && m_callBridge->hfpConnected();
    const bool callAudio = m_callBridge && m_callBridge->callAudioActive();
    QString devName = connected ? m_activeClient->deviceName : QString();
    if (devName.isEmpty() && !m_pairedDevices.isEmpty())
        devName = m_pairedDevices.first().toMap().value("deviceName").toString();
    if (devName.isEmpty() && m_callBridge)
        devName = m_callBridge->hfpDeviceName();
    QJsonArray quickContacts;
    for (const QVariant &v : std::as_const(m_recentCallers))
        quickContacts.append(QJsonObject::fromVariantMap(v.toMap()));
    for (int i = 0; i < m_cachedContacts.size() && quickContacts.size() < 6; ++i) {
        const QVariantMap cm = m_cachedContacts[i].toMap();
        const QString num = cm.value("number").toString();
        bool dup = false;
        for (const QVariant &rv : std::as_const(m_recentCallers)) {
            if (rv.toMap().value("number").toString() == num) {
                dup = true;
                break;
            }
        }
        if (!dup)
            quickContacts.append(QJsonObject::fromVariantMap(cm));
    }

    const bool hasCall = (connected || hfpReady) && !m_callState.isEmpty();
    const QJsonObject obj{
        {"connected", connected},
        {"hasPairedPhone", !m_pairedDevices.isEmpty()},
        {"biometricReady", ready},
        {"deviceName", devName},
        {"host", m_hostname},
        {"phoneBattery", connected ? m_phoneBattery : -1},
        {"phoneCharging", connected ? m_phoneCharging : false},
        {"phoneWifi", connected ? m_phoneWifi : QString()},
        {"callState", hasCall ? m_callState : QString()},
        {"callCaller", hasCall ? m_callCaller : QString()},
        {"callMuted", hasCall ? m_callMuted : false},
        {"callStartedAt", (hasCall && m_callState == QLatin1String("offhook") && m_callStartedAtMs > 0) ? m_callStartedAtMs : 0},
        {"hfpConnected", hfpReady},
        {"callAudioActive", callAudio},
        {"quickContacts", quickContacts},
    };
    const QByteArray payload = QJsonDocument(obj).toJson(QJsonDocument::Compact);
    if (payload == m_lastPhoneUnlockJson)
        return;
    if (writePrivateAtomicFile(dirPath + QStringLiteral("/phone-unlock.json"), payload))
        m_lastPhoneUnlockJson = payload;
}

bool NetworkServer::isWebTokenValid(const QString &token) const {
    if (token.isEmpty())
        return false;
    bool ok = false;
    for (const QString &candidate : m_webTokens) {
        if (constantTimeEqualStr(candidate, token))
            ok = true;
    }
    return ok;
}

void NetworkServer::writeHttpResponse(QTcpSocket *sock, const QByteArray &status,
                                      const QByteArray &contentType, const QByteArray &body,
                                      const QByteArray &extraHeaders) {
    if (!sock || sock->state() != QAbstractSocket::ConnectedState)
        return;
    QByteArray hdr = "HTTP/1.1 " + status + "\r\n"
        + "Content-Type: " + contentType + "\r\n"
        + "Content-Length: " + QByteArray::number(body.size()) + "\r\n"
        + "X-Content-Type-Options: nosniff\r\n"
        + "X-Frame-Options: DENY\r\n"
        + "Cache-Control: no-store\r\n"
        + "Connection: close\r\n"
        + extraHeaders
        + "\r\n";
    sock->write(hdr);
    if (!body.isEmpty())
        sock->write(body);
    sock->disconnectFromHost();
}

void NetworkServer::streamApkResponse(QTcpSocket *sock, bool headOnly, const QString &rangeHeader) {
    auto file = std::make_shared<QFile>(m_config.apkPath);
    if (!file->open(QIODevice::ReadOnly)) {
        writeHttpResponse(sock, "404 Not Found", "text/plain; charset=utf-8",
                          "Omalexy.apk has not been built yet.");
        return;
    }

    const qint64 totalSize = file->size();
    qint64 start = 0;
    qint64 end = totalSize - 1;
    bool partial = false;

    if (rangeHeader.startsWith("bytes=", Qt::CaseInsensitive)) {
        const QString spec = rangeHeader.mid(6).trimmed();
        const int dash = spec.indexOf('-');
        if (dash >= 0) {
            const QString sStr = spec.left(dash).trimmed();
            const QString eStr = spec.mid(dash + 1).trimmed();
            bool okS = false;
            bool okE = false;
            if (sStr.isEmpty() && !eStr.isEmpty()) {
                const qint64 suffixLen = eStr.toLongLong(&okE);
                if (okE && suffixLen > 0 && totalSize > 0) {
                    start = qMax<qint64>(0, totalSize - suffixLen);
                    end = totalSize - 1;
                    partial = true;
                }
            } else {
                if (!sStr.isEmpty()) {
                    const qint64 parsedS = sStr.toLongLong(&okS);
                    if (okS && parsedS >= 0 && parsedS < totalSize) {
                        start = parsedS;
                        partial = true;
                    }
                }
                if (!eStr.isEmpty()) {
                    const qint64 parsedE = eStr.toLongLong(&okE);
                    if (okE && parsedE >= start && parsedE < totalSize) {
                        end = parsedE;
                        partial = true;
                    }
                }
            }
        }
    }

    const qint64 length = (end >= start && totalSize > 0) ? (end - start + 1) : 0;
    QByteArray hdr;
    hdr += partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n";
    hdr += "Content-Type: application/vnd.android.package-archive\r\n";
    hdr += "Accept-Ranges: bytes\r\n";
    hdr += "Content-Disposition: attachment; filename=\"Omalexy.apk\"\r\n";
    hdr += "Content-Length: " + QByteArray::number(length) + "\r\n";
    if (partial) {
        hdr += "Content-Range: bytes " + QByteArray::number(start) + "-"
            + QByteArray::number(end) + "/" + QByteArray::number(totalSize) + "\r\n";
    }
    hdr += "Connection: close\r\n\r\n";

    sock->write(hdr);
    if (headOnly || length == 0) {
        sock->disconnectFromHost();
        return;
    }

    file->seek(start);
    auto remaining = std::make_shared<qint64>(length);
    auto locker = std::make_shared<QEventLoopLocker>();

    auto sendChunk = [sock, file, remaining, locker]() {
        if (!sock || sock->state() != QAbstractSocket::ConnectedState)
            return;
        while (*remaining > 0 && sock->bytesToWrite() < kHttpStreamChunkBytes * 16) {
            const qint64 toRead = qMin(kHttpStreamChunkBytes, *remaining);
            const QByteArray chunk = file->read(toRead);
            if (chunk.isEmpty()) {
                *remaining = 0;
                break;
            }
            *remaining -= chunk.size();
            sock->write(chunk);
        }
        if (*remaining <= 0 && sock->bytesToWrite() == 0)
            sock->disconnectFromHost();
    };

    connect(sock, &QIODevice::bytesWritten, this, [sendChunk](qint64) { sendChunk(); });
    sendChunk();
}

void NetworkServer::onHttpConnection() {
    while (m_httpServer.hasPendingConnections()) {
        QTcpSocket *sock = m_httpServer.nextPendingConnection();
        sock->setSocketOption(QAbstractSocket::LowDelayOption, 1);
        auto *state = new HttpRequestState();
        state->socket = sock;

        connect(sock, &QTcpSocket::readyRead, this, [this, state]() {
            processHttpSocketData(state);
        });
        connect(sock, &QTcpSocket::disconnected, this, [state, sock]() {
            if (state->uploadFile) {
                state->uploadFile->close();
                state->uploadFile.reset();
                if (!state->uploadTargetPath.isEmpty())
                    ::unlink(QFile::encodeName(state->uploadTargetPath).constData());
            }
            delete state;
            sock->deleteLater();
        });
    }
}

void NetworkServer::processHttpSocketData(HttpRequestState *state) {
    if (!state || !state->socket || state->handled)
        return;

    state->buffer.append(state->socket->readAll());

    if (!state->headersParsed) {
        const int headerEnd = state->buffer.indexOf("\r\n\r\n");
        if (headerEnd < 0) {
            if (state->buffer.size() > 32768)
                state->socket->disconnectFromHost();
            return;
        }

        const QByteArray headerBlock = state->buffer.left(headerEnd);
        state->buffer.remove(0, headerEnd + 4);
        state->headersParsed = true;

        const QList<QByteArray> lines = headerBlock.split('\n');
        const QList<QByteArray> reqParts = lines.value(0).trimmed().split(' ');
        state->method = QString::fromLatin1(reqParts.value(0)).toUpper();
        state->rawTarget = QString::fromLatin1(reqParts.value(1));

        for (int i = 1; i < lines.size(); ++i) {
            const QByteArray line = lines[i].trimmed();
            const int colon = line.indexOf(':');
            if (colon > 0) {
                const QString k = QString::fromLatin1(line.left(colon)).trimmed().toLower();
                const QString v = QString::fromLatin1(line.mid(colon + 1)).trimmed();
                state->headers.insert(k, v);
            }
        }
        state->contentLength = state->headers.value("content-length").toLongLong();

        const QUrl parsedUrl(state->rawTarget);
        if (state->method == QLatin1String("POST") && parsedUrl.path() == QLatin1String("/api/upload")) {
            const QString token = state->headers.value("x-omalexy-token");
            if (!isWebTokenValid(token)) {
                state->handled = true;
                writeHttpResponse(state->socket, "401 Unauthorized", "application/json",
                                  "{\"ok\":false,\"error\":\"Pairing required\"}");
                return;
            }
            if (state->contentLength < 0 || state->contentLength > kMaxWebUploadBytes) {
                state->handled = true;
                writeHttpResponse(state->socket, "413 Payload Too Large", "application/json",
                                  "{\"ok\":false,\"error\":\"File too large\"}");
                return;
            }
            const QUrlQuery q(parsedUrl);
            const QString rawName = q.queryItemValue("name", QUrl::FullyDecoded);
            state->uploadFileName = sanitizeFileName(rawName.isEmpty() ? QStringLiteral("web-upload.bin") : rawName);
            state->uploadTargetPath = uniqueTargetPath(m_config.downloadDir, state->uploadFileName);
            const int ufd = ::open(QFile::encodeName(state->uploadTargetPath).constData(),
                                   O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0600);
            state->uploadFile = std::make_unique<QFile>();
            if (ufd < 0 || !state->uploadFile->open(ufd, QIODevice::WriteOnly, QFileDevice::AutoCloseHandle)) {
                if (ufd >= 0) {
                    ::close(ufd);
                    ::unlink(QFile::encodeName(state->uploadTargetPath).constData());
                }
                state->uploadFile.reset();
                state->handled = true;
                writeHttpResponse(state->socket, "500 Internal Server Error", "application/json",
                                  "{\"ok\":false,\"error\":\"Cannot open destination file\"}");
                return;
            }
            state->handlingUpload = true;
        } else if (state->contentLength < 0 || state->contentLength > kMaxHttpJsonBodyBytes) {
            state->handled = true;
            writeHttpResponse(state->socket, "413 Payload Too Large", "application/json",
                              "{\"ok\":false,\"error\":\"Request body too large\"}");
            return;
        }
    }

    if (state->handlingUpload) {
        if (!state->buffer.isEmpty()) {
            const qint64 remaining = state->contentLength - state->uploadWritten;
            const qint64 toWrite = qMin<qint64>(state->buffer.size(), remaining);
            if (toWrite > 0) {
                if (state->uploadFile->write(state->buffer.constData(), toWrite) != toWrite) {
                    state->uploadFile->close();
                    state->uploadFile.reset();
                    if (!state->uploadTargetPath.isEmpty())
                        ::unlink(QFile::encodeName(state->uploadTargetPath).constData());
                    state->handled = true;
                    writeHttpResponse(state->socket, "500 Internal Server Error", "application/json",
                                      "{\"ok\":false,\"error\":\"Write failed\"}");
                    return;
                }
                state->uploadWritten += toWrite;
            }
            state->buffer.clear();
        }
        if (state->uploadWritten >= state->contentLength) {
            state->uploadFile->close();
            state->uploadFile.reset();
            state->handled = true;
            emit activityLogged(tr("Saved file from Web Companion: %1").arg(state->uploadTargetPath), false);
            const QByteArray resp = QJsonDocument(QJsonObject{
                {"ok", true},
                {"savedAs", QFileInfo(state->uploadTargetPath).fileName()},
            }).toJson(QJsonDocument::Compact);
            writeHttpResponse(state->socket, "200 OK", "application/json", resp);
        }
        return;
    }

    if (state->buffer.size() < state->contentLength)
        return;

    state->handled = true;
    const QByteArray body = state->contentLength > 0 ? state->buffer.left(state->contentLength) : QByteArray();
    dispatchHttpRequest(state, body);
}

void NetworkServer::dispatchHttpRequest(HttpRequestState *state, const QByteArray &body) {
    QTcpSocket *sock = state->socket;
    const QUrl parsedUrl(state->rawTarget);
    const QString path = parsedUrl.path();
    const QString method = state->method;

    if (method == QLatin1String("OPTIONS")) {
        writeHttpResponse(sock, "204 No Content", "text/plain", {},
                          "Access-Control-Allow-Methods: GET, POST, HEAD, OPTIONS\r\n"
                          "Access-Control-Allow-Headers: Content-Type, X-Omalexy-Token\r\n");
        return;
    }

    if (path == QLatin1String("/omalexy.apk")) {
        streamApkResponse(sock, method == QLatin1String("HEAD"), state->headers.value("range"));
        return;
    }

    if (path == QLatin1String("/api/info")) {
        const QJsonObject info{
            {"name", "Omalexy"},
            {"host", m_hostname},
            {"ip", m_localIp},
            {"tlsPort", static_cast<int>(tlsPort())},
            {"httpPort", static_cast<int>(httpPort())},
            {"fingerprint", m_tlsCert.fingerprintSha256()},
            {"apkAvailable", apkExists()},
            {"deviceConnected", isPhoneConnected()},
            {"deviceName", connectedDeviceName()},
        };
        writeHttpResponse(sock, "200 OK", "application/json", QJsonDocument(info).toJson(QJsonDocument::Compact));
        return;
    }

    if (method == QLatin1String("POST") && path == QLatin1String("/api/pair")) {
        if (isPairingLockedOut()) {
            writeHttpResponse(sock, "429 Too Many Requests", "application/json",
                              "{\"ok\":false,\"error\":\"Too many failed pairing attempts; code rotated\"}");
            return;
        }
        const QJsonObject req = QJsonDocument::fromJson(body).object();
        const QString code = req.value("code").toString().trimmed();
        const QString devName = req.value("deviceName").toString(QStringLiteral("Web Companion"));
        if (code.isEmpty() || !constantTimeEqualStr(code, m_pairingCode)) {
            recordPairingFailure();
            writeHttpResponse(sock, "403 Forbidden", "application/json",
                              "{\"ok\":false,\"error\":\"Invalid pairing code\"}");
            return;
        }
        resetPairingFailures();
        const QString tok = generateDeviceToken();
        m_webTokens.insert(tok);
        regeneratePairingCode();
        emit activityLogged(tr("Paired Web Companion (%1)").arg(devName), false);
        const QJsonObject resp{
            {"ok", true},
            {"token", tok},
            {"host", m_hostname},
        };
        writeHttpResponse(sock, "200 OK", "application/json", QJsonDocument(resp).toJson(QJsonDocument::Compact));
        return;
    }

    const QString webTok = state->headers.value("x-omalexy-token");
    if (path.startsWith("/api/")) {
        if (!isWebTokenValid(webTok)) {
            writeHttpResponse(sock, "401 Unauthorized", "application/json",
                              "{\"ok\":false,\"error\":\"Pairing required\"}");
            return;
        }
        if (path == QLatin1String("/api/state")) {
            QJsonObject st{
                {"ok", true},
                {"host", m_hostname},
                {"clipboard", m_bridge ? m_bridge->clipboardText() : QString()},
                {"media", m_bridge ? QJsonObject::fromVariantMap(m_bridge->readMediaState()) : QJsonObject()},
                {"deviceConnected", isPhoneConnected()},
                {"deviceName", connectedDeviceName()},
            };
            writeHttpResponse(sock, "200 OK", "application/json", QJsonDocument(st).toJson(QJsonDocument::Compact));
            return;
        }
        if (method == QLatin1String("POST") && path == QLatin1String("/api/clipboard")) {
            const QJsonObject req = QJsonDocument::fromJson(body).object();
            const QString text = req.value("text").toString();
            if (m_bridge)
                m_bridge->setClipboardText(text);
            emit phoneClipboardReceived(text);
            writeHttpResponse(sock, "200 OK", "application/json", "{\"ok\":true}");
            return;
        }
        if (method == QLatin1String("POST") && path == QLatin1String("/api/url")) {
            const QJsonObject req = QJsonDocument::fromJson(body).object();
            const QString url = req.value("url").toString();
            if (m_bridge)
                m_bridge->openSafeUrl(url);
            emit activityLogged(tr("Opened link from Web Companion: %1").arg(url), false);
            writeHttpResponse(sock, "200 OK", "application/json", "{\"ok\":true}");
            return;
        }
        if (method == QLatin1String("POST") && path == QLatin1String("/api/ring")) {
            if (m_bridge)
                m_bridge->ringLaptop();
            emit activityLogged(tr("Find My Laptop pinged from Web Companion"), false);
            writeHttpResponse(sock, "200 OK", "application/json", "{\"ok\":true}");
            return;
        }
        if (method == QLatin1String("POST") && path == QLatin1String("/api/media")) {
            const QJsonObject req = QJsonDocument::fromJson(body).object();
            if (m_bridge)
                m_bridge->mediaAction(req.value("action").toString());
            writeHttpResponse(sock, "200 OK", "application/json", "{\"ok\":true}");
            return;
        }
        writeHttpResponse(sock, "404 Not Found", "application/json", "{\"ok\":false,\"error\":\"Not found\"}");
        return;
    }

    const QString apkBtn = apkExists()
        ? QStringLiteral("<a class='btn primary' href='/omalexy.apk' download='Omalexy.apk'>Download Android APK</a>")
        : QStringLiteral("<p class='muted'>Android APK is not built yet on laptop.</p>");

    const QByteArray html = QStringLiteral(R"HTML(<!doctype html>
<html lang="en"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Omalexy · %1</title>
<style>
:root{--bg:#0d0e14;--card:#171923;--line:#2b2f42;--fg:#f4f4f6;--muted:#a1a7b8;--acc:#ffd60a;--accfg:#111}
*{box-sizing:border-box}
body{margin:0;padding:18px;font-family:system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg);line-height:1.45}
.wrap{max-width:520px;margin:0 auto;display:grid;gap:14px}
.card{background:var(--card);border:1px solid var(--line);border-radius:18px;padding:18px}
h1{margin:0 0 6px;font-size:22px}h2{margin:0 0 10px;font-size:16px}
.muted{color:var(--muted);font-size:13px;margin:0 0 10px}
.row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
.btn{display:inline-flex;align-items:center;justify-content:center;padding:11px 16px;border-radius:999px;border:1px solid var(--line);background:#232738;color:var(--fg);font-weight:600;font-size:14px;text-decoration:none;cursor:pointer}
.btn.primary{background:var(--acc);color:var(--accfg);border-color:transparent}
input,textarea{width:100%;padding:11px 13px;border-radius:12px;border:1px solid var(--line);background:#10121a;color:var(--fg);font:inherit;margin-bottom:10px}
code{background:#10121a;padding:2px 6px;border-radius:6px;font-size:12px}
.hide{display:none}
.pill{display:inline-block;padding:4px 10px;border-radius:999px;background:#232738;font-size:12px;color:var(--muted)}
</style></head>
<body><div class="wrap">
  <div class="card">
    <div class="row" style="justify-content:space-between">
      <h1>Omalexy · %1</h1>
      <span class="pill">%2:%3</span>
    </div>
    <p class="muted">Cross-platform bridge for Android, iOS, macOS, Windows &amp; Linux.</p>
    <div class="row">%4</div>
  </div>

  <div class="card" id="pairCard">
    <h2>Web Companion (iPhone / Desktop / Any Browser)</h2>
    <p class="muted">Enter the 6-digit code shown on the Omalexy laptop window to share files, clipboard, links, and media controls.</p>
    <input id="codeIn" inputmode="numeric" maxlength="6" placeholder="6-digit pairing code">
    <button class="btn primary" onclick="pair()">Connect Web Companion</button>
    <p class="muted" id="pairMsg" style="margin-top:8px"></p>
  </div>

  <div class="card hide" id="toolsCard">
    <div class="row" style="justify-content:space-between;margin-bottom:10px">
      <h2 style="margin:0">Connected to %1</h2>
      <button class="btn" onclick="refreshState()">Refresh</button>
    </div>
    <textarea id="clipBox" rows="3" placeholder="Shared clipboard text..."></textarea>
    <div class="row" style="margin-bottom:12px">
      <button class="btn primary" onclick="pushClip()">Push Clipboard</button>
      <button class="btn" onclick="openUrl()">Open as URL</button>
      <button class="btn" onclick="ring()">Ring Laptop</button>
    </div>
    <h2>Send Files to Laptop</h2>
    <input type="file" id="filePick" multiple>
    <button class="btn primary" onclick="uploadFiles()">Upload to Downloads/Omalexy</button>
    <p class="muted" id="uploadMsg" style="margin-top:8px"></p>
    <h2>Media Quick Controls</h2>
    <div class="row">
      <button class="btn" onclick="media('previous')">Prev</button>
      <button class="btn primary" onclick="media('play_pause')">Play / Pause</button>
      <button class="btn" onclick="media('next')">Next</button>
    </div>
    <p class="muted" id="mediaInfo" style="margin-top:8px"></p>
  </div>
</div>
<script>
let token = localStorage.getItem('omalexy_web_token') || '';
async function api(p, opts={}) {
  opts.headers = Object.assign({'X-Omalexy-Token': token}, opts.headers||{});
  const r = await fetch(p, opts);
  return {ok: r.ok, status: r.status, data: await r.json().catch(()=>({}))};
}
function showTools(yes){
  document.getElementById('pairCard').classList.toggle('hide', yes);
  document.getElementById('toolsCard').classList.toggle('hide', !yes);
}
async function pair(){
  const code = document.getElementById('codeIn').value.trim();
  const r = await fetch('/api/pair',{method:'POST',headers:{'Content-Type':'application/json'},
    body: JSON.stringify({code, deviceName: navigator.platform || 'Web Browser'})});
  const d = await r.json().catch(()=>({}));
  if(r.ok && d.ok){
    token = d.token; localStorage.setItem('omalexy_web_token', token);
    showTools(true); refreshState();
  } else {
    document.getElementById('pairMsg').textContent = d.error || 'Pairing failed';
  }
}
async function refreshState(){
  if(!token) return;
  const r = await api('/api/state');
  if(!r.ok){ localStorage.removeItem('omalexy_web_token'); token=''; showTools(false); return; }
  showTools(true);
  if(r.data.clipboard) document.getElementById('clipBox').value = r.data.clipboard;
  const m = r.data.media || {};
  document.getElementById('mediaInfo').textContent = m.title ? (m.title + (m.artist ? ' — ' + m.artist : '')) : 'No active player';
}
async function pushClip(){
  await api('/api/clipboard',{method:'POST',headers:{'Content-Type':'application/json'},
    body: JSON.stringify({text: document.getElementById('clipBox').value})});
}
async function openUrl(){
  await api('/api/url',{method:'POST',headers:{'Content-Type':'application/json'},
    body: JSON.stringify({url: document.getElementById('clipBox').value.trim()})});
}
async function ring(){ await api('/api/ring',{method:'POST'}); }
async function media(action){
  await api('/api/media',{method:'POST',headers:{'Content-Type':'application/json'},
    body: JSON.stringify({action})});
  setTimeout(refreshState, 300);
}
async function uploadFiles(){
  const files = document.getElementById('filePick').files;
  const msg = document.getElementById('uploadMsg');
  for(const f of files){
    msg.textContent = 'Uploading ' + f.name + '...';
    const r = await fetch('/api/upload?name=' + encodeURIComponent(f.name), {
      method:'POST', headers:{'X-Omalexy-Token': token}, body: f
    });
    const d = await r.json().catch(()=>({}));
    msg.textContent = d.ok ? ('Saved ' + d.savedAs) : (d.error || 'Upload failed');
  }
}
if(token) refreshState();
</script></body></html>)HTML")
        .arg(m_hostname.toHtmlEscaped(), m_localIp, QString::number(tlsPort()), apkBtn)
        .toUtf8();

    writeHttpResponse(sock, "200 OK", "text/html; charset=utf-8", html);
}

void NetworkServer::unlockWatchInputWithPassword(const QString &password) {
    if (!m_watchClient || !m_watchClient->socket || !m_pamAuth)
        return;
    QPointer<QSslSocket> sockGuard(m_watchClient->socket);
    m_pamAuth->verifyAndCreateSession(
        m_watchClient->deviceId, m_watchClient->deviceName, password,
        [this, sockGuard](bool ok, const QString &authToken, const QString &error) {
            if (!sockGuard)
                return;
            ClientState *c = m_clients.value(sockGuard.data());
            if (!c || c != m_watchClient)
                return;
            if (ok) {
                c->authToken = authToken;
                sendJson(c->socket, QJsonObject{
                    {"type", "auth.result"},
                    {"ok", true},
                    {"authToken", authToken},
                    {"user", m_pamAuth->username()},
                });
                emit watchConnectionChanged();
                emit activityLogged(tr("Authorized watch input bridge for %1").arg(c->deviceName), false);
            } else {
                emit activityLogged(tr("Failed laptop password for watch %1: %2").arg(c->deviceName, error), true);
            }
        });
}

void NetworkServer::updateWatchScreenStream(int fps, int quality) {
    if (!m_watchClient || !m_watchClient->socket)
        return;
    const bool needStream = m_laptopWatchingScreen || m_phoneWatchingScreen;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.screen_stream"},
        {"active", needStream},
        {"fps", qBound(1, fps, 20)},
        {"quality", qBound(25, quality, 85)},
    });
}

void NetworkServer::setLaptopWatchScreenStream(bool active, int fps, int quality) {
    m_laptopWatchingScreen = active;
    updateWatchScreenStream(fps, quality);
}

void NetworkServer::sendWatchTap(double normX, double normY) {
    if (!m_watchClient || !m_watchClient->socket)
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.tap"},
        {"normX", qBound(0.0, normX, 1.0)},
        {"normY", qBound(0.0, normY, 1.0)},
    });
}

void NetworkServer::sendWatchSwipe(double startX, double startY, double endX, double endY, int durationMs) {
    if (!m_watchClient || !m_watchClient->socket)
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.swipe"},
        {"startX", qBound(0.0, startX, 1.0)},
        {"startY", qBound(0.0, startY, 1.0)},
        {"endX", qBound(0.0, endX, 1.0)},
        {"endY", qBound(0.0, endY, 1.0)},
        {"durationMs", qBound(60, durationMs, 1500)},
    });
}

void NetworkServer::sendWatchAction(const QString &action) {
    if (!m_watchClient || !m_watchClient->socket || action.isEmpty())
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.action"},
        {"action", action},
    });
}

void NetworkServer::sendWatchText(const QString &text) {
    if (!m_watchClient || !m_watchClient->socket || text.isEmpty())
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.text"},
        {"text", text},
    });
}

void NetworkServer::setWatchBridgeEnabled(bool enabled) {
    m_watchBridgeEnabled = enabled;
    if (!enabled && m_input)
        m_input->releaseAllKeys();
    if (m_watchClient && m_watchClient->socket) {
        sendJson(m_watchClient->socket, QJsonObject{
            {"type", "watch.bridge_set"},
            {"enabled", enabled},
        });
    }
    pushWatchStatusToPhone();
    emit watchConnectionChanged();
}

void NetworkServer::ringWatch(bool active) {
    if (!m_watchClient || !m_watchClient->socket)
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.ring"},
        {"active", active},
    });
}

void NetworkServer::sendWatchSpeak(const QString &text) {
    if (!m_watchClient || !m_watchClient->socket || text.trimmed().isEmpty())
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.speak"},
        {"text", text.trimmed()},
    });
}

void NetworkServer::sendWatchSpeakAudio(const QByteArray &wavBytes, const QString &text) {
    if (!m_watchClient || !m_watchClient->socket || wavBytes.isEmpty())
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.speak_audio"},
        {"wavBase64", QString::fromLatin1(wavBytes.toBase64())},
        {"text", text.trimmed()},
    });
}

void NetworkServer::sendWatchVoiceRecord(bool active, bool enrollOnly) {
    if (!m_watchClient || !m_watchClient->socket)
        return;
    sendJson(m_watchClient->socket, QJsonObject{
        {"type", "watch.voice_record"},
        {"active", active},
        {"enrollOnly", enrollOnly},
    });
}

void NetworkServer::pushWatchStatusToPhone() {
    if (!m_activeClient || !m_activeClient->socket)
        return;
    sendJson(m_activeClient->socket, QJsonObject{
        {"type", "watch.status"},
        {"connected", m_watchClient != nullptr},
        {"name", watchDeviceName()},
        {"battery", m_watchBattery},
        {"charging", m_watchCharging},
        {"wifi", m_watchWifi},
        {"bridgeEnabled", m_watchBridgeEnabled},
        {"screenStreaming", watchScreenStreaming()},
    });
}

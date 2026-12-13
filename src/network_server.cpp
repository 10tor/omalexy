#include "network_server.h"

#include <QDir>
#include <QFileInfo>
#include <QHostAddress>
#include <QHostInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QNetworkInterface>
#include <QPointer>
#include <QRandomGenerator>
#include <QSaveFile>
#include <QSslConfiguration>
#include <QThread>
#include <QUrlQuery>
#include <QUuid>
#include <QtEndian>
#include <cstring>

namespace {

constexpr quint32 kMaxFrameBytes = 16 * 1024 * 1024;
constexpr int kChunkSizeBytes = 256 * 1024;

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

} // namespace

NetworkServer::NetworkServer(const Config &config,
                             PamAuth *pamAuth,
                             DesktopBridge *bridge,
                             WaylandInput *input,
                             QObject *parent)
    : QObject(parent),
      m_config(config),
      m_pamAuth(pamAuth),
      m_bridge(bridge),
      m_input(input),
      m_localIp(detectBestLanIp()),
      m_hostname(QHostInfo::localHostName()),
      m_pairingCode(generatePairingCode()) {
    loadPairedDevices();

    connect(&m_udpSocket, &QUdpSocket::readyRead, this, &NetworkServer::onDiscoveryDatagram);
    connect(&m_tlsServer, &QSslServer::pendingConnectionAvailable,
            this, &NetworkServer::onTlsPendingConnection);
    connect(&m_httpServer, &QTcpServer::newConnection,
            this, &NetworkServer::onHttpConnection);

    if (m_pamAuth) {
        connect(m_pamAuth, &PamAuth::sessionsChanged, this, [this]() {
            // If the laptop user revoked sessions, drop any active PTYs right away.
            for (ClientState *c : std::as_const(m_clients)) {
                if (!c->authToken.isEmpty() && !m_pamAuth->validateToken(c->authToken)) {
                    c->authToken.clear();
                    cleanupClientPtys(c);
                    sendJson(c->socket, QJsonObject{{"type", "auth.revoked"}});
                }
            }
        });
    }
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

    if (!m_tlsServer.listen(QHostAddress::AnyIPv4, m_config.tlsPort)) {
        if (errorOut)
            *errorOut = QStringLiteral("TLS server failed: ") + m_tlsServer.errorString();
        return false;
    }

    if (!m_httpServer.listen(QHostAddress::AnyIPv4, m_config.httpPort)) {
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
    m_udpSocket.close();
    m_tlsServer.close();
    m_httpServer.close();

    const auto clients = m_clients.values();
    m_clients.clear();
    m_activeClient = nullptr;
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
            t->file->remove();
        delete t;
    }
    m_incomingTransfers.clear();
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
    url.setScheme("omarlexy");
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

void NetworkServer::regeneratePairingCode() {
    m_pairingCode = generatePairingCode();
    emit pairingChanged();
}

void NetworkServer::disconnectPhone() {
    if (!m_activeClient || !m_activeClient->socket)
        return;
    m_activeClient->socket->disconnectFromHost();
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
    QSaveFile f(QDir(m_config.configDir).filePath("paired_devices.json"));
    f.setDirectWriteFallback(false);
    if (f.open(QIODevice::WriteOnly)) {
        f.write(QJsonDocument(arr).toJson(QJsonDocument::Indented));
        f.commit();
    }
}

bool NetworkServer::isDeviceTokenValid(const QString &deviceId, const QString &token) const {
    if (deviceId.isEmpty() || token.isEmpty())
        return false;
    for (const QVariant &v : m_pairedDevices) {
        const QVariantMap m = v.toMap();
        if (m.value("deviceId").toString() == deviceId
            && m.value("deviceToken").toString() == token) {
            return true;
        }
    }
    return false;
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

        if (data.trimmed().startsWith("OMARLEXY_DISCOVER")) {
            m_localIp = detectBestLanIp();
            const QJsonObject reply{
                {"type", "omarlexy.beacon"},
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
        auto *state = new ClientState{socket, {}, false, {}, {}, {}, {}, {}};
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

    while (client->rxBuffer.size() >= 4) {
        const quint32 frameLen = qFromBigEndian<quint32>(
            reinterpret_cast<const uchar *>(client->rxBuffer.constData()));
        if (frameLen == 0 || frameLen > kMaxFrameBytes) {
            socket->disconnectFromHost();
            return;
        }
        if (client->rxBuffer.size() < static_cast<qsizetype>(4 + frameLen))
            return;

        const QByteArray payload = client->rxBuffer.mid(4, static_cast<qsizetype>(frameLen));
        client->rxBuffer.remove(0, static_cast<qsizetype>(4 + frameLen));

        QJsonParseError err{};
        const QJsonDocument doc = QJsonDocument::fromJson(payload, &err);
        if (err.error == QJsonParseError::NoError && doc.isObject())
            handlePacket(client, doc.object());
    }
}

void NetworkServer::onClientDisconnected(QSslSocket *socket) {
    ClientState *client = m_clients.take(socket);
    if (client) {
        cleanupClientPtys(client);
        const bool wasActive = (m_activeClient == client);
        if (wasActive)
            m_activeClient = nullptr;
        const QString name = client->deviceName;
        delete client;
        if (wasActive) {
            emit connectionChanged();
            emit activityLogged(tr("%1 disconnected").arg(name.isEmpty() ? tr("Phone") : name), false);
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

void NetworkServer::handlePacket(ClientState *client, const QJsonObject &obj) {
    const QString type = obj.value("type").toString();

    if (type == QLatin1String("pair.request")) {
        const QString deviceId = obj.value("deviceId").toString();
        const QString deviceName = obj.value("deviceName").toString("Samsung S25");
        const QString model = obj.value("model").toString("Samsung S25");
        const QString code = obj.value("code").toString();
        const QString token = obj.value("deviceToken").toString();

        const bool tokenOk = isDeviceTokenValid(deviceId, token);
        const bool codeOk = !code.isEmpty() && code == m_pairingCode;
        if (!tokenOk && !codeOk) {
            sendJson(client->socket, QJsonObject{
                {"type", "pair.result"},
                {"ok", false},
                {"error", "Invalid pairing code"},
            });
            emit activityLogged(tr("Rejected pairing attempt from %1").arg(deviceName), true);
            return;
        }

        const QString issuedToken = tokenOk ? token : generateDeviceToken();
        addOrUpdatePairedDevice(deviceId, deviceName, model, issuedToken);
        if (codeOk)
            regeneratePairingCode();

        if (m_activeClient && m_activeClient != client && m_activeClient->socket)
            m_activeClient->socket->disconnectFromHost();

        client->paired = true;
        client->deviceId = deviceId;
        client->deviceName = deviceName;
        client->deviceModel = model;
        m_activeClient = client;

        sendJson(client->socket, QJsonObject{
            {"type", "pair.result"},
            {"ok", true},
            {"deviceToken", issuedToken},
            {"host", m_hostname},
            {"user", m_pamAuth ? m_pamAuth->username() : qEnvironmentVariable("USER")},
        });
        emit connectionChanged();
        emit activityLogged(tr("Connected to %1 (%2)").arg(deviceName, model), false);
        return;
    }

    if (!client->paired) {
        sendJson(client->socket, QJsonObject{{"type", "pair.required"}});
        return;
    }

    if (type == QLatin1String("auth.login")) {
        const QString password = obj.value("password").toString();
        QPointer<QSslSocket> sockGuard(client->socket);
        if (!m_pamAuth)
            return;
        m_pamAuth->verifyAndCreateSession(
            client->deviceId, client->deviceName, password,
            [this, sockGuard](bool ok, const QString &authToken, const QString &error) {
                if (!sockGuard)
                    return;
                ClientState *c = m_clients.value(sockGuard.data());
                if (!c)
                    return;
                if (ok) {
                    c->authToken = authToken;
                    sendJson(c->socket, QJsonObject{
                        {"type", "auth.result"},
                        {"ok", true},
                        {"authToken", authToken},
                        {"user", m_pamAuth->username()},
                    });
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
        cleanupClientPtys(client);
        sendJson(client->socket, QJsonObject{{"type", "auth.revoked"}});
        return;
    }

    if (type == QLatin1String("ping")) {
        sendJson(client->socket, QJsonObject{{"type", "pong"}});
        return;
    }

    if (type == QLatin1String("telemetry")) {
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

    if (type == QLatin1String("share.url")) {
        const QString url = obj.value("url").toString();
        if (m_bridge)
            m_bridge->openSafeUrl(url);
        emit activityLogged(tr("Opened link from phone: %1").arg(url), false);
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
        const QVariantMap map = obj.toVariantMap();
        if (m_bridge) {
            const QString state = obj.value("state").toString();
            const QString caller = obj.value("displayName").toString(obj.value("number").toString());
            if (state == QLatin1String("ringing"))
                m_bridge->showDesktopNotification(tr("Phone Call"), tr("Incoming call"), caller);
        }
        emit phoneCallEventReceived(map);
        return;
    }

    if (type == QLatin1String("fs.list_resp")) {
        const QString path = obj.value("path").toString();
        const QVariantList entries = obj.value("entries").toArray().toVariantList();
        emit phoneDirReceived(path, entries);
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

    if (type == QLatin1String("camera.frame")) {
        const QByteArray jpeg = QByteArray::fromBase64(obj.value("jpegBase64").toString().toLatin1());
        if (!jpeg.isEmpty())
            emit phoneCameraFrameReceived(jpeg);
        return;
    }

    if (type == QLatin1String("file.offer")) {
        const QString id = obj.value("id").toString();
        const QString name = obj.value("name").toString();
        const qint64 size = obj.value("size").toVariant().toLongLong();
        if (id.isEmpty() || size < 0)
            return;

        const QString target = uniqueTargetPath(m_config.downloadDir, name);
        auto *t = new IncomingTransfer();
        t->id = id;
        t->fileName = QFileInfo(target).fileName();
        t->targetPath = target;
        t->totalBytes = size;
        t->file = std::make_unique<QFile>(target);
        if (!t->file->open(QIODevice::WriteOnly)) {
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
        if (!t || !t->file)
            return;
        const QByteArray raw = QByteArray::fromBase64(obj.value("dataBase64").toString().toLatin1());
        t->file->write(raw);
        t->receivedBytes += raw.size();
        const double pct = t->totalBytes > 0
            ? qBound(0.0, static_cast<double>(t->receivedBytes) / t->totalBytes, 1.0)
            : 1.0;
        emit fileTransferProgress(t->fileName, pct);
        return;
    }

    if (type == QLatin1String("file.complete")) {
        const QString id = obj.value("id").toString();
        IncomingTransfer *t = m_incomingTransfers.take(id);
        if (!t)
            return;
        if (t->file)
            t->file->close();
        emit fileTransferProgress(t->fileName, 1.0);
        emit activityLogged(tr("Saved file from phone: %1").arg(t->targetPath), false);
        delete t;
        return;
    }

    // Everything below is privileged laptop control and requires valid PAM session token.
    if (type.startsWith("pty.") || type.startsWith("input.") || type.startsWith("system.")) {
        const QString token = obj.value("authToken").toString(client->authToken);
        if (!m_pamAuth || !m_pamAuth->validateToken(token)) {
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
    if (type == QLatin1String("pty.open")) {
        const QString sid = obj.value("sessionId").toString(QStringLiteral("default"));
        const int cols = obj.value("cols").toInt(80);
        const int rows = obj.value("rows").toInt(24);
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

        if (pty->start(cols, rows)) {
            client->ptys.insert(sid, pty);
            sendJson(client->socket, QJsonObject{{"type", "pty.opened"}, {"sessionId", sid}});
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

    if (!m_bridge)
        return;

    if (type == QLatin1String("system.stats_req")) {
        QJsonObject resp = QJsonObject::fromVariantMap(m_bridge->readSystemStats());
        resp.insert("type", "system.stats");
        sendJson(client->socket, resp);
    } else if (type == QLatin1String("system.volume")) {
        if (obj.value("muteToggle").toBool())
            m_bridge->toggleMute();
        else
            m_bridge->setVolume(obj.value("percent").toInt(50));
    } else if (type == QLatin1String("system.brightness")) {
        m_bridge->setBrightness(obj.value("percent").toInt(50));
    } else if (type == QLatin1String("system.media")) {
        m_bridge->mediaAction(obj.value("action").toString());
    } else if (type == QLatin1String("system.workspace")) {
        m_bridge->switchWorkspace(obj.value("id").toInt(1));
    } else if (type == QLatin1String("system.lock")) {
        m_bridge->lockScreen();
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

void NetworkServer::sendUrl(const QString &url) {
    sendJsonToActive(QJsonObject{{"type", "share.url"}, {"url", url}});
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
        emit activityLogged(tr("Connect your Samsung S25 before sending files"), true);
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
    auto *locker = new QEventLoopLocker();

    auto *thread = QThread::create([guard, sockGuard, locker, id, localPath, name, total]() {
        QFile f(localPath);
        if (f.open(QIODevice::ReadOnly)) {
            qint64 sent = 0;
            while (!f.atEnd() && sockGuard && guard) {
                const QByteArray chunk = f.read(kChunkSizeBytes);
                if (chunk.isEmpty())
                    break;
                sent += chunk.size();
                const double pct = total > 0 ? static_cast<double>(sent) / total : 1.0;
                const QString b64 = QString::fromLatin1(chunk.toBase64());
                QMetaObject::invokeMethod(guard.data(), [guard, sockGuard, id, name, b64, pct]() {
                    if (guard && sockGuard) {
                        guard->sendJson(sockGuard.data(), QJsonObject{
                            {"type", "file.chunk"},
                            {"id", id},
                            {"dataBase64", b64},
                        });
                        emit guard->fileTransferProgress(name, pct);
                    }
                }, Qt::BlockingQueuedConnection);
            }
        }
        QMetaObject::invokeMethod(guard.data(), [guard, sockGuard, locker, id, name]() {
            if (guard && sockGuard) {
                guard->sendJson(sockGuard.data(), QJsonObject{{"type", "file.complete"}, {"id", id}});
                emit guard->fileTransferProgress(name, 1.0);
                emit guard->activityLogged(tr("Sent file to phone: %1").arg(name), false);
            }
            delete locker;
        }, Qt::QueuedConnection);
    });
    connect(thread, &QThread::finished, thread, &QObject::deleteLater);
    thread->start();
}

void NetworkServer::requestPhoneDir(const QString &path) {
    sendJsonToActive(QJsonObject{{"type", "fs.list"}, {"path", path}});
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

void NetworkServer::togglePhoneCameraStream(bool start, const QString &facing) {
    sendJsonToActive(QJsonObject{{"type", "camera.stream"}, {"active", start}, {"facing", facing}});
}

void NetworkServer::onHttpConnection() {
    while (m_httpServer.hasPendingConnections()) {
        QTcpSocket *sock = m_httpServer.nextPendingConnection();
        connect(sock, &QTcpSocket::readyRead, this, [this, sock]() {
            const QByteArray req = sock->readAll();
            const QString firstLine = QString::fromLatin1(req.split('\n').value(0)).trimmed();
            const QString path = firstLine.split(' ').value(1);

            auto writeResponse = [sock](const QByteArray &status, const QByteArray &contentType,
                                        const QByteArray &body, const QByteArray &extraHeaders = {}) {
                QByteArray hdr = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + QByteArray::number(body.size()) + "\r\n"
                    + "Connection: close\r\n"
                    + extraHeaders
                    + "\r\n";
                sock->write(hdr);
                sock->write(body);
                sock->disconnectFromHost();
            };

            if (path == QLatin1String("/omarlexy.apk")) {
                QFile apk(m_config.apkPath);
                if (apk.open(QIODevice::ReadOnly)) {
                    const QByteArray data = apk.readAll();
                    writeResponse("200 OK", "application/vnd.android.package-archive", data,
                                  "Content-Disposition: attachment; filename=\"Omarlexy.apk\"\r\n");
                } else {
                    writeResponse("404 Not Found", "text/plain; charset=utf-8",
                                  "Omarlexy.apk has not been built yet.");
                }
            } else if (path == QLatin1String("/api/info")) {
                const QJsonObject info{
                    {"name", "Omarlexy"},
                    {"host", m_hostname},
                    {"ip", m_localIp},
                    {"tlsPort", static_cast<int>(tlsPort())},
                    {"pairingCode", m_pairingCode},
                    {"fingerprint", m_tlsCert.fingerprintSha256()},
                    {"apkAvailable", apkExists()},
                };
                writeResponse("200 OK", "application/json", QJsonDocument(info).toJson());
            } else {
                const QString apkBtn = apkExists()
                    ? QStringLiteral("<a class='btn' href='/omarlexy.apk'>Download Omarlexy.apk</a>")
                    : QStringLiteral("<p class='muted'>APK not built yet on laptop.</p>");
                const QByteArray html = QStringLiteral(
                    "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
                    "<title>Omarlexy</title><style>"
                    "body{font-family:system-ui,sans-serif;background:#111;color:#f5f5f5;padding:24px;max-width:480px;margin:auto}"
                    ".card{background:#1d1d1f;padding:20px;border-radius:14px;border:1px solid #333}"
                    ".btn{display:inline-block;background:#ffd60a;color:#000;font-weight:700;padding:12px 18px;border-radius:10px;text-decoration:none;margin-top:12px}"
                    "code{background:#2a2a2e;padding:3px 7px;border-radius:6px}.muted{color:#999}"
                    "</style></head><body><div class='card'><h2>Omarlexy · %1</h2>"
                    "<p>Host IP: <code>%2:%3</code></p>"
                    "<p>Pairing Code: <code>%4</code></p>"
                    "%5</div></body></html>")
                    .arg(m_hostname.toHtmlEscaped(), m_localIp, QString::number(tlsPort()),
                         m_pairingCode, apkBtn)
                    .toUtf8();
                writeResponse("200 OK", "text/html; charset=utf-8", html);
            }
        });
        connect(sock, &QTcpSocket::disconnected, sock, &QObject::deleteLater);
    }
}

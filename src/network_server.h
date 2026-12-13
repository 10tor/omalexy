#pragma once

#include <QByteArray>
#include <QDateTime>
#include <QEventLoopLocker>
#include <QFile>
#include <QHash>
#include <QJsonObject>
#include <QObject>
#include <QSslServer>
#include <QSslSocket>
#include <QString>
#include <QTcpServer>
#include <QTcpSocket>
#include <QUdpSocket>
#include <QVariantList>
#include <memory>

#include "desktop_bridge.h"
#include "pam_auth.h"
#include "pty_session.h"
#include "tls_cert.h"
#include "wayland_input.h"

class NetworkServer : public QObject {
    Q_OBJECT

public:
    struct Config {
        QString configDir;
        QString downloadDir;
        QString apkPath;
        quint16 discoveryPort = 45920;
        quint16 tlsPort = 45921;
        quint16 httpPort = 45922;
    };

    NetworkServer(const Config &config,
                  PamAuth *pamAuth,
                  DesktopBridge *bridge,
                  WaylandInput *input,
                  QObject *parent = nullptr);
    ~NetworkServer() override;

    bool start(QString *errorOut = nullptr);
    void stop();

    quint16 tlsPort() const;
    quint16 httpPort() const;
    QString localIp() const { return m_localIp; }
    QString hostname() const { return m_hostname; }
    QString pairingCode() const { return m_pairingCode; }
    QString fingerprint() const { return m_tlsCert.fingerprintSha256(); }
    QString apkPath() const { return m_config.apkPath; }
    bool apkExists() const;

    QString pairQrUri() const;
    QString apkQrUrl() const;

    bool isPhoneConnected() const { return m_activeClient != nullptr; }
    QString connectedDeviceId() const;
    QString connectedDeviceName() const;
    QString connectedDeviceModel() const;
    QString connectedDeviceIp() const;
    QVariantList pairedDevices() const { return m_pairedDevices; }

    void regeneratePairingCode();
    void disconnectPhone();
    void unpairDevice(const QString &deviceId);

    // Laptop -> Phone actions
    void sendClipboard(const QString &text);
    void sendUrl(const QString &url);
    void ringPhone(bool start);
    void sendFiles(const QStringList &paths);
    void requestPhoneDir(const QString &path);
    void downloadPhoneFile(const QString &remotePath);
    void uploadFileToPhone(const QString &localPath, const QString &remoteDir);
    void replyPhoneNotification(const QString &notifKey, const QString &replyText);
    void requestSmsThreads();
    void requestSmsMessages(const QString &threadId);
    void sendSms(const QString &address, const QString &body);
    void togglePhoneCameraStream(bool start, const QString &facing);

    // Expose packet dispatch for unit tests over real TLS or direct injection.
    void sendJsonToActive(const QJsonObject &obj);

signals:
    void connectionChanged();
    void pairingChanged();
    void pairedDevicesChanged();
    void phoneTelemetryUpdated(const QVariantMap &telemetry);
    void phoneClipboardReceived(const QString &text);
    void phoneNotificationReceived(const QVariantMap &notif);
    void phoneNotificationRemoved(const QString &key);
    void phoneDirReceived(const QString &path, const QVariantList &entries);
    void phoneSmsThreadsReceived(const QVariantList &threads);
    void phoneSmsMessagesReceived(const QString &threadId, const QVariantList &messages);
    void phoneCallEventReceived(const QVariantMap &callInfo);
    void phoneCameraFrameReceived(const QByteArray &jpegBytes);
    void fileTransferProgress(const QString &label, double progress);
    void activityLogged(const QString &message, bool isError);

private slots:
    void onDiscoveryDatagram();
    void onTlsPendingConnection();
    void onClientReadyRead(QSslSocket *socket);
    void onClientDisconnected(QSslSocket *socket);
    void onHttpConnection();

private:
    struct ClientState {
        QSslSocket *socket = nullptr;
        QByteArray rxBuffer;
        bool paired = false;
        QString deviceId;
        QString deviceName;
        QString deviceModel;
        QString authToken;
        QHash<QString, PtySession *> ptys;
    };

    struct IncomingTransfer {
        QString id;
        QString fileName;
        QString targetPath;
        qint64 totalBytes = 0;
        qint64 receivedBytes = 0;
        std::unique_ptr<QFile> file;
        std::unique_ptr<QEventLoopLocker> locker;
    };

    void loadPairedDevices();
    void savePairedDevices();
    bool isDeviceTokenValid(const QString &deviceId, const QString &token) const;
    void addOrUpdatePairedDevice(const QString &deviceId, const QString &name,
                                 const QString &model, const QString &token);

    void sendJson(QSslSocket *socket, const QJsonObject &obj);
    void handlePacket(ClientState *client, const QJsonObject &obj);
    void handlePrivilegedPacket(ClientState *client, const QString &type, const QJsonObject &obj);
    void cleanupClientPtys(ClientState *client);
    void sendFileAsync(const QString &localPath, const QString &remoteDir);

    static QString detectBestLanIp();
    static QString generatePairingCode();
    static QString generateDeviceToken();

    Config m_config;
    PamAuth *m_pamAuth = nullptr;
    DesktopBridge *m_bridge = nullptr;
    WaylandInput *m_input = nullptr;

    TlsCert m_tlsCert;
    QUdpSocket m_udpSocket;
    QSslServer m_tlsServer;
    QTcpServer m_httpServer;

    QString m_localIp;
    QString m_hostname;
    QString m_pairingCode;
    QVariantList m_pairedDevices;

    QHash<QSslSocket *, ClientState *> m_clients;
    ClientState *m_activeClient = nullptr;
    QHash<QString, IncomingTransfer *> m_incomingTransfers;
};

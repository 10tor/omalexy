#pragma once

#include <QByteArray>
#include <QDateTime>
#include <QEventLoopLocker>
#include <QFile>
#include <QHash>
#include <QJsonObject>
#include <QMutex>
#include <QObject>
#include <QSet>
#include <QSslServer>
#include <QSslSocket>
#include <QString>
#include <QTcpServer>
#include <QTcpSocket>
#include <QThreadPool>
#include <QUdpSocket>
#include <QVariantList>
#include <QVariantMap>
#include <QWaitCondition>
#include <atomic>
#include <functional>
#include <memory>

#include "call_bridge.h"
#include "desktop_bridge.h"
#include "midi_bridge.h"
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
                  MidiBridge *midi = nullptr,
                  CallBridge *callBridge = nullptr,
                  QObject *parent = nullptr);
    ~NetworkServer() override;

    bool start(QString *errorOut = nullptr);
    void stop();
    bool isListening() const { return m_tlsServer.isListening() && m_httpServer.isListening(); }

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
    bool isWatchConnected() const { return m_watchClient != nullptr; }
    bool isWatchInputUnlocked() const;
    QString connectedDeviceId() const;
    QString connectedDeviceName() const;
    QString connectedDeviceModel() const;
    QString connectedDeviceIp() const;
    QString watchDeviceName() const;
    QString watchDeviceIp() const;
    bool watchBridgeEnabled() const { return m_watchBridgeEnabled; }
    bool watchScreenStreaming() const { return m_laptopWatchingScreen || m_phoneWatchingScreen; }
    QVariantList pairedDevices() const { return m_pairedDevices; }

    void setThemePalette(const QVariantMap &palette);
    void setAllowLiveScreen(bool allow);
    bool allowLiveScreen() const { return m_allowLiveScreen; }
    void setAllowOmarchyMenu(bool allow);
    bool allowOmarchyMenu() const { return m_allowOmarchyMenu; }

    void regeneratePairingCode();
    void disconnectPhone();
    void disconnectWatch();
    void unpairDevice(const QString &deviceId);

    // Laptop -> Watch actions
    void unlockWatchInputWithPassword(const QString &password);
    void setLaptopWatchScreenStream(bool active, int fps = 10, int quality = 55);
    void sendWatchTap(double normX, double normY);
    void sendWatchSwipe(double startX, double startY, double endX, double endY, int durationMs = 220);
    void sendWatchAction(const QString &action);
    void sendWatchText(const QString &text);
    void setWatchBridgeEnabled(bool enabled);
    void ringWatch(bool active);
    void sendWatchSpeak(const QString &text);
    void sendWatchSpeakAudio(const QByteArray &wavBytes, const QString &text = QString());
    void sendWatchVoiceRecord(bool active, bool enrollOnly = false);
    void pushWatchStatusToPhone();

    // Laptop -> Phone actions
    void sendClipboard(const QString &text);
    void sendClipboardImage(const QByteArray &pngBytes, const QString &hashHex);
    void sendUrl(const QString &url);
    void sendLaptopHandoff(const QString &url, const QString &title);
    void ringPhone(bool start);
    void sendDndState(bool enabled);
    void toggleWifiMic(bool active);
    void sendCallAction(const QString &action);
    void dialNumber(const QString &number);
    void requestContacts();
    void sendFiles(const QStringList &paths);
    void requestPhoneDir(const QString &path);
    QJsonObject requestFsRpc(const QJsonObject &req, int timeoutMs = 8000);
    void unlockPhoneFiles(const QString &password, const QString &path);
    void lockPhoneFiles();
    void downloadPhoneFile(const QString &remotePath);
    void uploadFileToPhone(const QString &localPath, const QString &remoteDir);
    void replyPhoneNotification(const QString &notifKey, const QString &replyText);
    void requestSmsThreads();
    void requestSmsMessages(const QString &threadId);
    void sendSms(const QString &address, const QString &body);
    void requestEvents();
    void togglePhoneCameraStream(bool start, const QString &facing);
    void unlockPhoneCamera(const QString &password, const QString &facing);
    void lockPhoneCamera();
    bool requestPhoneBiometricUnlock(const QString &purpose = QStringLiteral("unlock"),
                                     const QString &command = QString());
    void sendBluetoothPairHint(const QString &adapterAddress, const QString &adapterName);

    // Expose packet dispatch for unit tests over real TLS or direct injection.
    void sendJsonToActive(const QJsonObject &obj);

signals:
    void connectionChanged();
    void pairingChanged();
    void pairedDevicesChanged();
    void phoneTelemetryUpdated(const QVariantMap &telemetry);
    void phoneClipboardReceived(const QString &text);
    void phoneClipboardImageReceived(const QByteArray &pngBytes, const QString &hashHex);
    void phoneOtpReceived(const QVariantMap &otp);
    void phoneDndReceived(bool enabled);
    void phoneMicFrameReceived(const QByteArray &pcmBytes, int sampleRate, int channels);
    void phoneMicStateChanged(bool active, const QString &error);
    void phoneBiometricChallengeVerified(const QString &purpose, const QString &command, bool ok, const QString &error);
    void phoneHandoffReceived(const QString &url, const QString &title);
    void phoneNotificationReceived(const QVariantMap &notif);
    void phoneNotificationRemoved(const QString &key);
    void phoneDirReceived(const QString &path, const QVariantList &entries);
    void phoneFilesLockChanged(bool locked, const QString &error);
    void phoneSmsThreadsReceived(const QVariantList &threads);
    void phoneSmsMessagesReceived(const QString &threadId, const QVariantList &messages);
    void phoneContactsReceived(const QVariantList &contacts);
    void phoneEventsReceived(const QVariantList &events);
    void phoneCallEventReceived(const QVariantMap &callInfo);
    void phoneCameraFrameReceived(const QByteArray &jpegBytes);
    void phoneCameraLockChanged(bool locked, bool hasPassword, const QString &error);
    void watchConnectionChanged();
    void watchTelemetryUpdated(const QVariantMap &telemetry);
    void watchScreenFrameReceived(const QByteArray &jpegBytes);
    void watchScreenStatusChanged(bool active, const QString &error);
    void watchVoicePromptReceived(const QByteArray &wavBytes, bool enrollOnly);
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
        bool isWatch = false;
        bool biometricReady = false;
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
        ClientState *owner = nullptr;
        qint64 totalBytes = 0;
        qint64 receivedBytes = 0;
        std::unique_ptr<QFile> file;
        std::unique_ptr<QEventLoopLocker> locker;
    };

    struct HttpRequestState {
        QTcpSocket *socket = nullptr;
        QByteArray buffer;
        bool headersParsed = false;
        QString method;
        QString rawTarget;
        QHash<QString, QString> headers;
        qint64 contentLength = 0;
        bool handlingUpload = false;
        QString uploadFileName;
        QString uploadTargetPath;
        std::unique_ptr<QFile> uploadFile;
        qint64 uploadWritten = 0;
        bool handled = false;
    };

    struct PendingFsRpc {
        QMutex mutex;
        QWaitCondition cond;
        bool done = false;
        QJsonObject response;
    };

    void loadPairedDevices();
    void savePairedDevices();
    bool isDeviceTokenValid(const QString &deviceId, const QString &token) const;
    void addOrUpdatePairedDevice(const QString &deviceId, const QString &name,
                                 const QString &model, const QString &token);

    void sendJson(QSslSocket *socket, const QJsonObject &obj);
    void sendJsonOffThread(QSslSocket *socket, std::function<QJsonObject()> work);
    void sendThemePalette(QSslSocket *socket);
    void writePhoneUnlockStateFile();
    void handlePacket(ClientState *client, const QJsonObject &obj);
    void handlePrivilegedPacket(ClientState *client, const QString &type, const QJsonObject &obj);
    void updateWatchScreenStream(int fps = 10, int quality = 55);
    void cleanupClientPtys(ClientState *client);
    void sendFileAsync(const QString &localPath, const QString &remoteDir);
    bool completeFsRpcIfMatched(const QJsonObject &obj);
    void failAllPendingFsRpcs(const QString &error);

    void processHttpSocketData(HttpRequestState *state);
    void dispatchHttpRequest(HttpRequestState *state, const QByteArray &body);
    void streamApkResponse(QTcpSocket *sock, bool headOnly, const QString &rangeHeader);
    void writeHttpResponse(QTcpSocket *sock, const QByteArray &status,
                           const QByteArray &contentType, const QByteArray &body,
                           const QByteArray &extraHeaders = {});
    bool isWebTokenValid(const QString &token) const;
    bool isPairingLockedOut() const;
    void recordPairingFailure();
    void resetPairingFailures();

    static QString detectBestLanIp();
    static QString generatePairingCode();
    static QString generateDeviceToken();

    Config m_config;
    PamAuth *m_pamAuth = nullptr;
    DesktopBridge *m_bridge = nullptr;
    WaylandInput *m_input = nullptr;
    MidiBridge *m_midi = nullptr;
    CallBridge *m_callBridge = nullptr;

    TlsCert m_tlsCert;
    QUdpSocket m_udpSocket;
    QSslServer m_tlsServer;
    QTcpServer m_httpServer;

    QString m_localIp;
    qint64 m_lastLocalIpCheckMs = 0;
    QByteArray m_lastPhoneUnlockJson;
    QString m_hostname;
    QString m_pairingCode;
    int m_pairingFailures = 0;
    qint64 m_pairingLockoutUntilMs = 0;
    QVariantList m_pairedDevices;
    QVariantMap m_themePalette;
    bool m_allowLiveScreen = true;
    bool m_allowOmarchyMenu = true;

    QHash<QSslSocket *, ClientState *> m_clients;
    ClientState *m_activeClient = nullptr;
    ClientState *m_watchClient = nullptr;
    QHash<QString, IncomingTransfer *> m_incomingTransfers;
    QSet<QString> m_webTokens;

    int m_phoneBattery = -1;
    bool m_phoneCharging = false;
    QString m_phoneWifi;
    int m_watchBattery = -1;
    bool m_watchCharging = false;
    QString m_watchWifi;
    bool m_watchBridgeEnabled = true;
    bool m_laptopWatchingScreen = false;
    bool m_phoneWatchingScreen = false;
    QString m_callState;
    QString m_callCaller;
    bool m_callMuted = false;
    qint64 m_callStartedAtMs = 0;
    QVariantList m_cachedContacts;
    QVariantList m_recentCallers;

    QMutex m_fsRpcMutex;
    QHash<QString, std::shared_ptr<PendingFsRpc>> m_pendingFsRpcs;
    QThreadPool m_workerPool;
    std::atomic<bool> m_shuttingDown{false};
    QString m_pendingAuthNonce;
    QString m_pendingAuthPurpose;
    QString m_pendingAuthCommand;
    qint64 m_pendingAuthExpiresAtMs = 0;
};

#pragma once

#include <QByteArray>
#include <QDBusMessage>
#include <QFileSystemWatcher>
#include <QImage>
#include <QMutex>
#include <QObject>
#include <QProcess>
#include <QSet>
#include <QThreadPool>
#include <QString>
#include <QTimer>
#include <QVariantList>
#include <QVariantMap>
#include <atomic>
#include <functional>
#include <memory>

class DesktopBridge : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool adbAvailable READ adbAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyAvailable READ scrcpyAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyRunning READ scrcpyRunning NOTIFY scrcpyRunningChanged)
    Q_PROPERTY(bool grimAvailable READ grimAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool webcamAvailable READ webcamAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool webcamActive READ webcamActive NOTIFY webcamChanged)
    Q_PROPERTY(bool wifiMicAvailable READ wifiMicAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool wifiMicActive READ wifiMicActive NOTIFY wifiMicChanged)
    Q_PROPERTY(bool wifiSpeakerActive READ wifiSpeakerActive NOTIFY wifiSpeakerChanged)
    Q_PROPERTY(bool sidecarActive READ sidecarActive NOTIFY sidecarChanged)
    Q_PROPERTY(bool liveScreenStreaming READ liveScreenStreaming NOTIFY liveScreenChanged)
    Q_PROPERTY(bool omarchyAvailable READ omarchyAvailable NOTIFY toolsChanged)
    Q_PROPERTY(QString adbStatus READ adbStatus NOTIFY adbChanged)
    Q_PROPERTY(QVariantList adbDevices READ adbDevices NOTIFY adbChanged)
    Q_PROPERTY(QVariantList customCommands READ customCommands NOTIFY customCommandsChanged)
    Q_PROPERTY(QString activeMediaSummary READ activeMediaSummary NOTIFY mediaChanged)

public:
    explicit DesktopBridge(const QString &configDir, QObject *parent = nullptr);
    ~DesktopBridge() override;

    bool adbAvailable() const { return !m_adbPath.isEmpty(); }
    bool scrcpyAvailable() const { return !m_scrcpyPath.isEmpty(); }
    bool scrcpyRunning() const { return m_scrcpyProcess != nullptr; }
    bool grimAvailable() const { return !m_grimPath.isEmpty(); }
    bool webcamAvailable() const { return !m_gstPath.isEmpty(); }
    bool webcamActive() const { return m_webcamProc != nullptr; }
    bool wifiMicAvailable() const { return !m_pwCatPath.isEmpty(); }
    bool wifiMicActive() const { return m_wifiMicProc != nullptr; }
    bool wifiSpeakerActive() const { return m_wifiSpeakerProc != nullptr; }
    bool sidecarActive() const { return m_sidecarActive; }
    QString sidecarMonitor() const { return m_sidecarOutput; }
    bool liveScreenStreaming() const { return m_screenTimer.isActive() || m_pipewireStreamActive; }
    bool omarchyAvailable() const { return !m_omarchyMenuPath.isEmpty(); }
    QString adbStatus() const { return m_adbStatus; }
    QVariantList adbDevices() const { return m_adbDevices; }
    QVariantList customCommands() const { return m_customCommands; }
    QString activeMediaSummary() const;

    void setClipboardSyncEnabled(bool enabled);
    void setClipboardText(const QString &text);
    QString clipboardText() const;
    void setClipboardImage(const QByteArray &pngBytes, const QString &hashHex = QString());
    QByteArray clipboardImagePng() const;

    void setDesktopNotificationPopups(bool enabled) { m_desktopNotificationPopups = enabled; }
    bool desktopNotificationPopups() const { return m_desktopNotificationPopups; }
    void setAppNotificationMuted(const QString &appName, bool muted);
    bool isAppNotificationMuted(const QString &appName) const;
    QStringList mutedNotificationApps() const;

    void showDesktopNotification(const QString &appName, const QString &title, const QString &body);
    void showOtpNotification(const QString &code, const QString &sender, const QString &appName, bool autoCopy = true);
    bool desktopDnd() const;
    void setDesktopDnd(bool enabled);
    void showIncomingCallNotification(const QString &caller, std::function<void(const QString &action)> onAction);
    void closeIncomingCallNotification();
    void ringLaptop();
    void startCallRing();
    void stopCallRing();
    void pauseMediaForCall();
    void resumeMediaAfterCall();
    void openSafeUrl(const QString &url);

    // Privileged laptop controls (called only after PAM session validation)
    QVariantMap readSystemStats();
    QVariantMap readMediaState();
    void setVolume(int percent);
    void adjustVolume(int deltaPercent);
    void toggleMute();
    void setBrightness(int percent);
    void adjustBrightness(int deltaPercent);
    void mediaAction(const QString &action);
    void seekMediaTo(qint64 positionMs);
    void switchWorkspace(int workspaceId);
    void focusWindow(const QString &address);
    void moveWindowToWorkspace(const QString &address, int workspaceId);
    QString windowBusyReason(const QString &address) const;
    void windowAction(const QString &action);
    void quickToggle(const QString &toggleId);
    void powerAction(const QString &action);
    void launchDesktopApp(const QString &appId);
    bool openUrlOnWorkspace(const QString &url, int workspaceId);
    bool launchAppByNameOnWorkspace(const QString &appQuery, int workspaceId);
    void controlBrowserPlay(const QString &urlMatch, const QString &urlToOpen, int workspaceId,
                            const QString &query,
                            std::function<void(bool ok, const QString &detail)> callback);
    QStringList readClipboardHistory(int maxItems = 12) const;
    void lockScreen();
    bool isScreenLocked() const;
    void unlockScreenWithPassword(const QString &password);
    bool backgroundServiceEnabled() const;
    bool setBackgroundServiceEnabled(bool enabled, QString *errorOut = nullptr);
    void captureScreenshot(std::function<void(bool ok, const QByteArray &png, const QString &error)> callback);

    // Live laptop screen stream (PipeWire ScreenCast 60fps + Wayland grim fallback)
    void startLiveScreen(const QString &monitor, double scale, int quality, int fps,
                         std::function<void(const QByteArray &jpeg, const QString &monitor)> onFrame);
    void stopLiveScreen();
    static QByteArray extractLatestJpegFrame(QByteArray *buffer);
    static QByteArray extractLatestJpegFrame(QByteArray *buffer, qsizetype *scanCursor);
    bool startVirtualWebcam();
    void stopVirtualWebcam();
    void feedVirtualWebcamFrame(const QByteArray &jpegBytes);
    void feedVirtualWebcamFrame(const QImage &frame);
    bool startWifiPhoneMic(int sampleRate = 48000, int channels = 1);
    void stopWifiPhoneMic();
    void feedWifiPhoneMicPcm(const QByteArray &pcmBytes);
    bool startLaptopAudioForward(std::function<void(const QByteArray &pcmBytes)> onPcm);
    void stopLaptopAudioForward();
    bool startSidecar(int width = 1600, int height = 1000, double scale = 1.0);
    void stopSidecar();
    QVariantList listMonitors() const;
    bool resolveMonitorExtent(const QString &monitor, double normX, double normY,
                              double *desktopNormX, double *desktopNormY) const;

    // Omarchy Menu integration
    QVariantList omarchyMenuItems(const QString &parentId, const QString &searchQuery = QString());
    bool resolveOmarchyMenuAction(const QString &itemId, QString *labelOut, QString *terminalCmdOut, QString *errorOut);
    bool execOmarchyMenuItem(const QString &itemId, QString *labelOut = nullptr, QString *errorOut = nullptr);
    bool triggerOmarchyMenuOnLaptop(const QString &verb, const QString &route = QStringLiteral("root"));

    // Custom commands
    void addCustomCommand(const QString &label, const QString &command);
    void removeCustomCommand(const QString &id);
    bool runCustomCommand(const QString &id, QString *errorOut = nullptr);

    // ADB & scrcpy
    void refreshTools();
    void refreshAdbDevices();
    void connectWirelessAdb(const QString &host, int port);
    void pairWirelessAdb(const QString &host, int port, const QString &pairingCode);
    void enableTcpipAdb();
    void installApkViaAdb(const QString &apkPath);
    void launchScrcpyScreen(bool turnScreenOff, bool stayAwake);
    void launchScrcpyCamera(const QString &facing);
    void stopScrcpy();

signals:
    void clipboardChangedByUser(const QString &text);
    void clipboardImageChangedByUser(const QByteArray &pngBytes, const QString &hashHex);
    void desktopDndChanged(bool enabled);
    void toolsChanged();
    void adbChanged();
    void scrcpyRunningChanged();
    void liveScreenChanged();
    void webcamChanged();
    void wifiMicChanged();
    void wifiSpeakerChanged();
    void sidecarChanged();
    void customCommandsChanged();
    void mediaChanged();
    void laptopNotificationReceived(const QVariantMap &notif);
    void statusMessage(const QString &msg, bool isError);

private slots:
    void onClipboardChanged();
    void captureNextScreenFrame();
    void checkDesktopNotifications();
    void onNotificationActionInvoked(quint32 id, const QString &actionKey);
    void onNotificationClosed(quint32 id, quint32 reason);
    void onPortalResponse(const QDBusMessage &msg);

private:
    struct OmarchyMenuItem {
        QString id;
        QString parent;
        QString kind;
        QString label;
        QString description;
        QString action;
        QString icon;
        QString checkedCmd;
        int order = 0;
    };

    void loadCustomCommands();
    void saveCustomCommands();
    QString findAdbBinary() const;
    QString findScrcpyBinary() const;
    QString findGrimBinary() const;
    QString findOmarchyMenuBinary() const;
    void runAdb(const QStringList &args, const QString &successMsg);
    QList<OmarchyMenuItem> parseOmarchyMenu() const;
    static QByteArray stripJsoncCommentsAndTrailingCommas(const QByteArray &raw);

    QString m_configDir;
    QString m_adbPath;
    QString m_scrcpyPath;
    QString m_grimPath;
    QString m_gstPath;
    QString m_pwCatPath;
    QString m_omarchyMenuPath;
    QString m_adbStatus;
    QVariantList m_adbDevices;
    QVariantList m_customCommands;
    QProcess *m_scrcpyProcess = nullptr;
    QString m_activeMediaSummary;
    QString m_pausedMprisService;

    QString ensureChimeWavPath() const;
    void playRingChimeOnce();
    void scanNotificationsDirectory(bool emitNew);

    QTimer m_screenTimer;
    QTimer m_callRingTimer;
    QProcess *m_callRingProc = nullptr;
    quint32 m_callNotifId = 0;
    std::function<void(const QString &)> m_callNotifCallback;
    bool m_callNotifSignalsConnected = false;
    QFileSystemWatcher m_notifWatcher;
    QSet<QString> m_seenDesktopNotifKeys;
    QHash<QString, QString> m_cachedWindowBusy;
    bool m_screenCaptureBusy = false;
    QProcess *m_screenProc = nullptr;
    QProcess *m_pipewireScreenProc = nullptr;
    QByteArray m_mjpegStreamBuf;
    qsizetype m_mjpegScanOffset = 0;
    bool m_pipewireStreamActive = false;
    QString m_screenCastSessionPath;
    quint64 m_screenStreamSeq = 0;
    QProcess *m_webcamProc = nullptr;
    QProcess *m_wifiMicProc = nullptr;
    QProcess *m_wifiSpeakerProc = nullptr;
    std::function<void(const QByteArray &)> m_audioForwardCallback;
    bool m_sidecarActive = false;
    QString m_sidecarOutput;
    QString m_screenMonitor;
    double m_screenScale = 0.45;
    int m_screenQuality = 65;
    int m_screenFps = 10;
    std::function<void(const QByteArray &, const QString &)> m_screenFrameCallback;

    void startGrimScreenLoop();
    void startPipeWireScreenCast(quint64 seq);
    void launchPipeWireMjpegPipeline(quint64 seq, int fd, quint32 nodeId, int srcWidth, int srcHeight,
                                     bool allowHardware = true);
    void watchPortalRequest(const QString &requestPath, std::function<void(uint, const QVariantMap &)> cb);
    QHash<QString, std::function<void(uint, const QVariantMap &)>> m_portalCallbacks;

    bool m_desktopNotificationPopups = true;
    QSet<QString> m_mutedNotificationApps;
    QHash<QString, qint64> m_recentNotifPopupsMs;

    bool m_clipboardSyncEnabled = true;
    bool m_suppressNextClipboard = false;
    QString m_lastClipboardText;
    QString m_lastClipboardImageHash;
    std::atomic<quint64> m_clipboardEncodeSeq{0};
    QThreadPool m_clipboardPool;
    bool m_desktopDnd = false;

    quint64 m_prevCpuTotal = 0;
    quint64 m_prevCpuIdle = 0;
    qint64 m_lastCpuSampleMs = 0;
    int m_lastCpuPercent = 0;

    struct OmarchyMenuCache {
        QMutex mutex;
        QList<OmarchyMenuItem> staticItems;
        QList<OmarchyMenuItem> desktopItems;
        QList<OmarchyMenuItem> mergedItems;
        qint64 menuCacheMs = 0;
        qint64 desktopCacheMs = 0;
        std::atomic<bool> refreshing{false};
    };
    void scheduleOmarchyMenuRefresh() const;
    static QList<OmarchyMenuItem> buildOmarchyMenuItems(const std::shared_ptr<OmarchyMenuCache> &cache, bool forceDesktopRescan);
    std::shared_ptr<OmarchyMenuCache> m_omarchyMenuState;
    mutable QVariantList m_monitorsCache;
    mutable qint64 m_monitorsCacheMs = 0;
    mutable QMutex m_statsMutex;
    mutable QMutex m_mediaMutex;
    std::atomic<bool> m_liveScreenFlag{false};
    std::atomic<bool> m_omarchyAvailableFlag{false};
    std::atomic<bool> m_grimAvailableFlag{false};
};

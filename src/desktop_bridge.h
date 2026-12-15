#pragma once

#include <QByteArray>
#include <QFileSystemWatcher>
#include <QObject>
#include <QProcess>
#include <QSet>
#include <QString>
#include <QTimer>
#include <QVariantList>
#include <QVariantMap>
#include <functional>

class DesktopBridge : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool adbAvailable READ adbAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyAvailable READ scrcpyAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyRunning READ scrcpyRunning NOTIFY scrcpyRunningChanged)
    Q_PROPERTY(bool grimAvailable READ grimAvailable NOTIFY toolsChanged)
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
    bool liveScreenStreaming() const { return m_screenTimer.isActive(); }
    bool omarchyAvailable() const { return !m_omarchyMenuPath.isEmpty(); }
    QString adbStatus() const { return m_adbStatus; }
    QVariantList adbDevices() const { return m_adbDevices; }
    QVariantList customCommands() const { return m_customCommands; }
    QString activeMediaSummary() const { return m_activeMediaSummary; }

    void setClipboardSyncEnabled(bool enabled);
    void setClipboardText(const QString &text);
    QString clipboardText() const;

    void showDesktopNotification(const QString &appName, const QString &title, const QString &body);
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
    void toggleMute();
    void setBrightness(int percent);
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
    QStringList readClipboardHistory(int maxItems = 12) const;
    void lockScreen();
    bool isScreenLocked() const;
    void unlockScreenWithPassword(const QString &password);
    bool backgroundServiceEnabled() const;
    bool setBackgroundServiceEnabled(bool enabled, QString *errorOut = nullptr);
    void captureScreenshot(std::function<void(bool ok, const QByteArray &png, const QString &error)> callback);

    // Live laptop screen stream (Wayland grim)
    void startLiveScreen(const QString &monitor, double scale, int quality, int fps,
                         std::function<void(const QByteArray &jpeg, const QString &monitor)> onFrame);
    void stopLiveScreen();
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
    void toolsChanged();
    void adbChanged();
    void scrcpyRunningChanged();
    void liveScreenChanged();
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
    QString m_screenMonitor;
    double m_screenScale = 0.45;
    int m_screenQuality = 65;
    std::function<void(const QByteArray &, const QString &)> m_screenFrameCallback;

    bool m_clipboardSyncEnabled = true;
    bool m_suppressNextClipboard = false;
    QString m_lastClipboardText;

    quint64 m_prevCpuTotal = 0;
    quint64 m_prevCpuIdle = 0;
    qint64 m_lastCpuSampleMs = 0;
    int m_lastCpuPercent = 0;
};

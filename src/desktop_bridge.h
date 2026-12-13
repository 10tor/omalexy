#pragma once

#include <QByteArray>
#include <QObject>
#include <QProcess>
#include <QString>
#include <QVariantList>
#include <QVariantMap>
#include <functional>

class DesktopBridge : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool adbAvailable READ adbAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyAvailable READ scrcpyAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyRunning READ scrcpyRunning NOTIFY scrcpyRunningChanged)
    Q_PROPERTY(QString adbStatus READ adbStatus NOTIFY adbChanged)
    Q_PROPERTY(QVariantList adbDevices READ adbDevices NOTIFY adbChanged)
    Q_PROPERTY(QVariantList customCommands READ customCommands NOTIFY customCommandsChanged)

public:
    explicit DesktopBridge(const QString &configDir, QObject *parent = nullptr);
    ~DesktopBridge() override;

    bool adbAvailable() const { return !m_adbPath.isEmpty(); }
    bool scrcpyAvailable() const { return !m_scrcpyPath.isEmpty(); }
    bool scrcpyRunning() const { return m_scrcpyProcess != nullptr; }
    QString adbStatus() const { return m_adbStatus; }
    QVariantList adbDevices() const { return m_adbDevices; }
    QVariantList customCommands() const { return m_customCommands; }

    void setClipboardSyncEnabled(bool enabled);
    void setClipboardText(const QString &text);
    QString clipboardText() const;

    void showDesktopNotification(const QString &appName, const QString &title, const QString &body);
    void ringLaptop();
    void openSafeUrl(const QString &url);

    // Privileged laptop controls (called only after PAM session validation)
    QVariantMap readSystemStats();
    void setVolume(int percent);
    void toggleMute();
    void setBrightness(int percent);
    void mediaAction(const QString &action);
    void switchWorkspace(int workspaceId);
    void lockScreen();
    void captureScreenshot(std::function<void(bool ok, const QByteArray &png, const QString &error)> callback);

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
    void customCommandsChanged();
    void statusMessage(const QString &msg, bool isError);

private slots:
    void onClipboardChanged();

private:
    void loadCustomCommands();
    void saveCustomCommands();
    QString findAdbBinary() const;
    QString findScrcpyBinary() const;
    void runAdb(const QStringList &args, const QString &successMsg);

    QString m_configDir;
    QString m_adbPath;
    QString m_scrcpyPath;
    QString m_adbStatus;
    QVariantList m_adbDevices;
    QVariantList m_customCommands;
    QProcess *m_scrcpyProcess = nullptr;

    bool m_clipboardSyncEnabled = true;
    bool m_suppressNextClipboard = false;
    QString m_lastClipboardText;

    quint64 m_prevCpuTotal = 0;
    quint64 m_prevCpuIdle = 0;
};

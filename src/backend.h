#pragma once

#include <QObject>
#include <QString>
#include <QStringList>
#include <QThreadPool>
#include <QVariantList>
#include <QVariantMap>
#include <memory>

#include "call_bridge.h"
#include "camera_provider.h"
#include "desktop_bridge.h"
#include "filepicker.h"
#include "midi_bridge.h"
#include "network_server.h"
#include "pam_auth.h"
#include "phone_fuse.h"
#include "qr_provider.h"
#include "voice_agent.h"
#include "wayland_input.h"

class QWindow;

class Backend : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool phoneConnected READ phoneConnected NOTIFY connectionChanged)
    Q_PROPERTY(QString deviceName READ deviceName NOTIFY connectionChanged)
    Q_PROPERTY(QString deviceModel READ deviceModel NOTIFY connectionChanged)
    Q_PROPERTY(QString deviceIp READ deviceIp NOTIFY connectionChanged)
    Q_PROPERTY(QString hostName READ hostName NOTIFY pairingChanged)
    Q_PROPERTY(QString localIp READ localIp NOTIFY pairingChanged)
    Q_PROPERTY(int tlsPort READ tlsPort NOTIFY pairingChanged)
    Q_PROPERTY(int httpPort READ httpPort NOTIFY pairingChanged)
    Q_PROPERTY(QString pairingCode READ pairingCode NOTIFY pairingChanged)
    Q_PROPERTY(QString pairQrSource READ pairQrSource NOTIFY pairingChanged)
    Q_PROPERTY(QString apkQrSource READ apkQrSource NOTIFY pairingChanged)
    Q_PROPERTY(bool apkAvailable READ apkAvailable NOTIFY pairingChanged)
    Q_PROPERTY(QVariantList pairedDevices READ pairedDevices NOTIFY pairedDevicesChanged)

    Q_PROPERTY(int phoneBattery READ phoneBattery NOTIFY telemetryChanged)
    Q_PROPERTY(bool phoneCharging READ phoneCharging NOTIFY telemetryChanged)
    Q_PROPERTY(QString phoneWifi READ phoneWifi NOTIFY telemetryChanged)

    Q_PROPERTY(bool clipboardSyncEnabled READ clipboardSyncEnabled WRITE setClipboardSyncEnabled NOTIFY clipboardSyncChanged)
    Q_PROPERTY(QString latestClipboard READ latestClipboard NOTIFY latestClipboardChanged)
    Q_PROPERTY(QString transferStatus READ transferStatus NOTIFY transferChanged)
    Q_PROPERTY(double transferProgress READ transferProgress NOTIFY transferChanged)

    Q_PROPERTY(QString phonePath READ phonePath NOTIFY phoneFilesChanged)
    Q_PROPERTY(QVariantList phoneEntries READ phoneEntries NOTIFY phoneFilesChanged)
    Q_PROPERTY(bool phoneFilesLocked READ phoneFilesLocked NOTIFY phoneFilesChanged)
    Q_PROPERTY(QString phoneFileUnlockError READ phoneFileUnlockError NOTIFY phoneFilesChanged)
    Q_PROPERTY(bool phoneMounted READ phoneMounted NOTIFY phoneMountChanged)
    Q_PROPERTY(QString phoneMountPath READ phoneMountPath NOTIFY phoneMountChanged)

    Q_PROPERTY(QVariantList phoneNotifications READ phoneNotifications NOTIFY notificationsChanged)
    Q_PROPERTY(bool desktopNotificationPopups READ desktopNotificationPopups WRITE setDesktopNotificationPopups NOTIFY notificationPolicyChanged)
    Q_PROPERTY(QVariantList phoneEvents READ phoneEvents NOTIFY eventsChanged)
    Q_PROPERTY(QVariantList smsThreads READ smsThreads NOTIFY smsChanged)
    Q_PROPERTY(QVariantList smsMessages READ smsMessages NOTIFY smsChanged)
    Q_PROPERTY(QString activeSmsThreadId READ activeSmsThreadId NOTIFY smsChanged)
    Q_PROPERTY(QVariantList phoneContacts READ phoneContacts NOTIFY contactsChanged)
    Q_PROPERTY(QString incomingCallText READ incomingCallText NOTIFY callChanged)
    Q_PROPERTY(QString incomingCallState READ incomingCallState NOTIFY callChanged)
    Q_PROPERTY(bool callMuted READ callMuted NOTIFY callChanged)
    Q_PROPERTY(bool callSpeaker READ callSpeaker NOTIFY callChanged)
    Q_PROPERTY(qint64 callStartedAtMs READ callStartedAtMs NOTIFY callChanged)
    Q_PROPERTY(bool hfpAvailable READ hfpAvailable NOTIFY callAudioChanged)
    Q_PROPERTY(bool hfpConnected READ hfpConnected NOTIFY callAudioChanged)
    Q_PROPERTY(bool hfpPaired READ hfpPaired NOTIFY callAudioChanged)
    Q_PROPERTY(QString hfpDeviceName READ hfpDeviceName NOTIFY callAudioChanged)
    Q_PROPERTY(bool callAudioActive READ callAudioActive NOTIFY callAudioChanged)

    Q_PROPERTY(bool adbAvailable READ adbAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyAvailable READ scrcpyAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool grimAvailable READ grimAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool omarchyAvailable READ omarchyAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool scrcpyRunning READ scrcpyRunning NOTIFY scrcpyRunningChanged)
    Q_PROPERTY(bool liveScreenStreaming READ liveScreenStreaming NOTIFY liveScreenChanged)
    Q_PROPERTY(QString adbStatus READ adbStatus NOTIFY adbChanged)
    Q_PROPERTY(QVariantList adbDevices READ adbDevices NOTIFY adbChanged)
    Q_PROPERTY(bool phoneCameraStreaming READ phoneCameraStreaming NOTIFY cameraChanged)
    Q_PROPERTY(QString phoneCameraFacing READ phoneCameraFacing NOTIFY cameraChanged)
    Q_PROPERTY(bool phoneCameraLocked READ phoneCameraLocked NOTIFY cameraChanged)
    Q_PROPERTY(bool phoneCameraHasPassword READ phoneCameraHasPassword NOTIFY cameraChanged)
    Q_PROPERTY(QString phoneCameraUnlockError READ phoneCameraUnlockError NOTIFY cameraChanged)
    Q_PROPERTY(bool webcamAvailable READ webcamAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool webcamActive READ webcamActive NOTIFY webcamChanged)
    Q_PROPERTY(bool wifiMicAvailable READ wifiMicAvailable NOTIFY toolsChanged)
    Q_PROPERTY(bool wifiMicActive READ wifiMicActive NOTIFY wifiMicChanged)
    Q_PROPERTY(bool sidecarActive READ sidecarActive NOTIFY sidecarChanged)
    Q_PROPERTY(int cameraFrameCounter READ cameraFrameCounter NOTIFY cameraChanged)

    Q_PROPERTY(bool watchConnected READ watchConnected NOTIFY watchChanged)
    Q_PROPERTY(QString watchName READ watchName NOTIFY watchChanged)
    Q_PROPERTY(QString watchIp READ watchIp NOTIFY watchChanged)
    Q_PROPERTY(int watchBattery READ watchBattery NOTIFY watchChanged)
    Q_PROPERTY(bool watchCharging READ watchCharging NOTIFY watchChanged)
    Q_PROPERTY(QString watchWifi READ watchWifi NOTIFY watchChanged)
    Q_PROPERTY(bool watchBridgeEnabled READ watchBridgeEnabled NOTIFY watchChanged)
    Q_PROPERTY(bool watchInputUnlocked READ watchInputUnlocked NOTIFY watchChanged)
    Q_PROPERTY(bool watchScreenStreaming READ watchScreenStreaming NOTIFY watchScreenChanged)
    Q_PROPERTY(int watchScreenCounter READ watchScreenCounter NOTIFY watchScreenChanged)
    Q_PROPERTY(QString watchScreenError READ watchScreenError NOTIFY watchScreenChanged)
    Q_PROPERTY(QString watchBtKeyboard READ watchBtKeyboard NOTIFY watchChanged)
    Q_PROPERTY(QString watchBtMouse READ watchBtMouse NOTIFY watchChanged)
    Q_PROPERTY(QString watchLastKey READ watchLastKey NOTIFY watchChanged)
    Q_PROPERTY(bool voiceEnrolled READ voiceEnrolled NOTIFY voiceChanged)
    Q_PROPERTY(int voiceSampleCount READ voiceSampleCount NOTIFY voiceChanged)
    Q_PROPERTY(bool voiceMatchEnabled READ voiceMatchEnabled WRITE setVoiceMatchEnabled NOTIFY voiceChanged)
    Q_PROPERTY(bool voiceBusy READ voiceBusy NOTIFY voiceChanged)
    Q_PROPERTY(QString voiceLastTranscript READ voiceLastTranscript NOTIFY voiceChanged)
    Q_PROPERTY(QString voiceLastReply READ voiceLastReply NOTIFY voiceChanged)
    Q_PROPERTY(double voiceLastScore READ voiceLastScore NOTIFY voiceChanged)
    Q_PROPERTY(QString voicePendingApproval READ voicePendingApproval NOTIFY voiceChanged)
    Q_PROPERTY(QString voiceTtsStyle READ voiceTtsStyle WRITE setVoiceTtsStyle NOTIFY voiceChanged)

    Q_PROPERTY(bool midiAvailable READ midiAvailable NOTIFY midiChanged)
    Q_PROPERTY(QString midiPortName READ midiPortName NOTIFY midiChanged)
    Q_PROPERTY(QString activeMediaSummary READ activeMediaSummary NOTIFY mediaChanged)
    Q_PROPERTY(bool allowLiveScreen READ allowLiveScreen WRITE setAllowLiveScreen NOTIFY remotePolicyChanged)
    Q_PROPERTY(bool allowOmarchyMenu READ allowOmarchyMenu WRITE setAllowOmarchyMenu NOTIFY remotePolicyChanged)
    Q_PROPERTY(bool backgroundServiceEnabled READ backgroundServiceEnabled WRITE setBackgroundServiceEnabled NOTIFY backgroundServiceChanged)

    Q_PROPERTY(int activeRemoteSessions READ activeRemoteSessions NOTIFY securityChanged)
    Q_PROPERTY(int failedAuthAttempts READ failedAuthAttempts NOTIFY securityChanged)
    Q_PROPERTY(bool authLockedOut READ authLockedOut NOTIFY securityChanged)
    Q_PROPERTY(QVariantList customCommands READ customCommands NOTIFY customCommandsChanged)

    Q_PROPERTY(QString statusText READ statusText NOTIFY statusChanged)
    Q_PROPERTY(bool statusIsError READ statusIsError NOTIFY statusChanged)
    Q_PROPERTY(QVariantList activityLog READ activityLog NOTIFY activityChanged)

public:
    struct Options {
        QString configDir;
        QString downloadDir;
        QString apkPath;
        quint16 discoveryPort = 45920;
        quint16 tlsPort = 45921;
        quint16 httpPort = 45922;
        bool startServer = true;
        FilePicker *filePicker = nullptr;
        PamAuth::VerifierFn authVerifier = nullptr;
    };

    explicit Backend(QObject *parent = nullptr);
    explicit Backend(const Options &opts, QObject *parent = nullptr);
    ~Backend() override;

    QrProvider *createQrProvider();
    CameraProvider *createCameraProvider();
    CameraProvider *createWatchScreenProvider();

    void setWindow(QWindow *window) { m_window = window; }
    void setThemePalette(const QVariantMap &palette);

    bool phoneConnected() const { return m_server->isPhoneConnected(); }
    QString deviceName() const { return m_server->connectedDeviceName(); }
    QString deviceModel() const { return m_server->connectedDeviceModel(); }
    QString deviceIp() const { return m_server->connectedDeviceIp(); }
    QString hostName() const { return m_server->hostname(); }
    QString localIp() const { return m_server->localIp(); }
    int tlsPort() const { return m_server->tlsPort(); }
    int httpPort() const { return m_server->httpPort(); }
    QString pairingCode() const { return m_server->pairingCode(); }
    QString pairQrSource() const { return QStringLiteral("image://qr/pair?v=%1").arg(m_qrVersion); }
    QString apkQrSource() const { return QStringLiteral("image://qr/apk?v=%1").arg(m_qrVersion); }
    bool apkAvailable() const { return m_server->apkExists(); }
    QVariantList pairedDevices() const { return m_server->pairedDevices(); }

    int phoneBattery() const { return m_phoneBattery; }
    bool phoneCharging() const { return m_phoneCharging; }
    QString phoneWifi() const { return m_phoneWifi; }

    bool clipboardSyncEnabled() const { return m_clipboardSyncEnabled; }
    void setClipboardSyncEnabled(bool enabled);
    QString latestClipboard() const { return m_latestClipboard; }
    QString transferStatus() const { return m_transferStatus; }
    double transferProgress() const { return m_transferProgress; }

    QString phonePath() const { return m_phonePath; }
    QVariantList phoneEntries() const { return m_phoneEntries; }
    bool phoneFilesLocked() const { return m_phoneFilesLocked; }
    QString phoneFileUnlockError() const { return m_phoneFileUnlockError; }
    bool phoneMounted() const { return m_phoneFuse && m_phoneFuse->isMounted(); }
    QString phoneMountPath() const { return m_phoneFuse ? m_phoneFuse->mountPoint() : PhoneFuse::defaultMountPoint(); }

    QVariantList phoneNotifications() const { return m_phoneNotifications; }
    bool desktopNotificationPopups() const { return m_bridge->desktopNotificationPopups(); }
    void setDesktopNotificationPopups(bool enabled);
    QVariantList phoneEvents() const { return m_phoneEvents; }
    QVariantList smsThreads() const { return m_smsThreads; }
    QVariantList smsMessages() const { return m_smsMessages; }
    QString activeSmsThreadId() const { return m_activeSmsThreadId; }
    QVariantList phoneContacts() const { return m_phoneContacts; }
    QString incomingCallText() const { return m_incomingCallText; }
    QString incomingCallState() const { return m_incomingCallState; }
    bool callMuted() const { return m_callMuted; }
    bool callSpeaker() const { return m_callSpeaker; }
    qint64 callStartedAtMs() const { return m_callStartedAtMs; }
    bool hfpAvailable() const { return m_callBridge && m_callBridge->hfpAvailable(); }
    bool hfpConnected() const { return m_callBridge && m_callBridge->hfpConnected(); }
    bool hfpPaired() const { return m_callBridge && m_callBridge->hfpPaired(); }
    QString hfpDeviceName() const { return m_callBridge ? m_callBridge->hfpDeviceName() : QString(); }
    bool callAudioActive() const { return m_callBridge && m_callBridge->callAudioActive(); }

    bool adbAvailable() const { return m_bridge->adbAvailable(); }
    bool scrcpyAvailable() const { return m_bridge->scrcpyAvailable(); }
    bool grimAvailable() const { return m_bridge->grimAvailable(); }
    bool omarchyAvailable() const { return m_bridge->omarchyAvailable(); }
    bool scrcpyRunning() const { return m_bridge->scrcpyRunning(); }
    bool liveScreenStreaming() const { return m_bridge->liveScreenStreaming(); }
    QString adbStatus() const { return m_bridge->adbStatus(); }
    QVariantList adbDevices() const { return m_bridge->adbDevices(); }
    bool phoneCameraStreaming() const { return m_phoneCameraStreaming; }
    QString phoneCameraFacing() const { return m_phoneCameraFacing; }
    bool phoneCameraLocked() const { return m_phoneCameraLocked; }
    bool phoneCameraHasPassword() const { return m_phoneCameraHasPassword; }
    QString phoneCameraUnlockError() const { return m_phoneCameraUnlockError; }
    bool webcamAvailable() const { return m_bridge->webcamAvailable(); }
    bool webcamActive() const { return m_bridge->webcamActive(); }
    bool wifiMicAvailable() const { return m_bridge->wifiMicAvailable(); }
    bool wifiMicActive() const { return m_bridge->wifiMicActive(); }
    bool sidecarActive() const { return m_bridge->sidecarActive(); }
    int cameraFrameCounter() const { return m_cameraFrameCounter; }
    bool watchConnected() const { return m_server->isWatchConnected(); }
    QString watchName() const { return m_server->watchDeviceName(); }
    QString watchIp() const { return m_server->watchDeviceIp(); }
    int watchBattery() const { return m_watchBattery; }
    bool watchCharging() const { return m_watchCharging; }
    QString watchWifi() const { return m_watchWifi; }
    bool watchBridgeEnabled() const { return m_server->watchBridgeEnabled(); }
    bool watchInputUnlocked() const { return m_server->isWatchInputUnlocked(); }
    bool watchScreenStreaming() const { return m_watchScreenStreaming; }
    int watchScreenCounter() const { return m_watchScreenCounter; }
    QString watchScreenError() const { return m_watchScreenError; }
    QString watchBtKeyboard() const { return m_watchBtKeyboard; }
    QString watchBtMouse() const { return m_watchBtMouse; }
    QString watchLastKey() const { return m_watchLastKey; }
    bool voiceEnrolled() const { return m_voiceAgent && m_voiceAgent->isEnrolled(); }
    int voiceSampleCount() const { return m_voiceAgent ? m_voiceAgent->enrolledSamples() : 0; }
    bool voiceMatchEnabled() const { return m_voiceAgent && m_voiceAgent->voiceMatchEnabled(); }
    void setVoiceMatchEnabled(bool enabled);
    bool voiceBusy() const { return m_voiceBusy; }
    QString voiceLastTranscript() const { return m_voiceLastTranscript; }
    QString voiceLastReply() const { return m_voiceLastReply; }
    double voiceLastScore() const { return m_voiceLastScore; }
    QString voicePendingApproval() const { return m_voicePendingApproval; }
    QString voiceTtsStyle() const { return m_voiceAgent ? m_voiceAgent->ttsVoice() : QStringLiteral("ava"); }
    void setVoiceTtsStyle(const QString &style);
    QVariantMap continuitySnapshot() const;

    bool midiAvailable() const { return m_midi ? m_midi->isAvailable() : false; }
    QString midiPortName() const { return m_midi ? m_midi->portName() : QString(); }
    QString activeMediaSummary() const { return m_bridge->activeMediaSummary(); }
    bool allowLiveScreen() const { return m_server->allowLiveScreen(); }
    void setAllowLiveScreen(bool allow);
    bool allowOmarchyMenu() const { return m_server->allowOmarchyMenu(); }
    void setAllowOmarchyMenu(bool allow);
    bool backgroundServiceEnabled() const { return m_bridge->backgroundServiceEnabled(); }
    void setBackgroundServiceEnabled(bool enabled);

    int activeRemoteSessions() const { return m_pamAuth->activeSessionCount(); }
    int failedAuthAttempts() const { return m_pamAuth->failedAttempts(); }
    bool authLockedOut() const { return m_pamAuth->lockedOut(); }
    QVariantList customCommands() const { return m_bridge->customCommands(); }

    QString statusText() const { return m_statusText; }
    bool statusIsError() const { return m_statusIsError; }
    QVariantList activityLog() const { return m_activityLog; }

    NetworkServer *server() const { return m_server.get(); }
    PamAuth *pamAuth() const { return m_pamAuth.get(); }
    DesktopBridge *bridge() const { return m_bridge.get(); }

    Q_INVOKABLE void regenerateCode();
    Q_INVOKABLE void disconnectPhone();
    Q_INVOKABLE void unpairDevice(const QString &deviceId);
    Q_INVOKABLE void ringPhone(bool active = true);
    Q_INVOKABLE void respondToCall(const QString &action);
    Q_INVOKABLE void dialNumber(const QString &number);
    Q_INVOKABLE void refreshContacts();
    Q_INVOKABLE void enableLaptopCallAudio();

    Q_INVOKABLE void sendFilesPrompt();
    Q_INVOKABLE void sendFilePaths(const QStringList &paths);
    Q_INVOKABLE void sendClipboardNow();
    Q_INVOKABLE void sendTextToPhone(const QString &text);
    Q_INVOKABLE void sendUrlToPhone(const QString &url);
    Q_INVOKABLE void copyPairingCode();

    Q_INVOKABLE void browsePhonePath(const QString &path);
    Q_INVOKABLE void browsePhoneParent();
    Q_INVOKABLE void unlockPhoneFiles(const QString &password);
    Q_INVOKABLE void lockPhoneFiles();
    Q_INVOKABLE void downloadPhoneFile(const QString &remotePath);
    Q_INVOKABLE void mountPhoneFiles();
    Q_INVOKABLE void unmountPhoneFiles();
    Q_INVOKABLE void openPhoneInFiles();
    Q_INVOKABLE void toggleWifiMic();
    Q_INVOKABLE void toggleSidecar();
    Q_INVOKABLE void toggleDndSync();
    Q_INVOKABLE void openHandoffUrl();
    Q_INVOKABLE void sendLaptopTabHandoff(const QString &url, const QString &title);

    Q_INVOKABLE void replyNotification(const QString &key, const QString &text);
    Q_INVOKABLE void dismissNotification(const QString &key);
    Q_INVOKABLE void clearAllNotifications();
    Q_INVOKABLE void toggleMuteNotificationApp(const QString &appName);
    Q_INVOKABLE bool isNotificationAppMuted(const QString &appName) const;
    Q_INVOKABLE void refreshPhoneEvents();
    Q_INVOKABLE void refreshSmsThreads();
    Q_INVOKABLE void openSmsThread(const QString &threadId);
    Q_INVOKABLE void sendSms(const QString &address, const QString &body);

    Q_INVOKABLE void refreshAdb();
    Q_INVOKABLE void connectWirelessAdb(const QString &host, int port);
    Q_INVOKABLE void pairWirelessAdb(const QString &host, int port, const QString &code);
    Q_INVOKABLE void enableTcpipAdb();
    Q_INVOKABLE void installApkOnPhone();
    Q_INVOKABLE void startMirror(bool turnScreenOff, bool stayAwake);
    Q_INVOKABLE void startScrcpyCamera(const QString &facing);
    Q_INVOKABLE void stopScrcpy();
    Q_INVOKABLE void stopLiveScreen();
    Q_INVOKABLE void togglePhoneCameraStream(const QString &facing);
    Q_INVOKABLE void toggleVirtualWebcam(const QString &facing);
    Q_INVOKABLE void unlockPhoneCamera(const QString &password, const QString &facing);
    Q_INVOKABLE void lockPhoneCamera();
    Q_INVOKABLE void promptPhoneCameraApproval(const QString &facing);

    Q_INVOKABLE void disconnectWatch();
    Q_INVOKABLE void unlockWatchInput(const QString &password);
    Q_INVOKABLE void toggleWatchScreenStream();
    Q_INVOKABLE void stopWatchScreenStream();
    Q_INVOKABLE void sendWatchTap(double normX, double normY);
    Q_INVOKABLE void sendWatchSwipe(double startX, double startY, double endX, double endY);
    Q_INVOKABLE void sendWatchAction(const QString &action);
    Q_INVOKABLE void sendWatchText(const QString &text);
    Q_INVOKABLE void toggleWatchBridge();
    Q_INVOKABLE void ringWatch(bool active = true);
    Q_INVOKABLE void triggerWatchVoice(bool enrollOnly = false);
    Q_INVOKABLE void clearVoiceprint();
    Q_INVOKABLE void approvePendingVoiceTask();
    Q_INVOKABLE void cancelPendingVoiceTask();
    Q_INVOKABLE void speakOnWatch(const QString &text);

    Q_INVOKABLE void lockRemoteAccess();
    Q_INVOKABLE void addCustomCommand(const QString &label, const QString &command);
    Q_INVOKABLE void removeCustomCommand(const QString &id);

signals:
    void continuityJsonChanged(const QByteArray &json);
    void connectionChanged();
    void pairingChanged();
    void pairedDevicesChanged();
    void telemetryChanged();
    void clipboardSyncChanged();
    void latestClipboardChanged();
    void transferChanged();
    void phoneFilesChanged();
    void phoneMountChanged();
    void notificationsChanged();
    void notificationPolicyChanged();
    void eventsChanged();
    void smsChanged();
    void contactsChanged();
    void callChanged();
    void callAudioChanged();
    void toolsChanged();
    void scrcpyRunningChanged();
    void liveScreenChanged();
    void webcamChanged();
    void wifiMicChanged();
    void sidecarChanged();
    void continuityChanged();
    void adbChanged();
    void cameraChanged();
    void watchChanged();
    void watchScreenChanged();
    void voiceChanged();
    void midiChanged();
    void mediaChanged();
    void remotePolicyChanged();
    void backgroundServiceChanged();
    void securityChanged();
    void customCommandsChanged();
    void statusChanged();
    void activityChanged();

private:
    void init(const Options &opts);
    void refreshQrPayloads();
    void pushLog(const QString &msg, bool isError);
    bool tryFastVoiceIntent(const QString &prompt);
    void executeVoiceAgyPrompt(const QString &prompt);
    static QString defaultApkPath();

    QWindow *m_window = nullptr;
    QrProvider *m_qrProvider = nullptr;
    CameraProvider *m_cameraProvider = nullptr;
    CameraProvider *m_watchScreenProvider = nullptr;
    std::unique_ptr<FilePicker> m_ownedPicker;
    FilePicker *m_picker = nullptr;

    std::unique_ptr<PamAuth> m_pamAuth;
    std::unique_ptr<DesktopBridge> m_bridge;
    std::unique_ptr<WaylandInput> m_input;
    std::unique_ptr<MidiBridge> m_midi;
    std::unique_ptr<CallBridge> m_callBridge;
    std::unique_ptr<VoiceAgent> m_voiceAgent;
    std::unique_ptr<NetworkServer> m_server;
    std::unique_ptr<PhoneFuse> m_phoneFuse;
    QThreadPool m_voiceStatsPool;

    bool m_autoMountPhoneFiles = true;
    bool m_startServerEnabled = false;
    QString m_latestOtpCode;
    QString m_latestOtpSender;
    QString m_handoffUrl;
    QString m_handoffTitle;
    QByteArray m_lastContinuityJson;
    struct ContinuityWriter;
    static void scheduleContinuityWrite(Backend *owner,
                                        const std::shared_ptr<ContinuityWriter> &writer,
                                        const QString &dirPath,
                                        const QByteArray &payload);
    std::shared_ptr<ContinuityWriter> m_continuityWriter;

    int m_qrVersion = 1;
    int m_phoneBattery = -1;
    bool m_phoneCharging = false;
    QString m_phoneWifi;

    bool m_clipboardSyncEnabled = true;
    QString m_latestClipboard;
    QString m_transferStatus;
    double m_transferProgress = 0.0;

    QString m_phonePath = QStringLiteral("/sdcard");
    QVariantList m_phoneEntries;
    bool m_phoneFilesLocked = false;
    QString m_phoneFileUnlockError;

    QVariantList m_phoneNotifications;
    QVariantList m_phoneEvents;
    QVariantList m_smsThreads;
    QVariantList m_smsMessages;
    QString m_activeSmsThreadId;
    QVariantList m_phoneContacts;
    QString m_incomingCallText;
    QString m_incomingCallState;
    QString m_callCaller;
    bool m_callMuted = false;
    bool m_callSpeaker = false;
    qint64 m_callStartedAtMs = 0;

    bool m_phoneCameraStreaming = false;
    QString m_phoneCameraFacing = QStringLiteral("back");
    bool m_phoneCameraLocked = false;
    bool m_phoneCameraHasPassword = false;
    QString m_phoneCameraUnlockError;
    int m_cameraFrameCounter = 0;

    int m_watchBattery = -1;
    bool m_watchCharging = false;
    QString m_watchWifi;
    QString m_watchBtKeyboard;
    QString m_watchBtMouse;
    QString m_watchLastKey;
    bool m_watchScreenStreaming = false;
    int m_watchScreenCounter = 0;
    QString m_watchScreenError;
    bool m_voiceBusy = false;
    QString m_voiceLastTranscript;
    QString m_voiceLastReply;
    double m_voiceLastScore = 0.0;
    QString m_voicePendingApproval;
    quint64 m_voiceSeq = 0;

    QString m_statusText;
    bool m_statusIsError = false;
    QVariantList m_activityLog;
};

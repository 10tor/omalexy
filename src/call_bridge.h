#pragma once

#include <QDBusMessage>
#include <QObject>
#include <QProcess>
#include <QString>
#include <QTimer>

class CallBridge : public QObject {
    Q_OBJECT

public:
    explicit CallBridge(QObject *parent = nullptr);
    ~CallBridge() override;

    bool hfpAvailable() const { return m_adapterPowered && !m_pwLoopbackPath.isEmpty(); }
    bool hfpConnected() const { return m_hfpConnected; }
    bool hfpPaired() const { return !m_pairedPhonePath.isEmpty(); }
    QString hfpDeviceName() const { return m_hfpDeviceName; }
    QString bluetoothAdapterAddress() const { return m_adapterAddress; }
    QString bluetoothAdapterName() const { return m_adapterName; }
    bool callAudioActive() const { return m_callAudioActive; }
    bool laptopMicMuted() const { return m_laptopMicMuted; }
    QString hfpCallState() const { return m_hfpCallState; }
    QString hfpCaller() const { return m_hfpCaller; }

    // Call control via PipeWire HFP (org.pipewire.Telephony)
    bool hasIncomingHfpCall() const;
    bool hasActiveHfpCall() const;
    bool answerHfpCall();
    bool hangupHfpCall();
    bool dialHfpCall(const QString &number);

    // Two-way PipeWire SCO audio bridge (phone SCO <-> laptop speaker/mic)
    void ensureAudioBridgeForActiveCall();
    void stopCallAudioBridge();
    bool toggleLaptopMicMute();
    bool transferCallToPhone();
    bool transferCallToLaptop();

    // BlueZ pairing/connection helper
    QString enableLaptopCallAudio(QString *btAddressOut = nullptr,
                                  QString *btNameOut = nullptr,
                                  bool *needsPairingOut = nullptr);

signals:
    void stateChanged();
    void hfpCallUpdated(const QString &state, const QString &caller);
    void statusMessage(const QString &message, bool isError);

private slots:
    void onTelephonyChanged(const QDBusMessage &msg);
    void onBluezChanged(const QDBusMessage &msg);
    void tryStartScoLoopbacks();

private:
    void refreshTelephonyState();
    void refreshBluezState();
    void applyBluezManagedObjects(const QDBusMessage &reply);
    void applyTelephonyManagedObjects(const QDBusMessage &reply);
    void updateHfpConnectedFlag();
    void activateTransportIfNeeded();
    bool findScoNodes(QString *sourceNodeOut, QString *sinkNodeOut, bool *nativeStreamOut = nullptr) const;
    int findTxStreamNodeId() const;
    void startScoLoopbacksFromNodes(const QString &scoSource, const QString &scoSink, bool nativeStream);
    void applyMicMuteToPipeWire(bool muted);
    void stopLoopbackProcesses();

    QString m_pwLoopbackPath;
    QString m_pwDumpPath;
    QString m_wpctlPath;

    // BlueZ adapter & phone state
    QString m_adapterPath;
    QString m_adapterAddress;
    QString m_adapterName;
    bool m_adapterPowered = false;
    QString m_pairedPhonePath;
    QString m_pairedPhoneName;
    QString m_connectedPhonePath;
    QString m_hfpDeviceName;
    bool m_bluezHfpConnected = false;

    // org.pipewire.Telephony state
    QString m_agPath;
    QString m_agAddress;
    QString m_transportState;
    QString m_hfpCallPath;
    QString m_hfpCallState;
    QString m_hfpCaller;
    bool m_hfpConnected = false;

    // SCO loopback state
    QTimer m_scoRetryTimer;
    QTimer m_telephonyRefreshTimer;
    QTimer m_bluezRefreshTimer;
    int m_scoRetryCount = 0;
    bool m_wantAudioBridge = false;
    bool m_pendingTransferToLaptop = false;
    bool m_callAudioActive = false;
    bool m_laptopMicMuted = false;
    QString m_activeScoSource;
    QString m_activeScoSink;
    QProcess *m_rxLoopback = nullptr;
    QProcess *m_txLoopback = nullptr;
    bool m_bluezRefreshInFlight = false;
    bool m_telephonyRefreshInFlight = false;
    bool m_scoProbeInFlight = false;
    bool m_txNodeProbeInFlight = false;
    int m_cachedTxNodeId = -1;
};
